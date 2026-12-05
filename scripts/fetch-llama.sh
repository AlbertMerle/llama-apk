#!/usr/bin/env bash
# Fetch the exact upstream llama.cpp revision this wrapper is built against.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PIN="7c710194f31192e67dd57d853e88563ed90c9f0b"
DEST="$ROOT/llama.cpp"

if [ ! -d "$DEST/.git" ]; then
    git clone https://github.com/ggml-org/llama.cpp.git "$DEST"
fi

cd "$DEST"
if ! git cat-file -e "${PIN}^{commit}" 2>/dev/null; then
    git fetch --depth 1 origin "$PIN" || git fetch --unshallow
fi
git checkout --quiet "$PIN"

ACTUAL="$(git rev-parse HEAD)"
echo "llama.cpp: $ACTUAL"
if [ "$ACTUAL" != "$PIN" ]; then
    echo "warning: expected $PIN, checked out $ACTUAL" >&2
fi
