#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
  echo "Usage: bash tools/device/mobilemoe-smoke.sh MODEL_DIRECTORY OUTPUT_DIRECTORY" >&2
  exit 2
fi
model_dir="$(cd "$1" && pwd)"
output_dir="$2"
project_root="$(cd "$(dirname "$0")/../.." && pwd)"
runner="$project_root/app/src/main/jniLibs/arm64-v8a/libllama_main.so"

mkdir -p "$output_dir"
adb get-state | grep -x device
abi="$(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
if [[ "$abi" != arm64-v8a ]]; then
  echo "This test requires an ARM64 Android phone." >&2
  exit 2
fi
{
  adb shell getprop ro.product.model
  adb shell getprop ro.soc.model
  adb shell getprop ro.build.version.sdk
  adb shell getconf PAGESIZE
  adb shell 'grep "^MemTotal:" /proc/meminfo'
} > "$output_dir/device.txt"

files=(model.pte tokenizer.json tokenizer_config.json special_tokens_map.json)
for file in "${files[@]}"; do
  test -s "$model_dir/$file"
done
(cd "$model_dir" && sha256sum "${files[@]}") > "$output_dir/model.sha256"
(cd "$project_root" && python3 tools/check_import.py)

remote="$(adb shell 'mktemp -d /data/local/tmp/mobilemoe-test.XXXXXX' | tr -d '\r')"
if [[ ! "$remote" =~ ^/data/local/tmp/mobilemoe-test\.[A-Za-z0-9]+$ ]]; then
  echo "Unexpected Android temporary directory" >&2
  exit 1
fi
trap 'adb shell rm -rf "$remote" >/dev/null 2>&1 || true' EXIT
adb push "$runner" "$remote/llama_main"
adb shell chmod 700 "$remote/llama_main"
for file in "${files[@]}"; do
  adb push "$model_dir/$file" "$remote/$file"
done
printf '<|begin_of_text|><|header_start|>user<|header_end|>\n\nName the first three planets from the Sun in order.<|eot|><|header_start|>assistant<|header_end|>\n\n' > "$output_dir/prompt.txt"
adb push "$output_dir/prompt.txt" "$remote/prompt.txt"
cat <<'REMOTE_SCRIPT' | adb shell "cd $remote && sh -s"
./llama_main --model_path model.pte --tokenizer_path . --prompt_file prompt.txt \
    --temperature 0 --max_new_tokens 128 --cpu_threads 4 >stdout.txt 2>stderr.txt &
child=$!
trap 'kill "$child" 2>/dev/null || true' INT TERM EXIT
while kill -0 "$child" 2>/dev/null; do
    grep -E '^(VmHWM|VmRSS):' "/proc/$child/status" >> rss.txt 2>/dev/null || true
    sleep 0.2
done
wait "$child"
status=$?
echo "$status" > exit.txt
exit 0
REMOTE_SCRIPT

for file in stdout stderr rss exit; do
  adb pull "$remote/$file.txt" "$output_dir/$file.txt" || test "$file" = rss
done
test "$(tr -d '\r\n' < "$output_dir/exit.txt")" = 0
grep -q 'PyTorchObserver' "$output_dir/stdout.txt"
if [[ -f "$output_dir/rss.txt" ]]; then
  awk '$1=="VmHWM:" && $2>peak { peak=$2 } END { if (peak) print peak " KiB"; else print "unavailable" }' \
    "$output_dir/rss.txt" > "$output_dir/peak-rss.txt"
fi
echo "Runner exited successfully and emitted statistics. Review the real reply in $output_dir/stdout.txt."
