#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
trap 'rc=$?; echo "BUILD_FAILED line=$LINENO rc=$rc" >&2; exit "$rc"' ERR
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
test "$GITHUB_REPOSITORY" = initial2024/mobileoe
test "$GITHUB_REF_NAME" = experiment/mobilemoe-v2-vulkan-smoke-20261224
test "$GITHUB_RUN_ATTEMPT" = 1
sha256sum -c SOURCE-SHA256SUMS
sdk="${ANDROID_HOME:?}"
ndk="$sdk/ndk/27.3.13750724"
bt="$sdk/build-tools/35.0.0"
jar="$sdk/platforms/android-35/android.jar"
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang++"
glslc="$ndk/shader-tools/linux-x86_64/glslc"
python3 - "$sdk" <<'PY'
import sys,pathlib
s=pathlib.Path(sys.argv[1])
for p,k,v in [('ndk/27.3.13750724/source.properties','Pkg.Revision','27.3.13750724'),('build-tools/35.0.0/source.properties','Pkg.Revision','35.0.0'),('platforms/android-35/source.properties','AndroidVersion.ApiLevel','35')]:
 values=[line.split('=',1)[1].strip() for line in (s/p).read_text().splitlines() if '=' in line and line.split('=',1)[0].strip()==k]
 assert values==[v],(p,k,values)
 print('SDK_PROPERTY_OK',p,k,v)
PY
for f in "$cc" "$glslc" "$bt/aapt2" "$bt/aapt" "$bt/d8" "$bt/zipalign" "$bt/apksigner"; do test -x "$f"; done
test -r "$jar"
test -n "${JAVA_HOME_17_X64:?runner JDK17 missing}"
export JAVA_HOME="$JAVA_HOME_17_X64"
export PATH="$JAVA_HOME/bin:$PATH"
java -version; javac -version
"$cc" --version
"$glslc" --version
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
mkdir -p "$tmp/classes" "$tmp/dex" "$tmp/assets" "$tmp/lib/arm64-v8a" deliver
"$glslc" --target-env=vulkan1.0 -fshader-stage=compute smoke.comp -o "$tmp/assets/smoke.spv"
python3 - "$tmp/assets/smoke.spv" <<'PY'
import struct,sys,pathlib
b=pathlib.Path(sys.argv[1]).read_bytes()
assert 20<=len(b)<=262144 and len(b)%4==0
assert struct.unpack_from('<2I',b)==(0x07230203,0x10000)
print('SPIRV_HEADER_OK',len(b))
PY
cp LICENSE.md NOTICE.md "$tmp/assets/"
"$cc" -std=c++17 -O2 -fPIC -shared -static-libstdc++ -Wl,--no-undefined -Wl,-soname,libvulkan_smoke.so -Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384 -Wall -Wextra -Werror -Wno-misleading-indentation smoke.cpp smoke_jni.cpp -lvulkan -o "$tmp/lib/arm64-v8a/libvulkan_smoke.so"
lib="$tmp/lib/arm64-v8a/libvulkan_smoke.so"
readelf -hW "$lib" | tee deliver/VERIFY.txt
readelf -lW "$lib" | tee -a deliver/VERIFY.txt
readelf -dW "$lib" | tee -a deliver/VERIFY.txt
python3 verify.py elf "$lib" | tee -a deliver/VERIFY.txt
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$jar" -d "$tmp/classes" java/app/mobilemoe/vulkan/SmokeActivity.java
mapfile -d '' classes < <(find "$tmp/classes" -type f -name '*.class' -print0)
test "${#classes[@]}" -ge 1
"$bt/d8" --min-api 29 --lib "$jar" --output "$tmp/dex" "${classes[@]}"
test -r "$tmp/dex/classes.dex"
"$bt/aapt2" link -I "$jar" --manifest AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 35 --version-code 1 --version-name 1.0 -A "$tmp/assets" -o "$tmp/base.apk"
python3 - "$tmp" <<'PY'
import sys,zipfile,pathlib
p=pathlib.Path(sys.argv[1])
with zipfile.ZipFile(p/'base.apk') as src,zipfile.ZipFile(p/'unsigned.apk','w') as dst:
 for info in src.infolist(): dst.writestr(info,src.read(info))
 dst.write(p/'dex/classes.dex','classes.dex',compress_type=zipfile.ZIP_STORED)
 dst.write(p/'lib/arm64-v8a/libvulkan_smoke.so','lib/arm64-v8a/libvulkan_smoke.so',compress_type=zipfile.ZIP_STORED)
PY
"$bt/zipalign" -P 16 -f 4 "$tmp/unsigned.apk" "$tmp/aligned.apk"
pass=$(openssl rand -hex 24)
echo "::add-mask::$pass"
export VULKAN_SMOKE_PASS="$pass"
keytool -genkeypair -noprompt -storetype PKCS12 -keystore "$tmp/test.p12" -storepass "$VULKAN_SMOKE_PASS" -keypass "$VULKAN_SMOKE_PASS" -alias smoke -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=MobileMoE Vulkan smoke test only'
apk="deliver/MobileMoE-Vulkan-Compute-Smoke-ARM64.apk"
"$bt/apksigner" sign --ks "$tmp/test.p12" --ks-key-alias smoke --ks-pass env:VULKAN_SMOKE_PASS --key-pass env:VULKAN_SMOKE_PASS --min-sdk-version 29 --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --out "$apk" "$tmp/aligned.apk"
unset VULKAN_SMOKE_PASS pass
"$bt/apksigner" verify --min-sdk-version 29 --verbose --print-certs "$apk" | tee -a deliver/VERIFY.txt
grep -Fq 'Verified using v3 scheme (APK Signature Scheme v3): true' deliver/VERIFY.txt
"$bt/zipalign" -c -P 16 -v 4 "$apk" | tail -3 | tee -a deliver/VERIFY.txt
python3 verify.py apk "$apk" "$bt/aapt" "$lib" "$tmp/assets/smoke.spv" | tee -a deliver/VERIFY.txt
printf 'source_commit=%s\nreal_device_gpu_compute=NOT_RUN\nTEST_SIGNATURE_ONLY=true\n' "$GITHUB_SHA" >>deliver/VERIFY.txt
(cd deliver && sha256sum MobileMoE-Vulkan-Compute-Smoke-ARM64.apk VERIFY.txt >SHA256SUMS)
