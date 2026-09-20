#!/data/data/com.termux/files/usr/bin/bash
# 04b-run-zcode.sh — lança ZCode no desktop VNC (:1)
nohup proot-distro login debian --user xfce-user -- \
  env DISPLAY=:1 LANG=C.UTF-8 HOME=/home/xfce-user /usr/local/bin/start-zcode \
  > /dev/null 2>&1 < /dev/null &
sleep 10
proot-distro login debian --user xfce-user -- bash -c "ps aux | grep -i zcode | grep -v grep | head -2"
echo ZCODE_LANCADO
