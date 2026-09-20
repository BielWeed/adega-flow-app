#!/data/data/com.termux/files/usr/bin/bash
# 93-full-rebuild.sh — reconstrucao total: bot Baileys + Debian GUI + ZCode
M=$HOME/.bot-logs/markers.txt
L=$HOME/.bot-logs/rebuild.log
mkdir -p $HOME/.bot-logs $HOME/bf-bot
termux-wake-lock 2>/dev/null

echo "[FASE-BOT] instalando baileys..." >> $M
cd $HOME/bf-bot
[ -f bf-bot.js ] || cp /sdcard/bf-bot/bf-bot.js .
[ -f package.json ] || echo '{"name":"bf-bot","version":"1.0.0","main":"bf-bot.js"}' > package.json
npm install --no-audit --no-fund @whiskeysockets/baileys qrcode-terminal >> $L 2>&1 && echo "[OK] baileys" >> $M || echo "[FAIL] baileys" >> $M

echo "[FASE-DEBIAN] proot-distro + debian + xfce + vnc..." >> $M
bash /sdcard/phone-stack/10-install-linux.sh >> $L 2>&1

echo "[FASE-ZCODE] baixando e instalando zcode arm64..." >> $M
proot-distro login debian -- bash /sdcard/phone-stack/04-install-zcode.sh >> $L 2>&1

echo "[FASE-GUI] subindo vnc + novnc + zcode..." >> $M
bash /sdcard/phone-stack/12-start-gui.sh >> $L 2>&1
sleep 5
bash /sdcard/phone-stack/04b-run-zcode.sh >> $L 2>&1

echo "ALL_DONE_REBUILD" >> $M
tail -8 $M
