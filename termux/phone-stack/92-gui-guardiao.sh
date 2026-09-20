#!/data/data/com.termux/files/usr/bin/bash
# 92-gui-guardiao.sh — reergue VNC+noVNC+ZCode e agenda auto-recuperação
mkdir -p $HOME/.bot-logs
termux-wake-lock 2>/dev/null
# 1) conserto imediato
bash /sdcard/phone-stack/91-gui-fix.sh >> $HOME/.bot-logs/guardiao.log 2>&1
sleep 3
bash /sdcard/phone-stack/04b-run-zcode.sh >> $HOME/.bot-logs/guardiao.log 2>&1
# 2) vigia permanente: a cada 60s, se a porta 6080 morrer, reergue GUI+ZCode
cat > $HOME/guardiao.sh <<'GEOF'
#!/data/data/com.termux/files/usr/bin/bash
while true; do
  if ! proot-distro login debian -- bash -c "ss -tln 2>/dev/null | grep -q ':6080'"; then
    echo "[$(date +%H:%M)] GUI caiu - reerguendo" >> $HOME/.bot-logs/guardiao.log
    bash /sdcard/phone-stack/91-gui-fix.sh >> $HOME/.bot-logs/guardiao.log 2>&1
    sleep 5
    bash /sdcard/phone-stack/04b-run-zcode.sh >> $HOME/.bot-logs/guardiao.log 2>&1
  fi
  sleep 60
done
GEOF
chmod +x $HOME/guardiao.sh
# vigia no boot do Termux para sempre
mkdir -p $HOME/.termux/boot
cp $HOME/guardiao.sh $HOME/.termux/boot/guardiao.sh
cp /sdcard/phone-stack/01-start-bot.sh $HOME/.termux/boot/start-bot.sh 2>/dev/null
# 3) vigia detached rodando agora
nohup setsid $HOME/guardiao.sh > /dev/null 2>&1 < /dev/null &
sleep 5
proot-distro login debian -- bash -c "ss -tln | grep -E '5901|6080' | head -2"
echo GUARDIAO_ATIVO
