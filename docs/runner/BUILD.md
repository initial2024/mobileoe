# MobileMoE ARM64 CPU runner

The rebuilt Android runner SHA-256 is recorded in [SHA256SUMS](SHA256SUMS). The build uses ExecuTorch revision `4776f71b6f0daa5dfc7d758d5836fc1cc0d40154`, which is upstream tag `v1.6.0`. The Android PIE requests `/system/bin/linker64`. The embedded symbols and diagnostics contain the torchao INT4 linear operator, the optimized MoE op and its NEON dot-product check, and PCRE2. All three ELF `PT_LOAD` segments use 16 KiB alignment. These observations are static. The UTF-8 patch was exercised with a host callback test using one-byte pieces of CJK and emoji. Android execution with official weights and any performance change still need repeat device validation.

## Rebuild from the upstream revision

Use Linux x86-64, Python 3.12, NDK r28c, CMake 3.31.10 and CPU PyTorch 2.15.0. Meta's reference build uses API 23 for the runner. The Android application keeps its existing minimum API 26.

```bash
python3.12 -m venv et-build
source et-build/bin/activate
pip install torch==2.15.0 --index-url https://download.pytorch.org/whl/cpu
pip install executorch==1.6.0 cmake==3.31.10
git clone --branch v1.6.0 --recursive https://github.com/pytorch/executorch.git
cd executorch
test "$(git rev-parse HEAD)" = 4776f71b6f0daa5dfc7d758d5836fc1cc0d40154
git apply /path/to/mobilemoe/docs/runner/preserve-utf8-token-bytes.patch
export ANDROID_NDK=/absolute/path/to/android-ndk-r28c
torch_cmake="$(python -c 'import torch; print(torch.utils.cmake_prefix_path)')"
torch_library="$(python -c 'import pathlib, torch; print(pathlib.Path(torch.__file__).parent / "lib/libtorch.so")')"
toolchain=(
  "-DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake"
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-23
  "-DCMAKE_INSTALL_PREFIX=$PWD/cmake-out-android"
  -DCMAKE_BUILD_TYPE=Release -DPYTHON_EXECUTABLE=python
)
kernels=(
  -DEXECUTORCH_BUILD_XNNPACK=ON -DEXECUTORCH_BUILD_KERNELS_OPTIMIZED=ON
  -DEXECUTORCH_BUILD_KERNELS_QUANTIZED=ON -DEXECUTORCH_BUILD_KERNELS_LLM=ON
)
cmake -S . -B cmake-out-android "${toolchain[@]}" "${kernels[@]}" \
  -DEXECUTORCH_BUILD_EXTENSION_DATA_LOADER=ON -DEXECUTORCH_BUILD_EXTENSION_FLAT_TENSOR=ON \
  -DEXECUTORCH_BUILD_EXTENSION_MODULE=ON -DEXECUTORCH_BUILD_EXTENSION_TENSOR=ON \
  -DEXECUTORCH_BUILD_EXTENSION_NAMED_DATA_MAP=ON -DEXECUTORCH_BUILD_EXTENSION_LLM=ON \
  -DEXECUTORCH_BUILD_EXTENSION_LLM_RUNNER=ON -DEXECUTORCH_ENABLE_LOGGING=1 \
  -DEXECUTORCH_BUILD_KERNELS_TORCHAO=ON -DEXECUTORCH_BUILD_KERNELS_LLM_QUANTIZED_MOE_OPTIMIZED=ON \
  "-DTorch_DIR=$torch_cmake/Torch" "-DCaffe2_DIR=$torch_cmake/Caffe2" "-DTORCH_LIBRARY=$torch_library"
cmake --build cmake-out-android --parallel --target install
cmake -S examples/models/llama -B cmake-out-android/examples/models/llama \
  "${toolchain[@]}" "${kernels[@]}" -DSUPPORT_REGEX_LOOKAHEAD=ON
cmake --build cmake-out-android/examples/models/llama --parallel
sha256sum cmake-out-android/examples/models/llama/llama_main
readelf -Wl cmake-out-android/examples/models/llama/llama_main
```

The CMake flags were checked against Meta's PTE model card and the upstream revision. The patch allows UTF-8 high bytes to reach the app parser when the tokenizer emits them one at a time. The original routine dropped such bytes as nonprintable. The resulting Android ARM64 PIE uses NDK r28c, API 23, and three 16 KiB-aligned load segments. It is built from the same kernel configuration. The previous candidate remains useful as a device baseline.

## Device order

First obtain the four PTE package files from the gated S repository using an authorized Hugging Face account. `model.pte` includes the weight data. There are no sidecar weight files in the official packages at the catalog revisions. An alternative imported PTE can supply separate `.ptd` files through `--data_paths`.

Turn on airplane mode before running inference. Use USB debugging if recording command-line metrics.

```bash
bash tools/device/mobilemoe-smoke.sh /path/to/mobilemoe-s-pte evidence/mobilemoe-s
```

Review the actual answer in `stdout.txt`, and record the observer statistics, device data, model SHA-256 and sampled peak RSS. An exit code or statistics line alone is insufficient. Next run the app to confirm execution under its UID and replay the checklist in [TESTING.md](../TESTING.md). Repeat with M, then L, on a device with sufficient RAM. Review `adb shell getconf PAGESIZE` and exercise a real 16 KiB Android configuration separately if the existing phone is running at 4 KiB.

Model cards for [S](https://huggingface.co/facebook/MobileMoE-S-PTE), [M](https://huggingface.co/facebook/MobileMoE-M-PTE) and [L](https://huggingface.co/facebook/MobileMoE-L-PTE). See [upstream ExecuTorch](https://github.com/pytorch/executorch/tree/4776f71b6f0daa5dfc7d758d5836fc1cc0d40154).
