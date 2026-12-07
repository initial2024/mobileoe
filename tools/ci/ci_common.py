#!/usr/bin/env python3
"""Shared helpers for tools/ci/*.py (standard library only; Python 3.8+)."""
import hashlib
import os
import re
import shutil
import subprocess
import sys


def setup_stdout():
    """Make sure Chinese text survives whatever locale the runner has."""
    for s in (sys.stdout, sys.stderr):
        try:
            s.reconfigure(encoding="utf-8", errors="replace")
        except Exception:  # noqa: BLE001 - best effort only
            pass


def version_key(name):
    return tuple(int(x) for x in re.findall(r"\d+", name))


def sdk_roots():
    roots = []
    for var in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        v = os.environ.get(var)
        if v:
            roots.append(v)
    roots += [
        "/usr/local/lib/android/sdk",  # GitHub-hosted Ubuntu images
        os.path.expanduser("~/Android/Sdk"),
        os.path.expanduser("~/.android/sdk"),
        os.path.expanduser("~/android-sdk"),
    ]
    seen, out = set(), []
    for r in roots:
        if r not in seen:
            seen.add(r)
            out.append(r)
    return out


def find_build_tool(name):
    """Newest <sdk>/build-tools/<version>/<name> in the first SDK root that has one; else PATH."""
    for root in sdk_roots():
        bt = os.path.join(root, "build-tools")
        if not os.path.isdir(bt):
            continue
        found = []
        for ver in os.listdir(bt):
            p = os.path.join(bt, ver, name)
            if os.path.isfile(p) and os.access(p, os.X_OK):
                found.append((version_key(ver), p))
        if found:
            found.sort()
            return found[-1][1]
    return shutil.which(name)


def run(cmd, env=None, timeout=600):
    """Runs a command, returns (returncode, stdout+stderr). Never raises."""
    try:
        r = subprocess.run(
            cmd,
            stdin=subprocess.DEVNULL,  # never wait for input on a CI runner
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            env=env,
            timeout=timeout,
            universal_newlines=True,
            errors="replace",
        )
        return r.returncode, r.stdout or ""
    except (OSError, subprocess.SubprocessError) as e:
        return 127, "%s: %s" % (type(e).__name__, e)


def sha256_file(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def human_size(n):
    return "%.1f MiB" % (n / 1048576.0)


def norm_hex(s):
    """'55:0F:BD' / ' 550fbd ' -> '550fbd'"""
    return re.sub(r"[^0-9a-fA-F]", "", s or "").lower()


def find_keytool():
    kt = shutil.which("keytool")
    if kt:
        return kt
    jh = os.environ.get("JAVA_HOME")
    if jh:
        p = os.path.join(jh, "bin", "keytool")
        if os.path.isfile(p):
            return p
    return None


def keytool_sha256(keystore, storepass):
    """SHA-256 fingerprint (normalised hex) of the first certificate in a keystore, or None."""
    kt = find_keytool()
    if not kt or not os.path.isfile(keystore):
        return None
    env = dict(os.environ)
    env["LC_ALL"] = "C"  # keep keytool's labels in English
    rc, out = run([kt, "-list", "-keystore", keystore, "-storepass", storepass], env=env, timeout=60)
    m = re.search(r"Certificate fingerprint \(SHA-?256\):\s*([0-9A-Fa-f:]+)", out)
    return norm_hex(m.group(1)) if m else None


def gh_escape_data(s):
    return s.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A")


def gh_escape_prop(s):
    return gh_escape_data(s).replace(":", "%3A").replace(",", "%2C")


def write_github_output(pairs):
    """Appends key=value lines to $GITHUB_OUTPUT (no-op outside Actions)."""
    path = os.environ.get("GITHUB_OUTPUT")
    if not path:
        return
    with open(path, "a", encoding="utf-8") as f:
        for k, v in pairs:
            f.write("%s=%s\n" % (k, v))
