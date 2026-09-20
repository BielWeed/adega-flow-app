#!/data/data/com.termux/files/usr/bin/bash
# 90-rebuild.sh — reinstala node+proot-distro e verifica rootfs/bot
M=$HOME/.bot-logs/markers.txt
L=$HOME/.bot-logs/rebuild.log
mkdir -p $HOME/.bot-logs
pkg install -y nodejs-lts proot-distro >> $L 2>&1 && echo "[OK] reinstall-node-proot" >> $M || echo "[FAIL] reinstall" >> $M
echo == binarios ==
command -v node proot-distro
echo == rootfs ==
ls $PREFIX/var/lib/proot-distro/installed-rootfs/ 2>/dev/null || echo SEM_ROOTFS
echo == bot dir ==
ls $HOME/bf-bot/bf-bot.js 2>/dev/null || echo SEM_BOT_DIR
echo REBUILD_CHECK_OK
