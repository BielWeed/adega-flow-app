#!/data/data/com.termux/files/usr/bin/bash
# 00-status.sh — gate universal: imprime estado de tudo no Termux
echo ===== STATUS $(date +%H:%M:%S) =====
if [ -f $HOME/.bot-logs/bot.pid ]; then
  PID=$(cat $HOME/.bot-logs/bot.pid)
  [ -d /proc/$PID ] && echo BOT_RUNNING pid=$PID || echo BOT_DEAD
  tail -n 4 $HOME/.bot-logs/bot.log 2>/dev/null
else echo SEM_BOT_DETACHED; fi
echo --- node processos ---
ps -A -o PID,NAME 2>/dev/null | grep -E "node" | head -3
echo --- rootfs debian ---
ls $PREFIX/var/lib/proot-distro/installed-rootfs/ 2>/dev/null || echo SEM_DEBIAN
echo ===== FIM =====
