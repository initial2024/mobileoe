# Work handoff — 2026-12-07

This is the consolidated **source candidate**, not a built APK. Base: Claude's `MobileMoEChat-merge-wip.zip` (chat A v2 + feature backends). W2/W3/W5 overlays have been applied. Do not overlay them again. Historical `START_HERE.md`, `TASKS.md`, and `docs/WINDOWS.md` predate this handoff; use them for design details only.

## Completed in this pass
- W2 service and compile-risk checker; preserved newer CodeRunner with `s.blockNetworkLoads = true` and exception guard. Fixed the static checker's false positive from the nonnullable Vosk callback name by disambiguating it; no change to callback semantics.
- W3 CI/release workflows and CI scripts; added feature and compile-risk checks and their stub-test coverage; Gradle version properties and material-icons-core; Material3 InputBar opt-in. Public release signing requires an independent release key, never fallback to the bundled public CI test key. Kotlin unit tests remain nonblocking for debug artifact production; they must pass before formal delivery.
- W5 documentation; current INTERNET permission and offline-code boundary documented; added J1–J7 acceptance cases. S/M/L official catalog IDs verified at https://huggingface.co/collections/facebook/mobilemoe.
- Download token made session-only; legacy plaintext preference cleared; nonofficial endpoint + token rejected. This is Kotlin source-level hardening only, still needs Android compile and behavioral tests. Review host/port redirects, pagination, signed URL/log redaction and checksum/revision integrity.
- Bundled runner SHA-256 matches docs/runner/SHA256SUMS. ELF aarch64 Android PIE executable, upstream revision recorded as 4776f71b6f0daa5dfc7d758d5836fc1cc0d40154. Hash match does not prove operator compatibility, source provenance or 16 KiB page-size compatibility.

## Evidence obtained locally
- `sh tools/selftest/run-features.sh`: 144/144 (after changes).
- `python3 tools/verify_static.py`: 0 errors, 0 warnings.
- `python3 tools/verify_compile_risks.py`: 46 Kotlin files, 0 errors, 0 warnings (heuristic only).
- `python3 tools/ci/check_workflows.py`: 2 files, 0 errors, 0 warnings.
- `sh tools/selftest/run.sh`: 12/12 + preflight 10/10.
- `python3 tools/proto/test_stream_parser.py`: 7256 combinations OK.
- Selected W3 integration tests: 4/4 (static runner pass/fail and APK permission reporting). Full CI Python selftest attempted but exceeded the local time limit; rerun in Work, do not mark passed.
- No Android SDK/Gradle or device in this environment; no Kotlin compiler result, APK or model inference claim.

## Remaining work (ordered gates)
1. Import this project's root into `initial2024/mobileoe` on a new branch from latest main; preserve repository handoff and check `tools/check_import.py`. Do not publish private screenshots, model weights, credentials or nonredistributable third-party assets. Verify runner source, redistribution notices and reproducible build before public distribution; model access/FAIR noncommercial research license remains separate.
2. Complete all Compose UI from `docs/UI_INTEGRATION_TODO.md` (ChatExtras, DownloadSection, FeatureSettings, and three screen integrations). Preserve benchmark, local code, voice, storage and existing settings. Confirm send-with-attachment, compression concurrency, real progress and state, accessibility, error/cancel/retry, persistence. Never send tokens to mirrors; do not reintroduce plaintext storage. Model-generated tool calls are off by default; maintain allowlist, bounded calls, no automatic external execution or network access.
3. Build using JDK17/Gradle8.9/AGP8.7.3/Kotlin2.0.21/SDK35. Run full CI selftest, unit tests, assembleDebug and lint. Check pinned Actions versions and CI permissions; fix actual compile diagnostics. Validate ML Kit dependency and local OCR including concurrent PDF processing and bitmap memory. If OCR fails, preserve other attachments and explicitly degrade OCR only. Do not silently remove features. Verify signing workflow with independent release key and fail closed; keep signing secrets out of logs and public artifacts. Do not publish a formal release without passing gates and owner approval.
4. Reproduce official MobileMoE-S PTE + correct tokenizer and runner command via ADB on ARM64 before testing M/L. Verify S/M/L file lists, gated download, revision/checksum, disk and RAM budget, resume/cancel/errors, offline generation. Test actual llama_main subprocess under Android app UID, stdout/stderr parser, lifecycle/cancel, 16 KiB page size, no fake output, no network during inference. Then validate M/L where device memory allows. Report TTFT, decode tok/s, peak RSS, prompt/context lengths, phone CPU/RAM/ABI and actual test evidence. Do not claim M/L passed if device memory or access prevents testing.
5. Finish `docs/TESTING.md` including new J tests, Chinese and English multi-turn, context/token calibration, compression history preservation, text/PDF/image OCR/subtitle attachments (no native vision/video), bounded tool call, code WebView offline, background/rotation/stop, persistence, uninstall/upgrade safety. User's phone vivo Android API 36 requires real-device evidence; emulator is not a substitute.
6. Optional Phase 2 (message search/edit/branch/export and bilingual UI) only after core passes. Do not add a GGUF engine as a mandatory condition unless user separately authorizes it. Preserve PTE-first scope.
7. Deliver exact commit, PR, Actions links, actual APK artifact+hash, signing fingerprint, size, device log/test matrix, remaining blockers and exact user actions. If no real device or gated weights, stop at verified candidate rather than invent pass. Do not touch Orbit or unrelated repos.
