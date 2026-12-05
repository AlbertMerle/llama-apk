# Changelog

## 0.1.1 — 2026-12-05

Native chat release.

### Changed

- Replaced the WebView chat with a native, lltalk-style single conversation:
  dark blue palette, message bubbles, streaming replies, composer, New chat,
  and End chat.
- After llama-server reports ready, the app opens the chat automatically.
- Chat talks directly to `/v1/chat/completions` with `stream: true` and renders
  SSE tokens as they arrive. No WebView is used for chat.
- **End chat / Back** confirms, stops llama-server, unloads the model, clears the
  conversation, and returns to setup.
- **Swiping the app from Recents** calls a hard shutdown, releases the wake lock,
  and stops the foreground service.
- New chat clears the conversation without unloading the model.
- Conversation history is trimmed to a safe size before each request.

### APK

- Asset: `llama-cpp-local-0.1.1.apk`
- Package: `dev.albert.llamacpp`
- Version: 0.1.1 (versionCode 2)
- Min SDK 28 / target SDK 35, arm64-v8a
- Size: 30,627,164 bytes
- SHA-256: `6a85925f983be2ab3f9d1854488f7391a7fff7400f76f899e41faeb48df727bd`
- Debug-signed for sideloading; not Play Store ready.

### Install

Download `llama-cpp-local-0.1.1.apk` from this release, then:

```bash
adb install -r llama-cpp-local-0.1.1.apk
```

Import a `.gguf`, press **Start server**, and the chat opens when the model is
ready. Press **X** to unload it, or swipe the app away.

### Known caveats

- CPU-only inference is slow and heats the phone.
- The APK is validated on the host and under qemu with Android bionic libraries,
  but the native chat UI has not been run on a physical Android device in this
  build environment.
- Models are not bundled. Start with a 0.5B–3B `Q4_K_M` instruct model.

## 0.1.0 — 2026-12-05

First release of **llama.cpp Local for Android**, a wrapper around upstream
llama.cpp with no C/C++ changes.

### Included

- Upstream `llama-server` built from llama.cpp commit
  `7c710194f31192e67dd57d853e88563ed90c9f0b` (CPU only, static, Android arm64).
- Portable `armv8-a` and optimized `armv8.2-a+dotprod` server binaries, selected
  at runtime from `/proc/cpuinfo`.
- Always passes `--jinja`; the GGUF's chat template is used.
- Local OpenAI-compatible HTTP server on `127.0.0.1`, default port `8080`.
- GGUF import through the Android document picker, model picker, port/context/
  thread settings, live logs, copy/share logs.
- Embedded llama.cpp chat UI in a WebView.
- Foreground service with a partial wake lock so the server keeps running.
- CORS restricted to same-origin localhost.

### APK

- Asset: `llama-cpp-local-0.1.0.apk`
- Package: `dev.albert.llamacpp`
- Version: 0.1.0 (versionCode 1)
- Min SDK 28 / target SDK 35, arm64-v8a
- Size: 30,458,413 bytes
- SHA-256: `2b7831619101e82a8ea465e526697285cf06ee23c40755ba02749750555ead7f`
- Debug-signed for sideloading; not Play Store ready.

### Install

Download `llama-cpp-local-0.1.0.apk` from this release, then:

```bash
adb install -r llama-cpp-local-0.1.0.apk
```

Open the app, import a `.gguf` model, select it, and press **Start server**.
The chat UI is at `http://127.0.0.1:8080` on the phone.

### Known caveats

- CPU-only inference is slow and heats the phone.
- The APK has been validated on the host and under qemu with Android 28 bionic
  libraries, but not on a physical Android device in this build environment.
- Models are not bundled. Import a GGUF file; start with a 0.5B–3B `Q4_K_M`
  instruct model.
