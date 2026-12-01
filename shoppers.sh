#!/usr/bin/env bash
# Sends simulated shoppers, and an admin, to a shop that's already running, such as one that
# ./start.sh started: ./shoppers.sh --target http://localhost:8080 --profile heavy. Run it with no
# options to see them all. The shoppers buy things, so only point it at a shop you started.
# See docs/operating/shoppers.md.
set -euo pipefail

cd "$(dirname "$0")"

# Built as a distribution, rather than through `gradlew run`, so the options reach it as they
# were typed and its exit code is its own
./gradlew -q :commerce-shoppers:installDist
exec commerce-shoppers/build/install/commerce-shoppers/bin/commerce-shoppers "$@"
