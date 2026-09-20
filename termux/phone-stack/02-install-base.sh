#!/data/data/com.termux/files/usr/bin/bash
# 02-install-base.sh — x11-repo + termux-x11-nightly + proot-distro
M=$HOME/.bot-logs/markers.txt
L=$HOME/.bot-logs/install.log
mkdir -p $HOME/.bot-logs
pkg install -y x11-repo >> $L 2>&1 && echo "[OK] x11-repo" >> $M || echo "[FAIL] x11-repo" >> $M
pkg install -y termux-x11-nightly >> $L 2>&1 && echo "[OK] termux-x11-nightly" >> $M || echo "[FAIL] termux-x11-nightly" >> $M
pkg install -y proot-distro >> $L 2>&1 && echo "[OK] proot-distro" >> $M || echo "[FAIL] proot-distro" >> $M
echo "ALL_DONE_F2" >> $M
tail -6 $M
