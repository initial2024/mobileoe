#!/usr/bin/env python3
"""Report helpers for the CI workflows (standard library only; Python 3.8+).

They only *describe* a build for people reading the run page on a phone; they never decide whether a
build passes, and every workflow step that calls them is marked continue-on-error.

  errors   LOG [--root DIR] [--title T] [--max N] [--out F] [--annotate]   compiler / Gradle errors -> markdown
  tests    DIR [--max N] [--out FILE]                             JUnit XML results -> markdown
  apk-info APK [--ci-keystore F] [--expect-version V] [--out F]   size, hash, version, permissions, signer
  notes    --tag T --apk APK --key-kind release|ci --cert HEX     GitHub Release notes -> markdown
"""
import argparse
import glob
import os
import re
import sys
import xml.etree.ElementTree as ET
import zipfile

import ci_common as cc

ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")
# Kotlin 2.x (K2):  e: file:///abs/path/File.kt:12:34 message
KT_K2 = re.compile(r"^e: (?:file://)?(?P<path>/.+?\.kts?):(?P<line>\d+):(?P<col>\d+)\s+(?P<msg>.*)$")
# Kotlin 1.x (K1):  e: /abs/path/File.kt: (12, 34): message
KT_K1 = re.compile(r"^e: (?:file://)?(?P<path>/.+?\.kts?): ?\((?P<line>\d+), ?(?P<col>\d+)\): ?(?P<msg>.*)$")
JAVAC = re.compile(r"^(?P<path>/.+?\.java):(?P<line>\d+): error: (?P<msg>.*)$")
TASK_FAILED = re.compile(r"^> Task (?P<task>\S+) FAILED\s*$")
WRONG_END = re.compile(r"^\* (Try|Exception is|Get more help|What went wrong)")


# ------------------------------------------------------------------------------------- errors
def rel_path(path, root):
    if root:
        r = root.rstrip("/") + "/"
        if path.startswith(r):
            return path[len(r):]
    i = path.rfind("/app/src/")
    if i >= 0:
        return path[i + 1:]
    return path


def collect_errors(text, root=""):
    """Pulls the interesting lines out of a Gradle console log.

    Returns a dict: kotlin / java -> [(path, line, col, message, context_lines)], aapt -> [line],
    tasks -> [task path], wrong -> [text of each '* What went wrong:' block], failed -> bool.
    """
    lines = ANSI.sub("", text).splitlines()
    res = {"kotlin": [], "java": [], "aapt": [], "tasks": [], "wrong": [], "failed": False}
    seen = set()

    def add(key, item):
        k = (key, item)
        if k not in seen:
            seen.add(k)
            res[key].append(item)

    i, n = 0, len(lines)
    while i < n:
        line = lines[i].rstrip()
        if line.startswith("FAILURE: Build failed") or line.startswith("BUILD FAILED"):
            res["failed"] = True
        if line.startswith("* What went wrong:"):
            j = i + 1
            block = []
            while j < n and not WRONG_END.match(lines[j]):
                block.append(lines[j].rstrip())
                j += 1
            while block and not block[-1]:
                block.pop()
            if block:
                add("wrong", "\n".join(block[:40]))
            i = j
            continue
        m = TASK_FAILED.match(line)
        if m:
            add("tasks", m.group("task"))
        elif line.startswith("e: "):
            m = KT_K2.match(line) or KT_K1.match(line)
            if m:
                add("kotlin", (rel_path(m.group("path"), root), int(m.group("line")), int(m.group("col")),
                               m.group("msg").strip(), ()))
            else:
                add("kotlin", ("", 0, 0, line[3:].strip(), ()))
        else:
            m = JAVAC.match(line)
            if m:
                ctx = tuple(x.rstrip() for x in lines[i + 1:i + 3])
                add("java", (rel_path(m.group("path"), root), int(m.group("line")), 0,
                             m.group("msg").strip(), ctx))
            elif "AAPT" in line and "error" in line.lower():
                add("aapt", line.strip())
        i += 1
    return res


def fmt_entry(e):
    path, line, col, msg, ctx = e
    msg = msg if len(msg) <= 500 else msg[:500] + " …"
    if path:
        loc = "%s:%d" % (path, line) + (":%d" % col if col else "")
        s = "%s  %s" % (loc, msg)
    else:
        s = msg
    for c in ctx:
        s += "\n    " + c
    return s


def fence(text):
    return "```text\n" + text.replace("```", "'''") + "\n```"


def render_errors_md(res, tail, max_entries=60, title="构建失败"):
    out = ["### ❌ %s" % title, ""]
    if res["tasks"]:
        out += ["失败的任务：" + "、".join("`%s`" % t for t in res["tasks"][:6]), ""]
    found = False
    for key, label in (("kotlin", "Kotlin 编译错误"), ("java", "Java 编译错误")):
        items = res[key]
        if not items:
            continue
        found = True
        extra = "，只列前 %d 个" % max_entries if len(items) > max_entries else ""
        out.append("**%s（%d 个%s）**" % (label, len(items), extra))
        out.append(fence("\n".join(fmt_entry(e) for e in items[:max_entries])))
        out.append("")
    if res["aapt"]:
        found = True
        out.append("**资源 / AAPT 错误（%d 行）**" % len(res["aapt"]))
        out.append(fence("\n".join(res["aapt"][:max_entries])))
        out.append("")
    if res["wrong"]:
        found = True
        out.append("**Gradle 报告（What went wrong）**")
        out.append(fence("\n\n".join(res["wrong"][:3])))
        out.append("")
    if not found:
        out.append("没能自动识别出具体错误，下面是日志的最后几十行：")
        out.append(fence("\n".join(tail)))
        out.append("")
    out.append("> 把上面的内容整块复制给 AI 会话即可修复；完整日志在本次运行的 `reports` 产物里。")
    return "\n".join(out) + "\n"


def annotations(res, limit=10):
    """GitHub workflow commands (file/line pinned errors). GitHub shows only the first ~10 per step."""
    out = []
    for key, title in (("kotlin", "Kotlin 编译错误"), ("java", "Java 编译错误")):
        for path, line, col, msg, _ctx in res[key]:
            if not path:
                continue
            props = "file=%s,line=%d" % (cc.gh_escape_prop(path), line)
            if col:
                props += ",col=%d" % col
            props += ",title=%s" % cc.gh_escape_prop(title)
            out.append("::error %s::%s" % (props, cc.gh_escape_data(msg)))
            if len(out) >= limit:
                return out
    return out


def cmd_errors(a):
    try:
        with open(a.log, encoding="utf-8", errors="replace") as f:
            text = f.read()
    except OSError:
        emit("### ❌ %s\n\n没有找到日志 `%s`。\n" % (a.title, a.log), a.out)
        return 0
    res = collect_errors(text, a.root)
    tail = ANSI.sub("", text).splitlines()[-40:]
    emit(render_errors_md(res, tail, a.max, a.title), a.out)
    if a.annotate:
        for line in annotations(res):
            print(line)
    return 0


# ------------------------------------------------------------------------------------- tests
def parse_junit(dirpath):
    files = sorted(glob.glob(os.path.join(dirpath, "**", "TEST-*.xml"), recursive=True))
    r = {"files": len(files), "total": 0, "failed": 0, "skipped": 0, "time": 0.0, "bad": []}
    for f in files:
        try:
            root = ET.parse(f).getroot()
        except (ET.ParseError, OSError):
            continue
        for tc in root.iter("testcase"):
            r["total"] += 1
            try:
                r["time"] += float(tc.get("time") or 0)
            except ValueError:
                pass
            name = "%s.%s" % ((tc.get("classname") or "").rsplit(".", 1)[-1], tc.get("name") or "?")
            bad = tc.find("failure")
            if bad is None:
                bad = tc.find("error")
            if bad is not None:
                r["failed"] += 1
                msg = (bad.get("message") or bad.text or "").strip()
                r["bad"].append((name, msg.splitlines()[0] if msg else ""))
            elif tc.find("skipped") is not None:
                r["skipped"] += 1
    return r


def md_cell(s, limit=200):
    s = s.replace("|", "\\|").replace("`", "'").replace("\n", " ")
    return s if len(s) <= limit else s[:limit] + " …"


def render_tests_md(r, max_rows=30):
    out = ["### 🧪 Kotlin 单元测试（不阻塞）", ""]
    if r["total"] == 0:
        out.append("没有生成测试结果——多半是测试代码没能编译，或测试任务没跑起来（原因见日志）。")
    elif r["failed"] == 0:
        out.append("✅ 全部通过：%d 个（跳过 %d 个，用时 %.1f 秒）。" % (r["total"], r["skipped"], r["time"]))
    else:
        out.append("❌ 失败 %d 个 / 共 %d 个（跳过 %d 个）。这不影响 APK。" % (r["failed"], r["total"], r["skipped"]))
        out += ["", "| 测试 | 原因 |", "|---|---|"]
        for name, msg in r["bad"][:max_rows]:
            out.append("| `%s` | %s |" % (md_cell(name), md_cell(msg)))
        if len(r["bad"]) > max_rows:
            out.append("| … | 另有 %d 个失败未列出 |" % (len(r["bad"]) - max_rows))
    return "\n".join(out) + "\n"


def cmd_tests(a):
    emit(render_tests_md(parse_junit(a.dir), a.max), a.out)
    return 0


# ------------------------------------------------------------------------------------- apk-info
def parse_badging(text):
    info = {"package": None, "code": None, "name": None, "min_sdk": None, "target_sdk": None,
            "perms": [], "debuggable": False}
    for line in text.splitlines():
        if line.startswith("package:"):
            m = re.search(r"\bname='([^']*)'", line)
            info["package"] = m.group(1) if m else None
            m = re.search(r"versionCode='([^']*)'", line)
            info["code"] = m.group(1) if m else None
            m = re.search(r"versionName='([^']*)'", line)
            info["name"] = m.group(1) if m else None
        elif line.startswith("sdkVersion:"):
            m = re.match(r"sdkVersion:'(\d+)'", line)
            info["min_sdk"] = m.group(1) if m else None
        elif line.startswith("targetSdkVersion:"):
            m = re.match(r"targetSdkVersion:'(\d+)'", line)
            info["target_sdk"] = m.group(1) if m else None
        elif line.startswith("uses-permission:"):
            m = re.search(r"name='([^']*)'", line)
            if m:
                info["perms"].append(m.group(1))
        elif line.startswith("application-debuggable"):
            info["debuggable"] = True
    return info


def apk_info_md(apk, ci_keystore=None, ci_storepass="mobilemoe", expect_version=None):
    rows = []

    def row(k, v):
        rows.append("| %s | %s |" % (k, v))

    row("文件", "`%s`" % os.path.basename(apk))
    row("大小", cc.human_size(os.path.getsize(apk)))
    row("SHA-256", "`%s`" % cc.sha256_file(apk))

    try:
        with zipfile.ZipFile(apk) as z:
            names = z.namelist()
    except (OSError, zipfile.BadZipFile):
        names = []
    row("runner（libllama_main.so）",
        "✅ 已包含" if "lib/arm64-v8a/libllama_main.so" in names else "❌ 缺失——App 将无法运行模型")
    has_py = any(n.startswith("assets/pyodide/") and n.endswith("pyodide.asm.wasm") for n in names)
    row("Pyodide（Python 代码运行）", "✅ 已包含" if has_py else "➖ 未包含（JavaScript 不受影响）")
    abis = sorted({n.split("/")[1] for n in names if n.startswith("lib/") and n.count("/") >= 2})
    if abis:
        row("原生库 ABI", ", ".join(abis))

    aapt2 = cc.find_build_tool("aapt2")
    if aapt2:
        rc, out = cc.run([aapt2, "dump", "badging", apk], timeout=120)
        info = parse_badging(out) if rc == 0 else None
    else:
        info = None
    if info and info["package"]:
        row("包名 / 版本", "`%s` · %s (%s)" % (info["package"], info["name"], info["code"]))
        if expect_version and info["name"] != expect_version:
            row("版本号检查",
                "⚠ APK 里的 versionName 是 `%s`，和 tag 的 `%s` 不一致——`app/build.gradle.kts` 还没有接收 "
                "`-Pmoe.versionName`（见 docs/CI.md）" % (info["name"], expect_version))
        row("minSdk / targetSdk", "%s / %s" % (info["min_sdk"] or "?", info["target_sdk"] or "?"))
        short = sorted(p.replace("android.permission.", "") for p in info["perms"])
        row("权限", ", ".join(short) if short else "无")
        row("联网权限（INTERNET）",
            "有（模型下载需要；离线隔离需实测）" if "android.permission.INTERNET" in info["perms"] else "无（模型在线下载不可用）")
        if info["debuggable"]:
            row("debuggable", "是（debug 构建）")
    else:
        row("版本 / 权限", "➖ 没找到 aapt2（build-tools 未安装），或它没能解析这个 APK；已跳过")

    apksigner = cc.find_build_tool("apksigner")
    if apksigner:
        rc, out = cc.run([apksigner, "verify", "--print-certs", apk], timeout=120)
        m = re.search(r"certificate SHA-256 digest:\s*([0-9A-Fa-f:]+)", out)
        cert = cc.norm_hex(m.group(1)) if m else None
        if rc == 0 and not cert:
            row("签名", "✅ 校验通过（没能读出证书指纹）")
        elif rc == 0:
            row("签名", "✅ 校验通过 · 证书 SHA-256 `%s`" % cert)
            ci = cc.keytool_sha256(ci_keystore, ci_storepass) if ci_keystore else None
            if ci:
                if ci == cert:
                    row("签名钥匙", "与仓库里的 CI 钥匙相同 → 可以直接覆盖安装之前的 CI 构建（对话不丢）")
                else:
                    row("签名钥匙", "⚠ 与仓库里的 CI 钥匙不同 → 手机上装着 CI 构建时，必须先卸载才能装这个（会丢对话和复制导入的模型）")
        elif rc != 0:
            row("签名", "❌ 校验没通过：%s" % md_cell(out.strip().splitlines()[-1] if out.strip() else "无输出"))
    else:
        row("签名", "➖ 没找到 apksigner，已跳过")

    return "### 📦 APK 信息\n\n| 项 | 值 |\n|---|---|\n" + "\n".join(rows) + "\n"


def cmd_apk_info(a):
    emit(apk_info_md(a.apk, a.ci_keystore, a.ci_storepass, a.expect_version), a.out)
    return 0


# ------------------------------------------------------------------------------------- notes
def git(repo, *args):
    return cc.run(["git", "-C", repo] + list(args), timeout=60)


def previous_tag(repo):
    rc, out = git(repo, "describe", "--tags", "--abbrev=0", "--match", "v[0-9]*", "HEAD^")
    lines = [x.strip() for x in out.splitlines() if x.strip()]
    return lines[-1] if rc == 0 and lines else ""


def commit_list(repo, max_commits=30):
    prev = previous_tag(repo)
    rc, out = git(repo, "log", "--no-merges", "-n", str(max_commits), "--pretty=format:- %s (%h)",
                  "%s..HEAD" % prev if prev else "HEAD")
    if rc != 0 or not out.strip():
        return prev, []
    return prev, [x for x in out.splitlines() if x.startswith("- ")]


def notes_md(tag, apk, key_kind, cert, repo=".", max_commits=30):
    sha = cc.sha256_file(apk) if apk and os.path.isfile(apk) else ""
    name = os.path.basename(apk) if apk else "MobileMoEChat-%s.apk" % tag
    out = ["## MobileMoE Chat %s" % tag, "",
           "安卓离线聊天 App：arm64-v8a，Android 8.0+。模型不随 APK 提供（需自己导入 `*-PTE` 模型文件夹）。", "",
           "**安装**：下载 `%s` → 允许“安装未知应用” → 点开安装。" % name, ""]
    if key_kind == "release":
        out.append("**签名**：发布钥匙（来自仓库 Secrets）。")
    else:
        out.append("**签名**：⚠ 仓库里公开的 CI 调试钥匙（`keystore/mobilemoe-ci.jks`）——任何人都能用它签出“同一个签名”的 APK，"
                   "所以这个版本只适合自用；对外发布请先配置发布钥匙（见 docs/CI.md）。")
    if cert:
        out.append("- 证书 SHA-256：`%s`" % cert)
    out.append("- 签名相同才能直接覆盖安装；换了钥匙必须先卸载（会清空对话和复制导入的模型）。")
    if sha:
        out += ["", "**校验**：APK SHA-256 `%s`" % sha]
    out += ["", "> MobileMoE 模型的许可是 FAIR Noncommercial Research License，仅限非商业研究用途（见 README“许可”）。", ""]
    prev, commits = commit_list(repo, max_commits)
    if commits:
        out.append("### 更新内容（%s）" % ("自 %s 起" % prev if prev else "最近提交"))
        out += commits
        out.append("")
    return "\n".join(out)


def cmd_notes(a):
    emit(notes_md(a.tag, a.apk, a.key_kind, a.cert, a.repo, a.max), a.out)
    return 0


# ------------------------------------------------------------------------------------- cli
def emit(text, out):
    if out:
        d = os.path.dirname(out)
        if d:
            os.makedirs(d, exist_ok=True)
        with open(out, "w", encoding="utf-8") as f:
            f.write(text)
    else:
        sys.stdout.write(text)


def build_parser():
    ap = argparse.ArgumentParser(prog="ci_report.py", description="CI report helpers (never gate a build).")
    sub = ap.add_subparsers(dest="cmd")
    sub.required = True

    p = sub.add_parser("errors", help="compiler / Gradle errors from a build log")
    p.add_argument("log")
    p.add_argument("--root", default="", help="workspace root, stripped from file paths")
    p.add_argument("--max", type=int, default=60)
    p.add_argument("--out", default="")
    p.add_argument("--title", default="构建失败", help="heading of the markdown block")
    p.add_argument("--annotate", action="store_true", help="also print ::error:: workflow commands")
    p.set_defaults(fn=cmd_errors)

    p = sub.add_parser("tests", help="JUnit XML results")
    p.add_argument("dir")
    p.add_argument("--max", type=int, default=30)
    p.add_argument("--out", default="")
    p.set_defaults(fn=cmd_tests)

    p = sub.add_parser("apk-info", help="describe an APK")
    p.add_argument("apk")
    p.add_argument("--ci-keystore", default="")
    p.add_argument("--ci-storepass", default="mobilemoe")
    p.add_argument("--expect-version", default="")
    p.add_argument("--out", default="")
    p.set_defaults(fn=cmd_apk_info)

    p = sub.add_parser("notes", help="release notes")
    p.add_argument("--tag", required=True)
    p.add_argument("--apk", default="")
    p.add_argument("--key-kind", choices=["release", "ci"], default="ci")
    p.add_argument("--cert", default="")
    p.add_argument("--repo", default=".")
    p.add_argument("--max", type=int, default=30)
    p.add_argument("--out", default="")
    p.set_defaults(fn=cmd_notes)
    return ap


def main(argv=None):
    cc.setup_stdout()
    a = build_parser().parse_args(argv)
    return a.fn(a)


if __name__ == "__main__":
    sys.exit(main())
