"""Python transliterations of the pure logic added with the voice / code-runner / benchmark work, checked with the
same expectations as the Kotlin unit tests. It proves the algorithms and the hand-derived test values, not the Kotlin syntax."""
import re

# ---------------- VoskLogic
def json_string(js, key):
    k = js.find('"' + key + '"')
    if k < 0:
        return None
    i = js.find(':', k + len(key) + 2)
    if i < 0:
        return None
    i += 1
    while i < len(js) and js[i].isspace():
        i += 1
    if i >= len(js) or js[i] != '"':
        return None
    i += 1
    sb = []
    while i < len(js):
        c = js[i]
        if c == '"':
            return ''.join(sb)
        if c == '\\' and i + 1 < len(js):
            n = js[i + 1]
            if n == 'u':
                code = None
                if i + 5 < len(js):
                    try:
                        code = int(js[i + 2:i + 6], 16)
                    except ValueError:
                        code = None
                if code is not None:
                    sb.append(chr(code)); i += 6
                else:
                    sb.append('u'); i += 2
            else:
                sb.append({'n': '\n', 't': '\t', 'r': '\r', 'b': '\b'}.get(n, n)); i += 2
        else:
            sb.append(c); i += 1
    return None

final_text = lambda j: (json_string(j, 'text') or '').strip()
partial_text = lambda j: (json_string(j, 'partial') or '').strip()

def looks_like_model(paths):
    s = [p.replace('\\', '/') for p in paths]
    return 'am/final.mdl' in s or 'conf/model.conf' in s

def choose_model(names, preferred, tag):
    if not names:
        return None
    if preferred and preferred in names:
        return preferred
    lang = (tag or '').split('-')[0].lower()
    has = lambda n, *t: any(x in n.lower() for x in t)
    by = None
    if lang == 'zh':
        by = next((n for n in names if has(n, '-cn', '_cn', 'zh', 'chinese')), None)
    elif lang == 'en':
        by = next((n for n in names if has(n, '-en', '_en', 'english')), None)
    return by or names[0]

assert final_text("{\n  \"text\" : \"hello world\"\n}") == "hello world"
assert partial_text("{ \"partial\" : \"hel\" }") == "hel"
assert final_text('{"partial":"x"}') == "" and final_text("not json") == ""
assert final_text('{"text":"a \\"b\\"\\nc"}') == 'a "b"\nc'
assert partial_text('{"partial" : "\\u4f60\\u597d"}') == "\u4f60\u597d"
assert final_text('{"text":"abc') == ""
assert looks_like_model(["am/final.mdl", "conf/mfcc.conf"]) and looks_like_model(["conf/model.conf"]) and looks_like_model(["am\\final.mdl"])
assert not looks_like_model(["readme.txt", "model.pte"]) and not looks_like_model([])
names = ["vosk-model-small-cn-0.22", "vosk-model-small-en-us-0.15"]
assert choose_model(names, "vosk-model-small-en-us-0.15", "zh-CN") == "vosk-model-small-en-us-0.15"
assert choose_model(names, "", "zh-CN") == "vosk-model-small-cn-0.22"
assert choose_model(names, "", "en-US") == "vosk-model-small-en-us-0.15"
assert choose_model(names, "", "fr-FR") == "vosk-model-small-cn-0.22"
assert choose_model(names, "gone", None) == "vosk-model-small-cn-0.22" and choose_model([], "", "en-US") is None

# ---------------- TtsVoicePicker
def pick(c, tag, offline):
    lang = tag.split('-')[0].lower()
    pool = [v for v in c if not v[4] and v[1].lower().split('-')[0].split('_')[0] == lang]
    if offline:
        pool = [v for v in pool if not v[2]]
    if not pool:
        return None
    return sorted(pool, key=lambda v: (not v[1].lower() == tag.lower(), -v[3]))[0]
V = [("en-us-offline", "en-US", False, 300, False), ("en-gb-network", "en-GB", True, 400, False),
     ("zh-cn-offline", "zh-CN", False, 200, False), ("en-us-missing", "en-US", False, 500, True)]
assert pick(V, "en-US", False)[0] == "en-us-offline" and pick(V, "en-US", True)[0] == "en-us-offline"
assert pick(V, "zh-CN", True)[0] == "zh-cn-offline" and pick(V, "fr-FR", False) is None
net = [("de-net", "de-DE", True, 400, False)]
assert pick(net, "de-DE", True) is None and pick(net, "de-DE", False)[0] == "de-net"
assert pick([("a", "en-GB", False, 100, False), ("b", "en-AU", False, 300, False)], "en-US", True)[0] == "b"

# ---------------- CodeRunnerLogic
def js_quote(t):
    out = ['"']
    for c in t:
        out.append({'"': '\\"', '\\': '\\\\', '\n': '\\n', '\r': '\\r', '\t': '\\t', '\u2028': '\\u2028',
                    '\u2029': '\\u2029', '<': '\\u003c'}.get(c, c if c >= ' ' else '\\u%04x' % ord(c)))
    out.append('"')
    return ''.join(out)

def cap(t, m=20000):
    return t if len(t) <= m else t[:m] + "\n…（输出太长，已截断 %d 个字符）" % (len(t) - m)

def split_sql(sql):
    out, cur, none, quote, i, n = [], [], '\0', '\0', 0, len(sql)
    while i < n:
        c = sql[i]
        if quote != none:
            cur.append(c)
            if c == quote:
                if i + 1 < n and sql[i + 1] == quote:
                    cur.append(sql[i + 1]); i += 1
                else:
                    quote = none
        elif c in "'\"`":
            quote = c; cur.append(c)
        elif c == '-' and i + 1 < n and sql[i + 1] == '-':
            while i < n and sql[i] != '\n':
                i += 1
            continue
        elif c == '/' and i + 1 < n and sql[i + 1] == '*':
            end = sql.find('*/', i + 2)
            i = n if end < 0 else end + 2
            continue
        elif c == ';':
            s = ''.join(cur).strip()
            if s:
                out.append(s)
            cur = []
        else:
            cur.append(c)
        i += 1
    last = ''.join(cur).strip()
    if last:
        out.append(last)
    return out

def format_table(cols, rows, total=None, max_rows=200, max_w=40):
    total = len(rows) if total is None else total
    if not cols:
        return ""
    shown = rows[:max_rows]
    cell = lambda s: (lambda one: one[:max_w - 1] + "…" if len(one) > max_w else one)(s.replace('\n', ' ').replace('\r', ' '))
    widths = [len(cell(c)) for c in cols]
    for r in shown:
        for i in range(len(cols)):
            if i < len(r):
                widths[i] = max(widths[i], len(cell(r[i])))
    def line(cells):
        s = ""
        for i in range(len(cols)):
            if i > 0:
                s += " | "
            v = cell(cells[i]) if i < len(cells) else ""
            s += v
            if i < len(cols) - 1:
                s += " " * (widths[i] - len(v))
        return s
    out = line(cols) + "\n" + "-" * max(sum(widths) + 3 * (len(cols) - 1), 1) + "\n"
    for r in shown:
        out += line(r) + "\n"
    out += "(%d 行" % total + ("，只显示前 %d 行" % len(shown) if total > len(shown) else "") + ")\n"
    return out

assert js_quote('a"b\\c\n</script>') == '"a\\"b\\\\c\\n\\u003c/script>"'
assert js_quote("\u0001") == '"\\u0001"' and js_quote("\u2028") == '"\\u2028"' and js_quote("") == '""'
assert cap("abc", 3) == "abc" and cap("abcdef", 3) == "abc\n…（输出太长，已截断 3 个字符）"
assert split_sql("select 1; select 'a;b' ; -- c;d\n insert into t values (1);") == ["select 1", "select 'a;b'", "insert into t values (1)"]
assert split_sql('select "x;y" from t') == ['select "x;y" from t']
assert split_sql("select 1; /* a;b */ select 2") == ["select 1", "select 2"]
assert split_sql("select 'it''s;ok';") == ["select 'it''s;ok'"] and split_sql("  ;; \n ") == []
assert format_table(["id", "name"], [["1", "alice"], ["22", "bob"]]) == "id | name\n----------\n1  | alice\n22 | bob\n(2 行)\n"
assert "(10 行，只显示前 2 行)" in format_table(["n"], [["1"], ["2"], ["3"]], 10, 2, 40)
assert "xxxxxxxxx…" in format_table(["c"], [["x" * 100]], 1, 200, 10) and format_table([], []) == ""

# ---------------- Benchmark
def median(v):
    if not v:
        return 0.0
    s = sorted(v); n = len(s)
    return s[n // 2] if n % 2 else (s[n // 2 - 1] + s[n // 2]) / 2.0

def summarize(runs):  # runs: (ok, prefill, decode, ttft, error)
    ok = [r for r in runs if r[0]]
    used = ok[1:] if len(ok) >= 3 else ok
    if not used:
        errs = [r[4] for r in runs if not r[0]]
        return dict(ok=0, prefill=0.0, decode=0.0, best=0.0, error=errs[-1] if errs else "没有成功的测量")
    return dict(ok=len(ok), runs=len(runs), prefill=median([r[1] for r in used]), decode=median([r[2] for r in used]),
                ttft=median([r[3] for r in used]), best=max(r[2] for r in used), error=None)

def thread_candidates(cores):
    fit = [t for t in (2, 3, 4, 6, 8) if t <= cores]
    return fit or [max(cores, 1)]

SENT = "The quick brown fox jumps over the lazy dog while the sun sets behind the quiet hills. "
def filler(tokens):
    chars = max(tokens, 1) * 4
    s = ""
    while len(s) < chars:
        s += SENT
    return s[:chars].rstrip()

assert median([]) == 0.0 and median([5.0, 1.0, 3.0]) == 3.0 and median([4.0, 1.0, 3.0, 2.0]) == 2.5
g = lambda p, d, t=0.5: (True, p, d, t, None)
s = summarize([g(50.0, 5.0), g(100.0, 10.0), g(110.0, 12.0), g(120.0, 11.0)])
assert s["prefill"] == 110.0 and s["decode"] == 11.0 and s["best"] == 12.0 and s["runs"] == 4 and s["ok"] == 4
s = summarize([g(100.0, 10.0), g(120.0, 14.0)])
assert s["prefill"] == 110.0 and s["decode"] == 12.0
s = summarize([g(100.0, 10.0), (False, 0, 0, 0, "x")])
assert s["ok"] == 1 and s["prefill"] == 100.0
s = summarize([(False, 0, 0, 0, "first"), (False, 0, 0, 0, "boom")])
assert s["ok"] == 0 and s["error"] == "boom" and s["decode"] == 0.0
assert thread_candidates(4) == [2, 3, 4] and thread_candidates(12) == [2, 3, 4, 6, 8] and thread_candidates(1) == [1]
assert 36 <= len(filler(10)) <= 40 and 3996 <= len(filler(1000)) <= 4000 and filler(0)
assert "%.1f" % 123.45 == "123.5" and "%.1f" % 9.87 == "9.9" and "%.2f" % 0.456 == "0.46"

# ---------------- SpeechText
def speakable(md):
    s = md.replace("\r\n", "\n")
    s = re.sub(r"```[\s\S]*?(```|\Z)", "\n", s)
    s = re.sub(r"`([^`\n]*)`", r"\1", s)
    s = re.sub(r"\[([^\]\n]*)\]\(([^)\n]*)\)", r"\1", s)
    s = re.sub(r"(?m)^[ \t]{0,3}#{1,6}[ \t]*", "", s)
    s = re.sub(r"(?m)^[ \t]*[-*+][ \t]+", "", s)
    s = re.sub(r"\*\*|\*|~~", "", s)
    s = re.sub(r"[ \t]+", " ", s)
    s = re.sub(r"\n{3,}", "\n\n", s)
    return s.strip()

def guess_tag(text):
    letters = [c for c in text if c.isalpha()]
    cjk = sum(1 for c in letters if 0x4E00 <= ord(c) <= 0x9FFF or 0x3400 <= ord(c) <= 0x4DBF)
    return "zh-CN" if letters and cjk * 100 // len(letters) >= 15 else "en-US"

def chunk(text, m):
    if len(text) <= m:
        return [text]
    out, rest = [], text
    while len(rest) > m:
        cut = rest.rfind("\n", 0, m + 1)
        if cut < m // 2:
            cut = max(rest.rfind("。", 0, m + 1), rest.rfind(". ", 0, m + 1), rest.rfind("！", 0, m + 1), rest.rfind("？", 0, m + 1))
        if cut < m // 2:
            cut = m
        piece = rest[:cut + 1].strip()
        if piece:
            out.append(piece)
        rest = rest[cut + 1:]
    if rest.strip():
        out.append(rest.strip())
    return out

md = "# Title\n\nSome **bold** and `code` text.\n\n- item one\n- item two\n\n```python\nprint('x')\n```\nDone."
sp = speakable(md)
assert "```" not in sp and "print" not in sp and "**" not in sp and "#" not in sp
assert all(x in sp for x in ("Title", "bold", "item one", "Done."))
assert guess_tag("你好，今天天气不错") == "zh-CN" and guess_tag("Hello there") == "en-US"
parts = chunk("Sentence number one. " * 500, 1000)
assert len(parts) > 1 and all(len(p) <= 1001 for p in parts)
print("logic ports OK")
