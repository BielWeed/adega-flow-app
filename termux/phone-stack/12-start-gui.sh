#!/data/data/com.termux/files/usr/bin/bash
# 12-start-gui.sh v2 — sobe VNC SEM senha (localhost only) + noVNC
mkdir -p $HOME/.bot-logs
termux-wake-lock 2>/dev/null
nohup proot-distro login debian -- bash -c ' 
pkill -f Xvnc 2>/dev/null; pkill -f websockify 2>/dev/null; sleep 1
  su - xfce-user -c "vncserver :1 -geometry 1280x800 -localhost yes -SecurityTypes None -IdleTimeout 0" >> /root/gui.log 2>&1
  su - xfce-user -c "nohup websockify --web=/usr/share/novnc 6080 localhost:5901 >> /root/gui.log 2>&1 &"
  sleep 2; ss -tln | grep -E "5901|6080"' > /dev/null 2>&1 < /dev/null &
sleep 15
echo == gui v2 ==
proot-distro login debian -- bash -c "ss -tln | grep -E \"5901|6080\" | head -2"
echo GUI_SEM_SENHA_NO_AR
