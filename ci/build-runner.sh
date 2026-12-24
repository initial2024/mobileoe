#!/usr/bin/env bash
set -euo pipefail
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
echo 'ce4a07e9b6d9b443b611522a9212d95511b77f49783bc26a5729cd0f447e3b88  defer-mmap.patch' | sha256sum -c -
echo '923a13bf8d53af655ea6736bbb6960d29417d8cf3d60e737f7e734bbd7e603b0  expert-trace.patch' | sha256sum -c -
ndk="$ANDROID_HOME/ndk/27.3.13750724"
test -f "$ndk/build/cmake/android.toolchain.cmake"
grep -E '^Pkg\.Revision[[:space:]]*=[[:space:]]*27\.3\.13750724[[:space:]]*$' "$ndk/source.properties"
command -v cmake; command -v ninja; command -v g++; command -v readelf
root="$PWD"
mkdir -p "$root/deliver" "$root/review/original/src" "$root/review/patched/src"
git clone --depth 1 --branch b9590 https://github.com/ggml-org/llama.cpp.git "$root/upstream"
cd "$root/upstream"
test "$(git rev-parse HEAD)" = d2462f8f7ac6d80070a587ffebf6cd73730f4280
test "$(git hash-object src/llama-mmap.cpp)" = ed572da7fb5450e3cd4a7446b137b0e92d2895f5
cp src/llama-mmap.cpp "$root/review/original/src/"
git apply --check "$root/defer-mmap.patch"
git apply "$root/defer-mmap.patch"
test "$(git diff --name-only)" = src/llama-mmap.cpp
cp src/llama-mmap.cpp "$root/review/patched/src/"
cp "$root/verify.py" "$root/review/"
(cd "$root/review" && python3 verify.py) | tee "$root/deliver/VERIFY.txt"
test "$(git hash-object ggml/src/ggml-cpu/ggml-cpu.c)" = af7827aec39b798103d4819e991dbd832553641f
git apply --check "$root/expert-trace.patch"
git apply "$root/expert-trace.patch"
test "$(git diff --name-only)" = "$(printf 'ggml/src/ggml-cpu/ggml-cpu.c\nsrc/llama-mmap.cpp')"
echo 'PASS: pinned CPU source and isolated trace apply' | tee -a "$root/deliver/VERIFY.txt"
cmake -S . -B "$root/android-build" -G Ninja \
 -DCMAKE_BUILD_TYPE=Release \
 -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
 -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-34 \
 -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON \
 -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384" \
 -DBUILD_SHARED_LIBS=OFF -DGGML_BACKEND_DL=OFF -DGGML_NATIVE=OFF \
 -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod -DGGML_OPENMP=OFF \
 -DGGML_LLAMAFILE=OFF -DGGML_CPU_KLEIDIAI=OFF -DGGML_CCACHE=OFF \
 -DGGML_VULKAN=OFF -DGGML_OPENCL=OFF -DGGML_CUDA=OFF -DGGML_RPC=OFF \
 -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_APP=OFF \
 -DLLAMA_BUILD_TOOLS=ON -DLLAMA_BUILD_SERVER=ON -DLLAMA_BUILD_UI=OFF \
 -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_OPENSSL=OFF -DLLAMA_LLGUIDANCE=OFF \
 -DMTMD_VIDEO=OFF
cmake --build "$root/android-build" --target llama-cli --parallel 3
mkdir -p "$root/runner"
bin="$root/runner/llama-cli"
cp "$root/android-build/bin/llama-cli" "$bin"
chmod 755 "$bin"
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$bin"
readelf -hW "$bin" | tee -a "$root/deliver/VERIFY.txt"
readelf -lW "$bin" | tee -a "$root/deliver/VERIFY.txt"
readelf -dW "$bin" | tee -a "$root/deliver/VERIFY.txt"
python3 - "$bin" <<'PY' | tee -a "$root/deliver/VERIFY.txt"
import pathlib,sys,struct,subprocess,re
p=pathlib.Path(sys.argv[1]); b=p.read_bytes()
assert b[:6]==b'\x7fELF\x02\x01', "not ELF64 little endian"
assert struct.unpack_from('<HH',b,16)==(3,183), "not AArch64 PIE"
off=struct.unpack_from('<Q',b,32)[0]
entsize,count=struct.unpack_from('<HH',b,54)
loads=[]
for i in range(count):
 x=struct.unpack_from('<IIQQQQQQ',b,off+i*entsize)
 if x[0]==1:
  loads.append(x)
  assert x[7]>=16384 and x[2]%16384==x[3]%16384, x
assert loads
ph=subprocess.check_output(['readelf','-lW',str(p)],text=True)
assert 'Requesting program interpreter: /system/bin/linker64' in ph, ph
d=subprocess.check_output(['readelf','-dW',str(p)],text=True)
deps=re.findall(r'NEEDED.*\[(.*?)\]',d)
assert deps and set(deps)<= {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so'}, deps
assert not re.search(r'\((?:RPATH|RUNPATH)\)',d), d
v=subprocess.check_output(['readelf','--version-info',str(p)],text=True)
assert 'GLIBC_' not in v and 'GLIBCXX_' not in v, "GNU userspace ABI"
assert b'MOBILEMOE_DEFER_MMAP' in b and b'mobilemoe: deferred mmap' in b
print('PASS: AArch64 Android PIE, 16-KiB load alignment, Bionic linker, static C++/internal libraries, deps=',deps)
assert b'MOBILEMOE_EXPERT_TRACE' in b and b'MMOE_TRACE_TRUNCATED' in b and b'MMOE_TRACE ' in b
print('PASS: expert trace opt-in and bounded marker present.')
print('PASS: opt-in marker present. Device execution NOT tested.')
PY
cp LICENSE "$root/runner/LICENSE-upstream"
cp "$root/defer-mmap.patch" "$root/expert-trace.patch" "$root/runner/"
# Include all license files in vendored code; models not included.
find vendor ggml -type f \( -iname 'LICENSE*' -o -iname 'NOTICE*' -o -iname 'COPYING*' \) -print0 | xargs -0 -r cp --parents -t "$root/runner/"
printf 'upstream=%s\nbuild_repository_commit=%s\nndk=27.3.13750724\nandroid_api=34\nabi=arm64-v8a\ncpu_features=armv8.2-a+dotprod\n' "$(git rev-parse HEAD)" "$GITHUB_SHA" > "$root/runner/SOURCE.txt"
cat "$root/README-runner.md" > "$root/runner/README.md"
cp "$root/deliver/VERIFY.txt" "$root/runner/VERIFY.txt"
(cd "$root/runner" && find . -type f ! -name SHA256SUMS -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS)
tar -czf "$root/deliver/mobilemoe-expert-trace-b9590-android-arm64.tar.gz" -C "$root" runner
(cd "$root/deliver" && sha256sum mobilemoe-expert-trace-b9590-android-arm64.tar.gz VERIFY.txt > SHA256SUMS)
