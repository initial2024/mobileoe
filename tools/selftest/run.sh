#!/bin/sh
# Compiles the Java helper classes (with minimal Android API stubs) and runs their self tests.
# Needs only a JDK. The Kotlin code cannot be compiled without the Android toolchain;
# see tools/verify_static.py for the cheap static checks and tools/proto for the parser prototype.
set -e
cd "$(dirname "$0")/../.."
OUT="${TMPDIR:-/tmp}/mobilemoe-selftest"
rm -rf "$OUT" && mkdir -p "$OUT"
SRC=app/src/main/java/app/mobilemoe/chat/engine
if command -v javac >/dev/null 2>&1; then JAVAC="javac"; else JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"; fi
$JAVAC -encoding UTF-8 -Xlint:all -d "$OUT" \
  $(find tools/selftest/stubs -name '*.java') $SRC/*.java \
  tools/selftest/LogFallbackSelfTest.java tools/selftest/PreflightSmokeTest.java
java -cp "$OUT" LogFallbackSelfTest
java -cp "$OUT" PreflightSmokeTest
