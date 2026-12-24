#!/usr/bin/env bash
set -euo pipefail
# Supply an existing clean checkout at exact pinned b9590. Does not clone/download or publish.
upstream="$(realpath "${1:?path to clean pinned upstream checkout}")"
out="$(realpath -m "${2:?new output directory}")"
here="$(cd "$(dirname "$0")" && pwd)"
ndk="${ANDROID_HOME:?set ANDROID_HOME}/ndk/27.3.13750724"
test -f "$ndk/build/cmake/android.toolchain.cmake"
grep -Eq '^Pkg\.Revision[[:space:]]*=[[:space:]]*27\.3\.13750724[[:space:]]*$' "$ndk/source.properties"
test ! -e "$out"
test "$(git -C "$upstream" rev-parse HEAD)" = d2462f8f7ac6d80070a587ffebf6cd73730f4280
test -z "$(git -C "$upstream" status --porcelain)"
mkdir -p "$out"
git -C "$upstream" worktree add --detach "$out/source" d2462f8f7ac6d80070a587ffebf6cd73730f4280
cd "$out/source"
git apply --check "$here/defer-mmap.patch" "$here/machine-cli.patch"
git apply "$here/defer-mmap.patch" "$here/machine-cli.patch"
test "$(git diff --name-only | LC_ALL=C sort | paste -sd,)" = src/llama-mmap.cpp,tools/cli/cli.cpp
cmake -S . -B "$out/build" -G Ninja \
 -DCMAKE_BUILD_TYPE=Release -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
 -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-34 -DANDROID_STL=c++_static \
 -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384" \
 -DBUILD_SHARED_LIBS=OFF -DGGML_BACKEND_DL=OFF -DGGML_NATIVE=OFF \
 -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF \
 -DGGML_CPU_KLEIDIAI=OFF -DGGML_CCACHE=OFF -DGGML_VULKAN=OFF -DGGML_OPENCL=OFF \
 -DGGML_CUDA=OFF -DGGML_RPC=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
 -DLLAMA_BUILD_APP=OFF -DLLAMA_BUILD_TOOLS=ON -DLLAMA_BUILD_SERVER=ON -DLLAMA_BUILD_UI=OFF \
 -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_OPENSSL=OFF -DLLAMA_LLGUIDANCE=OFF -DMTMD_VIDEO=OFF
cmake --build "$out/build" --target llama-cli --parallel 2
bin="$out/libllama_machine.so"
cp "$out/build/bin/llama-cli" "$bin"
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$bin"
chmod 755 "$bin"
python3 - "$bin" <<'PY2'
import pathlib,sys,struct,subprocess,re
p=pathlib.Path(sys.argv[1]); b=p.read_bytes()
assert b[:6]==b'\x7fELF\x02\x01' and struct.unpack_from('<HH',b,16)==(3,183)
off=struct.unpack_from('<Q',b,32)[0]; entsize,count=struct.unpack_from('<HH',b,54)
loads=[struct.unpack_from('<IIQQQQQQ',b,off+i*entsize) for i in range(count)]
loads=[x for x in loads if x[0]==1];assert loads
assert all(x[7]>=16384 and x[2]%16384==x[3]%16384 for x in loads)
ph=subprocess.check_output(['readelf','-lW',str(p)],text=True)
assert 'Requesting program interpreter: /system/bin/linker64' in ph
d=subprocess.check_output(['readelf','-dW',str(p)],text=True)
deps=re.findall(r'NEEDED.*\[(.*?)\]',d)
assert deps and set(deps)<= {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so'}
assert not re.search(r'\((?:RPATH|RUNPATH)\)',d)
assert all(marker in b for marker in [b'MOBILEMOE_DEFER_MMAP',b'MOBILEMOE_MACHINE',b'MMOE_JSON',b'dropped_pairs'])
print('PASS static ARM64 Android ELF checks; device inference untested')
PY2
sha256sum "$bin" | awk '{print $1}' > "$out/MACHINE_SHA256"
find vendor ggml -type f \( -iname 'LICENSE*' -o -iname 'NOTICE*' -o -iname 'COPYING*' \) -print0 | xargs -0 -r cp --parents -t "$out"
cp LICENSE "$out/LICENSE-upstream"
printf '%s\n' 'Build complete; place exact bin+receipt in isolated app source before signed APK validation.'
