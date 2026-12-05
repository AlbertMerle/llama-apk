#!/usr/bin/env bash
# Build upstream llama-server for Android, CPU only, and install it into the APK.
#
# The source tree is not modified. The resulting PIE executable is renamed to
# libllamaserver.so so Android extracts it into nativeLibraryDir, the only place
# an app is allowed to execute a binary from.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ABI="${1:-arm64-v8a}"
JOBS="${JOBS:-$(nproc)}"
BUILD_SUFFIX="${BUILD_SUFFIX:-}"
OUT_NAME="${OUT_NAME:-libllamaserver.so}"

SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$HOME/Android/Sdk}}"
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK:-$SDK/ndk/28.2.13676358}}"
BUILD_DIR="$ROOT/build/llama-android-$ABI$BUILD_SUFFIX"
OUT_DIR="$ROOT/app/src/main/jniLibs/$ABI"
OUT="$OUT_DIR/$OUT_NAME"

if [ ! -d "$ROOT/llama.cpp" ]; then
    echo "llama.cpp is missing; run scripts/fetch-llama.sh first" >&2
    exit 1
fi
if [ ! -d "$NDK" ]; then
    echo "Android NDK not found at $NDK" >&2
    echo "Set ANDROID_NDK_HOME or install NDK 28.2.13676358 with sdkmanager." >&2
    exit 1
fi

CMAKE_ARGS=(
    -G Ninja
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake"
    -DANDROID_ABI="$ABI"
    -DANDROID_PLATFORM=android-28
    -DANDROID_STL=c++_static
    -DCMAKE_BUILD_TYPE=Release
    -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384"
    -DBUILD_SHARED_LIBS=OFF
    -DLLAMA_BUILD_TESTS=OFF
    -DLLAMA_BUILD_EXAMPLES=OFF
    -DLLAMA_BUILD_TOOLS=ON
    -DLLAMA_BUILD_SERVER=ON
    -DLLAMA_BUILD_APP=OFF
    -DLLAMA_BUILD_UI=OFF
    -DLLAMA_USE_PREBUILT_UI=ON
    -DLLAMA_OPENSSL=OFF
    -DLLAMA_CURL=OFF
    -DGGML_OPENMP=OFF
    -DGGML_LLAMAFILE=OFF
    -DGGML_NATIVE=OFF
    -DGGML_BACKEND_DL=OFF
    -DGGML_CUDA=OFF
    -DGGML_VULKAN=OFF
    -DGGML_METAL=OFF
    -DGGML_SYCL=OFF
    -DGGML_OPENCL=OFF
    -DGGML_RPC=OFF
    -DGGML_CCACHE=OFF
)

# Optional: raise the ARM baseline for more speed, e.g.
#   ARM_ARCH="armv8.2-a+dotprod+fp16" scripts/build-llama-android.sh
# Leave empty for maximum device compatibility (runtime feature checks still work).
if [ -n "${ARM_ARCH:-}" ]; then
    CMAKE_ARGS+=("-DGGML_CPU_ARM_ARCH=$ARM_ARCH")
fi

cmake -S "$ROOT/llama.cpp" -B "$BUILD_DIR" "${CMAKE_ARGS[@]}"
cmake --build "$BUILD_DIR" --target llama-server -j "$JOBS"

BIN="$BUILD_DIR/bin/llama-server"
if [ ! -x "$BIN" ]; then
    echo "llama-server was not produced at $BIN" >&2
    exit 1
fi

mkdir -p "$OUT_DIR"
STRIP="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
if [ -x "$STRIP" ]; then
    "$STRIP" --strip-unneeded -o "$OUT" "$BIN"
else
    cp "$BIN" "$OUT"
fi
chmod 755 "$OUT"

echo
echo "Installed: $OUT"
ls -lh "$OUT"
echo "Dynamic dependencies:"
readelf -d "$OUT" | grep NEEDED || true
echo "LOAD alignment (must be 0x4000 for 16 KB-page devices):"
readelf -lW "$OUT" | grep LOAD || true
