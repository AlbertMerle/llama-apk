# llama.cpp Local for Android

A small, honest Android wrapper around [llama.cpp](https://github.com/ggml-org/llama.cpp).
It runs **upstream `llama-server`**, compiled for Android, **CPU only**, and exposes an
OpenAI-compatible HTTP API on a local port. The model's **Jinja chat template is always
used** (`--jinja`), and the app has a clean, native **LLTalk-style single chat** that
streams tokens straight from the local server.

No llama.cpp C or C++ source was modified. The wrapper is Android/Java, Gradle, and a
packaging script.

**Latest release:** [v0.1.1](https://github.com/AlbertMerle/llama-apk/releases/tag/v0.1.1)
(private repository; the APK is attached to the release).

```
┌────────────────────────────── Android app ──────────────────────────────┐
│  MainActivity (Java)                                                    │
│    • import / choose a GGUF from the system file picker                 │
│    • configure port, context size, threads                              │
│    • start / stop                                                       │
│            │                                                            │
│            ▼                                                            │
│  ServerService (foreground service, partial wake lock)                  │
│            │  ProcessBuilder                                           │
│            ▼                                                            │
│  nativeLibraryDir/libllamaserver.so                                     │
│    upstream llama-server, static, CPU only                              │
│    --model … --host 127.0.0.1 --port … --jinja --n-gpu-layers 0          │
│            │                                                            │
│            ▼                                                            │
│  http://127.0.0.1:8080  ──►  native LLTalk-style chat (Java)             │
└─────────────────────────────────────────────────────────────────────────┘
```

## What you get

- **Upstream llama.cpp server**, unmodified, built from commit
  `7c710194f31192e67dd57d853e88563ed90c9f0b` (version `1.1.1-dev` at build time).
- **Two arm64 CPU builds** in one APK: a portable `armv8-a` baseline and an
  `armv8.2-a+dotprod` optimized build. At startup the wrapper reads
  `/proc/cpuinfo` and uses the optimized one when the CPU supports `asimddp`,
  otherwise it falls back to the baseline.
- **CPU only**: no CUDA, Vulkan, OpenCL, Metal, or GPU offload. The server is also
  started with `--n-gpu-layers 0`.
- **`--jinja` always passed**. Chat requests use the template stored in the GGUF.
- **A real local port**, default `8080`, bound to `127.0.0.1` only.
- **GGUF import** through Android's document picker, copied into private app storage.
- **Native chat** modeled on lltalk: dark, minimal bubbles, streaming replies,
  a single conversation, and a New chat button.
- **End chat unloads the model** and stops llama-server; swiping the app from
  Recents does the same.
- **Model picker**, server settings, live log, and copy/share log.
- **Foreground service** so generation continues with the screen off.
- **No telemetry and no analytics.** The wrapper itself makes no network calls. The
  embedded Llama Chat UI includes optional Hugging Face sharing; it is only used if
  you choose it.

## Requirements

- Android **9.0 (API 28)** or newer.
- **arm64-v8a** device (almost all modern phones).
- A **GGUF** model file. Start small: 0.5B–3B parameters, `Q4_K_M` quantization.
- 4 GB RAM minimum for a 0.5B model; 6–8 GB for 1B–3B models. The model is mmap'ed,
  but the KV cache and compute buffers still need RAM.
- The debug APK is signed with the standard Android debug key. It is meant for
  sideloading, not Play Store distribution.

## Install

Download `llama-cpp-local-0.1.1.apk` from the
[v0.1.1 release](https://github.com/AlbertMerle/llama-apk/releases/tag/v0.1.1), then:

```bash
adb install -r llama-cpp-local-0.1.1.apk
```

Or copy the APK to the phone and open it (allow “install unknown apps” for your file
manager/browser). The release APK is debug-signed and is meant for sideloading.

## Use

1. Open **llama.cpp Local**.
2. Tap **Import GGUF** and pick a `.gguf` file. It is copied into the app's private
   storage; the copy can take a while for multi-GB models.
3. Select the model in the dropdown.
4. Set **port** (default 8080), **context** (default 4096), and **threads**
   (default 4 or one less than the CPU count).
5. Tap **Start server**. The first load takes seconds to minutes depending on model
   size and phone speed. Watch the log if you are curious.
6. When the model is ready, the app **automatically opens the chat**. Type a message
   and press the blue send button.
7. Tap the **X** (End chat) when you are done. This stops llama-server, unloads the
   model, and returns to the setup screen. **New chat** clears the conversation but
   keeps the model loaded.
8. If you swipe the app away from Android's Recents screen, the server is stopped and
   the model is unloaded too. Pressing Home does not unload it.

You can also point your own client at `http://127.0.0.1:8080`.

## API

The server is bound to loopback on the phone. To reach it from a computer over USB:

```bash
adb forward tcp:8080 tcp:8080
curl http://127.0.0.1:8080/health
curl http://127.0.0.1:8080/v1/models
```

Chat completion:

```bash
curl http://127.0.0.1:8080/v1/chat/completions \
  -H 'Content-Type: application/json' \
  -d '{
    "model": "local",
    "messages": [{"role": "user", "content": "Explain mmap in one sentence."}],
    "stream": false,
    "max_tokens": 128
  }'
```

Other llama.cpp endpoints are available too: `/completion`, `/v1/completions`,
`/v1/embeddings`, `/props`, `/slots`, and the built-in UI at `/`.

> **Localhost is not a security boundary between apps.** Any app on the phone can
> connect to `127.0.0.1:8080`. There is no API key in this wrapper. Do not expose the
> port to your LAN.

## Model suggestions

| Model | Quant | Approx. file | Practical RAM |
|---|---|---|---|
| Qwen2.5 0.5B Instruct | Q4_K_M | ~0.4 GB | 4 GB |
| Llama 3.2 1B Instruct | Q4_K_M | ~0.8 GB | 6 GB |
| Gemma 3 1B IT | Q4_K_M | ~0.8 GB | 6 GB |
| Qwen2.5 1.5B Instruct | Q4_K_M | ~1.1 GB | 6–8 GB |
| Llama 3.2 3B Instruct | Q4_K_M | ~2.0 GB | 8 GB+ |

Use `Q4_K_M` or `Q5_K_M` for a good size/quality balance. Very small phones will be
slow no matter what; CPU inference is compute-bound and warms the device.

## Build from source

### 1. Prerequisites

- Linux or macOS build host (these instructions use Linux paths).
- JDK 17.
- Android SDK with:
  - `platform-tools`
  - `platforms;android-35`
  - `build-tools;35.0.0`
  - `ndk;28.2.13676358`
- CMake 3.20+ and Ninja.
- Network access during the llama.cpp build: the upstream build downloads the
  prebuilt Llama Chat UI from Hugging Face and embeds it. Set
  `LLAMA_USE_PREBUILT_UI=OFF` (and accept no optional server-served web UI) if you
  need a fully offline build. The native Android chat does not depend on it.

Example SDK setup:

```bash
export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" \
  "platform-tools" "platforms;android-35" "build-tools;35.0.0" \
  "ndk;28.2.13676358"
```

Create `local.properties`:

```properties
sdk.dir=/absolute/path/to/Android/Sdk
```

### 2. Fetch and build upstream llama-server

```bash
scripts/fetch-llama.sh
scripts/build-llama-all.sh
```

`build-llama-all.sh` runs two static, CPU-only builds and installs the stripped
executables as:

- `app/src/main/jniLibs/arm64-v8a/libllamaserver.so` — portable `armv8-a`
- `app/src/main/jniLibs/arm64-v8a/libllamaserver_v82.so` — `armv8.2-a+dotprod`

If you only want the portable build:

```bash
scripts/build-llama-android.sh arm64-v8a
```

If you want only the optimized build:

```bash
ARM_ARCH="armv8.2-a+dotprod" BUILD_SUFFIX="-v82" \
  OUT_NAME="libllamaserver_v82.so" scripts/build-llama-android.sh arm64-v8a
```

The app falls back to `libllamaserver.so` whenever the optimized file is absent or
the CPU does not advertise dotprod. The scripts also verify the dynamic
dependencies and 16 KB page alignment.

### 3. Build the APK

```bash
scripts/build-apk.sh
# or
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`, copied to
`dist/llama-cpp-local-debug.apk`. The v0.1.1 release asset is a copy named
`llama-cpp-local-0.1.1.apk`.

A release build is possible with your own signing config; the checked-in project
does not contain a keystore.

## How the no-C++ wrapper works

Android 10+ forbids executing binaries from the app's writable home directory, but
`ApplicationInfo.nativeLibraryDir` is executable. The APK therefore packages the
llama-server executable under the name `libllamaserver.so` in `jniLibs/arm64-v8a/`.
With legacy JNI packaging (`useLegacyPackaging = true`, which sets
`extractNativeLibs="true"` in the merged manifest), Android extracts it to the
read-only native library directory. `ServerService` then runs it with
`ProcessBuilder`:

```
libllamaserver.so
  --model /data/user/0/dev.albert.llamacpp/files/models/<model>.gguf
  --host 127.0.0.1
  --port 8080
  --jinja
  --threads 4
  --ctx-size 4096
  --parallel 1
  --n-gpu-layers 0
```

The wrapper reads stdout/stderr, writes `files/server.log`, polls `/health` until the
model is ready, and then opens `ChatActivity`. That screen posts to
`/v1/chat/completions` with `stream: true`, parses the SSE stream, and updates the
RecyclerView bubbles as tokens arrive. There is no WebView in the chat path.

Ending the chat calls a hard `shutdown()` that sends SIGTERM, then SIGKILL if the
server does not exit within 150 ms. Swiping the task away hits
`ServerService.onTaskRemoved()`, which does the same and releases the wake lock. The
llama.cpp source stays completely untouched.

## Verification performed in this repository

- llama-server built for `arm64-v8a`, `android-28`, NDK r28c, `c++_static`.
- Portable binary: 16,003,032 bytes; dotprod binary: 15,998,088 bytes.
- Both are stripped PIE executables with `DT_NEEDED` limited to `libc.so`,
  `libm.so`, `libdl.so`.
- All `LOAD` segments aligned to `0x4000` (16 KB pages).
- 294 Llama Chat UI assets embedded (gzip).
- APK: ~30 MB, APK Signature Scheme v2 debug-signed, both native library hashes
  match the built binaries, `extractNativeLibs=true`.
- Host smoke test of the exact server arguments with Qwen2.5-0.5B-Instruct:
  `/health` returns 200, `/v1/chat/completions` returns a valid response through
  the model's Jinja template, and a cross-origin request is rejected with 403.
- Native chat request/stream test: the exact JSON body and SSE parser inputs were
  exercised against llama-server; chunks, `[DONE]`, null deltas, and final content
  all parsed correctly.
- End chat and swipe-away both call a hard server shutdown; the code is compiled
  and reviewed, but the UI itself has not run on a physical phone here.
- Both Android binaries were executed with `qemu-aarch64` against the bionic
  linker and libs extracted from an Android 28 arm64 system image. `--version`
  works, and `llama-server` loads a GGUF, serves `/health`, and completes a
  `/completion` request under that Android userspace.
- The build environment has no connected Android device and no KVM, so the APK has
  **not** been smoke-tested on hardware here. See
  [`docs/verification.md`](docs/verification.md) for the commands and outputs.

## Limitations

- **CPU only.** No GPU/NPU acceleration. Expect a few tokens per second on small
  models and much less on larger ones.
- **One model and one conversation at a time.** New chat clears the conversation;
  End chat unloads the model. Chat history is not persisted.
- **The server is unloaded on End chat and swipe-away**, but pressing Home keeps it
  running so you can return to the chat.
- **No multimodal support** (no `mmproj` / vision projector wiring).
- **Localhost only.** No LAN toggle, no authentication.
- **The app must remain installed** and the foreground service running. Some OEM
  battery managers may still kill it; disable battery optimization for the app if
  needed.
- **Dotprod detection uses `/proc/cpuinfo`.** If a device hides that file, the
  portable build is used; there is no JNI feature probe.
- **Large models may be killed by the OS** if the phone runs out of RAM. Start small.
- The built-in UI is fetched at build time; it is not a separate web app maintained
  by this wrapper.

## License

The wrapper is MIT licensed. llama.cpp is MIT licensed; see
[`licenses/llama.cpp.LICENSE`](licenses/llama.cpp.LICENSE) and
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
