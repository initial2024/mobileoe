# MobileMoEChat V2: Phase 1 offline benchmark module

**Scope:** standalone diagnostic-only Android application, distinct package `app.mobilemoe.chat.benchmark`. This does not replace, update, re-sign or modify the existing MobileMoEChat project. No model weights and no Internet permission. The original repository is `initial2024/mobileoe`, PR #1 rev `64c0c8548955f3d4854521f7365d65ea793187a3` (Kotlin/Compose + ExecuTorch 1.6.0). The existing model benchmark and historical results should be retained; this separate module supplies missing device telemetry rather than reimplement chat or inference.

## What it measures
- Live Android Build SoC (API31+; target phone API36), ABI, native page size, HWCAP/HWCAP2.
- Actual Vulkan loader, instance creation, physical-device enumeration, device API and driver version, compute queue exposure. **Not shader execution or model acceleration.**
- ActivityManager available/total/threshold/lowMemory + this diagnostic APK's sampled PSS and RSS; samples every 3 seconds while visible; not the model app peak.
- Android thermal status and battery percent, temperature, charge counter (if accessible).
- Optional 64 MiB x3 aligned direct sequential reads on app-private data file. Creates temp random data, fsyncs before timing, deletes file afterwards; no read of other files. Refuses on low memory, severe/unknown temperature or low space; O_DIRECT unavailable is reported, never silently replaced with page-cache throughput. Prior 256 MiB real Termux direct test remains authoritative.
- Conservative dynamic budget: application ceiling 6 GiB (not an allocation); system reserve max(1.5 GiB, Android low-memory threshold + 0.75 GiB), additional allocation <= min(cap-current, available-reserve); moderate or unknown thermal cap <=4.5 GiB and <=2 threads; severe/low memory shuts admission. This is an estimate, not an OS-enforced limit.

## Build (local only; no CI triggered)
JDK 17, Gradle 8.9, Android SDK platform 35, Build Tools 35.0.0, NDK 27.2.12479018, CMake 3.22.1. Android platform 35 compilation is compatible with running on Android 16; no new API36-specific code. Install existing SDK components only if available. Set ANDROID_HOME/ANDROID_SDK_ROOT via SDK install. No vendor dependencies; Gradle/AGP dependencies and toolchains may require initial download. Run from source root:
```sh
gradle --version
gradle --no-daemon :app:assembleDebug
aapt2 dump badging app/build/outputs/apk/debug/app-debug.apk | head
apksigner verify --verbose --print-certs app/build/outputs/apk/debug/app-debug.apk
sha256sum app/build/outputs/apk/debug/app-debug.apk
```
The debug APK uses a separate local debug key; not the former app's signing identity. Do not publish publicly. Verify package `app.mobilemoe.chat.benchmark`, ARM64 native library, no INTERNET permission, APK alignment/signature. Do not install over the stable package. Test candidate only; no APK supplied until build verified.
Optional one local build or a manually dispatched isolated source branch and private artifact transfer after authorisation and capacity check. No automatic builds/large downloads included.

## Host gate tests
```sh
g++ -std=c++17 -Wall -Wextra -O2 tests/budget_test.cpp -o /tmp/mobilemoe_budget_test
/tmp/mobilemoe_budget_test
```
Test the exact header compiled into JNI. This is host arithmetic testing, not Android UI/Vulkan/model test.

## True device acceptance
1. Install separately. Confirm manifest has no network permission, use flight mode, open app.
2. Read hardware and thermal, compare to owner-reported device identity. If Vulkan enumeration fails, preserve CPU-only route.
3. Optional storage test. Copy report immediately before and after. Observe sampled peaks for this APK only. Battery temperature is not SoC hotspot temperature. 
4. On subsequent model test candidate, integrate same policy and telemetry in existing runner lifecycle; sample the app AND runner (same uid, own process), record process tree PSS/RSS, lowMemory callbacks, thermal status, actual disk reads via own /proc only if permitted; log only synthetic prompts; separate cold launch and repeated queries. No inference is provided by this diagnostic module.
5. Stop on thermal severity >=3, lowMemory, hard cap risk, or repeated I/O error. Actual UFS expert-cache miss and long-context model peak remain untested; wait for the explicit phase gate before changing inference/model kernels.

## Isolation
This branch is a diagnostic-only experiment; do not merge into the stable app. Only synthetic test fixtures are included; no device measurements, credentials, chat logs or model weights.
