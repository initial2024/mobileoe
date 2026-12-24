# Independent Android Vulkan compute smoke, research only

Scope: verify actual hardware computation in an Android app (NDK native Vulkan
linker), not the Termux loader namespace. Device must be hardware Mali/Immortalis,
not CPU, software-rasterizer, simulator. No model, network permission, private
inputs, or GGML integration. F32 vector and 32x32 matrix outputs and immutable
input checked against exact deterministic CPU reference.

Build: one isolated authorized CI on ubuntu-24.04; exact official SDK35,
build-tools 35.0.0, NDK 27.3.13750724 (including glslc), JDK17. Read build.sh;
no model or dependency downloads. Temporary dedicated test signature only.
No stable package, no Release. Do not re-run the workflow.

One test per process; opening the UI only performs no GPU work. Explicit Run
checks memory and system thermal status. Native fence has 2-second wait limit;
if timeout, resources in flight are deliberately not destroyed; do not repeat,
restart the app process to release resources. Driver call duration cannot be
guaranteed by a fence timeout. Report wall submit-to-fence and only supported GPU
timestamps. PASS requires 6144 unchanged inputs, 4096 vector outputs, 1024 matrix
outputs; does not imply quantized MoE correctness or speed.

Preflight performed: C++ core host compile -Werror using exact official Vulkan
Headers v1.1.126; Activity Java source compiled using official API35 public jar
and D8. JNI compile not checked (host JDK header unavailable); Android NDK link,
GLSL to SPIR-V, package/sign, actual hardware dispatch all pending. No GPU result
exists in this pack. Shader compiled by official glslc during authorized build,
not by manually emitting SPIR-V. Private preflight used official headers; this branch uses NDK headers. Official source:
https://github.com/KhronosGroup/Vulkan-Headers/tree/v1.1.126/include/vulkan
Git blobs: vulkan_core.h ea929a9602f27f12422754f741e22f1bae02f678;
vk_platform.h 7289299240a3a3c7f05c6c92c12426a99ec2c894.
Diagnostic source is personal non-commercial research; upstream licenses unchanged.
