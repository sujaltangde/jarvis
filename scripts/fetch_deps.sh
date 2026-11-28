#!/usr/bin/env bash
# Fetches third-party build inputs that are NOT committed to the repo:
#   * llama.cpp sources (pinned tag)            -> app/src/main/cpp/llama.cpp
#   * sherpa-onnx prebuilt Android AAR          -> app/libs/sherpa-onnx.aar
#   * sherpa-onnx English keyword-spotting model -> app/src/main/assets/kws/*.onnx
# Downloads are cached in third_party_cache/ (CI caches that folder).
set -euo pipefail

: "${LLAMA_CPP_TAG:=b12823}"
: "${SHERPA_ONNX_VERSION:=2.0.3}"
# NOTE: not the "-mobile" variant: its fixed-shape graph aborts onnxruntime on the first audio chunk.
: "${KWS_MODEL:=sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01}"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CACHE="$ROOT/third_party_cache"
mkdir -p "$CACHE" "$ROOT/app/libs" "$ROOT/app/src/main/assets/kws"

fetch() { # url dest
  if [ ! -s "$2" ]; then
    echo "Downloading $1"
    curl -fL --retry 4 --retry-delay 5 -o "$2.tmp" "$1"
    mv "$2.tmp" "$2"
  else
    echo "Cached: $(basename "$2")"
  fi
}

# --- llama.cpp -----------------------------------------------------------
LLAMA_DIR="$ROOT/app/src/main/cpp/llama.cpp"
if [ ! -f "$LLAMA_DIR/CMakeLists.txt" ]; then
  git clone --depth 1 --branch "$LLAMA_CPP_TAG" https://github.com/ggml-org/llama.cpp "$LLAMA_DIR"
fi
echo "llama.cpp: $(git -C "$LLAMA_DIR" describe --tags --always 2>/dev/null || echo unknown)"

# --- sherpa-onnx AAR (prebuilt, onnxruntime statically linked) -------------
AAR="sherpa-onnx-static-link-onnxruntime-$SHERPA_ONNX_VERSION.aar"
fetch "https://github.com/k2-fsa/sherpa-onnx/releases/download/v$SHERPA_ONNX_VERSION/$AAR" "$CACHE/$AAR"
cp "$CACHE/$AAR" "$ROOT/app/libs/sherpa-onnx.aar"

# --- KWS model -------------------------------------------------------------
TB="$KWS_MODEL.tar.bz2"
fetch "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/$TB" "$CACHE/$TB"
TMP="$(mktemp -d)"
tar xjf "$CACHE/$TB" -C "$TMP"
SRC="$TMP/$KWS_MODEL"
DST="$ROOT/app/src/main/assets/kws"
cp "$SRC/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx" "$DST/encoder.onnx"
cp "$SRC/decoder-epoch-12-avg-2-chunk-16-left-64.onnx"      "$DST/decoder.onnx"
cp "$SRC/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"  "$DST/joiner.onnx"
# tokens.txt / vocab.tsv are committed; make sure they still match the model.
if ! cmp -s "$SRC/tokens.txt" "$DST/tokens.txt"; then
  echo "ERROR: committed kws/tokens.txt differs from the model's tokens.txt" >&2
  exit 1
fi
rm -rf "$TMP"
ls -la "$DST"
