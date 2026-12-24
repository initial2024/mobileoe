#!/usr/bin/env bash
set -Eeuo pipefail
umask 077
trap 'rc=$?; echo "BUILD_FAILED line=$LINENO rc=$rc" >&2; exit "$rc"' ERR
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
test "$GITHUB_REPOSITORY" = initial2024/mobileoe
test "$GITHUB_REF_NAME" = experiment/mobilemoe-v2-vulkan-realshape-20261224
test "$GITHUB_RUN_ATTEMPT" = 1
sha256sum -c SOURCE-SHA256SUMS
root="$PWD"
sdk="${ANDROID_HOME:?}"
ndk="$sdk/ndk/27.3.13750724"
bt="$sdk/build-tools/35.0.0"
jar="$sdk/platforms/android-35/android.jar"
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android29-clang++"
syslib="$ndk/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/29/libvulkan.so"
# Prefer r27.3 (already proven native Vulkan shader tool); use r29 only if
# the required host quant shader probe fails and official r29 is installed.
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
test -r "$jar";test -r "$syslib"
test -r "$ndk/build/cmake/android.toolchain.cmake"
export JAVA_HOME="${JAVA_HOME_17_X64:?}"
export PATH="$JAVA_HOME/bin:$PATH"
java -version; javac -version; "$cc" --version
cmake --version; ninja --version; g++ --version
df -h "$root"
# One run; explicit public source pin verification. No model, no SDK download.
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
git clone --depth 1 --branch b9590 https://github.com/ggml-org/llama.cpp.git "$tmp/llama"
test "$(git -C "$tmp/llama" rev-parse HEAD)" = d2462f8f7ac6d80070a587ffebf6cd73730f4280
test "$(git hash-object "$tmp/llama/LICENSE")" = e7dca554bcb802f98408383a864404e3aa4eacca
cmp "$tmp/llama/LICENSE" LICENSE-upstream
test "$(git hash-object "$tmp/llama/ggml/src/ggml-vulkan/ggml-vulkan.cpp")" = 22405f234dec1da517f862b969a05e8d58af559f
test "$(git hash-object "$tmp/llama/ggml/src/ggml-vulkan/CMakeLists.txt")" = 2d9e85794ad4412a00fc8ecb8b8471962e297467
test "$(git hash-object "$tmp/llama/ggml/src/ggml-backend-reg.cpp")" = 8165ae2c8bbea5105b113348fab4e814820f5ac8
git clone --depth 1 --branch vulkan-sdk-1.4.350.0 https://github.com/KhronosGroup/Vulkan-Headers.git "$tmp/vulkan-headers"
test "$(git -C "$tmp/vulkan-headers" rev-parse HEAD)" = 8864cdc896bbc2a9b6eb36b3218fc9ef57908d77
git clone --depth 1 --branch vulkan-sdk-1.4.350.0 https://github.com/KhronosGroup/SPIRV-Headers.git "$tmp/spirv-headers"
test "$(git -C "$tmp/spirv-headers" rev-parse HEAD)" = ad9184e76a66b1001c29db9b0a3e87f646c64de0
cmake -S "$tmp/spirv-headers" -B "$tmp/spirv-config" -DCMAKE_INSTALL_PREFIX="$tmp/spirv-install" -DCMAKE_INSTALL_DATADIR=share -DCMAKE_INSTALL_INCLUDEDIR=include -DSPIRV_HEADERS_ENABLE_TESTS=OFF -DSPIRV_HEADERS_ENABLE_INSTALL=ON
cmake --install "$tmp/spirv-config"
test -r "$tmp/spirv-install/share/cmake/SPIRV-Headers/SPIRV-HeadersConfig.cmake"
test -r "$tmp/vulkan-headers/include/vulkan/vulkan.hpp"
test -r "$tmp/spirv-install/include/spirv/unified1/spirv.hpp"
# Required quant shader language features probe; not a runtime GPU capability test.
cat > "$tmp/quant-probe.comp" <<'GLSL'
#version 450
#extension GL_EXT_shader_explicit_arithmetic_types_int8 : require
#extension GL_EXT_shader_explicit_arithmetic_types_int16 : require
#extension GL_EXT_shader_explicit_arithmetic_types_float16 : require
#extension GL_EXT_shader_8bit_storage : require
layout(local_size_x=1) in;
layout(set=0,binding=0,std430) buffer Data { uint8_t x[]; };
void main() { x[0]=uint8_t(uint16_t(x[0])+uint16_t(float16_t(1.0))); }
GLSL
if ! "$glslc" --target-env=vulkan1.3 -fshader-stage=compute "$tmp/quant-probe.comp" -o "$tmp/quant-probe.spv"; then
 echo 'NDK27 GLSLC REQUIRED PROBE FAILED; checking preinstalled r29'
 shader_ndk="$sdk/ndk/29.0.14206865"
 glslc="$shader_ndk/shader-tools/linux-x86_64/glslc"
 test -x "$glslc"
 python3 - "$shader_ndk/source.properties" <<'PYSDK'
import pathlib,sys
vals=[line.split('=',1)[1].strip() for line in pathlib.Path(sys.argv[1]).read_text().splitlines() if '=' in line and line.split('=',1)[0].strip()=='Pkg.Revision']
assert vals==['29.0.14206865'],vals
PYSDK
 "$glslc" --target-env=vulkan1.3 -fshader-stage=compute "$tmp/quant-probe.comp" -o "$tmp/quant-probe.spv"
fi
echo "SELECTED_GLSLC=$glslc";"$glslc" --version
python3 - "$tmp/quant-probe.spv" <<'PYSPV'
import pathlib,struct,sys
p=pathlib.Path(sys.argv[1]).read_bytes()
assert 20<=len(p)<262144 and len(p)%4==0 and struct.unpack_from('<I',p)[0]==0x07230203
print('QUANT_LANGUAGE_PROBE_COMPILED',len(p))
PYSPV
# Advanced shader extensions are checked by exact upstream CMake; never force enable.
# compile the only Java UI before costly native build, against exact Android SDK
mkdir -p "$tmp/classes" "$tmp/dex" "$tmp/assets" "$tmp/lib/arm64-v8a" deliver
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$jar" -d "$tmp/classes" java/app/mobilemoe/vulkanops/OpActivity.java
mapfile -d '' classes < <(find "$tmp/classes" -type f -name '*.class' -print0)
test "${#classes[@]}" -ge 1
"$bt/d8" --min-api 29 --lib "$jar" --output "$tmp/dex" "${classes[@]}"
"$bt/aapt2" compile --dir res -o "$tmp/resources.zip"
cp LICENSE.md LICENSE-upstream NOTICE.md "$tmp/assets/"
test "$(git hash-object "$tmp/vulkan-headers/LICENSE.md")" = d6a0648b652ade1defb1eb481643d2f8d14828b5
test "$(git hash-object "$tmp/vulkan-headers/LICENSES/Apache-2.0.txt")" = d645695673349e3947e8e5ae42332d0ac3164cd7
test "$(git hash-object "$tmp/vulkan-headers/LICENSES/MIT.txt")" = 8495fe9e901b430947d54980af7c77c0bb8a6221
test "$(git hash-object "$tmp/spirv-headers/LICENSE")" = a63e9c620ee123267192113ab0be3814782ba909
cp "$tmp/vulkan-headers/LICENSE.md" "$tmp/assets/Vulkan-Headers-LICENSE.md"
cp "$tmp/vulkan-headers/LICENSES/Apache-2.0.txt" "$tmp/assets/Vulkan-Headers-Apache-2.0.txt"
cp "$tmp/vulkan-headers/LICENSES/MIT.txt" "$tmp/assets/Vulkan-Headers-MIT.txt"
cp "$tmp/spirv-headers/LICENSE" "$tmp/assets/SPIRV-Headers-LICENSE"
for n in NOTICE NOTICE.toolchain; do if [ -r "$ndk/$n" ]; then cp "$ndk/$n" "$tmp/assets/NDK-$n"; fi; done
"$bt/aapt2" link -I "$jar" --manifest AndroidManifest.xml --min-sdk-version 29 --target-sdk-version 35 --version-code 1 --version-name 1.0 -A "$tmp/assets" "$tmp/resources.zip" -o "$tmp/base.apk"
cmake -S "$root" -B "$tmp/native" -G Ninja \
  -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static \
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
  -DLLAMA_B9590="$tmp/llama" -DSPIRV_INCLUDE="$tmp/spirv-install/include" \
  "-DSPIRV-Headers_DIR=$tmp/spirv-install/share/cmake/SPIRV-Headers" \
  -DVulkan_INCLUDE_DIR="$tmp/vulkan-headers/include" -DVulkan_LIBRARY="$syslib" \
  -DVulkan_GLSLC_EXECUTABLE="$glslc"
# Limit parallel build load on standard ubuntu runner.
cmake --build "$tmp/native" --target ggml_smoke --parallel 2
lib="$tmp/lib/arm64-v8a/libggml_smoke.so"
cp "$tmp/native/libggml_smoke.so" "$lib"
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$lib"
readelf -hW "$lib" | tee deliver/VERIFY.txt
readelf -lW "$lib" | tee -a deliver/VERIFY.txt
readelf -dW "$lib" | tee -a deliver/VERIFY.txt
python3 verify.py elf "$lib" | tee -a deliver/VERIFY.txt
python3 - "$tmp" <<'PY'
import sys,zipfile,pathlib
p=pathlib.Path(sys.argv[1])
with zipfile.ZipFile(p/'base.apk') as src,zipfile.ZipFile(p/'unsigned.apk','w') as dst:
 for info in src.infolist(): dst.writestr(info,src.read(info))
 dst.write(p/'dex/classes.dex','classes.dex',compress_type=zipfile.ZIP_STORED)
 dst.write(p/'lib/arm64-v8a/libggml_smoke.so','lib/arm64-v8a/libggml_smoke.so',compress_type=zipfile.ZIP_STORED)
PY
"$bt/zipalign" -P 16 -f 4 "$tmp/unsigned.apk" "$tmp/aligned.apk"
pass=$(openssl rand -hex 24);echo "::add-mask::$pass"
export VULKAN_OPS_PASS="$pass"
keytool -genkeypair -noprompt -storetype PKCS12 -keystore "$tmp/test.p12" -storepass "$VULKAN_OPS_PASS" -keypass "$VULKAN_OPS_PASS" -alias smoke -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=MobileMoE GGML Vulkan real-shape test only'
apk=deliver/MobileMoE-GGML-Vulkan-RealShape-ARM64.apk
"$bt/apksigner" sign --ks "$tmp/test.p12" --ks-key-alias smoke --ks-pass env:VULKAN_OPS_PASS --key-pass env:VULKAN_OPS_PASS --min-sdk-version 29 --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true --out "$apk" "$tmp/aligned.apk"
unset VULKAN_OPS_PASS pass
"$bt/apksigner" verify --min-sdk-version 29 --verbose --print-certs "$apk" | tee -a deliver/VERIFY.txt
grep -Fq 'Verified using v3 scheme (APK Signature Scheme v3): true' deliver/VERIFY.txt
"$bt/zipalign" -c -P 16 -v 4 "$apk" | tail -3 | tee -a deliver/VERIFY.txt
python3 verify.py apk "$apk" "$bt/aapt" "$lib" | tee -a deliver/VERIFY.txt
test "$(stat -c %s "$apk")" -le 104857600
printf 'source_commit=%s\nreal_device_ggml_vulkan_compute=NOT_RUN\nTEST_SIGNATURE_ONLY=true\n' "$GITHUB_SHA" >>deliver/VERIFY.txt
(cd deliver && sha256sum MobileMoE-GGML-Vulkan-RealShape-ARM64.apk VERIFY.txt > SHA256SUMS)
