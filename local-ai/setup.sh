#!/usr/bin/env bash

# Installs the image model that generate-images.sh draws with, and the backend that runs it, into this directory.
# They're too large for source control, so each copy of the project downloads them once.

set -euo pipefail

cd "$(dirname "$0")"

MODEL="z-image-diffusers"
BACKEND="diffusers"
NEEDED_GB=25

if ! command -v local-ai > /dev/null; then
  echo "LocalAI isn't installed. Install it with: brew install localai" >&2
  exit 1
fi

# The backend LocalAI picks here is its Metal build, which only runs on Apple Silicon
if [[ "$(uname -s)" != "Darwin" || "$(uname -m)" != "arm64" ]]; then
  echo "The image model is set up for macOS on Apple Silicon only." >&2
  exit 1
fi

free_gb=$(df -g . | awk 'NR == 2 { print $4 }')
if (( free_gb < NEEDED_GB )); then
  echo "Warning: the model needs about $NEEDED_GB GB, and only $free_gb GB is free." >&2
fi

# A download that stops part way leaves no marker, so the next run tries again
rm -f .setup-complete

echo "Installing the $BACKEND backend"
local-ai backends install --backends-path="$PWD/backends" "$BACKEND"

echo "Installing $MODEL, about 20 GB"
local-ai models install --models-path="$PWD/models" --backends-path="$PWD/backends" "$MODEL"

touch .setup-complete
echo "Set up. Start the model with local-ai/start.sh"
