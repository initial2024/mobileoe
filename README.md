# MobileMoE GGML Vulkan operator gate (private source candidate; NOT APK)

The already built separate F32 smoke has no model. Only after real Mali F32 PASS
is this second, direct quantized operator test useful. This candidate is adapted
from exact b9590 model-free test, with static native GGML backend in a standard
Android APK process; no Termux loader manipulation and no model weight file.

Test F32 then IQ2_XXS K2816 M32, eight routed experts, N1 and N4. Inputs are
synthetic, and weight quantization bytes exactly the same on CPU6 and Vulkan.
Direct graph (no scheduler fallback), fail unsupported device/op, reject
software CPU pretending GPU, all finite; NMSE<=5e-4 as upstream pinned test.
Log alloc+upload ms, first dispatch, eight synchronized warm p50/max, download,
actual backend buffer bytes, device identity and raw memory capabilities. These
numbers are NOT model TPS and backend raw free/total are NOT additional RAM.
The host guard checks 1.5GiB system reserve, thermal NORMAL/LIGHT, own RSS <=1GiB,
every 200ms, max 60s; only the dedicated diagnostic process is stopped on breach
and stores a local STOP result. Driver allocation may be outside RSS, so system
MemAvailable also monitored. Native tensors individually bounded; initialization
can still allocate driver resources. No unverified model loading.

Actual source preflight: gcc C++17 -Werror compile against exact pinned upstream
API headers; actual javac21 module -source/-target8 -bootclasspath Android35
and D8 succeeded. JNI/NDK link, full GGML build, shader generation and GPU
execution NOT done. Existing APK does not contain this candidate.

## Build dependency proof and next action (requires separate approval)
- Exact ggml-org/llama.cpp b9590 d2462f8f7ac6d80070a587ffebf6cd73730f4280.
  ggml-vulkan.cpp blob 22405f234dec1da517f862b969a05e8d58af559f;
  CMakeLists blob 2d9e85794ad4412a00fc8ecb8b8471962e297467.
  Official source requires Vulkan glslc and SPIRV-Headers CONFIG and separately
  generates shaders using a host C++ compiler.
- SDK35/NDK27.3.13750724, JDK17, Android arm64-v8a API29,
  `Vulkan_GLSLC_EXECUTABLE` explicit NDK shader-tools/linux-x86_64/glslc
  (used by successful first diagnostic). Potential missing newer shader extensions
  must be checked by upstream feature tests, not forced enabled or ignored.
- Prefer exact official Khronos Vulkan-Headers/SPIRV-Headers SDK 1.4.350.0
  candidates: Vulkan-Headers commit 8864cdc896bbc2a9b6eb36b3218fc9ef57908d77,
  SPIRV-Headers commit ad9184e76a66b1001c29db9b0a3e87f646c64de0.
  Confirm actual compatibility/toolchain and source pin before approved build.
  Install header-only SPIRV-Headers CMake config in isolated build prefix;
  pass `SPIRV-Headers_DIR`, `SPIRV_INCLUDE`, `Vulkan_INCLUDE_DIR`,
  `Vulkan_LIBRARY` NDK sysroot aarch64-linux-android/29/libvulkan.so,
  `LLAMA_B9590`, Android NDK toolchain, `ANDROID_STL=c++_static`.
  CMakeLists sets static GGML backends and position-independent code. It does
  not build llama server, weights, CLI or Android stable app.
- Check actual ARM64 ELF dependencies, 16KiB alignment, no unexpected network
  permissions, separate package app.mobilemoe.vulkanops, test signature only.
  CI not triggered. No production changes or model downloads.

## Real engine delta once these gates pass
1. Record exact layer/tensor types/dimensions from user's local model header,
   compare with calibrated ops (small K2816/M32 is deliberately not a full layer).
   Add model-free shape tests for selected gate/up/down dimensions and N1/4/16.
   Keep raw CPU/GPU latency and upload/download separate; test repeated runs for
   thermal stability before claiming gains. Unsupported shapes remain CPU.
2. Existing CPU b9590 deferred-mmap runner is reference. Upstream b9590
   Vulkan device supports IQ2_XXS and MUL_MAT_ID, but source L16645–16654
   explicitly rejects insufficient shared memory; no forcing backend.
   L16556–16560 declares buffer_from_host_ptr=false. While L17214–17257 has
   optional external-memory-host import with alignment checks, it is not an
   advertised supported route. Do NOT flip the flag or import a whole GGUF.
3. Mali's integrated memory shares system DRAM. Use existing CPU mmap/file pages
   as source of truth, no duplicate whole model weight. First evaluate a small
   contiguous resident GPU layer segment, not every expert. If required,
   GPU buffer is bounded and actual bytes/source offset tracked. Do not modify
   router, quantized bytes or selected expert IDs. Retain all experts on disk.
   Prefer whole contiguous operations to avoid ping-pong tensor copies,
   benchmark actual alloc/copy/barrier/compute/readback cost incl CPU wait.
   If GPU upload plus compute plus readback is worse than CPU, fallback.
4. Later expert paging can reuse immutable file ranges and lease/pin until
   completion. Page reuse is not direct GPU zero-copy: use explicit transfer
   only while supported and budgeted; never evict in-flight buffers, don't
   reinterpret host pointers. CPU+GPU shared-memory peak and available system
   memory gate unchanged: hard 6GiB RSS plus reserve1.5GiB, thermal guard.
   GPU allocation not necessarily represented fully by RSS; require budget/actual
   MemAvailable evidence. Treat OOM, unsupported op, bad numeric result or
   driver hang as disable GPU for session, preserve CPU.
5. A/B actual fixed model/prompt, same sampler/threads/context, no routing change,
   compare real logits/output quality, 128 token run, 2048 context, 30-min
   thermal/energy, p50 and p95 timings, peak rss/pss/available and storage
   reads. Only accept measured end-to-end speedup, not kernel timings or hit
   rate. Prior CPU reference 7.1 token/s short App; 20+ remains unproven.
   Current measured trace ~512.96MB logical expert bytes/decode token plus dense
   traffic, sequential UFS ~1.723GB/s ideal ~86MB/token at20 t/s, requiring
   >83% byte hits before compute. Existing measured trace cold 1GiB LRU75.4%,
   2GiB warm92.4% theoretical logical hit, not actual disk traffic. Do not
   allocate 2GiB anonymous buffer blindly; mmap and OS cache already use DRAM.

References (official source): https://github.com/ggml-org/llama.cpp/tree/d2462f8f7ac6d80070a587ffebf6cd73730f4280/ggml/src/ggml-vulkan
https://developer.android.com/ndk/guides/graphics/shader-compilers
https://github.com/KhronosGroup/Vulkan-Headers/tree/8864cdc896bbc2a9b6eb36b3218fc9ef57908d77
https://github.com/KhronosGroup/SPIRV-Headers/tree/ad9184e76a66b1001c29db9b0a3e87f646c64de0
Khronos and upstream GGML license unchanged. Private personal research only.

Actual device F32 smoke passed: Mali-G925-Immortalis MC12 API1.3.278, wall 2.40962 ms, GPU timestamp 0.0113846 ms, 0 input/vector/matrix errors. This is not GGML performance. UI uses same device-passed rescue hierarchy and explicit dialog; javac and D8 actual pass, manifest-only resource link passed. No full native build. Host GLSLC r27.3 selected if required probe compiles; only otherwise preinstalled r29.0.14206865, exact property checked. No SDK download. Original upstream header licenses packaged by exact Git hash.
