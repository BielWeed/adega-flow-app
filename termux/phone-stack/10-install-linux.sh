#!/data/data/com.termux/files/usr/bin/bash
# 10-install-linux.sh — proot-distro + Debian (rota noVNC, sem APK novo)
M=$HOME/.bot-logs/markers.txt
L=$HOME/.bot-logs/install.log
mkdir -p $HOME/.bot-logs
termux-wake-lock 2>/dev/null
pkg install -y proot-distro >> $L 2>&1 && echo "[OK] proot-distro" >> $M || { echo "[FAIL] proot-distro" >> $M; tail -4 $M; exit 1; }
proot-distro install debian >> $L 2>&1 && {
  echo "[OK] debian-rootfs" >> $M
  proot-distro login debian -- bash /sdcard/phone-stack/11-debian-novnc.sh
} || { echo "[FAIL] debian-rootfs" >> $M; tail -4 $M; }
