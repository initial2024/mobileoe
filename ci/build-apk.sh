#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
trap 'rc=$?; printf "BUILD_FAILED line=%s exit=%s\n" "$LINENO" "$rc" >&2; exit "$rc"' ERR
: "${RUNNER_TEMP:?missing RUNNER_TEMP}"
: "${GITHUB_ENV:?missing GITHUB_ENV}"

fail(){ printf 'BUILD_FAILED: %s\n' "$*" >&2; exit 1; }
need_file(){ [ -r "$1" ] || fail "required file missing: $1"; }
need_exec(){ [ -x "$1" ] || fail "required executable missing: $1"; }
sdk="${ANDROID_HOME:-/usr/local/lib/android/sdk}"
if [ ! -d "$sdk" ]; then sdk="$RUNNER_TEMP/android-sdk"; mkdir -p "$sdk"; fi
set_sdk_paths(){
  export ANDROID_HOME="$sdk" ANDROID_SDK_ROOT="$sdk"
  ndk="$sdk/ndk/27.3.13750724/toolchains/llvm/prebuilt/linux-x86_64"
  bt="$sdk/build-tools/35.0.0"
  jar="$sdk/platforms/android-35/android.jar"
}
sdk_ready(){
  [ -r "$jar" ] &&
  [ -x "$bt/aapt2" ] &&
  [ -x "$bt/aapt" ] &&
  [ -x "$bt/d8" ] &&
  [ -x "$bt/apksigner" ] &&
  [ -x "$bt/zipalign" ] &&
  [ -x "$ndk/bin/aarch64-linux-android29-clang++" ]
}
set_sdk_paths
printf 'SDK_DISCOVERY path=%s\n' "$sdk"
if sdk_ready; then
  echo 'SDK_PREINSTALLED exact tools present'
else
  echo 'SDK_BOOTSTRAP missing tools'
  if [ ! -w "$sdk" ]; then
    sdk="$RUNNER_TEMP/android-sdk"; mkdir -p "$sdk"; set_sdk_paths
  fi
  manager=""
  for candidate in "$sdk/cmdline-tools/latest/bin/sdkmanager" "$sdk/cmdline-tools/12.0/bin/sdkmanager"; do
    if [ -x "$candidate" ]; then manager="$candidate"; break; fi
  done
  if [ -z "$manager" ] && [ -d "$sdk/cmdline-tools" ]; then
    manager=$(find "$sdk/cmdline-tools" -path '*/bin/sdkmanager' -perm /111 -print -quit)
  fi
  if [ -z "$manager" ] || [ ! -x "$manager" ]; then
    echo 'SDK_BOOTSTRAP pinned official command-line tools 19.0'
    archive="$RUNNER_TEMP/commandlinetools-linux-13114758.zip"
    curl -fSL --retry 0 --connect-timeout 30 --max-time 240 --speed-time 45 --speed-limit 100000 -o "$archive" https://dl.google.com/android/repository/commandlinetools-linux-13114758_latest.zip
    printf '%s  %s\n' 5fdcc763663eefb86a5b8879697aa6088b041e70 "$archive" | sha1sum -c -
    mkdir -p "$RUNNER_TEMP/cmdline-extract" "$sdk/cmdline-tools"
    unzip -q "$archive" -d "$RUNNER_TEMP/cmdline-extract"
    mv "$RUNNER_TEMP/cmdline-extract/cmdline-tools" "$sdk/cmdline-tools/19.0"
    manager="$sdk/cmdline-tools/19.0/bin/sdkmanager"
  fi
  need_exec "$manager"
  printf 'SDK_MANAGER=%s\n' "$manager"
  (set +o pipefail; yes | "$manager" --sdk_root="$sdk" --licenses >/dev/null)
  "$manager" --sdk_root="$sdk" --install "platforms;android-35" "build-tools;35.0.0" "ndk;27.3.13750724"
fi
need_file "$jar"
need_exec "$bt/aapt2"
need_exec "$bt/aapt"
need_exec "$bt/d8"
need_exec "$bt/apksigner"
need_exec "$bt/zipalign"
need_exec "$ndk/bin/aarch64-linux-android29-clang++"
# Parse exact property values, not a regex or sed-generated shell fragment.
python3 - "$sdk" <<'PY'
import sys
from pathlib import Path
root=Path(sys.argv[1])
expected=[
 (root/"ndk/27.3.13750724/source.properties","Pkg.Revision","27.3.13750724"),
 (root/"build-tools/35.0.0/source.properties","Pkg.Revision","35.0.0"),
 (root/"platforms/android-35/source.properties","AndroidVersion.ApiLevel","35"),
]
for path,key,want in expected:
    if not path.is_file():
        raise SystemExit(f"SDK_PROPERTY_MISSING path={path}")
    values=[v.strip() for line in path.read_text(encoding="utf-8").splitlines()
            if "=" in line for k,v in [line.split("=",1)] if k.strip()==key]
    if values != [want]:
        raise SystemExit(f"SDK_PROPERTY_MISMATCH {path}: {key} observed={values!r} expected={want!r}")
    print(f"SDK_PROPERTY_OK {key}={want}")
PY
echo 'SDK_PATH_CONFIRMED'
"$ndk/bin/aarch64-linux-android29-clang++" --version
javac -version
out="$RUNNER_TEMP/mobilemoe-bench-out"
mkdir -p "$out/classes" "$out/dex" "$out/lib/arm64-v8a"

echo 'JAVA_COMPILE_START'
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$jar" -d "$out/classes" app/src/main/java/app/mobilemoe/chat/benchmark/MainActivity.java
mapfile -d '' classes < <(find "$out/classes" -type f -name '*.class' -print0)
[ "${#classes[@]}" -ge 1 ] || fail "no Java class files"
"$bt/d8" --min-api 29 --lib "$jar" --output "$out/dex" "${classes[@]}"
need_file "$out/dex/classes.dex"
echo 'NATIVE_COMPILE_START'
"$ndk/bin/aarch64-linux-android29-clang++" -std=c++17 -Wall -Wextra -O2 -shared -fPIC -static-libstdc++ -Wl,-soname,libmmoeprobe.so -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -o "$out/lib/arm64-v8a/libmmoeprobe.so" app/src/main/cpp/probe.cpp -ldl
need_file "$out/lib/arm64-v8a/libmmoeprobe.so"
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
echo 'APK_PACKAGE_START'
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
need_file "$out/aligned.apk"

echo 'TEST_SIGN_START'
# Disposable signer generated on ephemeral runner, never used for production.
KEYPASS=$(head -c 24 /dev/urandom | base64 | tr -d '\n')
export KEYPASS
keytool -genkeypair -keystore "$out/test-key.p12" -storetype PKCS12 -storepass:env KEYPASS -keypass:env KEYPASS -alias diagnostic -keyalg RSA -keysize 3072 -validity 365 -dname "CN=MobileMoE Phase 1 Test Only,O=Local Diagnostics"
mkdir -p deliver
apk=deliver/MobileMoEChat-V2-phase1-benchmark-TEST-ARM64.apk
"$bt/apksigner" sign --ks "$out/test-key.p12" --ks-key-alias diagnostic --ks-pass env:KEYPASS --v2-signing-enabled true --v3-signing-enabled true --out "$apk" "$out/aligned.apk"
unset KEYPASS
rm -f "$out/test-key.p12"
[ -s "$apk" ] || fail "APK file is missing or empty"
[ "$(stat -c %s "$apk")" -le 5242880 ] || fail "APK exceeds 5 MiB"
printf 'ANDROID_HOME=%s\n' "$sdk" >> "$GITHUB_ENV"
echo 'APK_BUILD_COMPLETE'
