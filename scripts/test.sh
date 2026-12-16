#!/usr/bin/env bash
set -Eeuo pipefail
source "$(dirname "$0")/_common.sh"
run_gradle :licensing-core:test :license-tool:test testDebugUnitTest
python3 -B -m unittest discover -s "$ROOT_DIR/contracts/tests" -v
