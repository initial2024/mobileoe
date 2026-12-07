#!/usr/bin/env bash
# Puts the optional Pyodide runtime into app/src/main/assets/pyodide/ (see the README.txt in that folder).
#
#   usage: bash tools/ci/fetch_pyodide.sh v0.26.4 [cache_dir]
#
# Downloads into cache_dir (default ci-cache/pyodide) unless it is already complete, then copies the five
# files into the assets folder. It never fails the build: on any problem it removes the partial download
# (so a broken folder is never saved by actions/cache) and prints a warning instead.
set -u
cd "$(dirname "$0")/../.."

version="${1:?usage: fetch_pyodide.sh vX.Y.Z [cache_dir]}"
dir="${2:-ci-cache/pyodide}"
need="pyodide.js pyodide.asm.js pyodide.asm.wasm python_stdlib.zip pyodide-lock.json"
base="https://cdn.jsdelivr.net/pyodide/${version}/full"

complete() {
  local f
  for f in $need; do
    [ -s "$dir/$f" ] || return 1
  done
}

if ! complete; then
  mkdir -p "$dir"
  for f in $need; do
    curl -fsSL --retry 3 --retry-delay 2 --connect-timeout 20 --max-time 300 \
      -o "$dir/$f" "$base/$f" || true
  done
fi

if complete; then
  mkdir -p app/src/main/assets/pyodide
  for f in $need; do
    cp "$dir/$f" "app/src/main/assets/pyodide/$f"
  done
  echo "Pyodide ${version}: copied to app/src/main/assets/pyodide/"
else
  rm -rf "$dir"
  echo "::warning title=Pyodide::下载失败：这次的 APK 不含 Python 运行时（JavaScript 不受影响）"
fi
exit 0
