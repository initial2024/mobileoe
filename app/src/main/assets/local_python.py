"""Restricted Python used for explicit in-chat runs. Manual code blocks use their own runner."""
import ast
import builtins
import json
import math
import operator
import re
import sys


class _OutsideSubset(Exception):
    pass


class _LimitExceeded(Exception):
    pass


_OPERATIONS = {
    ast.Add: operator.add, ast.Sub: operator.sub, ast.Mult: operator.mul,
    ast.Div: operator.truediv, ast.FloorDiv: operator.floordiv, ast.Mod: operator.mod,
    ast.Pow: operator.pow,
}
_ALLOWED = (
    ast.Module, ast.Expr, ast.Assign, ast.Name, ast.Load, ast.Store, ast.Constant,
    ast.If, ast.IfExp, ast.Compare, ast.Eq, ast.NotEq, ast.Lt, ast.LtE, ast.Gt, ast.GtE,
    ast.BoolOp, ast.And, ast.Or, ast.UnaryOp, ast.UAdd, ast.USub, ast.Not,
    ast.For, ast.Break, ast.Continue, ast.Pass,
    ast.FunctionDef, ast.arguments, ast.arg, ast.Return, ast.Call,
)


class _CheckSource(ast.NodeTransformer):
    def __init__(self, names):
        self.names = names

    def generic_visit(self, node):
        if not isinstance(node, _ALLOWED):
            raise _OutsideSubset()
        return super().generic_visit(node)

    def visit_Constant(self, node):
        v = node.value
        if v is None or type(v) is bool:
            return node
        if type(v) is str and len(v) <= 1000:
            return node
        if type(v) is int and v.bit_length() <= 256:
            return node
        if type(v) is float and math.isfinite(v):
            return node
        raise _OutsideSubset()

    def visit_Name(self, node):
        if node.id.startswith("_"):
            raise _OutsideSubset()
        return node

    def visit_arg(self, node):
        if node.arg.startswith("_") or node.annotation is not None:
            raise _OutsideSubset()
        return self.generic_visit(node)

    def visit_Call(self, node):
        if not isinstance(node.func, ast.Name) or node.func.id not in self.names or node.keywords or len(node.args) > 16:
            raise _OutsideSubset()
        return self.generic_visit(node)

    def visit_FunctionDef(self, node):
        if node.name.startswith("_") or node.decorator_list or node.returns is not None:
            raise _OutsideSubset()
        return self.generic_visit(node)

    def visit_BinOp(self, node):
        if type(node.op) not in _OPERATIONS:
            raise _OutsideSubset()
        return ast.copy_location(ast.Call(
            func=ast.Name(id="_op", ctx=ast.Load()),
            args=[ast.Constant(type(node.op).__name__), self.visit(node.left), self.visit(node.right)],
            keywords=[],
        ), node)

    def visit_AugAssign(self, node):
        if not isinstance(node.target, ast.Name):
            raise _OutsideSubset()
        left = ast.Name(id=node.target.id, ctx=ast.Load())
        operation = ast.BinOp(left=left, op=node.op, right=node.value)
        assignment = ast.Assign(targets=[self.visit(node.target)], value=self.visit_BinOp(operation))
        return ast.copy_location(assignment, node)

    def visit_JoinedStr(self, node):
        parts = []
        for item in node.values:
            if isinstance(item, ast.Constant):
                parts.append(self.visit_Constant(item))
                continue
            if not isinstance(item, ast.FormattedValue) or item.conversion != -1:
                raise _OutsideSubset()
            spec = item.format_spec
            pattern = ""
            if spec is not None:
                if len(spec.values) != 1 or not isinstance(spec.values[0], ast.Constant):
                    raise _OutsideSubset()
                pattern = spec.values[0].value
                if re.fullmatch(r"[0-9]{0,2}(?:\.[0-9]{1,2})?[dfeg%]", pattern, re.I) is None:
                    raise _OutsideSubset()
            parts.append(ast.Call(ast.Name("_format", ast.Load()),
                                  [self.visit(item.value), ast.Constant(pattern)], []))
        return ast.copy_location(ast.Call(ast.Name("_join", ast.Load()), parts, []), node)


_OP_BY_NAME = {key.__name__: value for key, value in _OPERATIONS.items()}


def _op(name, x, y):
    if type(x) not in (int, float, bool) or type(y) not in (int, float, bool):
        raise _OutsideSubset()
    if name == "Pow" and abs(y) > 64:
        raise _LimitExceeded()
    value = _OP_BY_NAME[name](x, y)
    if type(value) is int and value.bit_length() <= 256:
        return value
    if type(value) is float and math.isfinite(value):
        return value
    raise _LimitExceeded()


def _range(*args):
    value = range(*args)
    if len(value) > 1000:
        raise _LimitExceeded()
    return value


def _format(value, pattern):
    if type(value) not in (str, int, float, bool, type(None)):
        raise _OutsideSubset()
    return format(value, pattern)


def _join(*parts):
    if sum(map(len, parts)) > 1000:
        raise _LimitExceeded()
    return "".join(parts)


def _run_local_python(source, snapshot_json=""):
    lines = []
    remaining = 4000
    steps = 20_000

    def emit(*args):
        nonlocal remaining
        if any(type(value) not in (type(None), int, float, bool, str) for value in args):
            raise _OutsideSubset()
        # Fresh scopes expose no app, browser, modules or file handles to this code.
        text = " ".join(str(value) for value in args)
        if remaining <= 0 or len(text) + 1 > remaining:
            raise _LimitExceeded()
        remaining -= len(text) + 1
        lines.append(text)

    def trace(frame, event, arg):
        nonlocal steps
        if frame.f_code.co_filename != "<local-python>":
            return None
        steps -= 1
        if steps <= 0:
            raise _LimitExceeded()
        return trace

    allowed_builtins = {
        "print": emit, "range": _range, "abs": abs, "round": round,
        "min": min, "max": max, "len": len, "sum": sum,
    }
    queried = set()

    def read_local(key):
        if type(key) is not str or key not in snapshot:
            raise _OutsideSubset()
        queried.add(key)
        return snapshot[key]

    status, detail = "completed", ""
    previous_trace = sys.gettrace()
    try:
        if len(source) > 4000 or len(snapshot_json) > 4096:
            raise _OutsideSubset()
        if snapshot_json:
            snapshot = json.loads(snapshot_json)
            if type(snapshot) is not dict or len(snapshot) > 12 or any(
                type(value) not in (type(None), int, float, bool, str) for value in snapshot.values()
            ):
                raise _OutsideSubset()
            allowed_builtins["read_local"] = read_local
        tree = ast.parse(source, filename="<local-python>")
        names = set(allowed_builtins)
        names.update(node.name for node in ast.walk(tree) if isinstance(node, ast.FunctionDef))
        tree = _CheckSource(names).visit(tree)
        tree = ast.fix_missing_locations(tree)
        compiled = compile(tree, "<local-python>", "exec")
        sys.settrace(trace)
        builtins.exec(compiled, {
            "__builtins__": allowed_builtins, "_op": _op, "_format": _format, "_join": _join,
        })
        if snapshot_json and not queried:
            lines.clear()
            status = "failed"
            detail = "代码没有读取本机数据。请以本机查询卡片上的数值为准。"
    except _OutsideSubset:
        if snapshot_json:
            lines.clear()
            status = "failed"
            detail = "代码超出了本次只读查询范围。请以本机查询卡片上的数值为准。"
        else:
            status = "requires_manual"
            detail = "超出自动执行范围。检查代码后，可在代码块手动运行。"
    except (_LimitExceeded, RecursionError, OverflowError):
        status = "failed"
        detail = "已达到本地计算或输出上限。"
    except Exception as error:
        status = "failed"
        detail = type(error).__name__ + ": " + str(error)[:500]
    finally:
        sys.settrace(previous_trace)

    if snapshot_json and status != "completed":
        lines.clear()
    output = "\n".join(lines)
    if detail:
        output = (output + "\n\n" if output else "") + detail
    return json.dumps({"status": status, "output": output}, ensure_ascii=False)
