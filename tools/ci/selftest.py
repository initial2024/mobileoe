#!/usr/bin/env python3
"""Self-test for tools/ci/*.py and the workflow checker.  Run:  python3 tools/ci/selftest.py

Needs only Python 3.8+. Tests that need git / keytool / bash / PyYAML skip themselves when those are
missing. Nothing here touches the network or a real Android SDK: apksigner and aapt2 are replaced by
small stub scripts that record how they were called.
"""
import base64
import contextlib
import hashlib
import io
import json
import os
import runpy
import shutil
import subprocess
import sys
import tempfile
import textwrap
import unittest
import zipfile
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
REPO = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, HERE)

import check_workflows as cw  # noqa: E402
import ci_common as cc  # noqa: E402
import ci_report as cr  # noqa: E402
import sign_apk as sa  # noqa: E402

STUB_APKSIGNER = r'''
import hashlib, json, os, sys
argv = sys.argv[1:]
log = os.environ.get("STUB_LOG")
def val(flag):
    return argv[argv.index(flag) + 1] if flag in argv else None
def resolve(spec):
    if spec is None:
        return None
    if spec.startswith("env:"):
        return os.environ.get(spec[4:], "")
    if spec.startswith("pass:"):
        return spec[5:]
    return spec
if argv and argv[0] == "sign":
    ks = val("--ks")
    ks_bytes = open(ks, "rb").read()
    rec = {"argv": argv, "ks": ks, "ks_sha256": hashlib.sha256(ks_bytes).hexdigest(),
           "alias": val("--ks-key-alias"), "ks_pass": resolve(val("--ks-pass")),
           "key_pass": resolve(val("--key-pass"))}
    if log:
        open(log, "a").write(json.dumps(rec) + "\n")
    expect = os.environ.get("STUB_EXPECT_PASS")
    if expect is not None and rec["ks_pass"] != expect:
        print("java.io.IOException: keystore password was incorrect")
        sys.exit(1)
    data = open(argv[-1], "rb").read()
    open(val("--out"), "wb").write(data + b"\nSIGNED-BY:" + rec["ks_sha256"].encode())
    sys.exit(0)
if argv and argv[0] == "verify":
    parts = open(argv[-1], "rb").read().split(b"SIGNED-BY:")
    if len(parts) < 2:
        print("DOES NOT VERIFY")
        sys.exit(1)
    print("Verifies")
    print("Signer #1 certificate DN: CN=Stub")
    print("Signer #1 certificate SHA-256 digest: " + parts[-1].decode().strip())
    sys.exit(0)
sys.exit(2)
'''

STUB_AAPT2 = r'''
import os, sys
print("package: name='app.mobilemoe.chat' versionCode='7' versionName='1.0.0' platformBuildVersionName='15'")
print("sdkVersion:'26'")
print("targetSdkVersion:'34'")
print("uses-permission: name='android.permission.FOREGROUND_SERVICE'")
print("uses-permission: name='android.permission.POST_NOTIFICATIONS'")
if os.environ.get("STUB_INTERNET"):
    print("uses-permission: name='android.permission.INTERNET'")
print("application-debuggable")
print("native-code: 'arm64-v8a'")
'''

STUB_OLD_APKSIGNER = "#!%s\nimport sys\nsys.exit(9)\n"  # an older build-tools dir that must NOT be picked


def write_exe(path, body):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        f.write(body)
    os.chmod(path, 0o755)


def read(path, mode="r"):
    with open(path, mode, **({} if "b" in mode else {"encoding": "utf-8"})) as f:
        return f.read()


def write(path, data, mode=None):
    mode = mode or ("wb" if isinstance(data, bytes) else "w")
    with open(path, mode, **({} if "b" in mode else {"encoding": "utf-8"})) as f:
        f.write(data)


def make_sdk(root):
    py = "#!%s\n" % sys.executable
    write_exe(os.path.join(root, "build-tools", "34.0.0", "apksigner"), py + STUB_APKSIGNER)
    write_exe(os.path.join(root, "build-tools", "34.0.0", "aapt2"), py + STUB_AAPT2)
    write_exe(os.path.join(root, "build-tools", "33.0.2", "apksigner"), STUB_OLD_APKSIGNER % sys.executable)
    return root


def make_apk(path, files=None):
    files = files if files is not None else {
        "AndroidManifest.xml": b"<x/>",
        "classes.dex": b"dex",
        "lib/arm64-v8a/libllama_main.so": b"\x7fELF",
    }
    os.makedirs(os.path.dirname(os.path.abspath(path)), exist_ok=True)
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as z:
        for n, data in files.items():
            z.writestr(n, data)
    return path


def run_main(mod, argv, env=None, sdk=None):
    """Runs mod.main(argv) in-process with a clean RELEASE_* environment; returns (rc, output)."""
    drop = ("REQUIRE_RELEASE_KEY", "GITHUB_ACTIONS", "GITHUB_OUTPUT", "STUB_LOG", "STUB_EXPECT_PASS", "STUB_INTERNET")
    clean = {k: v for k, v in os.environ.items() if not (k.startswith("RELEASE_") or k in drop)}
    clean.update(env or {})
    buf = io.StringIO()
    patches = [mock.patch.dict(os.environ, clean, clear=True)]
    if sdk is not None:
        patches.append(mock.patch.object(cc, "sdk_roots", lambda: [sdk]))
    with contextlib.ExitStack() as st:
        for p in patches:
            st.enter_context(p)
        with contextlib.redirect_stdout(buf), contextlib.redirect_stderr(buf):
            rc = mod.main(argv)
    return rc, buf.getvalue()


class CommonTest(unittest.TestCase):
    def test_norm_hex(self):
        self.assertEqual(cc.norm_hex("55:0F:BD"), "550fbd")
        self.assertEqual(cc.norm_hex(" 55 0f\n"), "550f")
        self.assertEqual(cc.norm_hex(None), "")

    def test_gh_escape(self):
        self.assertEqual(cc.gh_escape_data("a%b\nc"), "a%25b%0Ac")
        self.assertEqual(cc.gh_escape_prop("a:b,c"), "a%3Ab%2Cc")

    def test_find_build_tool_prefers_newest_version(self):
        with tempfile.TemporaryDirectory() as d:
            make_sdk(d)
            write_exe(os.path.join(d, "build-tools", "9.0.0", "apksigner"), "#!/bin/sh\n")  # 9 < 34 numerically
            with mock.patch.object(cc, "sdk_roots", lambda: [d]):
                self.assertTrue(cc.find_build_tool("apksigner").endswith(os.path.join("34.0.0", "apksigner")))

    def test_find_build_tool_missing(self):
        with tempfile.TemporaryDirectory() as d, mock.patch.object(cc, "sdk_roots", lambda: [d]), \
                mock.patch.object(cc.shutil, "which", lambda n: None):
            self.assertIsNone(cc.find_build_tool("apksigner"))


class ErrorsTest(unittest.TestCase):
    ROOT = "/home/runner/work/MobileMoEChat/MobileMoEChat"
    K2 = textwrap.dedent("""\
        > Task :app:compileDebugKotlin FAILED
        e: file:///home/runner/work/MobileMoEChat/MobileMoEChat/app/src/main/java/app/mobilemoe/chat/ui/ChatScreen.kt:45:13 Unresolved reference 'Foo'.
        e: file:///home/runner/work/MobileMoEChat/MobileMoEChat/app/src/main/java/app/mobilemoe/chat/ui/ChatScreen.kt:45:13 Unresolved reference 'Foo'.
        e: file:///home/runner/work/MobileMoEChat/MobileMoEChat/app/src/main/java/app/mobilemoe/chat/ChatController.kt:80:21 Argument type mismatch: actual type is 'kotlin.String', but 'kotlin.Int' was expected.
        w: file:///home/runner/work/MobileMoEChat/MobileMoEChat/app/src/main/java/app/mobilemoe/chat/Old.kt:1:1 Just a warning

        FAILURE: Build failed with an exception.

        * What went wrong:
        Execution failed for task ':app:compileDebugKotlin'.
        > A failure occurred while executing org.jetbrains.kotlin.compilerRunner.GradleCompilerRunnerWithWorkers$GradleKotlinCompilerWorkAction
           > Compilation error. See log for more details

        * Try:
        > Run with --stacktrace option to get the stack trace.
        > Run with --info or --debug option to get more log output.

        BUILD FAILED in 1m 2s
        """)

    def test_kotlin_k2(self):
        res = cr.collect_errors(self.K2, self.ROOT)
        self.assertTrue(res["failed"])
        self.assertEqual(res["tasks"], [":app:compileDebugKotlin"])
        self.assertEqual(len(res["kotlin"]), 2, "duplicate line must be reported once, warnings ignored")
        path, line, col, msg, _ = res["kotlin"][0]
        self.assertEqual((path, line, col), ("app/src/main/java/app/mobilemoe/chat/ui/ChatScreen.kt", 45, 13))
        self.assertEqual(msg, "Unresolved reference 'Foo'.")
        self.assertEqual(len(res["wrong"]), 1)
        self.assertIn("Compilation error", res["wrong"][0])
        self.assertNotIn("--stacktrace", res["wrong"][0], "'* Try:' section must not leak into the report")

    def test_path_under_root_but_not_under_app_src(self):
        res = cr.collect_errors("e: file:///w/r/app/build.gradle.kts:7:3 Unresolved reference: foo\n", "/w/r")
        self.assertEqual(res["kotlin"][0][0], "app/build.gradle.kts")

    def test_very_long_message_is_truncated(self):
        res = cr.collect_errors("e: file:///w/r/app/src/A.kt:1:2 " + "x" * 3000 + "\n", "/w/r")
        text = cr.fmt_entry(res["kotlin"][0])
        self.assertLess(len(text), 600)
        self.assertTrue(text.endswith("…"))

    def test_kotlin_k1_format(self):
        res = cr.collect_errors("e: /work/r/app/src/main/java/A.kt: (12, 34): Unresolved reference: x\n", "/work/r")
        self.assertEqual(res["kotlin"][0][:3], ("app/src/main/java/A.kt", 12, 34))

    def test_kotlin_without_location(self):
        res = cr.collect_errors("e: Some compiler crash without a file\n")
        self.assertEqual(res["kotlin"][0][3], "Some compiler crash without a file")

    def test_javac_with_context(self):
        log = ("/w/r/app/src/main/java/app/mobilemoe/chat/engine/Preflight.java:10: error: cannot find symbol\n"
               "        Foo x;\n        ^\n  symbol:   class Foo\n")
        res = cr.collect_errors(log, "/w/r")
        path, line, _, msg, ctx = res["java"][0]
        self.assertEqual((path, line, msg), ("app/src/main/java/app/mobilemoe/chat/engine/Preflight.java", 10, "cannot find symbol"))
        self.assertEqual(ctx[0].strip(), "Foo x;")

    def test_aapt_and_unrecognised(self):
        log = "ERROR: /w/res/values/themes.xml:5: AAPT: error: style attribute 'x' not found.\n"
        self.assertEqual(len(cr.collect_errors(log)["aapt"]), 1)
        md = cr.render_errors_md(cr.collect_errors("nothing useful here\nline 2\n"), ["nothing useful here", "line 2"])
        self.assertIn("没能自动识别", md)
        self.assertIn("line 2", md)

    def test_ansi_is_stripped(self):
        res = cr.collect_errors("\x1b[31me: file:///w/r/app/src/A.kt:1:2 boom\x1b[0m\n", "/w/r")
        self.assertEqual(len(res["kotlin"]), 1)

    def test_markdown_and_fence_safety(self):
        res = cr.collect_errors("e: file:///w/r/app/src/A.kt:1:2 has ``` inside\n", "/w/r")
        md = cr.render_errors_md(res, [], title="单元测试没能跑起来")
        self.assertIn("### ❌ 单元测试没能跑起来", md)
        self.assertEqual(md.count("```"), 2, "a ``` in a message must not break the code fence")

    def test_annotations(self):
        res = cr.collect_errors(self.K2, self.ROOT)
        ann = cr.annotations(res)
        self.assertEqual(len(ann), 2)
        self.assertTrue(ann[0].startswith("::error file=app/src/main/java/app/mobilemoe/chat/ui/ChatScreen.kt,line=45,col=13,title="))
        res2 = cr.collect_errors("e: file:///w/r/app/src/A.kt:1:2 100% broken, really\n", "/w/r")
        self.assertIn("100%25 broken, really", cr.annotations(res2)[0])
        many = "".join("e: file:///w/r/app/src/A.kt:%d:1 m%d\n" % (i, i) for i in range(1, 40))
        self.assertEqual(len(cr.annotations(cr.collect_errors(many, "/w/r"))), 10)

    def test_cli_writes_file_and_prints_annotations(self):
        with tempfile.TemporaryDirectory() as d:
            log, out = os.path.join(d, "build.log"), os.path.join(d, "out", "e.md")
            write(log, self.K2)
            rc, text = run_main(cr, ["errors", log, "--root", self.ROOT, "--annotate", "--out", out])
            self.assertEqual(rc, 0)
            self.assertIn("::error file=", text)
            self.assertIn("Unresolved reference 'Foo'.", read(out))
            rc, _ = run_main(cr, ["errors", os.path.join(d, "missing.log"), "--out", out])
            self.assertEqual(rc, 0)
            self.assertIn("没有找到", read(out))


class TestsParseTest(unittest.TestCase):
    XML_OK = '<testsuite name="a.B" tests="2" failures="0"><testcase classname="a.B" name="one" time="0.5"/><testcase classname="a.B" name="two" time="0.25"/></testsuite>'
    XML_BAD = ('<testsuite name="a.C" tests="3"><testcase classname="a.C" name="x" time="1"/>'
               '<testcase classname="a.C" name="fails | pipe" time="0"><failure message="expected:&lt;1&gt; but was:&lt;2&gt;" type="AssertionError">trace</failure></testcase>'
               '<testcase classname="a.C" name="boom" time="0"><error message="NullPointerException">at ...</error></testcase>'
               '<testcase classname="a.C" name="skip" time="0"><skipped/></testcase></testsuite>')

    def _dir(self, files):
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d, True)
        for name, text in files.items():
            p = os.path.join(d, "testDebugUnitTest", name)
            os.makedirs(os.path.dirname(p), exist_ok=True)
            write(p, text)
        return d

    def test_all_pass(self):
        r = cr.parse_junit(self._dir({"TEST-a.B.xml": self.XML_OK}))
        self.assertEqual((r["total"], r["failed"], r["skipped"]), (2, 0, 0))
        self.assertIn("✅ 全部通过：2 个", cr.render_tests_md(r))

    def test_failures_errors_skips(self):
        r = cr.parse_junit(self._dir({"TEST-a.B.xml": self.XML_OK, "TEST-a.C.xml": self.XML_BAD}))
        self.assertEqual((r["total"], r["failed"], r["skipped"]), (6, 2, 1))
        md = cr.render_tests_md(r)
        self.assertIn("❌ 失败 2 个 / 共 6 个", md)
        self.assertIn("expected:<1> but was:<2>", md)
        self.assertIn("fails \\| pipe", md, "a | in a test name must be escaped inside the markdown table")

    def test_no_results(self):
        r = cr.parse_junit(self._dir({}))
        self.assertEqual(r["total"], 0)
        self.assertIn("没有生成测试结果", cr.render_tests_md(r))

    def test_broken_xml_is_skipped(self):
        r = cr.parse_junit(self._dir({"TEST-a.B.xml": self.XML_OK, "TEST-broken.xml": "<testsuite"}))
        self.assertEqual(r["total"], 2)


class ApkInfoTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.sdk = make_sdk(os.path.join(self.tmp, "sdk"))

    def info(self, apk, **kw):
        with mock.patch.object(cc, "sdk_roots", lambda: [self.sdk]):
            return cr.apk_info_md(apk, **kw)

    def test_full_report(self):
        apk = make_apk(os.path.join(self.tmp, "a.apk"), {"lib/arm64-v8a/libllama_main.so": b"x", "assets/pyodide/pyodide.asm.wasm": b"w"})
        write(apk, b"\nSIGNED-BY:" + b"ab" * 32, "ab")
        md = self.info(apk, expect_version="2.0.0")
        self.assertIn("`app.mobilemoe.chat` · 1.0.0 (7)", md)
        self.assertIn("✅ 已包含", md)
        self.assertIn("26 / 34", md)
        self.assertIn("FOREGROUND_SERVICE, POST_NOTIFICATIONS", md)
        self.assertIn("联网权限（INTERNET） | 无（模型在线下载不可用）", md)
        self.assertIn("debuggable", md)
        self.assertIn("`" + "ab" * 32 + "`", md)
        self.assertIn("versionName 是 `1.0.0`，和 tag 的 `2.0.0` 不一致", md)

    def test_internet_permission_is_flagged(self):
        apk = make_apk(os.path.join(self.tmp, "a.apk"))
        with mock.patch.dict(os.environ, {"STUB_INTERNET": "1"}):
            self.assertIn("有（模型下载需要；离线隔离需实测）", self.info(apk))

    def test_unreadable_fingerprint_in_info_table(self):
        stub = os.path.join(self.sdk, "build-tools", "34.0.0", "apksigner")
        write(stub, read(stub).replace('print("Signer #1 certificate SHA-256 digest: " + parts[-1].decode().strip())',
                                       'print("some future format")'))
        apk = make_apk(os.path.join(self.tmp, "a.apk"))
        write(apk, b"\nSIGNED-BY:" + b"ab" * 32, "ab")
        md = self.info(apk)
        self.assertIn("✅ 校验通过（没能读出证书指纹）", md)
        self.assertNotIn("❌ 校验没通过", md)

    def test_failed_verification_in_info_table(self):
        apk = make_apk(os.path.join(self.tmp, "a.apk"))  # no SIGNED-BY trailer -> stub says DOES NOT VERIFY, rc=1
        self.assertIn("❌ 校验没通过", self.info(apk))

    def test_missing_runner_is_flagged(self):
        apk = make_apk(os.path.join(self.tmp, "a.apk"), {"classes.dex": b"d"})
        self.assertIn("❌ 缺失", self.info(apk))

    def test_no_sdk_tools_degrades_gracefully(self):
        apk = make_apk(os.path.join(self.tmp, "a.apk"))
        with mock.patch.object(cc, "sdk_roots", lambda: []), mock.patch.object(cc.shutil, "which", lambda n: None):
            md = cr.apk_info_md(apk)
        self.assertIn("没找到 aapt2", md)
        self.assertIn("没找到 apksigner", md)
        self.assertIn("SHA-256", md)

    @unittest.skipUnless(cc.find_keytool(), "keytool not available")
    def test_ci_key_comparison(self):
        ks = os.path.join(self.tmp, "ci.jks")
        rc, out = cc.run([cc.find_keytool(), "-genkeypair", "-keystore", ks, "-storetype", "PKCS12", "-alias", "a",
                          "-keyalg", "RSA", "-keysize", "2048", "-validity", "100", "-storepass", "changeit",
                          "-keypass", "changeit", "-dname", "CN=selftest"], timeout=120)
        self.assertEqual(rc, 0, out)
        fp = cc.keytool_sha256(ks, "changeit")
        self.assertEqual(len(fp), 64)
        same = make_apk(os.path.join(self.tmp, "same.apk"))
        write(same, b"\nSIGNED-BY:" + fp.encode(), "ab")
        other = make_apk(os.path.join(self.tmp, "other.apk"))
        write(other, b"\nSIGNED-BY:" + b"00" * 32, "ab")
        self.assertIn("与仓库里的 CI 钥匙相同", self.info(same, ci_keystore=ks, ci_storepass="changeit"))
        self.assertIn("与仓库里的 CI 钥匙不同", self.info(other, ci_keystore=ks, ci_storepass="changeit"))

    @unittest.skipUnless(cc.find_keytool(), "keytool not available")
    def test_repo_ci_keystore_is_readable(self):
        fp = cc.keytool_sha256(os.path.join(REPO, "keystore", "mobilemoe-ci.jks"), "mobilemoe")
        self.assertIsNotNone(fp, "keystore/mobilemoe-ci.jks must open with the password 'mobilemoe' (build.gradle.kts uses it)")
        self.assertEqual(len(fp), 64)
        rc, out = cc.run([cc.find_keytool(), "-list", "-keystore", os.path.join(REPO, "keystore", "mobilemoe-ci.jks"),
                          "-storepass", "mobilemoe"], timeout=60)
        self.assertIn("mobilemoe,", out, "the key alias must be 'mobilemoe' (sign_apk.py default, build.gradle.kts keyAlias)")


class SignTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self.sdk = make_sdk(os.path.join(self.tmp, "sdk"))
        self.apk_in = make_apk(os.path.join(self.tmp, "in.apk"))
        self.apk_out = os.path.join(self.tmp, "out", "signed.apk")
        self.ci_ks = os.path.join(self.tmp, "ci.jks")
        write(self.ci_ks, b"ci-key-bytes")
        self.log = os.path.join(self.tmp, "calls.jsonl")
        self.gh_out = os.path.join(self.tmp, "gh_output")
        self.argv = [self.apk_in, self.apk_out, "--ci-keystore", self.ci_ks]
        self.base_env = {"STUB_LOG": self.log, "GITHUB_OUTPUT": self.gh_out}

    def sign(self, env=None, argv=None):
        e = dict(self.base_env)
        e.update(env or {})
        return run_main(sa, argv or self.argv, e, self.sdk)

    def calls(self):
        return [json.loads(x) for x in read(self.log).splitlines()]

    def outputs(self):
        return dict(x.split("=", 1) for x in read(self.gh_out).splitlines())

    def test_no_secrets_uses_ci_key(self):
        rc, out = self.sign()
        self.assertEqual(rc, 0, out)
        (call,) = self.calls()
        self.assertEqual((call["ks"], call["alias"], call["ks_pass"], call["key_pass"]), (self.ci_ks, "mobilemoe", "mobilemoe", "mobilemoe"))
        want = hashlib.sha256(b"ci-key-bytes").hexdigest()
        self.assertEqual(self.outputs(), {"key_kind": "ci", "cert_sha256": want})
        self.assertTrue(os.path.isfile(self.apk_out))
        self.assertIn("CI", out)

    def make_secrets(self, blob=b"\x30\x82fake-pkcs12-bytes" * 20, **extra):
        b64 = base64.b64encode(blob).decode()
        wrapped = "\n".join(b64[i:i + 76] for i in range(0, len(b64), 76)) + "\n"  # like `base64` without -w0
        env = {"RELEASE_KEYSTORE_BASE64": wrapped, "RELEASE_KEYSTORE_PASSWORD": "s3cret-store",
               "RELEASE_KEY_ALIAS": "my-alias"}
        env.update(extra)
        return blob, env

    def test_release_key_from_secrets(self):
        blob, env = self.make_secrets()
        rc, out = self.sign(env)
        self.assertEqual(rc, 0, out)
        (call,) = self.calls()
        self.assertEqual(call["ks_sha256"], hashlib.sha256(blob).hexdigest(), "keystore must be decoded byte-for-byte")
        self.assertEqual((call["alias"], call["ks_pass"], call["key_pass"]), ("my-alias", "s3cret-store", "s3cret-store"))
        self.assertNotIn("s3cret-store", json.dumps(call["argv"]), "passwords must not appear on the command line")
        self.assertFalse(os.path.exists(call["ks"]), "the decoded keystore must be deleted afterwards")
        self.assertEqual(self.outputs()["key_kind"], "release")
        self.assertNotIn("s3cret-store", out)

    def test_separate_key_password_and_trailing_newlines(self):
        _, env = self.make_secrets(RELEASE_KEY_PASSWORD="key-pw\n", RELEASE_KEYSTORE_PASSWORD="store-pw\r\n")
        rc, out = self.sign(env)
        self.assertEqual(rc, 0, out)
        (call,) = self.calls()
        self.assertEqual((call["ks_pass"], call["key_pass"]), ("store-pw", "key-pw"))

    def test_partial_secrets_are_an_error(self):
        _, env = self.make_secrets()
        del env["RELEASE_KEY_ALIAS"]
        rc, out = self.sign(env)
        self.assertEqual(rc, 2)
        self.assertIn("RELEASE_KEY_ALIAS", out)
        self.assertFalse(os.path.exists(self.log), "must not sign at all with a half-configured key")

    def test_require_release_key(self):
        rc, out = self.sign({"REQUIRE_RELEASE_KEY": "true"})
        self.assertEqual(rc, 2)
        self.assertIn("REQUIRE_RELEASE_KEY", out)
        self.assertFalse(os.path.exists(self.log))

    def test_require_release_key_with_secrets_is_fine(self):
        _, env = self.make_secrets(REQUIRE_RELEASE_KEY="true")
        self.assertEqual(self.sign(env)[0], 0)

    def test_bad_base64(self):
        _, env = self.make_secrets()
        env["RELEASE_KEYSTORE_BASE64"] = "this is *not* base64!!"
        rc, out = self.sign(env)
        self.assertEqual(rc, 2)
        self.assertIn("base64", out)

    def test_wrong_password_gives_a_hint(self):
        _, env = self.make_secrets(STUB_EXPECT_PASS="something-else")
        rc, out = self.sign(env)
        self.assertEqual(rc, 3)
        self.assertIn("RELEASE_KEYSTORE_PASSWORD", out)

    def test_unreadable_fingerprint_does_not_fail_a_valid_signature(self):
        # an apksigner whose verify output has no "certificate SHA-256 digest" line (format change)
        stub = os.path.join(self.sdk, "build-tools", "34.0.0", "apksigner")
        write(stub, read(stub).replace('print("Signer #1 certificate SHA-256 digest: " + parts[-1].decode().strip())',
                                       'print("some future format")'))
        rc, out = self.sign()
        self.assertEqual(rc, 0, out)
        self.assertEqual(self.outputs()["cert_sha256"], "")
        self.assertIn("没能从 apksigner 的输出里读出证书指纹", out)

    def test_in_equals_out(self):
        rc, _ = self.sign(argv=[self.apk_in, self.apk_in])
        self.assertEqual(rc, 2)

    def test_missing_input(self):
        rc, _ = self.sign(argv=[os.path.join(self.tmp, "nope.apk"), self.apk_out])
        self.assertEqual(rc, 2)

    def test_no_apksigner_available(self):
        with mock.patch.object(sa, "ensure_apksigner", lambda: None):
            rc, out = self.sign()
        self.assertEqual(rc, 3)
        self.assertIn("apksigner", out)

    def test_annotation_format_on_github(self):
        rc, out = self.sign({"GITHUB_ACTIONS": "true"})
        self.assertEqual(rc, 0)
        self.assertIn("::warning title=", out)


@unittest.skipUnless(shutil.which("git"), "git not available")
class NotesTest(unittest.TestCase):
    def setUp(self):
        self.repo = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.repo, True)
        self.git("init", "-q")

    def git(self, *args):
        subprocess.run(["git", "-C", self.repo, "-c", "user.name=t", "-c", "user.email=t@example.com",
                        "-c", "commit.gpgsign=false", "-c", "tag.gpgsign=false"] + list(args),
                       check=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)

    def commit(self, msg):
        self.git("commit", "-q", "--allow-empty", "-m", msg)

    def test_lists_commits_since_previous_tag(self):
        self.commit("first")
        self.commit("second")
        self.git("tag", "v1.0.0")
        self.commit("third")
        self.commit("fourth")
        self.git("tag", "v1.1.0")
        md = cr.notes_md("v1.1.0", "", "ci", "ab" * 32, self.repo)
        self.assertIn("自 v1.0.0 起", md)
        self.assertIn("- fourth (", md)
        self.assertIn("- third (", md)
        self.assertNotIn("second", md)

    def test_first_release_lists_recent_commits(self):
        self.commit("only")
        self.git("tag", "v0.1.0")
        md = cr.notes_md("v0.1.0", "", "release", "", self.repo)
        self.assertIn("最近提交", md)
        self.assertIn("- only (", md)

    def test_key_kind_wording(self):
        self.commit("x")
        ci = cr.notes_md("v1.0.0", "", "ci", "cd" * 32, self.repo)
        rel = cr.notes_md("v1.0.0", "", "release", "cd" * 32, self.repo)
        self.assertIn("公开的 CI 调试钥匙", ci)
        self.assertNotIn("公开的 CI 调试钥匙", rel)
        self.assertIn("`" + "cd" * 32 + "`", rel)

    def test_includes_apk_hash(self):
        self.commit("x")
        apk = make_apk(os.path.join(self.repo, "..", "n.apk"))
        self.addCleanup(os.remove, apk)
        self.assertIn(cc.sha256_file(apk), cr.notes_md("v1.0.0", apk, "ci", "", self.repo))

    def test_not_a_git_repo_still_works(self):
        with tempfile.TemporaryDirectory() as d:
            md = cr.notes_md("v1.0.0", "", "ci", "", d)
        self.assertIn("MobileMoE Chat v1.0.0", md)


@unittest.skipUnless(cw.yaml is not None and shutil.which("bash"), "PyYAML or bash not available")
class WorkflowCheckTest(unittest.TestCase):
    GOOD = textwrap.dedent("""\
        name: t
        on:
          workflow_dispatch:
            inputs:
              flag: {type: boolean, default: true}
        jobs:
          a:
            runs-on: ubuntu-24.04
            timeout-minutes: 5
            steps:
              - uses: actions/checkout@v6
              - id: one
                run: echo "x=1" >> "$GITHUB_OUTPUT"
              - if: ${{ steps.one.outputs.x == '1' && inputs.flag }}
                run: echo ok
        """)

    def check(self, text):
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d, True)
        p = os.path.join(d, "w.yml")
        write(p, text)
        return cw.check_file(p)

    def test_repo_workflows_are_clean(self):
        wf = os.path.join(REPO, ".github", "workflows")
        names = sorted(n for n in os.listdir(wf) if n.endswith((".yml", ".yaml")))
        self.assertTrue(names)
        for n in names:
            errors, _ = cw.check_file(os.path.join(wf, n))
            self.assertEqual(errors, [], n)

    def test_good_workflow(self):
        self.assertEqual(self.check(self.GOOD), ([], []))

    def test_unquoted_colon_in_name(self):  # the exact mistake the original build-apk.yml had
        text = self.GOOD.replace("      - uses: actions/checkout@v6\n",
                                 "      - uses: actions/checkout@v6\n      - name: Tests (not blocking: ever)\n        run: echo\n")
        errors, _ = self.check(text)
        self.assertTrue(any("YAML error" in e for e in errors), errors)

    def test_step_reference_before_definition(self):
        errors, _ = self.check(self.GOOD.replace("steps.one.outputs", "steps.later.outputs"))
        self.assertTrue(any("steps.later" in e for e in errors), errors)

    def test_secrets_in_if(self):
        errors, _ = self.check(self.GOOD.replace("steps.one.outputs.x == '1'", "secrets.TOKEN != ''"))
        self.assertTrue(any("secrets" in e for e in errors), errors)

    def test_shell_syntax_error(self):
        errors, _ = self.check(self.GOOD.replace("echo ok", "if then fi ("))
        self.assertTrue(any("shell syntax" in e for e in errors), errors)

    def test_undeclared_input(self):
        errors, _ = self.check(self.GOOD.replace("inputs.flag", "inputs.ghost"))
        self.assertTrue(any("inputs.ghost" in e for e in errors), errors)

    def test_missing_needs_target_and_runs_on(self):
        extra = "  b:\n    needs: [ghost]\n    steps:\n      - run: echo\n"
        errors, _ = self.check(self.GOOD + extra)
        self.assertTrue(any("needs `ghost`" in e for e in errors), errors)
        self.assertTrue(any("missing runs-on" in e for e in errors), errors)

    def test_duplicate_keys(self):
        errors, _ = self.check(self.GOOD.replace("    timeout-minutes: 5\n", "    timeout-minutes: 5\n    timeout-minutes: 6\n"))
        self.assertTrue(any("duplicate key" in e for e in errors), errors)

    def test_uses_and_run_together(self):
        errors, _ = self.check(self.GOOD.replace("      - uses: actions/checkout@v6\n",
                                                 "      - uses: actions/checkout@v6\n        run: echo both\n"))
        self.assertTrue(any("exactly one" in e for e in errors), errors)

    def test_tab_character(self):
        errors, _ = self.check(self.GOOD.replace("name: t", "name:\tt"))
        self.assertTrue(any("TAB" in e for e in errors), errors)

    def test_warnings(self):
        _, warns = self.check(self.GOOD.replace("actions/checkout@v6", "actions/checkout@main").replace("    timeout-minutes: 5\n", ""))
        self.assertTrue(any("not pinned" in w for w in warns), warns)
        self.assertTrue(any("timeout-minutes" in w for w in warns), warns)
        hidden = ("      - uses: actions/upload-artifact@v7\n"
                  "        with:\n"
                  "          path: .hidden/out.txt\n")
        errors, warns = self.check(self.GOOD + hidden)
        self.assertEqual(errors, [])
        self.assertTrue(any("hidden directory" in w for w in warns), warns)

    def test_main_exit_codes(self):
        with tempfile.TemporaryDirectory() as d:
            write(os.path.join(d, "ok.yml"), self.GOOD)
            with contextlib.redirect_stdout(io.StringIO()):
                self.assertEqual(cw.main([d]), 0)
                write(os.path.join(d, "bad.yml"), "on: [push\n")
                self.assertEqual(cw.main([d]), 1)


GH_STUB = ("#!" + sys.executable + "\nimport json, os, sys\n"
           "open(os.environ['GH_LOG'], 'a').write(json.dumps(sys.argv[1:]) + '\\n')\n"
           "sys.exit(int(os.environ.get('GH_VIEW_RC', '1')) if sys.argv[1:3] == ['release', 'view'] else 0)\n")


@unittest.skipUnless(cw.yaml is not None and shutil.which("bash") and shutil.which("git"),
                     "PyYAML, bash or git not available")
class WorkflowScriptsTest(unittest.TestCase):
    """Runs the real `run:` blocks of the workflows (read from the YAML, not copies) against stubs."""

    @classmethod
    def setUpClass(cls):
        def load(n):
            with open(os.path.join(REPO, ".github", "workflows", n), encoding="utf-8") as f:
                return cw.yaml.safe_load(f)
        cls.build = load("build-apk.yml")
        cls.release = load("release.yml")

    def setUp(self):
        self.ws = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, self.ws, True)
        shutil.copytree(os.path.join(REPO, "tools", "ci"), os.path.join(self.ws, "tools", "ci"),
                        ignore=shutil.ignore_patterns("__pycache__"))
        shutil.copytree(os.path.join(REPO, "keystore"), os.path.join(self.ws, "keystore"))
        self.bin = os.path.join(self.ws, "_bin")
        os.makedirs(self.bin)
        self.out = os.path.join(self.ws, "_gh_output")
        self.summary = os.path.join(self.ws, "_summary.md")
        for f in (self.out, self.summary):
            write(f, "")

    # -- helpers
    def script(self, wf, job, key):
        for st in wf["jobs"][job]["steps"]:
            if st.get("id") == key or st.get("name") == key:
                self.assertNotIn("${{", st["run"], "run blocks must take values from env:, not from expressions")
                return st["run"]
        self.fail("no step %r in job %r" % (key, job))

    def bash(self, script, env=None, cwd=None):
        e = {"PATH": self.bin + os.pathsep + os.environ["PATH"], "HOME": self.ws, "GITHUB_OUTPUT": self.out,
             "GITHUB_STEP_SUMMARY": self.summary, "GITHUB_WORKSPACE": self.ws, "GITHUB_RUN_NUMBER": "42",
             "GITHUB_SERVER_URL": "https://github.com", "GITHUB_REPOSITORY": "me/repo"}
        e.update(env or {})
        path = os.path.join(self.ws, "_step.sh")
        write(path, script)
        r = subprocess.run(["bash", "--noprofile", "--norc", "-eo", "pipefail", path], cwd=cwd or self.ws, env=e,
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True, timeout=120)
        return r.returncode, r.stdout

    def outputs(self):
        return dict(x.split("=", 1) for x in read(self.out).splitlines() if "=" in x)

    def git_repo(self, commits=3):
        subprocess.run(["git", "init", "-q", self.ws], check=True)
        for i in range(commits):
            subprocess.run(["git", "-C", self.ws, "-c", "user.name=t", "-c", "user.email=t@e.com", "-c", "commit.gpgsign=false",
                            "commit", "-q", "--allow-empty", "-m", "c%d" % i], check=True)

    # -- release.yml: ctx
    def ctx(self, **env):
        base = {"EVENT_NAME": "push", "REF_TYPE": "tag", "REF_NAME": "v1.2.3", "INPUT_PUBLISH": "",
                "COMMIT_SHA": "0123456789abcdef0123456789abcdef01234567"}
        base.update(env)
        rc, out = self.bash(self.script(self.release, "release", "ctx"), base)
        self.assertEqual(rc, 0, out)
        return self.outputs()

    def test_ctx_tag_push_does_not_publish(self):
        self.git_repo(3)
        o = self.ctx()
        self.assertEqual((o["tag"], o["version"], o["code"], o["label"], o["publish"]), ("v1.2.3", "1.2.3", "3", "v1.2.3", "false"))

    def test_ctx_manual_run_on_tag(self):
        self.git_repo(1)
        self.assertEqual(self.ctx(EVENT_NAME="workflow_dispatch", INPUT_PUBLISH="true")["publish"], "true")
        write(self.out, "")
        self.assertEqual(self.ctx(EVENT_NAME="workflow_dispatch", INPUT_PUBLISH="false")["publish"], "false")

    def test_ctx_manual_run_on_branch_is_a_dry_run_even_if_publish_ticked(self):
        self.git_repo(2)
        o = self.ctx(EVENT_NAME="workflow_dispatch", REF_TYPE="branch", REF_NAME="main", INPUT_PUBLISH="true")
        self.assertEqual((o["tag"], o["publish"], o["version"], o["label"]), ("", "false", "0.0.0-dev.0123456", "dev-run42-0123456"))

    def test_ctx_label_is_filename_safe(self):
        self.git_repo(1)
        o = self.ctx(REF_NAME="v1.0.0-rc.1+x$y")
        self.assertEqual(o["label"], "v1.0.0-rc.1_x_y")
        self.assertEqual(o["tag"], "v1.0.0-rc.1+x$y")

    # -- release.yml: sign
    def prepare_release_apk(self):
        make_sdk(os.path.join(self.ws, "sdk"))
        make_apk(os.path.join(self.ws, "app", "build", "outputs", "apk", "release", "app-release.apk"))
        os.makedirs(os.path.join(self.ws, "ci-out"))
        return {"ANDROID_HOME": os.path.join(self.ws, "sdk"), "LABEL": "v1.2.3", "STUB_LOG": os.path.join(self.ws, "_calls")}

    def test_sign_step_with_ci_key(self):
        env = self.prepare_release_apk()
        rc, out = self.bash(self.script(self.release, "release", "sign"), env)
        self.assertEqual(rc, 0, out)
        o = self.outputs()
        self.assertEqual((o["name"], o["key_kind"]), ("MobileMoEChat-v1.2.3.apk", "ci"))
        self.assertTrue(os.path.isfile(os.path.join(self.ws, "ci-out", "MobileMoEChat-v1.2.3.apk")))
        r = subprocess.run(["sha256sum", "-c", "MobileMoEChat-v1.2.3.apk.sha256"], cwd=os.path.join(self.ws, "ci-out"),
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True)
        self.assertEqual(r.returncode, 0, r.stdout)

    def test_sign_step_with_release_key(self):
        env = self.prepare_release_apk()
        env.update({"RELEASE_KEYSTORE_BASE64": base64.b64encode(b"\x30k").decode(), "RELEASE_KEYSTORE_PASSWORD": "pw",
                    "RELEASE_KEY_ALIAS": "al", "RELEASE_KEY_PASSWORD": "", "REQUIRE_RELEASE_KEY": ""})
        rc, out = self.bash(self.script(self.release, "release", "sign"), env)
        self.assertEqual(rc, 0, out)
        self.assertEqual(self.outputs()["key_kind"], "release")

    def test_sign_step_without_apk_fails_clearly(self):
        env = self.prepare_release_apk()
        os.remove(os.path.join(self.ws, "app", "build", "outputs", "apk", "release", "app-release.apk"))
        rc, out = self.bash(self.script(self.release, "release", "sign"), env)
        self.assertNotEqual(rc, 0)
        self.assertIn("没找到 APK", out)

    # -- release.yml: publish
    def publish(self, view_rc, key_kind="ci", tag="v1.2.3", notes=True):
        os.makedirs(os.path.join(self.ws, "ci-out"), exist_ok=True)
        write(os.path.join(self.bin, "gh"), GH_STUB)
        os.chmod(os.path.join(self.bin, "gh"), 0o755)
        name = "MobileMoEChat-%s.apk" % tag
        for f in (name, name + ".sha256"):
            write(os.path.join(self.ws, "ci-out", f), "x")
        notes_path = os.path.join(self.ws, "ci-out", "release-notes.md")
        if notes:
            write(notes_path, "my notes\n")
        elif os.path.exists(notes_path):
            os.remove(notes_path)
        log = os.path.join(self.ws, "_gh.log")
        write(log, "")
        env = {"GH_LOG": log, "GH_VIEW_RC": str(view_rc), "TAG": tag, "APK_NAME": name, "KEY_KIND": key_kind,
               "GH_TOKEN": "t", "GH_REPO": "me/repo"}
        rc, out = self.bash(self.script(self.release, "release", "发布到 GitHub Releases"), env)
        self.assertEqual(rc, 0, out)
        return [json.loads(x) for x in read(log).splitlines()]

    def test_publish_creates_a_prerelease_for_the_ci_key(self):
        calls = self.publish(view_rc=1, key_kind="ci")
        self.assertEqual(calls[0], ["release", "view", "v1.2.3"])
        self.assertEqual(calls[1], ["release", "create", "v1.2.3", "ci-out/MobileMoEChat-v1.2.3.apk",
                                    "ci-out/MobileMoEChat-v1.2.3.apk.sha256", "--title", "MobileMoE Chat v1.2.3",
                                    "--notes-file", "ci-out/release-notes.md", "--prerelease"])
        self.assertIn("https://github.com/me/repo/releases/tag/v1.2.3", read(self.summary))

    def test_publish_release_key_is_a_normal_release(self):
        create = self.publish(view_rc=1, key_kind="release")[1]
        self.assertNotIn("--prerelease", create)
        self.assertEqual(create[-2:], ["--notes-file", "ci-out/release-notes.md"])

    def test_publish_rc_tag_is_a_prerelease_even_with_release_key(self):
        self.assertIn("--prerelease", self.publish(view_rc=1, key_kind="release", tag="v1.0.0-rc1")[1])

    def test_publish_existing_release_only_uploads(self):
        calls = self.publish(view_rc=0)
        self.assertEqual(len(calls), 2, calls)
        self.assertEqual(calls[1][:2], ["release", "upload"])
        self.assertEqual(calls[1][-1], "--clobber")

    def test_publish_without_notes_file_falls_back(self):
        self.publish(view_rc=1, notes=False)
        self.assertEqual(read(os.path.join(self.ws, "ci-out", "release-notes.md")).strip(), "MobileMoE Chat v1.2.3")

    # -- build-apk.yml
    def test_collect_apk_step(self):
        d = os.path.join(self.ws, "app", "build", "outputs", "apk", "debug")
        make_apk(os.path.join(d, "app-debug.apk"))
        os.makedirs(os.path.join(self.ws, "ci-out"))
        write(os.path.join(self.ws, "tools", "check_candidate_apk.py"), "print('APK check stub')\n")
        sha = "89abcdef0123456789abcdef0123456789abcdef"
        rc, out = self.bash(self.script(self.build, "build", "apk"), {"COMMIT_SHA": sha})
        self.assertEqual(rc, 0, out)
        self.assertEqual(self.outputs()["name"], "MobileMoEChat-debug-run42-89abcde.apk")
        self.assertTrue(os.path.isfile(os.path.join(self.ws, "ci-out", "MobileMoEChat-debug-run42-89abcde.apk")))

    def test_collect_apk_step_fails_without_apk(self):
        os.makedirs(os.path.join(self.ws, "ci-out"))
        rc, out = self.bash(self.script(self.build, "build", "apk"), {"COMMIT_SHA": "a" * 40})
        self.assertNotEqual(rc, 0)
        self.assertIn("没找到 APK", out)

    def test_apk_info_step_writes_summary(self):
        make_sdk(os.path.join(self.ws, "sdk"))
        os.makedirs(os.path.join(self.ws, "ci-out"))
        make_apk(os.path.join(self.ws, "ci-out", "x.apk"))
        rc, out = self.bash(self.script(self.build, "build", "APK 信息（写进运行摘要）"),
                            {"APK_NAME": "x.apk", "ANDROID_HOME": os.path.join(self.ws, "sdk")})
        self.assertEqual(rc, 0, out)
        text = read(self.summary)
        self.assertIn("运行号 #42", text)
        self.assertIn("Artifacts", text)
        self.assertIn("### 📦 APK 信息", text)

    def test_compile_error_summary_step(self):
        os.makedirs(os.path.join(self.ws, "ci-out"))
        write(os.path.join(self.ws, "ci-out", "build.log"), ErrorsTest.K2.replace(ErrorsTest.ROOT, self.ws))
        rc, out = self.bash(self.script(self.build, "build", "摘要：编译错误"))
        self.assertEqual(rc, 0, out)
        self.assertIn("::error file=app/src/main/java/app/mobilemoe/chat/ui/ChatScreen.kt,line=45,col=13", out)
        text = read(self.summary)
        self.assertIn("app/src/main/java/app/mobilemoe/chat/ui/ChatScreen.kt:45:13", text)
        self.assertNotIn(self.ws, text, "absolute runner paths must be stripped")

    def test_unit_test_summary_step(self):
        os.makedirs(os.path.join(self.ws, "ci-out"))
        write(os.path.join(self.ws, "ci-out", "unit-tests.log"), ErrorsTest.K2.replace(ErrorsTest.ROOT, self.ws))
        step = self.script(self.build, "build", "摘要：单元测试")
        # 1) tests did not even compile: no XML -> explanation + compiler errors
        rc, out = self.bash(step, {"UNIT_OUTCOME": "failure"})
        self.assertEqual(rc, 0, out)
        text = read(self.summary)
        self.assertIn("没有生成测试结果", text)
        self.assertIn("单元测试没能跑起来", text)
        # 2) tests ran and one failed: table, but no compiler section
        write(self.summary, "")
        xml_dir = os.path.join(self.ws, "app", "build", "test-results", "testDebugUnitTest")
        os.makedirs(xml_dir)
        write(os.path.join(xml_dir, "TEST-a.C.xml"), TestsParseTest.XML_BAD)
        rc, out = self.bash(step, {"UNIT_OUTCOME": "failure"})
        self.assertEqual(rc, 0, out)
        text = read(self.summary)
        self.assertIn("❌ 失败 2 个", text)
        self.assertNotIn("单元测试没能跑起来", text)

    # -- build-apk.yml: the static job's check runner
    def static_script(self):
        return self.script(self.build, "static", "运行全部检查")

    def fake_checks(self, failing=()):
        tools = {"verify_static.py": "tools/verify_static.py", "proto": "tools/proto/test_stream_parser.py"}
        for rel in ("tools/check_import.py", "tools/verify_static.py", "tools/proto/test_stream_parser.py", "tools/verify_compile_risks.py"):
            write_exe(os.path.join(self.ws, rel), "#!%s\nimport sys\nprint('checking')\nsys.exit(%d)\n" % (
                sys.executable, 1 if rel in failing else 0))
        os.makedirs(os.path.join(self.ws, "tools", "selftest"), exist_ok=True)
        write(os.path.join(self.ws, "tools", "selftest", "run.sh"), "echo selftest-ok\n")
        write(os.path.join(self.ws, "tools", "selftest", "run-features.sh"), "echo features-ok\n")
        # the real ci selftest / workflow checker are replaced by trivial scripts for this test
        write(os.path.join(self.ws, "tools", "ci", "selftest.py"), "print('ci selftest stub')\n")
        write(os.path.join(self.ws, "tools", "ci", "check_workflows.py"), "print('wf stub')\n")

    def test_static_runner_all_green(self):
        self.fake_checks()
        rc, out = self.bash(self.static_script())
        self.assertEqual(rc, 0, out)
        text = read(self.summary)
        self.assertEqual(text.count("✅ 通过"), 8, text)
        self.assertNotIn("❌", text)

    def test_static_runner_reports_and_propagates_failure(self):
        self.fake_checks(failing=("tools/proto/test_stream_parser.py",))
        rc, out = self.bash(self.static_script())
        self.assertEqual(rc, 1, "one failing check must fail the step")
        text = read(self.summary)
        self.assertIn("| StreamParser 原型测试 | ❌ 失败（退出码 1） |", text)
        self.assertEqual(text.count("✅ 通过"), 7, text)
        self.assertIn("<details open>", text)
        self.assertIn("ci-out/static-proto.log", text)
        self.assertIn("::group::StreamParser 原型测试", out, "the other checks must still have run")


@unittest.skipUnless(shutil.which("bash"), "bash not available")
class FetchPyodideTest(unittest.TestCase):
    def test_complete_cache_is_copied_without_network(self):
        with tempfile.TemporaryDirectory() as d:
            os.makedirs(os.path.join(d, "tools", "ci"))
            shutil.copy(os.path.join(HERE, "fetch_pyodide.sh"), os.path.join(d, "tools", "ci"))
            cache = os.path.join(d, "ci-cache", "pyodide")
            os.makedirs(cache)
            names = "pyodide.js pyodide.asm.js pyodide.asm.wasm python_stdlib.zip pyodide-lock.json".split()
            for n in names:
                write(os.path.join(cache, n), "x-" + n)
            r = subprocess.run(["bash", os.path.join(d, "tools", "ci", "fetch_pyodide.sh"), "v0.0.0"],
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, universal_newlines=True, timeout=60)
            self.assertEqual(r.returncode, 0, r.stdout)
            for n in names:
                self.assertEqual(read(os.path.join(d, "app", "src", "main", "assets", "pyodide", n)), "x-" + n)


class LocalPythonGuardTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        path = os.path.join(REPO, "app", "src", "main", "assets", "local_python.py")
        cls.run_code = staticmethod(runpy.run_path(path)["_run_local_python"])

    def test_actually_executes_functions_and_bounded_arithmetic(self):
        result = json.loads(self.run_code("def add(a, b):\n    return a + b\nprint(add(5, 3))"))
        self.assertEqual({"status": "completed", "output": "8"}, result)
        result = json.loads(self.run_code("s = 0\nfor i in range(4):\n    s += i\nprint(f'{s/4:.2f}')"))
        self.assertEqual({"status": "completed", "output": "1.50"}, result)

    def test_requires_manual_review_for_capabilities_outside_subset(self):
        for code in (
            "print(8)\nimport js", "open('secret.txt')", "print((1).__class__)",
            "import os", "eval('2+2')", "print(f'{1:2000000f}')",
        ):
            with self.subTest(code=code):
                result = json.loads(self.run_code(code))
                self.assertEqual("requires_manual", result["status"])
                self.assertFalse(result["output"].startswith("8"))

    def test_bounds_loops_output_and_memory_growth(self):
        for code in (
            "for i in range(100000000):\n    pass",
            "for i in range(1000):\n    for j in range(1000):\n        pass",
            "for i in range(1000):\n    print(123456)",
            "x = '文字'\nfor i in range(1000):\n    x = f'{x}{x}'",
            "print(2 ** 10000)",
        ):
            with self.subTest(code=code):
                self.assertEqual("failed", json.loads(self.run_code(code))["status"])

    def test_each_run_has_fresh_names_and_reports_runtime_errors(self):
        self.assertEqual("completed", json.loads(self.run_code("n = 8"))["status"])
        result = json.loads(self.run_code("print(n)"))
        self.assertEqual("failed", result["status"])
        self.assertIn("NameError", result["output"])
        self.assertEqual("failed", json.loads(self.run_code("print(1 / 0)"))["status"])


if __name__ == "__main__":
    unittest.main(verbosity=1)
