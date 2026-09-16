#!/usr/bin/env bash
set -Eeuo pipefail
source "$(dirname "$0")/_common.sh"
run_gradle testDebugUnitTest

if [[ -d "$ROOT_DIR/supabase/tests" ]] && command -v supabase >/dev/null 2>&1; then
  note "Running Supabase database tests"
  (cd "$ROOT_DIR" && supabase test db)
else
  note "Supabase database tests skipped (tests or CLI unavailable)."
fi
