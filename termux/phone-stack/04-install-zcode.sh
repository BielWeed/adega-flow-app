#!/bin/bash
# 04-install-zcode.sh — DENTRO do Debian (root): baixa e instala ZCode arm64 + wrapper
M=/root/.markers
L=/root/install-zcode.log
URL=https://zcode.z.ai/linux-arm64/ZCode-3.14.0-linux-arm64.deb
cd /root
wget -c "$URL" -O /root/zcode-arm64.deb >> $L 2>&1 \
  && echo "[OK] download-zcode" >> $M || { echo "[FAIL] download-zcode" >> $M; tail -5 $L; exit 1; }
DEBIAN_FRONTEND=noninteractive apt-get install -y /root/zcode-arm64.deb >> $L 2>&1 \
  || DEBIAN_FRONTEND=noninteractive apt-get -f install -y >> $L 2>&1
cat > /usr/local/bin/start-zcode <<'EOF'
#!/bin/bash
export DISPLAY=${DISPLAY:-:0}
ZBIN="$(command -v zcode 2>/dev/null || echo /opt/ZCode/zcode)"
[ -x "$ZBIN" ] || ZBIN="$(grep -h -m1 '^Exec=' /usr/share/applications/*code*.desktop 2>/dev/null | sed 's/^Exec=//' | awk '{print $1}')"
exec "$ZBIN" --no-sandbox --ozone-platform=x11 --disable-gpu --disable-dev-shm-usage --password-store=basic "$@"
EOF
chmod 755 /usr/local/bin/start-zcode
dpkg -l 2>/dev/null | grep -i zcode | head -2
echo "[OK] zcode-instalado" >> $M
echo "ALL_DONE_F4" >> $M
tail -4 $M
