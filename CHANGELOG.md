# Changelog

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
