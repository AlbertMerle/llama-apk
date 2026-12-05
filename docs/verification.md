# Verification

This file records what was actually built and checked, and what could not be
checked in this environment.

Environment: Linux x86_64, JDK 17, Gradle 8.11.1, Android SDK 35,
build-tools 35.0.0, NDK 28.2.13676358. No `/dev/kvm`, no connected Android
device.

## 1. Upstream source

```text
llama.cpp commit: 7c710194f31192e67dd57d853e88563ed90c9f0b
llama.cpp version: 1.1.1-dev
```

No file under `llama.cpp/` was edited. The wrapper only invokes the built
`llama-server`.

## 2. Native builds

Built with:

```bash
scripts/build-llama-all.sh
```

Key CMake settings:

```text
ANDROID_ABI=arm64-v8a
ANDROID_PLATFORM=android-28
ANDROID_STL=c++_static
BUILD_SHARED_LIBS=OFF
LLAMA_BUILD_SERVER=ON
LLAMA_BUILD_UI=OFF
LLAMA_USE_PREBUILT_UI=ON
LLAMA_CURL=OFF
LLAMA_OPENSSL=OFF
GGML_OPENMP=OFF
GGML_LLAMAFILE=OFF
GGML_NATIVE=OFF
GGML_BACKEND_DL=OFF
GGML_CUDA/VULKAN/METAL/SYCL/OPENCL/RPC=OFF
CMAKE_EXE_LINKER_FLAGS=-Wl,-z,max-page-size=16384
```

Results:

| File | Size | Build |
|---|---:|---|
| `libllamaserver.so` | 16,003,032 bytes | portable `armv8-a` |
| `libllamaserver_v82.so` | 15,998,088 bytes | `armv8.2-a+dotprod` |

Both:

```text
ELF 64-bit LSB pie executable, ARM aarch64, interpreter /system/bin/linker64,
for Android 28, built by NDK r28c, stripped
```

```text
NEEDED libm.so
NEEDED libdl.so
NEEDED libc.so
```

No bundled `libc++_shared.so`, no llama.cpp `.so` dependencies.

```text
LOAD ... R E 0x4000
LOAD ... RW  0x4000
LOAD ... RW  0x4000
```

All load segments are 16 KB aligned. `readelf -n` reports the Android API 28
note, matching `minSdk 28`.

## 3. APK

```bash
./gradlew assembleDebug
```

- Package: `dev.albert.llamacpp`
- versionCode 1 / versionName 0.1.0
- minSdk 28, targetSdk 35, compileSdk 35
- ABIs: `arm64-v8a`
- APK: ~30 MB
- `apksigner verify`: v2 signature valid (debug key)
- `zipalign -c -P 16 -v 4`: successful
- `android:extractNativeLibs` is true in the compiled manifest (set by
  `useLegacyPackaging = true`)
- Both `libllamaserver*.so` hashes in the APK match the built files
- The APK is ~30 MB because it contains both CPU variants
- Permissions: `INTERNET`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`, `WAKE_LOCK`
- `ServerService` is `exported=false`, `foregroundServiceType=specialUse`
  with the special-use subtype property

## 4. Host smoke test of the exact server arguments

A Linux x86_64 build of the same llama.cpp revision was run with the same flags
the app uses. The chat test used
`https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF` (`q4_k_m`):

```bash
build/llama-host/bin/llama-server \
  --model testdata/qwen2.5-0.5b-instruct-q4_k_m.gguf \
  --host 127.0.0.1 --port 18085 --jinja \
  --cors-origins localhost --threads 8 --ctx-size 512 \
  --parallel 1 --n-gpu-layers 0
```

Results:

```text
GET /health                  -> 200 {"status":"ok"}
GET /v1/models               -> 200
GET /                          -> 200 text/html (with Accept-Encoding: gzip)
POST /v1/chat/completions    -> 200, assistant content produced via Jinja template
GET with Origin: http://evil.example -> 403
POST with Origin: http://evil.example -> 403
GET with Origin: http://127.0.0.1:18085 -> 200
```

The built-in UI is gzip-only; WebView/Chromium sends `Accept-Encoding: gzip`.
Curl needs `--compressed` (or the header) to fetch it.

## 5. Android userspace execution under qemu

The system image `system-images;android-28;default;arm64-v8a` was installed and
its ext4 system partition extracted with `debugfs`. The bionic `linker64`,
`libc.so`, `libm.so`, `libdl.so`, `liblog.so`, `libbase.so`, and
`/system/etc/ld.config.28.txt` were placed in a minimal `/system` tree.

Both binaries run under `qemu-aarch64` with that tree:

```bash
QEMU_LD_PREFIX=/tmp/android28-root \
ANDROID_ROOT=/system ANDROID_DATA=/data \
qemu-aarch64-static app/src/main/jniLibs/arm64-v8a/libllamaserver.so --version
# version: 1.1.1-dev (build 1, commit 7c71019)
# built with Clang 19.0.1 for Android aarch64
```

The portable binary was also started as a server with the tiny
`stories15M-q4_0.gguf` model
(`https://huggingface.co/ggml-org/models/resolve/main/tinyllamas/stories15M-q4_0.gguf`):

```text
GET /health       -> 200 {"status":"ok"}
GET /v1/models    -> 200
POST /completion  -> 200 (tokens generated)
```

The optimized `libllamaserver_v82.so` was started the same way and also served
`/health` and `/completion`, so the dotprod code path executes under qemu.

This validates the ELF, bionic dynamic linking, and server behavior. It does not
validate Android's per-app SELinux/exec rules or the APK's process launch.

## 6. Not tested on hardware

No Android device or emulator with KVM was available, so the following remain
unverified on a real device:

- `ProcessBuilder` execution of the extracted `libllamaserver.so` from
  `ApplicationInfo.nativeLibraryDir`.
- Foreground service behavior on Android 14/15 and OEM battery managers.
- WebView rendering of the embedded Llama Chat UI.
- Actual ARM CPU throughput.

The design relies on the documented Android behavior that `nativeLibraryDir`
is an executable location (unlike the app's writable home directory) and that
the binary is a normal PIE executable with only bionic system-library
dependencies. If a device blocks execution, the app reports the server exit
code in its log.

## 7. Final artifact

```text
dist/llama-cpp-local-0.1.0.apk
SHA-256 2b7831619101e82a8ea465e526697285cf06ee23c40755ba02749750555ead7f
size    30,458,413 bytes (~30 MB)
```
