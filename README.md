# MobileMoE V2 Android real expert shape operator diagnostic
Independent package app.mobilemoe.vulkanops.realshape; no model weights or input,
no network permission, no production changes. One isolated free standard CI.
Synthetic valid quant blocks; no model reconstruction. Public model shape metadata:
Google Gemma4 26B-A4B IT hidden2816, expert FF704, 128 experts/8 active.
The public GGUF mradermacher/gemma-4-26B-A4B-it-i1-GGUF pinned
93431f2e9dd05b4aabb2c458f4ba46b71f032082, SHA256
7fe9129eebedf4b3af8312c13f85b6734938915f60dfd633b1ff52355cf9f613,
has gate/up IQ2_XXS [2816,1408,128] (30), down IQ4_NL [704,2816,128] (29),
Q4_0 down (1). This diagnostic generates only synthetic eight resident experts
for each type, N1/4/8. No real weight data or any private device data in branch.
CPU6 and real hardware Mali Vulkan direct GGML same synthetic bytes/route,
finite/NMSE<=5e-4; warm p50/max and alloc/upload/first/download separate.
No claim model speed; holds eight experts resident and thus idealized locality.
Actual driver feature read reports physical Vulkan1.3 caps, not inferred.
One click only: dedicated process RSS≤1GiB, available≥1.5GiB, thermal≤LIGHT,
deadline60s. Persist completed partial progress; STOP is not PASS; only all 9
cases correct yields PASS_ALL_9. No automatic retries. No logs with prompts.
Pinned b9590 with proven static CPU/GPU Android NDK27.3 and glslc required
probe (same previous successful compiler; optional only if probe fails, pinned
preinstalled NDK29). Original MIT GGML and Khronos notices included.
Use existing standard APK signature and alignment gates, artifact max100MiB,
retention1d. Builds do not prove GPU results; this requires real phone execution.
