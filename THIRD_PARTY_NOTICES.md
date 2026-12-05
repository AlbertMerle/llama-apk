# Third-party notices

This project is an independent Android wrapper. It does not modify llama.cpp
source code. The APK embeds a compiled, unmodified build of upstream
`llama-server`.

## llama.cpp

- Project: https://github.com/ggml-org/llama.cpp
- Revision built: `7c710194f31192e67dd57d853e88563ed90c9f0b`
- License: MIT (see `licenses/llama.cpp.LICENSE` in this repository and
  `llama.cpp/LICENSE` upstream)
- The embedded Llama Chat web UI assets are part of upstream llama.cpp and are
  distributed under the same MIT license. Upstream's `licenses/` directory
  contains notices for bundled third-party components (fonts, JavaScript
  libraries, and similar). Those notices apply to the embedded UI assets.

## AndroidX and Material Components for Android

- AndroidX: Apache License 2.0
- Material Components for Android: Apache License 2.0

## This wrapper

The Java/Kotlin-free Android wrapper, Gradle files, layouts, and scripts in this
repository are MIT licensed. See `LICENSE`.
