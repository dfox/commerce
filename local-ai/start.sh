#!/bin/bash

set -euo pipefail

cd "$(dirname "$0")"

if [[ ! -f .setup-complete ]]; then
  ./setup.sh
fi

LOCALAI_MODELS_PATH="$PWD/models" \
LOCALAI_BACKENDS_PATH="$PWD/backends" \
local-ai run  --address=":8084"
