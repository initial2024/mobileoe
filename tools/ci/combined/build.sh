#!/usr/bin/env bash
set -euo pipefail
# Supply an existing clean checkout at exact pinned b9590. Does not clone/download or publish.
upstream="$(realpath "${1:?path to clean pinned upstream checkout}")"
out="$(realpath -m "${2:?new output directory}")"
combined="$(cd "$(dirname "$0")" && pwd)"
hot="$(realpath "$combined/../hotfirst")"
here="$(realpath "$combined/../session")"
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
cmp "$here/mobilemoe-prefetch.c" ggml/src/ggml-cpu/mobilemoe-prefetch.c
cmp "$here/mobilemoe-prefetch.h" ggml/src/ggml-cpu/mobilemoe-prefetch.h
test "$(sha256sum ggml/src/ggml-cpu/ggml-cpu.c | cut -d' ' -f1)" = 77428c22c97283e35230f54c2ad12a6c16a9ac47c0e44653bd24393352da6c40
test "$(sha256sum tools/cli/cli.cpp | cut -d' ' -f1)" = d4a43947e58cbb95cec1e4ee9d220f6cee65e4c5464afcf3e5cb6b3b95e8442e
git apply --check "$hot/hotfirst-after-v25.patch" "$hot/hotfirst-receipt.patch"
git apply "$hot/hotfirst-after-v25.patch" "$hot/hotfirst-receipt.patch"
cmp "$hot/mobilemoe-prefetch.c" ggml/src/ggml-cpu/mobilemoe-prefetch.c
cmp "$hot/mobilemoe-prefetch.h" ggml/src/ggml-cpu/mobilemoe-prefetch.h
git apply --check "$combined/combined-after-hotfirst.patch"
git apply "$combined/combined-after-hotfirst.patch"
for n in mobilemoe-prefetch.c mobilemoe-prefetch.h mobilemoe-experiment.h; do cmp "$combined/$n" "ggml/src/ggml-cpu/$n"; done
for n in test_modes test_hotfirst test_down; do
 cc -std=c11 -O2 -Wall -Wextra -Werror -pthread "$combined/$n.c" -o "$out/$n-combined"; "$out/$n-combined"
done

cc -std=c11 -O2 -Wall -Wextra -Werror -pthread "$hot/test_hotfirst.c" -o "$out/host-hotfirst"
"$out/host-hotfirst"
cc -std=c11 -O2 -Wall -Wextra -Werror -pthread "$hot/test_schedule.c" -o "$out/host-schedule"
"$out/host-schedule"

test "$(git diff --name-only | LC_ALL=C sort | paste -sd,)" = ggml/src/ggml-cpu/CMakeLists.txt,ggml/src/ggml-cpu/arch/arm/quants.c,ggml/src/ggml-cpu/ggml-cpu.c,src/llama-graph.cpp,src/llama-mmap.cpp,tools/cli/cli.cpp
# Separate model-free native selftest, compiled with identical pinned backend and flags.
for mode in hot down mr4; do
 cp "$combined/$mode-selftest.cpp" "tools/cli/mobilemoe-$mode-selftest.cpp"
 printf 'add_executable(mobilemoe-%s-selftest mobilemoe-%s-selftest.cpp)\ntarget_link_libraries(mobilemoe-%s-selftest PRIVATE ggml)\ntarget_compile_features(mobilemoe-%s-selftest PRIVATE cxx_std_17)\n' "$mode" "$mode" "$mode" "$mode" >> tools/cli/CMakeLists.txt
done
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
cmake --build "$out/build" --target llama-cli mobilemoe-hot-selftest mobilemoe-down-selftest mobilemoe-mr4-selftest --parallel 2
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
    grep -Fq ggml_vec_dot_iq2_xxs_q8_K_mr4 "$out/quant-symbols.txt"
    grep -Fq mobilemoe_iq2_mr4_count "$out/quant-symbols.txt"
    awk '/<ggml_vec_dot_iq2_xxs_q8_K_mr4>:/ {p=1;next} p && /^[[:space:]]*[[:xdigit:]]+ <[^>]+>:/ {exit} p {print}' "$out/quant-disassembly.txt" > "$out/mr4-quant-disassembly.txt"
    grep -Eq '[[:space:]]sdot[[:space:]]' "$out/mr4-quant-disassembly.txt"
    found=1; break
  fi
done
test "$found" = 1
echo 'PASS actual ARM64 MR4 symbol disassembly contains SDOT and group counter symbol'
bin="$out/libllama_machine.so"
cp "$out/build/bin/llama-cli" "$bin"
"$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$bin"
chmod 755 "$bin"
for mode in hot down mr4; do
 test -x "$out/build/bin/mobilemoe-$mode-selftest"
 cp "$out/build/bin/mobilemoe-$mode-selftest" "$out/mobilemoe-$mode-selftest"
 "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$out/mobilemoe-$mode-selftest"
done
python3 "$combined/verify-elf.py" "$bin" "$out/mobilemoe-hot-selftest" "$out/mobilemoe-down-selftest" "$out/mobilemoe-mr4-selftest"
sha256sum "$bin" | awk '{print $1}' > "$out/MACHINE_SHA256"
find vendor ggml -type f \( -iname 'LICENSE*' -o -iname 'NOTICE*' -o -iname 'COPYING*' \) -print0 | xargs -0 -r cp --parents -t "$out"
cp LICENSE "$out/LICENSE-upstream"
printf '%s\n' 'Build complete; isolated device diagnostic only, no APK or model.'
