#!/bin/sh
# Compile the pure-Java feature packages (tokens, tools, attach, download, util) and run their checks.
# Needs only a JDK. Does not need the Android SDK (these packages do not use Android classes).
set -e
cd "$(dirname "$0")/../.."
OUT="${TMPDIR:-/tmp}/mobilemoe-features-test"
rm -rf "$OUT" && mkdir -p "$OUT"
J=app/src/main/java/app/mobilemoe/chat
javac -encoding UTF-8 -Xlint:all -d "$OUT" $J/util/*.java $J/tokens/*.java $J/tools/*.java $J/attach/*.java $J/download/*.java tools/selftest/FeaturesSelfTest.java
java -cp "$OUT" FeaturesSelfTest
