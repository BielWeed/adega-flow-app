#!/data/data/com.termux/files/usr/bin/bash
# 01-start-bot.sh — bot Baileys detached (nohup+setsid) com wake-lock
mkdir -p $HOME/.bot-logs
termux-wake-lock 2>/dev/null
cd $HOME/bf-bot || { echo ERRO_SEM_BF_BOT; exit 1; }
OLD=$(cat $HOME/.bot-logs/bot.pid 2>/dev/null)
[ -n "$OLD" ] && kill "$OLD" 2>/dev/null && sleep 2
nohup setsid node bf-bot.js >> $HOME/.bot-logs/bot.log 2>&1 < /dev/null &
echo $! > $HOME/.bot-logs/bot.pid
sleep 4
PID=$(cat $HOME/.bot-logs/bot.pid)
if [ -d /proc/$PID ]; then echo BOT_RUNNING pid=$PID; else echo BOT_FAILED; fi
tail -n 5 $HOME/.bot-logs/bot.log
