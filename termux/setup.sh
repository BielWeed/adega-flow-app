#!/data/data/com.termux/files/usr/bin/bash
# Barber Flow — setup Termux (roda UMA vez; controla o resto via ADB depois)
set -u
echo "=== [1/6] Liberando controle remoto (ADB) para sempre..."
mkdir -p "$HOME/.termux"
grep -q "allow-external-apps" "$HOME/.termux/termux.properties" 2>/dev/null || echo "allow-external-apps = true" >> "$HOME/.termux/termux.properties"

echo "=== [2/6] Permissão de armazenamento compartilhado..."
termux-setup-storage || true

echo "=== [3/6] Wake lock (CPU acordada)..."
command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock || true

echo "=== [4/6] Instalando Node.js (isso demora 1-3 min)..."
yes 2>/dev/null | pkg update -qq || true
yes 2>/dev/null | pkg install -y nodejs-lts || { echo "ERRO no node"; exit 1; }

echo "=== [5/6] Instalando o bot (Baileys, 1-3 min)..."
mkdir -p "$HOME/bf-bot"
cp /sdcard/bf-bot/bf-bot.js "$HOME/bf-bot/" 2>/dev/null || cp /storage/emulated/0/bf-bot/bf-bot.js "$HOME/bf-bot/"
cd "$HOME/bf-bot"
[ -f package.json ] || echo '{"name":"bf-bot","version":"1.0.0","main":"bf-bot.js"}' > package.json
npm install --no-audit --no-fund @whiskeysockets/baileys qrcode-terminal 2>&1 | tail -2

echo "=== [6/6] Bot instalado. Sinal para o agente:"
echo "SETUP-OK node=$(node -v)" > /sdcard/bf-bot-setup-status.txt 2>/dev/null || echo "SETUP-OK node=$(node -v)" > /storage/emulated/0/bf-bot-setup-status.txt
echo ""
echo "PRONTO! Pode fechar o Termux se quiser — o agente controla o resto via ADB."
