#!/usr/bin/env python3
"""Verify presence of consolidated source and exact bundled runner bytes, not runtime validity."""
from pathlib import Path
import hashlib
import sys

ROOT = Path(__file__).resolve().parents[1]
REQUIRED = (
    'app/build.gradle.kts', 'settings.gradle.kts', 'build.gradle.kts',
    'app/src/main/AndroidManifest.xml',
    'app/src/main/java/app/mobilemoe/chat/ChatController.kt',
    'app/src/main/java/app/mobilemoe/chat/exec/CodeRunner.kt',
    'app/src/main/java/app/mobilemoe/chat/download/ModelDownloader.kt',
    'app/src/main/jniLibs/arm64-v8a/libllama_main.so',
    'docs/runner/SHA256SUMS', 'docs/runner/source-revision.txt',
    'docs/UI_INTEGRATION_TODO.md', 'docs/TESTING.md', 'docs/WORK_HANDOFF.md',
    '.github/workflows/build-apk.yml', '.github/workflows/release.yml',
    'tools/verify_static.py', 'tools/verify_compile_risks.py',
    'tools/selftest/run-features.sh', 'tools/ci/selftest.py',
)
missing = [p for p in REQUIRED if not (ROOT / p).is_file()]
if missing:
    print('Missing source files:\n' + '\n'.join(missing), file=sys.stderr)
    sys.exit(1)
runner = ROOT / 'app/src/main/jniLibs/arm64-v8a/libllama_main.so'
expected = (ROOT / 'docs/runner/SHA256SUMS').read_text().split()[0]
actual = hashlib.sha256(runner.read_bytes()).hexdigest()
if actual != expected:
    print('Runner checksum mismatch:', actual, file=sys.stderr)
    sys.exit(1)
code = (ROOT / 'app/src/main/java/app/mobilemoe/chat/exec/CodeRunner.kt').read_text()
if 's.blockNetworkLoads = true' not in code:
    print('CodeRunner offline guard missing', file=sys.stderr)
    sys.exit(1)
print('Import structure and runner SHA-256: OK', actual)
print('This check does not establish Android compilation or model inference.')
