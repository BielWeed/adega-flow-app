#!/usr/bin/env bash
# Instala a versao anterior, grava dados inventados, atualiza por cima e confere que nada se perdeu e que o app abre.
. ./versoes.sh
export PATH="$ANDROID_HOME/platform-tools:$PATH"
P=com.adegaflow.app; RUIM=0; TABELAS="messaging_bindings categories products product_variants neighborhoods clients orders order_items"
a() { adb -s emulator-5580 "$@"; }
sh() { a shell "$@" | tr -d '\r'; }
foto() { a exec-out screencap -p > "saida/$1.png"; }
tela() { sh uiautomator dump /sdcard/u.xml > /dev/null 2>&1; sh cat /sdcard/u.xml; }
textos() { tela | grep -oE '(text|content-desc)="[^"]+"' | sed -E 's/^(text|content-desc)=//' | sort -u; }
toca_desc() { B=$(tela | grep -o "content-desc=\"$1\"[^>]*bounds=\"[^\"]*\"" | tail -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' '); set -- $B; if [ -z "$4" ]; then return 1; fi; sh input tap $((($1+$3)/2)) $((($2+$4)/2)); sleep 4; }
toca() { NOME="$1"; B=$(tela | grep -o "text=\"$NOME\"[^>]*bounds=\"[^\"]*\"" | tail -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' '); set -- $B; if [ -z "$4" ]; then toca_desc "$NOME" || echo "nao achei"; return; fi; sh input tap $((($1+$3)/2)) $((($2+$4)/2)); sleep 4; }
abre() { sh monkey -p $P -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1; sleep "${1:-12}"; }
versao() { sh dumpsys package $P | grep -m1 versionName | tr -d ' '; }
sql() { sh "sqlite3 $BANCO '$1'"; }
# bairros por coluna: a 0.4.54 acrescenta isPickup no fim da linha, conferida a parte.
copia() { for t in $TABELAS; do echo "# $t"; C="*"; O=id; [ "$t" = messaging_bindings ] && O=conversationId; [ "$t" = neighborhoods ] && C="id,name,deliveryFeeCents,sortOrder,active"; sql "select $C from $t order by $O"; done; }
conta() { for t in $TABELAS; do echo -n "$t=$(sql "select count(*) from $t" | tail -1) "; done; echo; }
confere() { if [ "$2" = "$3" ]; then echo "CERTO $1: $2"; else echo "ERRADO $1: veio '$2', esperado '$3'"; RUIM=1; fi; }
tem() { T=$(textos); if echo "$T" | grep -qF "$2"; then echo "CERTO $1: aparece '$2'"; else echo "ERRADO $1: falta '$2'"; RUIM=1; echo "$T" | head -40; fi; }
telas() { toca "Pedidos"; foto "$1-pedidos"; tem "$1 pedidos" "Ana Paula"; toca "Cardápio"; foto "$1-cardapio"; tem "$1 cardapio" "Ensaio"; toca "Clientes"; foto "$1-clientes"; tem "$1 clientes" "Marcos Silva"; toca "Adega"; foto "$1-adega"; }

timeout 300 adb -s emulator-5580 wait-for-device
for i in $(seq 1 120); do [ "$(sh getprop sys.boot_completed 2>/dev/null)" = 1 ] && break; sleep 3; done
confere "celular ligado" "$(sh getprop sys.boot_completed)" 1
[ $RUIM = 0 ] || { echo "PARE: sem celular simulado"; exit 1; }
sleep 15; a root > /dev/null; sleep 5; a wait-for-device
a install apk/velho/android-app-release.apk | tail -1
confere "versao antiga" "$(versao)" "versionName=$VELHA"
abre 20; foto 1-aberto; echo "== primeira tela"; textos | head -40
echo "== dados na versao antiga"
sh ls /data/data/$P/databases
sh am force-stop $P; sleep 2
for f in $(sh ls /data/data/$P/databases | grep '\.db$'); do B=/data/data/$P/databases/$f; if sh "sqlite3 $B .tables" | grep -q order_items; then BANCO=$B; fi; done
echo "banco $BANCO"; DONO=$(sh stat -c %u:%g "$BANCO")
sed "s/AGORA/$(sh date +%s)000/g" dados.sql > /tmp/dados.sql; a push /tmp/dados.sql /data/local/tmp/dados.sql > /dev/null
sh "sqlite3 $BANCO < /data/local/tmp/dados.sql"
sh "chown $DONO /data/data/$P/databases/*; restorecon -R /data/data/$P/databases"
abre 15; telas 2-antes
sh am force-stop $P; sleep 2
ANTES=$(conta); copia > saida/antes.txt; echo "antes $ANTES"
confere "pedidos de ensaio gravados" "$(sql 'select count(*) from orders where orderNumber > 9000')" 3
echo "== atualizacao por cima"
a logcat -c; a logcat -b crash -c
a install -r apk/novo/android-app-release.apk | tail -1
confere "versao nova" "$(versao)" "versionName=$NOVA"
abre 20; telas 3-depois
echo "== fechar e abrir de novo"
sh am force-stop $P; abre 12; telas 4-reaberto
sh am force-stop $P; sleep 2
confere "linhas do banco" "$(conta)" "$ANTES"
copia > saida/depois.txt
if [ -s saida/antes.txt ] && cmp -s saida/antes.txt saida/depois.txt; then echo "CERTO conteudo identico: $(wc -l < saida/antes.txt) linhas"; else echo "ERRADO conteudo mudou"; diff saida/antes.txt saida/depois.txt | head -20; RUIM=1; fi
confere "banco na versao 6" "$(sql 'pragma user_version')" 6
confere "a retirada continua marcada, so nela" "$(sql 'select id from neighborhoods where isPickup <> 0')" ens-n2
confere "banco integro" "$(sql 'pragma integrity_check')" ok
echo "== pessoas sem cadastro: a pagina nova e o Bloquear (depois de conferir o conteudo)"
abre 12; toca "Clientes"; foto 7-lista; tem "cartao" "Pessoas sem cadastro"; tem "contagem do cartao" "2 escreveram no WhatsApp"
toca "Pessoas sem cadastro"; foto 7-pagina; tem "pagina" "Beatriz Ensaio"; tem "pagina" "Caio Ensaio"
toca_desc "Bloquear Beatriz Ensaio"; foto 7-pergunta; tem "pergunta antes" "Bloquear Beatriz Ensaio?"
confere "ainda nao bloqueou" "$(sql 'select count(*) from messaging_bindings where blocked = 1')" 1
toca "Bloquear"; foto 7-bloqueada; sh am force-stop $P; sleep 2
confere "bloqueou so ela" "$(sql 'select conversationId from messaging_bindings where blocked = 1 order by conversationId' | tr '\n' ' ')" "wa:ens-b1 wa:ens-b3 "
echo "== conversa com o robo de teste, loja aberta (20h30 em Sao Paulo)"
sh settings put global auto_time 0; sh date 010223302027 > /dev/null
fala() { toca "Digite sua mensagem"; sh input text "$1"; sleep 2; sh input keyevent 4; sleep 2; toca "Enviar"; sleep 3; }
abre 12; toca "Adega"; for i in 1 2 3 4 5 6; do sh input swipe 540 1700 540 500 300; sleep 1; done
toca "Testar o robô"; fala Oi; tem "robo cumprimenta" "te chamar"; fala "sao%sdois"; foto 5-nome-errado; tem "sao dois nao virou nome" "não peguei seu nome"; fala Lucas; tem "nome certo" "Prazer, Lucas"; fala 1; foto 5-robo-menu
fala "heineken%s0,0"; foto 6-robo-busca; tem "robo procura 0,0" "Heineken"; textos | head -40
confere "travamentos" "$(a logcat -d -b crash | grep -c "$P")" 0
confere "congelamentos" "$(a logcat -d | grep -c "ANR in $P")" 0
[ $RUIM = 0 ] && echo "ENSAIO PASSOU" || echo "ENSAIO COM ERRO"
exit $RUIM
