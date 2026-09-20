#!/data/data/com.termux/files/usr/bin/bash
# 03-install-debian.sh — instala rootfs Debian e roda setup interno
M=$HOME/.bot-logs/markers.txt
L=$HOME/.bot-logs/install.log
proot-distro install debian >> $L 2>&1 && {
  echo "[OK] debian-rootfs" >> $M
  proot-distro login debian -- bash /sdcard/phone-stack/03b-debian.sh
} || echo "[FAIL] debian-rootfs" >> $M
