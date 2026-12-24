#!/usr/bin/env bash
set -euo pipefail
umask 077
sdk="${ANDROID_HOME:-/usr/local/lib/android/sdk}"
if [ ! -d "$sdk" ]; then sdk="$RUNNER_TEMP/android-sdk"; mkdir -p "$sdk"; fi
export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
ndk="$sdk/ndk/27.3.13750724/toolchains/llvm/prebuilt/linux-x86_64"
bt="$sdk/build-tools/35.0.0"
jar="$sdk/platforms/android-35/android.jar"
# Prefer exact preinstalled tools; sdkmanager is unnecessary if all exist.
if ! { test -r "$jar" && test -x "$bt/aapt2" && test -x "$bt/d8" && test -x "$bt/apksigner" && test -x "$bt/zipalign" && test -x "$ndk/bin/aarch64-linux-android29-clang++"; }; then
  # If the hosted SDK is incomplete and not writable, bootstrap in the ephemeral job directory.
  if [ ! -w "$sdk" ]; then
    sdk="$RUNNER_TEMP/android-sdk"; mkdir -p "$sdk"
    export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
    ndk="$sdk/ndk/27.3.13750724/toolchains/llvm/prebuilt/linux-x86_64"
    bt="$sdk/build-tools/35.0.0"
    jar="$sdk/platforms/android-35/android.jar"
  fi
  manager=""
  for candidate in "$sdk/cmdline-tools/latest/bin/sdkmanager" "$sdk/cmdline-tools/12.0/bin/sdkmanager"; do
    if [ -x "$candidate" ]; then manager="$candidate"; break; fi
  done
  if [ -z "$manager" ] && [ -d "$sdk/cmdline-tools" ]; then
    manager=$(find "$sdk/cmdline-tools" -type f -path '*/bin/sdkmanager' -perm /111 -print -quit)
  fi
  if [ -z "$manager" ]; then
    # Official Google repository metadata checksum pinned for cmdline-tools 19.0.
    archive="$RUNNER_TEMP/commandlinetools-linux-13114758.zip"
    curl -fSL --retry 0 --connect-timeout 30 --max-time 240 --speed-time 45 --speed-limit 100000 -o "$archive" https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
    printf '%s  %s\n' 5fdcc763663eefb86a5b8879697aa6088b041e70 "$archive" | sha1sum -c -
    mkdir -p "$RUNNER_TEMP/cmdline-extract"
    unzip -q "$archive" -d "$RUNNER_TEMP/cmdline-extract"
    mkdir -p "$sdk/cmdline-tools"
    mv "$RUNNER_TEMP/cmdline-extract/cmdline-tools" "$sdk/cmdline-tools/19.0"
    manager="$sdk/cmdline-tools/19.0/bin/sdkmanager"
  fi
  test -x "$manager"
  # Official SDK Manager verifies package metadata. No model, emulator or CMake.
  (set +o pipefail; yes | "$manager" --sdk_root="$sdk" --licenses >/dev/null)
  "$manager" --sdk_root="$sdk" --install "platforms;android-35" "build-tools;35.0.0" "ndk;27.3.13750724"
fi
test -r "$jar"
test -x "$bt/aapt2"
test -x "$bt/aapt"
test -x "$bt/d8"
test -x "$bt/apksigner"
test -x "$bt/zipalign"
test -x "$ndk/bin/aarch64-linux-android29-clang++"
grep -E '^Pkg\.Revision[[:space:]]*=[[:space:]]*27\.3\.13750724[[:space:]]* "$sdk/ndk/27.3.13750724/source.properties"
grep -E '^Pkg\.Revision[[:space:]]*=[[:space:]]*35\.0\.0[[:space:]]* "$bt/source.properties"
echo "SDK path confirmed, native compiler:"
"$ndk/bin/aarch64-linux-android29-clang++" --version
javac -version
out="$RUNNER_TEMP/mobilemoe-bench-out"
mkdir -p "$out/classes" "$out/dex" "$out/lib/arm64-v8a"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$jar" -d "$out/classes" app/src/main/java/app/mobilemoe/chat/benchmark/MainActivity.java
mapfile -d '' classes < <(find "$out/classes" -type f -name '*.class' -print0)
test "${#classes[@]}" -ge 1
"$bt/d8" --min-api 29 --lib "$jar" --output "$out/dex" "${classes[@]}"
test -s "$out/dex/classes.dex"
"$ndk/bin/aarch64-linux-android29-clang++" -std=c++17 -Wall -Wextra -O2 -shared -fPIC -static-libstdc++ -Wl,-soname,libmmoeprobe.so -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -o "$out/lib/arm64-v8a/libmmoeprobe.so" app/src/main/cpp/probe.cpp -ldl
python3 - "$out" <<'PY'
import sys,xml.etree.ElementTree as E
from pathlib import Path
n="http://schemas.android.com/apk/res/android"
E.register_namespace("android",n)
t=E.parse("app/src/main/AndroidManifest.xml")
r=t.getroot()
assert not r.findall("uses-permission")
r.set("package","app.mobilemoe.chat.benchmark")
r.find("application").set("{"+n+"}extractNativeLibs","false")
t.write(Path(sys.argv[1])/"AndroidManifest.xml",encoding="utf-8",xml_declaration=True)
PY
"$bt/aapt2" link -I "$jar" --manifest "$out/AndroidManifest.xml" --min-sdk-version 29 --target-sdk-version 35 --version-code 1 --version-name 2.0-phase1 -o "$out/base.apk"
python3 - "$out" <<'PY'
from zipfile import ZipFile,ZIP_STORED
from pathlib import Path
import sys
p=Path(sys.argv[1])
with ZipFile(p/"base.apk","a",ZIP_STORED) as z:
    z.write(p/"dex/classes.dex","classes.dex")
    z.write(p/"lib/arm64-v8a/libmmoeprobe.so","lib/arm64-v8a/libmmoeprobe.so")
    z.write("LICENSE.md","assets/licenses/PolyForm-Noncommercial-1.0.0.md")
    z.write("NOTICE.md","assets/licenses/NOTICE.md")
PY
"$bt/zipalign" -P 16 -f 4 "$out/base.apk" "$out/aligned.apk"
# Disposable signer generated on ephemeral runner, never used for production.
KEYPASS=$(head -c 24 /dev/urandom | base64 | tr -d '\n')
export KEYPASS
keytool -genkeypair -keystore "$out/test-key.p12" -storetype PKCS12 -storepass:env KEYPASS -keypass:env KEYPASS -alias diagnostic -keyalg RSA -keysize 3072 -validity 365 -dname "CN=MobileMoE Phase 1 Test Only,O=Local Diagnostics"
mkdir -p deliver
apk=deliver/MobileMoEChat-V2-phase1-benchmark-TEST-ARM64.apk
"$bt/apksigner" sign --ks "$out/test-key.p12" --ks-key-alias diagnostic --ks-pass env:KEYPASS --v2-signing-enabled true --v3-signing-enabled true --out "$apk" "$out/aligned.apk"
unset KEYPASS
rm -f "$out/test-key.p12"
test -s "$apk"
test "$(stat -c %s "$apk")" -le 5242880
# No private key in deliver. Export only SDK location for independent validation.
printf 'ANDROID_HOME=%s\n' "$sdk" >> "$GITHUB_ENV"
 "$sdk/ndk/27.3.13750724/source.properties"
grep -E '^Pkg.Revision *= *35.0.0' "$bt/source.properties"
echo "SDK path confirmed, native compiler:"
"$ndk/bin/aarch64-linux-android29-clang++" --version
javac -version
out="$RUNNER_TEMP/mobilemoe-bench-out"
mkdir -p "$out/classes" "$out/dex" "$out/lib/arm64-v8a"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$jar" -d "$out/classes" app/src/main/java/app/mobilemoe/chat/benchmark/MainActivity.java
mapfile -d '' classes < <(find "$out/classes" -type f -name '*.class' -print0)
test "${#classes[@]}" -ge 1
"$bt/d8" --min-api 29 --lib "$jar" --output "$out/dex" "${classes[@]}"
test -s "$out/dex/classes.dex"
"$ndk/bin/aarch64-linux-android29-clang++" -std=c++17 -Wall -Wextra -O2 -shared -fPIC -static-libstdc++ -Wl,-soname,libmmoeprobe.so -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -o "$out/lib/arm64-v8a/libmmoeprobe.so" app/src/main/cpp/probe.cpp -ldl
python3 - "$out" <<'PY'
import sys,xml.etree.ElementTree as E
from pathlib import Path
n="http://schemas.android.com/apk/res/android"
E.register_namespace("android",n)
t=E.parse("app/src/main/AndroidManifest.xml")
r=t.getroot()
assert not r.findall("uses-permission")
r.set("package","app.mobilemoe.chat.benchmark")
r.find("application").set("{"+n+"}extractNativeLibs","false")
t.write(Path(sys.argv[1])/"AndroidManifest.xml",encoding="utf-8",xml_declaration=True)
PY
"$bt/aapt2" link -I "$jar" --manifest "$out/AndroidManifest.xml" --min-sdk-version 29 --target-sdk-version 35 --version-code 1 --version-name 2.0-phase1 -o "$out/base.apk"
python3 - "$out" <<'PY'
from zipfile import ZipFile,ZIP_STORED
from pathlib import Path
import sys
p=Path(sys.argv[1])
with ZipFile(p/"base.apk","a",ZIP_STORED) as z:
    z.write(p/"dex/classes.dex","classes.dex")
    z.write(p/"lib/arm64-v8a/libmmoeprobe.so","lib/arm64-v8a/libmmoeprobe.so")
PY
"$bt/zipalign" -P 16 -f 4 "$out/base.apk" "$out/aligned.apk"
# Disposable signer generated on ephemeral runner, never used for production.
KEYPASS=$(head -c 24 /dev/urandom | base64 | tr -d '\n')
export KEYPASS
keytool -genkeypair -keystore "$out/test-key.p12" -storetype PKCS12 -storepass:env KEYPASS -keypass:env KEYPASS -alias diagnostic -keyalg RSA -keysize 3072 -validity 365 -dname "CN=MobileMoE Phase 1 Test Only,O=Local Diagnostics"
mkdir -p deliver
apk=deliver/MobileMoEChat-V2-phase1-benchmark-TEST-ARM64.apk
"$bt/apksigner" sign --ks "$out/test-key.p12" --ks-key-alias diagnostic --ks-pass env:KEYPASS --v2-signing-enabled true --v3-signing-enabled true --out "$apk" "$out/aligned.apk"
unset KEYPASS
rm -f "$out/test-key.p12"
test -s "$apk"
test "$(stat -c %s "$apk")" -le 5242880
# No private key in deliver. Export only SDK location for independent validation.
printf 'ANDROID_HOME=%s\n' "$sdk" >> "$GITHUB_ENV"
 "$bt/source.properties"
echo "SDK path confirmed, native compiler:"
"$ndk/bin/aarch64-linux-android29-clang++" --version
javac -version
out="$RUNNER_TEMP/mobilemoe-bench-out"
mkdir -p "$out/classes" "$out/dex" "$out/lib/arm64-v8a"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$jar" -d "$out/classes" app/src/main/java/app/mobilemoe/chat/benchmark/MainActivity.java
mapfile -d '' classes < <(find "$out/classes" -type f -name '*.class' -print0)
test "${#classes[@]}" -ge 1
"$bt/d8" --min-api 29 --lib "$jar" --output "$out/dex" "${classes[@]}"
test -s "$out/dex/classes.dex"
"$ndk/bin/aarch64-linux-android29-clang++" -std=c++17 -Wall -Wextra -O2 -shared -fPIC -static-libstdc++ -Wl,-soname,libmmoeprobe.so -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -o "$out/lib/arm64-v8a/libmmoeprobe.so" app/src/main/cpp/probe.cpp -ldl
python3 - "$out" <<'PY'
import sys,xml.etree.ElementTree as E
from pathlib import Path
n="http://schemas.android.com/apk/res/android"
E.register_namespace("android",n)
t=E.parse("app/src/main/AndroidManifest.xml")
r=t.getroot()
assert not r.findall("uses-permission")
r.set("package","app.mobilemoe.chat.benchmark")
r.find("application").set("{"+n+"}extractNativeLibs","false")
t.write(Path(sys.argv[1])/"AndroidManifest.xml",encoding="utf-8",xml_declaration=True)
PY
"$bt/aapt2" link -I "$jar" --manifest "$out/AndroidManifest.xml" --min-sdk-version 29 --target-sdk-version 35 --version-code 1 --version-name 2.0-phase1 -o "$out/base.apk"
python3 - "$out" <<'PY'
from zipfile import ZipFile,ZIP_STORED
from pathlib import Path
import sys
p=Path(sys.argv[1])
with ZipFile(p/"base.apk","a",ZIP_STORED) as z:
    z.write(p/"dex/classes.dex","classes.dex")
    z.write(p/"lib/arm64-v8a/libmmoeprobe.so","lib/arm64-v8a/libmmoeprobe.so")
PY
"$bt/zipalign" -P 16 -f 4 "$out/base.apk" "$out/aligned.apk"
# Disposable signer generated on ephemeral runner, never used for production.
KEYPASS=$(head -c 24 /dev/urandom | base64 | tr -d '\n')
export KEYPASS
keytool -genkeypair -keystore "$out/test-key.p12" -storetype PKCS12 -storepass:env KEYPASS -keypass:env KEYPASS -alias diagnostic -keyalg RSA -keysize 3072 -validity 365 -dname "CN=MobileMoE Phase 1 Test Only,O=Local Diagnostics"
mkdir -p deliver
apk=deliver/MobileMoEChat-V2-phase1-benchmark-TEST-ARM64.apk
"$bt/apksigner" sign --ks "$out/test-key.p12" --ks-key-alias diagnostic --ks-pass env:KEYPASS --v2-signing-enabled true --v3-signing-enabled true --out "$apk" "$out/aligned.apk"
unset KEYPASS
rm -f "$out/test-key.p12"
test -s "$apk"
test "$(stat -c %s "$apk")" -le 5242880
# No private key in deliver. Export only SDK location for independent validation.
printf 'ANDROID_HOME=%s\n' "$sdk" >> "$GITHUB_ENV"
 "$sdk/ndk/27.3.13750724/source.properties"
grep -E '^Pkg.Revision *= *35.0.0' "$bt/source.properties"
echo "SDK path confirmed, native compiler:"
"$ndk/bin/aarch64-linux-android29-clang++" --version
javac -version
out="$RUNNER_TEMP/mobilemoe-bench-out"
mkdir -p "$out/classes" "$out/dex" "$out/lib/arm64-v8a"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$jar" -d "$out/classes" app/src/main/java/app/mobilemoe/chat/benchmark/MainActivity.java
mapfile -d '' classes < <(find "$out/classes" -type f -name '*.class' -print0)
test "${#classes[@]}" -ge 1
"$bt/d8" --min-api 29 --lib "$jar" --output "$out/dex" "${classes[@]}"
test -s "$out/dex/classes.dex"
"$ndk/bin/aarch64-linux-android29-clang++" -std=c++17 -Wall -Wextra -O2 -shared -fPIC -static-libstdc++ -Wl,-soname,libmmoeprobe.so -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -o "$out/lib/arm64-v8a/libmmoeprobe.so" app/src/main/cpp/probe.cpp -ldl
python3 - "$out" <<'PY'
import sys,xml.etree.ElementTree as E
from pathlib import Path
n="http://schemas.android.com/apk/res/android"
E.register_namespace("android",n)
t=E.parse("app/src/main/AndroidManifest.xml")
r=t.getroot()
assert not r.findall("uses-permission")
r.set("package","app.mobilemoe.chat.benchmark")
r.find("application").set("{"+n+"}extractNativeLibs","false")
t.write(Path(sys.argv[1])/"AndroidManifest.xml",encoding="utf-8",xml_declaration=True)
PY
"$bt/aapt2" link -I "$jar" --manifest "$out/AndroidManifest.xml" --min-sdk-version 29 --target-sdk-version 35 --version-code 1 --version-name 2.0-phase1 -o "$out/base.apk"
python3 - "$out" <<'PY'
from zipfile import ZipFile,ZIP_STORED
from pathlib import Path
import sys
p=Path(sys.argv[1])
with ZipFile(p/"base.apk","a",ZIP_STORED) as z:
    z.write(p/"dex/classes.dex","classes.dex")
    z.write(p/"lib/arm64-v8a/libmmoeprobe.so","lib/arm64-v8a/libmmoeprobe.so")
PY
"$bt/zipalign" -P 16 -f 4 "$out/base.apk" "$out/aligned.apk"
# Disposable signer generated on ephemeral runner, never used for production.
KEYPASS=$(head -c 24 /dev/urandom | base64 | tr -d '\n')
export KEYPASS
keytool -genkeypair -keystore "$out/test-key.p12" -storetype PKCS12 -storepass:env KEYPASS -keypass:env KEYPASS -alias diagnostic -keyalg RSA -keysize 3072 -validity 365 -dname "CN=MobileMoE Phase 1 Test Only,O=Local Diagnostics"
mkdir -p deliver
apk=deliver/MobileMoEChat-V2-phase1-benchmark-TEST-ARM64.apk
"$bt/apksigner" sign --ks "$out/test-key.p12" --ks-key-alias diagnostic --ks-pass env:KEYPASS --v2-signing-enabled true --v3-signing-enabled true --out "$apk" "$out/aligned.apk"
unset KEYPASS
rm -f "$out/test-key.p12"
test -s "$apk"
test "$(stat -c %s "$apk")" -le 5242880
# No private key in deliver. Export only SDK location for independent validation.
printf 'ANDROID_HOME=%s\n' "$sdk" >> "$GITHUB_ENV"
