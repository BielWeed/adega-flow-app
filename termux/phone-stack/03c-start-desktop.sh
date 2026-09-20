#!/data/data/com.termux/files/usr/bin/bash
# 03c-start-desktop.sh — sobe X (termux-x11) + XFCE (Debian proot), detached
mkdir -p $HOME/.bot-logs
termux-wake-lock 2>/dev/null
export XDG_RUNTIME_DIR=$PREFIX/tmp
nohup termux-x11 :0 > $HOME/.bot-logs/x11.log 2>&1 < /dev/null &
sleep 4
nohup proot-distro login debian --shared-tmp --user xfce-user -- \
  env DISPLAY=:0 LANG=C.UTF-8 dbus-launch --exit-with-session startxfce4 \
  >> $HOME/.bot-logs/desktop.log 2>&1 < /dev/null &
sleep 8
echo == desktop ==
pgrep -af "termux-x11|startxfce4" | head -4
tail -n 4 $HOME/.bot-logs/desktop.log
echo DESKTOP_LANCADO
