#!/usr/bin/env bash
# Downloads the alternative search embedding model (multilingual-e5-small,
# quantized ONNX), pinned to the revision and hashes the evaluation used. The
# default model, bge-small, needs nothing: it is inside its jar. See
# product-service/Dockerfile for running e5 in the container.
#
#   product-service/tools/fetch-e5-model.sh [target-dir]
#
# Default target: ~/.cache/shopkart-models/multilingual-e5-small, which is
# where application.properties and the search evaluation look.
set -euo pipefail

REVISION=761b726dd34fb83930e26aab4e9ac3899aa1fa78
BASE="https://huggingface.co/Xenova/multilingual-e5-small/resolve/${REVISION}"
DIR="${1:-$HOME/.cache/shopkart-models/multilingual-e5-small}"

mkdir -p "$DIR"
fetch() {
  local path="$1" name="$2" sha="$3"
  if [ -f "$DIR/$name" ] && echo "$sha  $DIR/$name" | sha256sum -c --status; then
    echo "$name: present"
    return
  fi
  curl -fL --retry 3 -o "$DIR/$name.part" "$BASE/$path"
  echo "$sha  $DIR/$name.part" | sha256sum -c --status || { echo "$name: checksum mismatch" >&2; exit 1; }
  mv "$DIR/$name.part" "$DIR/$name"
  echo "$name: downloaded"
}
fetch onnx/model_quantized.onnx model_quantized.onnx f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193
fetch tokenizer.json tokenizer.json 0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39
echo "Model in $DIR"
