#!/usr/bin/env bash
# Setup one-shot: cmdline-tools (sdkmanager/avdmanager) + system-image do AVD existente.
# SDK alvo: $ANDROID_HOME (C:/Users/Gabriel/Documents/android_RN14/android). Idempotente.
set -Eeuo pipefail

SDK="${ANDROID_HOME:-C:/Users/Gabriel/Documents/android_RN14/android}"
JAVA_HOME="${JAVA_HOME:-C:/Program Files/Java/jdk-23}"
if [[ "$(uname -s 2>/dev/null || true)" =~ ^(MINGW|MSYS|CYGWIN) ]] && command -v cygpath >/dev/null 2>&1; then
  JAVA_HOME="$(cygpath -w "$JAVA_HOME")"
fi
export JAVA_HOME
SDKMANAGER="$SDK/cmdline-tools/latest/bin/sdkmanager.bat"
PS="C:/Windows/System32/WindowsPowerShell/v1.0/powershell.exe"
CT_ZIP_FILE=""
CT_EXTRACT_DIR=""
DELETE_ZIP_ON_EXIT=0

cleanup() {
  if [[ -n "$CT_EXTRACT_DIR" ]]; then rm -rf "$CT_EXTRACT_DIR"; fi
  if [[ "$DELETE_ZIP_ON_EXIT" -eq 1 && -n "$CT_ZIP_FILE" ]]; then rm -f "$CT_ZIP_FILE"; fi
}
trap cleanup EXIT

if [[ ! -f "$SDKMANAGER" ]]; then
  # curl com retomada (-C -): Invoke-WebRequest fica ~55x mais lento (barra de progresso).
  TMPD_U="${TEMP:-${TMP:-/tmp}}"; [[ -d "$TMPD_U" ]] || TMPD_U="/tmp"
  TMPD_W="$(cygpath -w "$TMPD_U" 2>/dev/null || echo "$TMPD_U")"
  CT_ZIP_FILE="$TMPD_U/ct.zip"
  CT_EXTRACT_DIR="$TMPD_U/ct"
  rm -rf "$CT_EXTRACT_DIR"
  echo "[setup] baixando cmdline-tools (~156 MB) via curl (retomando se houver parcial)..."
  curl -fL -C - --retry 3 -sS -o "$CT_ZIP_FILE" "https://dl.google.com/android/repository/commandlinetools-win-15859902_latest.zip"
  if [[ -n "${CMDLINE_TOOLS_SHA256:-}" ]]; then
    expected_sha="$(printf '%s' "$CMDLINE_TOOLS_SHA256" | tr 'A-F' 'a-f')"
    got_sha="$(sha256sum "$CT_ZIP_FILE" | awk '{print tolower($1)}')"
    if [[ "$got_sha" != "$expected_sha" ]]; then
      echo "[setup] ERRO: SHA-256 divergente (esperado=$expected_sha, recebido=$got_sha)." >&2
      DELETE_ZIP_ON_EXIT=1
      exit 1
    fi
  else
    echo "[setup] aviso: CMDLINE_TOOLS_SHA256 nao definido; pulando verificacao de hash." >&2
  fi
  CT_ZIP="${TMPD_W}\\ct.zip" CT_DIR="${TMPD_W}\\ct" \
    "$PS" -NoProfile -Command 'Expand-Archive -LiteralPath $env:CT_ZIP -DestinationPath $env:CT_DIR -Force'
  if [[ ! -d "$CT_EXTRACT_DIR/cmdline-tools" ]]; then
    echo "[setup] ERRO: pasta cmdline-tools ausente apos extrair ct.zip." >&2
    exit 1
  fi
  mkdir -p "$SDK/cmdline-tools"
  rm -rf "$SDK/cmdline-tools/.tmp-latest"
  mv "$CT_EXTRACT_DIR/cmdline-tools" "$SDK/cmdline-tools/.tmp-latest"
  rm -rf "$SDK/cmdline-tools/latest"
  mv "$SDK/cmdline-tools/.tmp-latest" "$SDK/cmdline-tools/latest"
  DELETE_ZIP_ON_EXIT=1
  echo "[setup] cmdline-tools instalado em $SDK/cmdline-tools/latest"
else
  echo "[setup] cmdline-tools ja existe — pulando download."
fi

echo "[setup] aceitando licenças..."
yes | "$SDKMANAGER" --licenses || true

echo "[setup] instalando system-image do AVD existente (android-34 google_apis x86_64, ~1,3 GB)..."
"$SDKMANAGER" "system-images;android-34;google_apis;x86_64"

echo "[setup] OK. Verificação:"
ls "$SDK/system-images/android-34/google_apis/x86_64" 2>/dev/null | head -5
"$SDK/cmdline-tools/latest/bin/avdmanager.bat" list avd 2>/dev/null || true
