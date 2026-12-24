#!/usr/bin/env bash
# Mede se cada aviso da Adega toca, sai baixo ou sai mudo. Uso: medir.sh <velha|nova> <api>
QUAL=$1; API=$2; P=com.adegaflow.app; A="adb -s emulator-5554"; mkdir -p saida; RUIM=0; LOG=saida/alertas.log
sh() { $A shell "$@" < /dev/null | tr -d '\r'; }
nota() { echo "$*" | tee -a saida/resumo.txt; }
liga() { timeout 300 $A wait-for-device; for i in $(seq 1 120); do [ "$(sh getprop sys.boot_completed)" = 1 ] && return; sleep 2; done; }
liga; [ "$(sh getprop ro.build.version.sdk)" = "$API" ] || { nota "FALHOU: API errada"; exit 1; }
nota "Adega $QUAL no Android $(sh getprop ro.build.version.release) (API $API)"
$A install -r app.apk | tail -1; sh pm grant $P android.permission.POST_NOTIFICATIONS; sh dumpsys deviceidle whitelist +$P > /dev/null
sh settings put system notification_cooldown_enabled 1; sh settings put system notification_cooldown_all 1; sh svc power stayon true
$A logcat -G 8M; $A logcat -v epoch -b events -s notification_alert < /dev/null > $LOG 2>&1 & CAP=$!
sh monkey -p $P -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1; sleep 15
manda() { sh "am broadcast -f 32 -n $P/com.barberflow.app.messaging.MedirSomReceiver --es o $1 --es id $2" | grep -o 'data=.*'; }
manda fixo f; sleep 3; sh input keyevent 3; sleep 3
sh dumpsys notification --noredact > saida/bandeja-0.txt; if grep -q "id=7102" saida/bandeja-0.txt; then nota "aviso fixo do robo na bandeja: sim"; else nota "FALHOU: sem o aviso fixo do robo"; RUIM=1; fi
# Nos primeiros minutos depois de ligar o Android nao abaixa avisos: medir ali daria resultado falso.
while [ "$(sh cat /proc/uptime | cut -d. -f1)" -lt 330 ]; do sleep 5; done
# caso ROTULO O_QUE ID CHAVE ESPERADO_NA_NOVA
caso() {
  local n l r v i; n=$(wc -l < $LOG); r=$(manda $2 $3)
  for i in $(seq 1 24); do l=$(tail -n +$((n+1)) $LOG | tr -d '\r' | grep -F "$4" | head -1); [ -n "$l" ] && break; sleep 0.5; done
  if [ -z "$l" ]; then v="SEM LINHA"; else
    IFS=, read -r _ BUZZ BEEP BLINK EST MOT <<< "$(echo "$l" | sed 's/.*\[//; s/\].*//')"
    if [ "$BEEP" != 1 ]; then v="MUDO (motivo ${MOT:--})"; elif [ "$EST" = 1 ]; then v=BAIXO; else v=NORMAL; fi; fi
  sleep 1; sh dumpsys notification --noredact > saida/ultima.txt; grep -qF "$4" saida/ultima.txt; [ $? = 0 ] && b=sim || b=NAO
  nota "$1: $v | na bandeja: $b | $r"
  if [ "$QUAL" = nova ]; then case "$v" in $5*) ;; *) nota "  FALHOU: esperado $5"; RUIM=1;; esac; [ $b = sim ] || { nota "  FALHOU: sumiu da bandeja"; RUIM=1; }; fi
}
caso "1. primeiro pedido" pedido a1 "|7106|novo:a1|" NORMAL
sleep 30; caso "2. pedido 30 s depois" pedido a2 "|7106|novo:a2|" NORMAL
sleep 5; caso "3. pedido 5 s depois" pedido a3 "|7106|novo:a3|" NORMAL
sleep 75; caso "4. cliente pediu a loja, com pedidos na bandeja" loja c1 "|7105|c1|" NORMAL
sleep 30; caso "5. pedido depois do aviso da loja" pedido a4 "|7106|novo:a4|" NORMAL
sleep 5; caso "6. aviso repetido da loja, sem som de proposito" lojamuda c2 "|7105|c2|" MUDO
sleep 75; caso "7. pedido cancelado, com outros na bandeja" cancelado a1 "|7106|cancelado:a1|" NORMAL
for z in priority alarms; do sh cmd notification set_dnd $z; sleep 75; nota "nao perturbe ($z): zen_mode=$(sh settings get global zen_mode)"; caso "8. pedido com nao perturbe ($z)" pedido z$z "|7106|novo:z$z|" MUDO; done
sh cmd notification set_dnd off; sleep 75; caso "9. pedido com nao perturbe desligado de novo" pedido a5 "|7106|novo:a5|" NORMAL
sh dumpsys notification --noredact > saida/bandeja-fim.txt; sh cmd statusbar expand-notifications; sleep 3; $A exec-out screencap -p > saida/bandeja.png
sh logcat -d -b crash | grep -q "$P" && { nota "FALHOU: o aplicativo caiu"; RUIM=1; }
kill $CAP; [ $RUIM = 0 ] && nota "FIM sem falha" || nota "FIM COM FALHA"; cat saida/resumo.txt >> "$GITHUB_STEP_SUMMARY"; exit $RUIM
