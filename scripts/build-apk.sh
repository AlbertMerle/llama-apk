#!/usr/bin/env bash
# Build the debug APK and copy it to dist/.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [ ! -f app/src/main/jniLibs/arm64-v8a/libllamaserver.so ] \
        || [ ! -f app/src/main/jniLibs/arm64-v8a/libllamaserver_v82.so ]; then
    echo "llama-server binaries are missing; running scripts/build-llama-all.sh" >&2
    scripts/build-llama-all.sh
fi

./gradlew assembleDebug "$@"

mkdir -p dist
cp app/build/outputs/apk/debug/app-debug.apk dist/llama-cpp-local-debug.apk
ls -lh dist/llama-cpp-local-debug.apk
