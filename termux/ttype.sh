#!/bin/bash
# ttype.sh — digita um comando no Termux via ADB SEM mangling de caminhos (MSYS).
# Uso: bash ttype.sh "comando completo com espaços"   [-n = sem Enter]
ADB="C:/Users/Gabriel/Documents/android_RN14/android/platform-tools/adb.exe"
P=192.168.1.188:5555
NOENTER=0
if [ "$1" = "-n" ]; then NOENTER=1; shift; fi
CMD="$*"
"$ADB" -s $P shell am start -n com.termux/.app.TermuxActivity >/dev/null 2>&1
sleep 2
# digita palavra por palavra (espaço via keyevent 62) com conversão de caminho DESLIGADA
FIRST=1
for w in $CMD; do
  [ $FIRST -eq 0 ] && MSYS_NO_PATHCONV=1 "$ADB" -s $P shell input keyevent 62
  MSYS_NO_PATHCONV=1 "$ADB" -s $P shell input text "$w"
  FIRST=0
done
[ $NOENTER -eq 0 ] && MSYS_NO_PATHCONV=1 "$ADB" -s $P shell input keyevent 66
echo "[$(date +%H:%M:%S)] digitado: $CMD"
