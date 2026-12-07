#!/usr/bin/env python3
"""Lists what changed between two project snapshots (zip files or folders): added / removed / modified files
with changed-line counts. Use it before a merge review:

    python3 tools/diff_zip.py old.zip new.zip          # summary
    python3 tools/diff_zip.py old.zip new.zip --show app/src/main/java/app/mobilemoe/chat/ui/ChatScreen.kt
"""
import difflib
import os
import sys
import zipfile

SKIP_DIRS = (".git", "build", ".gradle", "__pycache__")


def load(path):
    out = {}
    if os.path.isdir(path):
        for dp, dn, fn in os.walk(path):
            dn[:] = [d for d in dn if d not in SKIP_DIRS]
            for f in fn:
                full = os.path.join(dp, f)
                with open(full, "rb") as fh:
                    out[os.path.relpath(full, path).replace(os.sep, "/")] = fh.read()
        return out
    with zipfile.ZipFile(path) as z:
        names = [n for n in z.namelist() if not n.endswith("/")]
        prefix = os.path.commonprefix(names)
        prefix = prefix[:prefix.rfind("/") + 1] if "/" in prefix else ""
        for n in names:
            parts = n[len(prefix):].split("/")
            if any(p in SKIP_DIRS for p in parts):
                continue
            out[n[len(prefix):]] = z.read(n)
    return out


def text(b):
    try:
        return b.decode("utf-8").splitlines()
    except UnicodeDecodeError:
        return None


def main(argv):
    show = None
    if "--show" in argv:
        i = argv.index("--show")
        show = argv[i + 1]
        argv = argv[:i] + argv[i + 2:]
    if len(argv) != 3:
        print(__doc__)
        return 2
    old, new = load(argv[1]), load(argv[2])
    if show:
        a, b = text(old.get(show, b"")) or [], text(new.get(show, b"")) or []
        sys.stdout.writelines(l + "\n" for l in difflib.unified_diff(a, b, "old/" + show, "new/" + show, lineterm=""))
        return 0
    added = sorted(set(new) - set(old))
    removed = sorted(set(old) - set(new))
    modified = sorted(p for p in set(old) & set(new) if old[p] != new[p])
    for p in added:
        t = text(new[p])
        print("A  %-90s %s" % (p, "+%d lines" % len(t) if t is not None else "%d bytes" % len(new[p])))
    for p in removed:
        print("D  %s" % p)
    for p in modified:
        a, b = text(old[p]), text(new[p])
        if a is None or b is None:
            print("M  %-90s binary %d -> %d bytes" % (p, len(old[p]), len(new[p])))
            continue
        plus = minus = 0
        for l in difflib.unified_diff(a, b, lineterm="", n=0):
            if l.startswith("+") and not l.startswith("+++"):
                plus += 1
            elif l.startswith("-") and not l.startswith("---"):
                minus += 1
        print("M  %-90s +%d -%d" % (p, plus, minus))
    print("%d added, %d removed, %d modified" % (len(added), len(removed), len(modified)))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
