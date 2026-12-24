#!/usr/bin/env bash
set -euo pipefail
test "$(git rev-parse HEAD)" = "$GITHUB_SHA"
test "$GITHUB_REPOSITORY" = initial2024/mobileoe
test "$GITHUB_REF_NAME" = experiment/mobilemoe-v2-session22-20261224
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
javac -d "$tmp/session-tests" "$src/MachineTransport.java" "$src/HistoryCodec.java" "$src/RunProfile.java" "$src/MarkdownRuns.java" tools/ci/session/MachineTest.java tools/ci/session/MarkdownTest.java
(cd tools/ci/session && java -cp "$tmp/session-tests" app.mobilemoe.chat.gguf.MachineTest && java -cp "$tmp/session-tests" app.mobilemoe.chat.gguf.MarkdownTest) | tee "$out/SESSION-TESTS.txt"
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
 -Pmoe.versionCode=1 -Pmoe.versionName=2.2.0-session.1
shopt -s nullglob
apks=(app/build/outputs/apk/release/*-unsigned.apk)
test "${#apks[@]}" = 1
unsigned="${apks[0]}"
# Validate unsigned release app package/manifest/backend media before signing.
python3 tools/ci/session/verify-apk.py apk "$unsigned" "$bt/aapt" | tee "$out/VERIFY.txt"
cat "$out/SESSION-TESTS.txt" >> "$out/VERIFY.txt"
tail -5 "$out/NATIVE-BUILD.txt" >> "$out/VERIFY.txt"
sha256sum "$unsigned" | tee -a "$out/VERIFY.txt"
"$bt/zipalign" -P 16 -f 4 "$unsigned" "$tmp/aligned.apk"
# New temporary key only for this test package. Never export keys. No stable key or repo secret used.
pass=$(openssl rand -hex 24)
echo "::add-mask::$pass"
export MMOE_TEST_PASS="$pass"
keytool -genkeypair -noprompt -storetype PKCS12 -keystore "$tmp/experiment.p12" \
 -storepass "$MMOE_TEST_PASS" -keypass "$MMOE_TEST_PASS" -alias experiment \
 -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=MobileMoE V2 experiment test only'
apk="$out/MobileMoEChat-V2.2-session-arm64.apk"
"$bt/apksigner" sign --ks "$tmp/experiment.p12" --ks-key-alias experiment \
 --ks-pass env:MMOE_TEST_PASS --key-pass env:MMOE_TEST_PASS \
 --min-sdk-version 26 --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
 --out "$apk" "$tmp/aligned.apk"
unset MMOE_TEST_PASS pass
"$bt/apksigner" verify --min-sdk-version 26 --verbose --print-certs "$apk" | tee -a "$out/VERIFY.txt"
grep -Fq 'Verified using v2 scheme (APK Signature Scheme v2): true' "$out/VERIFY.txt"
"$bt/zipalign" -c -P 16 -v 4 "$apk" | tail -3 | tee -a "$out/VERIFY.txt"
python3 tools/ci/session/verify-apk.py apk "$apk" "$bt/aapt" | tee -a "$out/VERIFY.txt"
printf 'source_commit=%s\ntest_signature_only=true\nreal_device_app_test=NOT_RUN\n' "$GITHUB_SHA" >> "$out/VERIFY.txt"
(cd "$out" && sha256sum MobileMoEChat-V2.2-session-arm64.apk VERIFY.txt > SHA256SUMS)
