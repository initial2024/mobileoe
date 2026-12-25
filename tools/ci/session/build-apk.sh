#!/usr/bin/env bash
set -euo pipefail
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
test "$GITHUB_REPOSITORY" = initial2024/mobileoe
test "$GITHUB_REF_NAME" = experiment/mobilemoe-v2-research26-20261225
test "$GITHUB_RUN_ATTEMPT" = 1
test -n "$GH_TOKEN"
sdk="${ANDROID_HOME:?missing SDK}"
bt="$sdk/build-tools/35.0.0"
test -f "$sdk/platforms/android-35/android.jar"
test -x "$bt/aapt" && test -x "$bt/zipalign" && test -x "$bt/apksigner"
java -version
gradle --version
test "$(gradle --version | awk '/^Gradle /{print $2;exit}')" = 8.9
out="$PWD/ci-out"; mkdir -p "$out"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
# Fetch only existing verified runner artifact, not weights or any new CI.
curl -fLsS --retry 2 --retry-delay 3 --max-time 120 \
 -H "Authorization: Bearer $GH_TOKEN" \
 -H 'Accept: application/vnd.github+json' \
 'https://api.github.com/repos/initial2024/mobileoe/actions/artifacts/17764179558/zip' \
 -o "$tmp/runner.zip"
unset GH_TOKEN
echo "6c5a1306d4050f4bd69875aba4b3c1cec20244cd401f102d82d2a7abc0376bbf  $tmp/runner.zip" | sha256sum -c -
python3 tools/ci/session/verify-apk.py materialize "$tmp/runner.zip" app/src/main/jniLibs/arm64-v8a/libllama_gguf.so
echo '983f885a7f24441b7c1641fe9b0f08c10125b81a608e95847e39cf52b92c19d3  app/src/main/jniLibs/arm64-v8a/libllama_main.so' | sha256sum -c -
# Run actual synthetic local child-process tests using the exact app Java source.
src=app/src/main/java/app/mobilemoe/chat/gguf
javac -d "$tmp/session-tests" "$src/MachineTransport.java" "$src/HistoryCodec.java" "$src/RunProfile.java" "$src/MarkdownRuns.java" "$src/GgufCompatibility.java" "$src/GgufLocalSettings.java" "$src/GgufSlot.java" tools/ci/session/MachineTest.java tools/ci/session/MarkdownTest.java tools/ci/session/LocalAdmissionTest.java tools/ci/session/SlotTest.java
(cd tools/ci/session && java -cp "$tmp/session-tests" app.mobilemoe.chat.gguf.MachineTest && java -cp "$tmp/session-tests" app.mobilemoe.chat.gguf.MarkdownTest && java -cp "$tmp/session-tests" app.mobilemoe.chat.gguf.LocalAdmissionTest && java -cp "$tmp/session-tests" app.mobilemoe.chat.gguf.SlotTest) | tee "$out/SESSION-TESTS.txt"
# Patched-function lane semantics, host emulation only, not ARM execution.
gcc -O2 -std=c11 -Wall -Wextra -Werror tools/ci/session/lane-test.c -o "$tmp/lane-test"
(env -u MOBILEMOE_IQ2_FUSED "$tmp/lane-test"; MOBILEMOE_IQ2_FUSED=0 "$tmp/lane-test"; MOBILEMOE_IQ2_FUSED=invalid "$tmp/lane-test"; MOBILEMOE_IQ2_FUSED=1 "$tmp/lane-test") | tee -a "$out/SESSION-TESTS.txt"
# Actual host read-only synthetic file test, no model data.
gcc -std=c11 -O2 -pthread -Wall -Wextra -Werror tools/ci/session/test-prefetch.c -o "$tmp/prefetch-test"
"$tmp/prefetch-test" | tee -a "$out/SESSION-TESTS.txt"
# Exact official upstream, no weights. Standard runner preinstalled NDK verified by native script.
git clone --depth 1 --branch b9590 https://github.com/ggml-org/llama.cpp.git "$tmp/upstream"
test "$(git -C "$tmp/upstream" rev-parse HEAD)" = d2462f8f7ac6d80070a587ffebf6cd73730f4280
bash tools/ci/session/build-machine-local.sh "$tmp/upstream" "$tmp/machine" | tee "$out/NATIVE-BUILD.txt"
test -s "$tmp/machine/libllama_machine.so"
install -m 755 "$tmp/machine/libllama_machine.so" app/src/main/jniLibs/arm64-v8a/libllama_machine.so
install -m 644 "$tmp/machine/MACHINE_SHA256" app/src/main/assets/gguf/MACHINE_SHA256
printf 'upstream=d2462f8f7ac6d80070a587ffebf6cd73730f4280\nbuild_repository_commit=%s\nndk=27.3.13750724\nandroid_api=34\nabi=arm64-v8a\ncpu_features=armv8.2-a+dotprod\n' "$GITHUB_SHA" > app/src/main/assets/gguf/MACHINE_SOURCE.txt
# Archive exact machine vendor license notices without any native source or model weights.
for d in vendor ggml; do
 if test -d "$tmp/machine/$d"; then cp -a "$tmp/machine/$d" app/src/main/assets/gguf/; fi
done
# Original optional Pyodide asset fetch omitted; no network Python/model data. Only Java/Gradle dependencies.
gradle :app:testDebugUnitTest :app:assembleRelease --console=plain --no-daemon \
 -Pmoe.versionCode=6 -Pmoe.versionName=2.6.0-research.1
shopt -s nullglob
apks=(app/build/outputs/apk/release/*-unsigned.apk)
test "${#apks[@]}" = 1
unsigned="${apks[0]}"
# Validate unsigned release app package/manifest/backend media before signing.
python3 tools/ci/session/verify-apk.py apk "$unsigned" "$bt/aapt" | tee "$out/VERIFY.txt"
cat "$out/SESSION-TESTS.txt" >> "$out/VERIFY.txt"
tail -5 "$out/NATIVE-BUILD.txt" >> "$out/VERIFY.txt"
sha256sum "$unsigned" | tee -a "$out/VERIFY.txt"
apk="$out/MobileMoEChat-V2.6-research-unsigned-arm64.apk"
"$bt/zipalign" -P 16 -f 4 "$unsigned" "$apk"
"$bt/zipalign" -c -P 16 -v 4 "$apk" | tail -3 | tee -a "$out/VERIFY.txt"
python3 tools/ci/session/verify-apk.py apk "$apk" "$bt/aapt" | tee -a "$out/VERIFY.txt"
if "$bt/apksigner" verify --min-sdk-version 26 "$apk" > "$tmp/unexpected-sign.txt" 2>&1; then
  echo "ERROR unsigned delivery unexpectedly verifies"; exit 1
fi
grep -Fq 'PASS actual ARM64 compiled quant object contains SDOT and fused-active symbol' "$out/NATIVE-BUILD.txt"
echo 'PASS actual ARM64 compiled quant object contains SDOT and fused-active symbol' | tee -a "$out/VERIFY.txt"
printf 'source_commit=%s\nowner_signing_required=true\nno_ci_signing_key=true\nreal_device_app_test=NOT_RUN\n' "$GITHUB_SHA" >> "$out/VERIFY.txt"
install -m 755 "$tmp/machine/mobilemoe-flat-selftest" "$out/mobilemoe-flat-selftest-arm64"
(cd "$out" && sha256sum MobileMoEChat-V2.6-research-unsigned-arm64.apk mobilemoe-flat-selftest-arm64 VERIFY.txt > SHA256SUMS)
