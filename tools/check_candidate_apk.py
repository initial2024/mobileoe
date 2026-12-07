#!/usr/bin/env python3
"""Check the packaged runner and 16 KiB ELF load alignment of all ARM64 libraries."""
from pathlib import Path
import hashlib
import struct
import sys
import zipfile


PAGE_SIZE = 16384
RUNNER = "lib/arm64-v8a/libllama_main.so"
ROOT = Path(__file__).resolve().parents[1]


def check_load_segments(name, payload):
    if payload[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", payload, 18)[0] != 183:
        raise ValueError(f"{name}: expected a little-endian ARM64 ELF")
    phoff, = struct.unpack_from("<Q", payload, 32)
    phentsize, phnum = struct.unpack_from("<HH", payload, 54)
    if phentsize != 56 or phoff + phentsize * phnum > len(payload):
        raise ValueError(f"{name}: invalid program header table")
    load_count = 0
    for position in range(phoff, phoff + phentsize * phnum, phentsize):
        kind, _, offset, address, _, _, _, align = struct.unpack_from("<IIQQQQQQ", payload, position)
        if kind == 1:
            load_count += 1
            if align < PAGE_SIZE or (address - offset) % PAGE_SIZE != 0:
                raise ValueError(f"{name}: a PT_LOAD segment does not support 16 KiB pages")
    if not load_count:
        raise ValueError(f"{name}: missing loadable segments")


def main():
    apk = Path(sys.argv[1])
    expected = (ROOT / "docs/runner/SHA256SUMS").read_text().split()[0]
    with zipfile.ZipFile(apk) as archive:
        if hashlib.sha256(archive.read(RUNNER)).hexdigest() != expected:
            raise ValueError("Packaged runner hash differs from the reviewed binary")
        for item in archive.infolist():
            if item.filename.startswith("lib/") and item.filename.endswith(".so"):
                if not item.filename.startswith("lib/arm64-v8a/"):
                    raise ValueError(f"Unexpected native ABI: {item.filename}")
                check_load_segments(item.filename, archive.read(item))
                print(f"16 KiB ELF alignment OK: {item.filename}")
    print(f"Packaged runner SHA-256: {expected}")
    print(f"APK size: {apk.stat().st_size} bytes")
    with apk.open("rb") as file:
        print("APK SHA-256:", hashlib.file_digest(file, "sha256").hexdigest())


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: check_candidate_apk.py APK")
    try:
        main()
    except (ValueError, KeyError, OSError, zipfile.BadZipFile, struct.error) as error:
        raise SystemExit(str(error))
