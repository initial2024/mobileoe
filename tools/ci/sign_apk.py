#!/usr/bin/env python3
"""Re-sign an APK for a release (standard library only; Python 3.8+).

  sign_apk.py IN.apk OUT.apk [--ci-keystore F] [--ci-alias A] [--ci-storepass P]

Why re-sign instead of configuring Gradle: app/build.gradle.kts signs every build type with the repo's
CI key and is owned by someone else, so the release workflow replaces that signature afterwards with
`apksigner` (it strips existing signatures, see the apksigner manual). Works with or without later
changes to build.gradle.kts.

Key selection, from the environment (normally GitHub Secrets):
  RELEASE_KEYSTORE_BASE64    base64 of the .jks / .p12 file
  RELEASE_KEYSTORE_PASSWORD  keystore password
  RELEASE_KEY_ALIAS          key alias
  RELEASE_KEY_PASSWORD       optional; defaults to the keystore password (PKCS12 needs them equal)
  REQUIRE_RELEASE_KEY        "true" -> never fall back to the CI key

  none of the first three set  -> sign with the repo's CI key (keystore/mobilemoe-ci.jks), loudly
  only some of them set        -> error (a half-configured key must not silently become the CI key)

Outputs (stdout, and $GITHUB_OUTPUT when present): key_kind=release|ci, cert_sha256=<hex>.
Exit codes: 0 ok, 2 bad configuration, 3 signing / verification failed.
"""
import argparse
import base64
import binascii
import glob
import os
import re
import shutil
import sys
import tempfile

import ci_common as cc

REPO = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))


def annotate(level, msg, title=""):
    if os.environ.get("GITHUB_ACTIONS") == "true":
        props = " title=%s" % cc.gh_escape_prop(title) if title else ""
        print("::%s%s::%s" % (level, props, cc.gh_escape_data(msg)))
    else:
        print("%s: %s" % (level.upper(), msg))
    sys.stdout.flush()


def ensure_apksigner():
    p = cc.find_build_tool("apksigner")
    if p:
        return p
    sdkm = shutil.which("sdkmanager")
    if not sdkm:
        for root in cc.sdk_roots():
            hits = sorted(glob.glob(os.path.join(root, "cmdline-tools", "*", "bin", "sdkmanager")))
            if hits:
                sdkm = hits[-1]
                break
    if sdkm:
        print("没找到 apksigner，尝试用 sdkmanager 安装 build-tools;34.0.0 …")
        sys.stdout.flush()
        cc.run([sdkm, "build-tools;34.0.0"], timeout=900)
        return cc.find_build_tool("apksigner")
    return None


def hints_for(output):
    low = output.lower()
    hints = []
    if "password was incorrect" in low or "tampered" in low:
        hints.append("RELEASE_KEYSTORE_PASSWORD 不对，或 RELEASE_KEYSTORE_BASE64 复制得不完整。")
    if "cannot recover key" in low:
        hints.append("密钥口令不对：PKCS12 格式（keytool 默认）的密钥口令必须等于库口令——"
                     "删掉 RELEASE_KEY_PASSWORD，或把它设成和 RELEASE_KEYSTORE_PASSWORD 一样。")
    if "alias" in low or "not found" in low:
        hints.append("RELEASE_KEY_ALIAS 在密钥库里不存在（区分大小写）。")
    return hints


def main(argv=None):
    cc.setup_stdout()
    ap = argparse.ArgumentParser(prog="sign_apk.py", description="Re-sign an APK for a release.")
    ap.add_argument("input")
    ap.add_argument("output")
    ap.add_argument("--ci-keystore", default=os.path.join(REPO, "keystore", "mobilemoe-ci.jks"))
    ap.add_argument("--ci-alias", default="mobilemoe")
    ap.add_argument("--ci-storepass", default="mobilemoe")
    a = ap.parse_args(argv)

    if not os.path.isfile(a.input):
        annotate("error", "要签名的 APK 不存在：%s" % a.input, "签名失败")
        return 2
    if os.path.realpath(a.input) == os.path.realpath(a.output):
        annotate("error", "输入和输出不能是同一个文件。", "签名失败")
        return 2

    env = os.environ
    b64 = (env.get("RELEASE_KEYSTORE_BASE64") or "").strip()
    spass = (env.get("RELEASE_KEYSTORE_PASSWORD") or "").rstrip("\r\n")
    alias = (env.get("RELEASE_KEY_ALIAS") or "").strip()
    kpass = (env.get("RELEASE_KEY_PASSWORD") or "").rstrip("\r\n")
    require = (env.get("REQUIRE_RELEASE_KEY") or "").strip().lower() in ("1", "true", "yes")

    given = [("RELEASE_KEYSTORE_BASE64", bool(b64)), ("RELEASE_KEYSTORE_PASSWORD", bool(spass)),
             ("RELEASE_KEY_ALIAS", bool(alias))]
    if any(v for _, v in given) and not all(v for _, v in given):
        annotate("error", "发布钥匙的 Secrets 只配了一部分，缺：%s。要么配齐三个，要么全删（全删会改用 CI 钥匙）。"
                 % "、".join(k for k, v in given if not v), "签名失败")
        return 2
    use_release = all(v for _, v in given)
    if not use_release and require:
        annotate("error", "仓库变量 REQUIRE_RELEASE_KEY=true，但没有配置发布钥匙的 Secrets；已拒绝改用 CI 钥匙。", "签名失败")
        return 2

    apksigner = ensure_apksigner()
    if not apksigner:
        annotate("error", "找不到 apksigner（Android build-tools）。已查找：%s" % "、".join(cc.sdk_roots()), "签名失败")
        return 3

    tmp_ks = None
    try:
        if use_release:
            try:
                blob = base64.b64decode(re.sub(r"\s+", "", b64), validate=True)
            except (binascii.Error, ValueError):
                annotate("error", "RELEASE_KEYSTORE_BASE64 不是合法的 base64（只能含 A-Z a-z 0-9 + / =，换行和空格会被忽略）。",
                         "签名失败")
                return 2
            if not blob:
                annotate("error", "RELEASE_KEYSTORE_BASE64 解码后是空的。", "签名失败")
                return 2
            fd, tmp_ks = tempfile.mkstemp(prefix="release-", suffix=".keystore")  # created with mode 0600
            with os.fdopen(fd, "wb") as f:
                f.write(blob)
            ks, ks_alias, ks_pass, key_pass, kind = tmp_ks, alias, spass, (kpass or spass), "release"
        else:
            ks, ks_alias, ks_pass, key_pass, kind = a.ci_keystore, a.ci_alias, a.ci_storepass, a.ci_storepass, "ci"
            if not os.path.isfile(ks):
                annotate("error", "找不到 CI 钥匙文件：%s" % ks, "签名失败")
                return 2

        out_dir = os.path.dirname(os.path.abspath(a.output))
        os.makedirs(out_dir, exist_ok=True)
        child_env = dict(os.environ)
        child_env["MOE_KS_PASS"] = ks_pass  # passwords go through the environment, not the command line
        child_env["MOE_KEY_PASS"] = key_pass
        rc, out = cc.run([apksigner, "sign", "--ks", ks, "--ks-key-alias", ks_alias,
                          "--ks-pass", "env:MOE_KS_PASS", "--key-pass", "env:MOE_KEY_PASS",
                          "--out", a.output, a.input], env=child_env, timeout=600)
        if rc != 0:
            print(out)
            annotate("error", "apksigner sign 失败（退出码 %d）。%s" % (rc, " ".join(hints_for(out))), "签名失败")
            return 3

        rc, out = cc.run([apksigner, "verify", "--print-certs", a.output], timeout=300)
        if rc != 0:  # the exit code is the verdict; the fingerprint below is only for display
            print(out)
            annotate("error", "签名后用 apksigner verify 校验没通过。", "签名失败")
            return 3
        m = re.search(r"certificate SHA-256 digest:\s*([0-9A-Fa-f:]+)", out)
        cert = cc.norm_hex(m.group(1)) if m else ""
        if not cert:
            annotate("warning", "签名校验通过，但没能从 apksigner 的输出里读出证书指纹（只影响显示）。", "读不到证书指纹")
    finally:
        if tmp_ks and os.path.exists(tmp_ks):
            try:
                os.remove(tmp_ks)
            except OSError:
                pass

    print("签名完成：%s" % a.output)
    print("钥匙：%s" % ("发布钥匙（来自 Secrets）" if kind == "release" else "仓库里公开的 CI 调试钥匙"))
    print("证书 SHA-256：%s" % cert)
    cc.write_github_output([("key_kind", kind), ("cert_sha256", cert)])
    if kind == "ci":
        annotate("warning", "没有配置发布钥匙，已用仓库里公开的 CI 调试钥匙签名：只适合自用；对外发布请先配置 Secrets（docs/CI.md）。",
                 "使用 CI 调试钥匙")
    return 0


if __name__ == "__main__":
    sys.exit(main())
