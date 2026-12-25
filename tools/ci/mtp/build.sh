#!/usr/bin/env bash
set -euo pipefail
# Supply an existing clean checkout at exact pinned b9590. Does not clone/download or publish.
upstream="$(realpath "${1:?path to clean pinned upstream checkout}")"
out="$(realpath -m "${2:?new output directory}")"
mtp="$(cd "$(dirname "$0")" && pwd)"
here="$(realpath "$mtp/../session")"
ndk="${ANDROID_HOME:?set ANDROID_HOME}/ndk/27.3.13750724"
test -f "$ndk/build/cmake/android.toolchain.cmake"
grep -Eq '^Pkg\.Revision[[:space:]]*=[[:space:]]*27\.3\.13750724[[:space:]]*$' "$ndk/source.properties"
test ! -e "$out"
test "$(git -C "$upstream" rev-parse HEAD)" = d2462f8f7ac6d80070a587ffebf6cd73730f4280
test -z "$(git -C "$upstream" status --porcelain)"
mkdir -p "$out"
git -C "$upstream" worktree add --detach "$out/source" d2462f8f7ac6d80070a587ffebf6cd73730f4280
cd "$out/source"
test "$(git hash-object ggml/src/ggml-cpu/arch/arm/quants.c)" = fe621332970829fc446107cdc3ef3b06eff81ee7
git apply --check "$here/defer-mmap.patch" "$here/machine-cli.patch" "$here/iq2-fused.patch" "$here/profile-snapshot.patch" "$here/flat-expert-queue.patch"
git apply "$here/defer-mmap.patch" "$here/machine-cli.patch" "$here/iq2-fused.patch" "$here/profile-snapshot.patch" "$here/flat-expert-queue.patch"
git apply --check "$here/prefetch-after-v24.patch"
git apply "$here/prefetch-after-v24.patch"
git apply --check "$here/profile-split-after-prefetch.patch"
git apply "$here/profile-split-after-prefetch.patch"
git apply --check "$mtp/mtp-ready.patch"
git apply "$mtp/mtp-ready.patch"
# Compile the identical native gate header that the actual server consumes.
c++ -std=c++17 -O2 -Wall -Wextra -Werror -I "$out/source/tools/server" "$mtp/mtp_gate_test.cpp" -o "$out/mtp-gate-test"
"$out/mtp-gate-test"
cmp "$here/mobilemoe-prefetch.c" ggml/src/ggml-cpu/mobilemoe-prefetch.c
cmp "$here/mobilemoe-prefetch.h" ggml/src/ggml-cpu/mobilemoe-prefetch.h
test "$(git diff --name-only | LC_ALL=C sort | paste -sd,)" = ggml/src/ggml-cpu/CMakeLists.txt,ggml/src/ggml-cpu/arch/arm/quants.c,ggml/src/ggml-cpu/ggml-cpu.c,src/llama-mmap.cpp,tools/cli/cli.cpp,tools/server/server-context.cpp,tools/server/server-context.h
# Separate model-free native selftest, compiled with identical pinned backend and flags.
cp "$here/flat-selftest.cpp" tools/cli/mobilemoe-flat-selftest.cpp
cat >> tools/cli/CMakeLists.txt <<'CMAKE'
add_executable(mobilemoe-flat-selftest mobilemoe-flat-selftest.cpp)
target_link_libraries(mobilemoe-flat-selftest PRIVATE ggml)
target_compile_features(mobilemoe-flat-selftest PRIVATE cxx_std_17)
CMAKE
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
cmake --build "$out/build" --target llama-cli mobilemoe-flat-selftest --parallel 2
# Verify actual ARM64 compiled object contains SDOT and active receipt function.
objdump="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objdump"
nm="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-nm"
test -x "$objdump" && test -x "$nm"
mapfile -t objects < <(find "$out/build" -path '*/arch/arm/quants.c.o' -type f)
test "${#objects[@]}" -ge 1
found=0
for obj in "${objects[@]}"; do
  "$nm" "$obj" > "$out/quant-symbols.txt"
  if grep -Fq mobilemoe_iq2_fused_active "$out/quant-symbols.txt"; then
    "$objdump" --mattr=+dotprod -d "$obj" > "$out/quant-disassembly.txt"
    grep -Eq '[[:space:]]sdot[[:space:]]' "$out/quant-disassembly.txt"
    found=1; break
  fi
done
test "$found" = 1
echo 'PASS actual ARM64 compiled quant object contains SDOT and fused-active symbol'
bin="$out/libllama_machine.so"
cp "$out/build/bin/llama-cli" "$bin"
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$bin"
chmod 755 "$bin"
test -x "$out/build/bin/mobilemoe-flat-selftest"
cp "$out/build/bin/mobilemoe-flat-selftest" "$out/mobilemoe-flat-selftest"
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$out/mobilemoe-flat-selftest"
# Verify separate device executable: ELF64 ARM64 Android, 16KiB LOAD, no host linker/rpath.
python3 - "$out/mobilemoe-flat-selftest" <<'PY3'
import pathlib,sys,struct,subprocess,re
p=pathlib.Path(sys.argv[1]); b=p.read_bytes()
assert b[:6]==b'\x7fELF\x02\x01' and struct.unpack_from('<HH',b,16)==(3,183)
off=struct.unpack_from('<Q',b,32)[0];size,count=struct.unpack_from('<HH',b,54)
loads=[struct.unpack_from('<IIQQQQQQ',b,off+i*size) for i in range(count)]
loads=[x for x in loads if x[0]==1]
assert loads and all(x[7]>=16384 and x[2]%16384==x[3]%16384 for x in loads)
assert 'Requesting program interpreter: /system/bin/linker64' in subprocess.check_output(['readelf','-lW',str(p)],text=True)
d=subprocess.check_output(['readelf','-dW',str(p)],text=True)
deps=re.findall(r'NEEDED.*\[(.*?)\]',d)
assert deps and set(deps)<= {'libc.so','libm.so','libdl.so','liblog.so','libandroid.so'}
assert not re.search(r'\((?:RPATH|RUNPATH)\)',d)
assert b'PASS_ALL_3' in b and b'MOBILEMOE_FLAT_EXPERTS' in b
print('PASS ARM64 synthetic-test executable ELF; DEVICE EXECUTION NOT RUN')
PY3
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
assert all(marker in b for marker in [b'MOBILEMOE_DEFER_MMAP',b'MOBILEMOE_MACHINE',b'MMOE_JSON',b'dropped_pairs',b'MOBILEMOE_IQ2_FUSED',b'iq2_fused',b'profile_active',b'wall_us',b'flat_configured',b'flat_ops',b'MOBILEMOE_FLAT_EXPERTS',b'MOBILEMOE_EXPERT_PREFETCH',b'prefetch_configured',b'wide_mm_us',b'mtp_active',b'mtp_not_ready',b'mtp_reason',b'mtp_mode_count',b'mtp_draft_context',b'draft_accepted'])
print('PASS static ARM64 Android ELF checks; device inference untested')
PY2
sha256sum "$bin" | awk '{print $1}' > "$out/MACHINE_SHA256"
find vendor ggml -type f \( -iname 'LICENSE*' -o -iname 'NOTICE*' -o -iname 'COPYING*' \) -print0 | xargs -0 -r cp --parents -t "$out"
cp LICENSE "$out/LICENSE-upstream"
printf '%s\n' 'Build complete; place exact bin+receipt in isolated app source before signed APK validation.'
