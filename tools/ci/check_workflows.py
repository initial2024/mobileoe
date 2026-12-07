#!/usr/bin/env python3
"""Offline sanity checks for .github/workflows/*.yml (needs PyYAML + bash; otherwise it skips).

  python3 tools/ci/check_workflows.py [DIR]        DIR defaults to .github/workflows

This is NOT GitHub's own validator (nothing here can be: it needs the network). It catches the mistakes
that are easy to make when editing a workflow by hand and that only show up after a push:
  - YAML syntax errors, tabs, duplicate keys
  - jobs without runs-on / steps; steps with both or neither of uses/run; duplicate step ids
  - `needs` pointing at a job that does not exist
  - `steps.<id>` used before (or without) the step that defines it; `inputs.<x>` that is not declared
  - `secrets.` inside an `if:` (GitHub does not allow it); unbalanced `${{ }}`
  - `uses:` not pinned to a version tag; upload-artifact paths inside hidden directories
  - shell syntax of every `run:` block (`bash -n`, with `${{ }}` replaced by a placeholder)
Exit code 1 if there is at least one ERROR (warnings do not fail).
"""
import glob
import os
import re
import subprocess
import sys
import tempfile

try:
    import yaml
except ImportError:  # pragma: no cover
    yaml = None

EXPR = re.compile(r"\$\{\{(.*?)\}\}", re.S)
USES = re.compile(r"^([\w.-]+/[\w./-]+)@([\w./-]+)$")
VERSION_TAG = re.compile(r"^v\d+(\.\d+){0,2}$")
SHA = re.compile(r"^[0-9a-f]{40}$")


def make_loader():
    class Loader(yaml.SafeLoader):
        pass

    def construct_mapping(loader, node, deep=False):
        seen = set()
        for key_node, _ in node.value:
            key = loader.construct_object(key_node, deep=deep)
            if key in seen:
                raise yaml.constructor.ConstructorError(None, None, "duplicate key: %r" % (key,),
                                                        key_node.start_mark)
            seen.add(key)
        return yaml.SafeLoader.construct_mapping(loader, node, deep)

    Loader.add_constructor(yaml.resolver.BaseResolver.DEFAULT_MAPPING_TAG, construct_mapping)
    return Loader


def texts_of(step):
    """Every string in a step that may contain expressions, with a label."""
    for key in ("if", "run", "name", "working-directory"):
        v = step.get(key)
        if isinstance(v, str):
            yield key, v
    for key in ("env", "with"):
        d = step.get(key)
        if isinstance(d, dict):
            for k, v in d.items():
                if isinstance(v, str):
                    yield "%s.%s" % (key, k), v


def bash_syntax(script):
    with tempfile.NamedTemporaryFile("w", suffix=".sh", delete=False, encoding="utf-8") as f:
        f.write(script)
        path = f.name
    try:
        r = subprocess.run(["bash", "-n", path], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                           universal_newlines=True, errors="replace")
        return r.returncode, r.stdout.replace(path, "<run block>")
    finally:
        os.remove(path)


def check_file(path):
    errors, warns = [], []
    name = os.path.basename(path)

    def err(m):
        errors.append("%s: %s" % (name, m))

    def warn(m):
        warns.append("%s: %s" % (name, m))

    with open(path, encoding="utf-8") as f:
        raw = f.read()
    if "\t" in raw:
        err("contains a TAB character (YAML does not allow tabs for indentation)")
    try:
        doc = yaml.load(raw, Loader=make_loader())
    except yaml.YAMLError as e:
        err("YAML error: %s" % str(e).replace("\n", " "))
        return errors, warns
    if not isinstance(doc, dict):
        err("top level is not a mapping")
        return errors, warns

    on = doc.get("on", doc.get(True))  # PyYAML reads the bare key `on` as boolean True
    if on is None:
        err("missing `on:`")
    dispatch_inputs = set()
    if isinstance(on, dict) and isinstance(on.get("workflow_dispatch"), dict):
        dispatch_inputs = set((on["workflow_dispatch"].get("inputs") or {}).keys())
    jobs = doc.get("jobs")
    if not isinstance(jobs, dict) or not jobs:
        err("missing `jobs:`")
        return errors, warns

    for jid, job in jobs.items():
        where = "job `%s`" % jid
        if not isinstance(job, dict):
            err("%s is not a mapping" % where)
            continue
        needs = job.get("needs") or []
        if isinstance(needs, str):
            needs = [needs]
        for n in needs:
            if n not in jobs:
                err("%s: needs `%s` which is not a job" % (where, n))
        if "uses" in job:  # reusable workflow call
            continue
        if "runs-on" not in job:
            err("%s: missing runs-on" % where)
        if "timeout-minutes" not in job:
            warn("%s: no timeout-minutes (a hung step would burn the whole 6 hours)" % where)
        steps = job.get("steps")
        if not isinstance(steps, list) or not steps:
            err("%s: missing steps" % where)
            continue
        if isinstance(job.get("if"), str) and "secrets." in job["if"]:
            err("%s: `secrets` is not available in `if:`" % where)

        ids_so_far = set()
        all_ids = [s.get("id") for s in steps if isinstance(s, dict) and s.get("id")]
        for dup in {i for i in all_ids if all_ids.count(i) > 1}:
            err("%s: duplicate step id `%s`" % (where, dup))
        for idx, step in enumerate(steps, 1):
            label = "%s step %d (%s)" % (where, idx, step.get("name") or step.get("uses") or "run")
            if not isinstance(step, dict):
                err("%s: not a mapping" % label)
                continue
            has_uses, has_run = "uses" in step, "run" in step
            if has_uses == has_run:
                err("%s: needs exactly one of `uses` / `run`" % label)
            if has_uses:
                u = str(step["uses"])
                if not u.startswith("./"):
                    m = USES.match(u)
                    if not m:
                        err("%s: odd `uses: %s`" % (label, u))
                    elif not (VERSION_TAG.match(m.group(2)) or SHA.match(m.group(2))):
                        warn("%s: `%s` is not pinned to a version tag (@v1) or a commit sha" % (label, u))
                if u.startswith("actions/upload-artifact"):
                    for line in str((step.get("with") or {}).get("path", "")).splitlines():
                        line = line.strip().lstrip("!")
                        if re.match(r"^\.[^/.]", line) or re.search(r"/\.[^/.][^/]*/", "/" + line):
                            warn("%s: artifact path `%s` is inside a hidden directory; "
                                 "upload-artifact skips hidden files by default" % (label, line))
            for where_txt, txt in texts_of(step):
                if txt.count("${{") != txt.count("}}"):
                    err("%s: unbalanced ${{ }} in %s" % (label, where_txt))
                for expr in EXPR.findall(txt):
                    for sid in re.findall(r"\bsteps\.([A-Za-z0-9_-]+)\b", expr):
                        if sid not in ids_so_far:
                            err("%s: `steps.%s` in %s is not defined by an earlier step" % (label, sid, where_txt))
                    for inp in re.findall(r"\binputs\.([A-Za-z0-9_-]+)\b", expr):
                        if inp not in dispatch_inputs:
                            err("%s: `inputs.%s` in %s is not declared under workflow_dispatch.inputs"
                                % (label, inp, where_txt))
                    for nd in re.findall(r"\bneeds\.([A-Za-z0-9_-]+)\b", expr):
                        if nd not in needs:
                            err("%s: `needs.%s` used but not listed in needs" % (label, nd))
                    if where_txt == "if" and "secrets." in expr:
                        err("%s: `secrets` is not available in `if:`" % label)
            if isinstance(step.get("if"), str) and "secrets." in step["if"]:
                err("%s: `secrets` is not available in `if:`" % label)
            if has_run and step.get("shell", "bash") in ("bash", "sh"):
                script = EXPR.sub("__EXPR__", str(step["run"]))
                rc, out = bash_syntax(script)
                if rc != 0:
                    err("%s: shell syntax error: %s" % (label, out.strip().replace("\n", " | ")))
            if step.get("id"):
                ids_so_far.add(step["id"])
    return errors, warns


def main(argv=None):
    argv = sys.argv[1:] if argv is None else argv
    d = argv[0] if argv else os.path.join(".github", "workflows")
    if yaml is None:
        print("check_workflows: PyYAML not installed - skipped")
        return 0
    files = sorted(glob.glob(os.path.join(d, "*.yml")) + glob.glob(os.path.join(d, "*.yaml")))
    if not files:
        print("check_workflows: no workflow files in %s" % d)
        return 0
    n_err = n_warn = 0
    for f in files:
        errors, warns = check_file(f)
        for w in warns:
            print("WARN  " + w)
        for e in errors:
            print("ERROR " + e)
        n_err += len(errors)
        n_warn += len(warns)
    print("check_workflows: %d file(s), %d error(s), %d warning(s)" % (len(files), n_err, n_warn))
    return 1 if n_err else 0


if __name__ == "__main__":
    sys.exit(main())
