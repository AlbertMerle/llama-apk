#!/usr/bin/env bash
# Build both arm64 variants used by the app:
#   1. portable armv8-a baseline (works on every arm64 device)
#   2. armv8.2-a+dotprod optimized build (selected at runtime when supported)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

scripts/build-llama-android.sh arm64-v8a
ARM_ARCH="armv8.2-a+dotprod" \
BUILD_SUFFIX="-v82" \
OUT_NAME="libllamaserver_v82.so" \
scripts/build-llama-android.sh arm64-v8a
