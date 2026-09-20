#!/data/data/com.termux/files/usr/bin/bash
# 91-gui-fix.sh — mata VNC velho, limpa locks e sobe SEM senha
nohup proot-distro login debian -- bash -c '
  pkill -9 -f Xvnc 2>/dev/null; pkill -9 -f websockify 2>/dev/null; sleep 2
  rm -f /tmp/.X1-lock /tmp/.X11-unix/X1 /home/xfce-user/.vnc/*:1.pid 2>/dev/null
  su - xfce-user -c "vncserver :1 -geometry 1280x800 -localhost yes -SecurityTypes None -IdleTimeout 0" >> /root/gui.log 2>&1
  sleep 2
  su - xfce-user -c "nohup websockify --web=/usr/share/novnc 6080 localhost:5901 >> /root/gui.log 2>&1 &"
  sleep 2; ss -tln | grep -E "5901|6080"
' > /dev/null 2>&1 < /dev/null &
sleep 18
proot-distro login debian -- bash -c 'ss -tln | grep -E "5901|6080" | head -2'
echo GUI_FIX_OK
