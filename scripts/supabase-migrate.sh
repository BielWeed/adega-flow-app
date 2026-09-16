#!/usr/bin/env bash
set -Eeuo pipefail
source "$(dirname "$0")/_common.sh"
command -v supabase >/dev/null 2>&1 || die "Supabase CLI is required"
(cd "$ROOT_DIR" && supabase db reset)
