# Receitas testadas — adb-copiloto
Todo bloco de shell começa com: `source scripts/adb/_env.sh && garantir_1_dispositivo`.
Formato de cada receita: Objetivo / Pré-requisitos / Comandos / Verificação de sucesso / Fallback.

## R0 — Pré-voo e reconexão
- Objetivo: exatamente 1 aparelho acessível.
- Comandos: `adbc devices -l` | sem fio: `adbc connect <IP>:5555` (o IP muda a cada reboot do celular).
- Verificação: `adb devices` lista 1 linha com estado `device`.
- Fallback: `/adb-recv`; NUNCA agir com 0 ou 2+ (com 2, exportar ADB_SERIAL ou desconectar um transporte: `adbc disconnect <ip>:5555`).

## R1 — VER (capturar e entender a tela)
- Comandos: `ver <tag>` → gera `.adb/ver/<tag>.png|.xml|.idx|.txt|.foco`.
- Verificação: PNG > 0 bytes lido VISUALMENTE + TXT numerado + `.foco` na janela esperada.
- Fallback: dump falhou (animação)? ver.sh já tenta 5x; se ainda falhar, decida pelo screenshot (canal visual) — e `"$ADB_CMD" shell input keyevent 111` fecha teclado/diálogo que atrapalhe.

## R2 — Abrir o app do projeto
- Comandos: `"$ADB_CMD" shell am start -n "$MAIN"`
- Verificação: `.foco` contém `com.barberflow.app`; R1 mostra a tela inicial.
- Fallback: `"$ADB_CMD" shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1`.

## R3 — Toque seguro
- Por índice do último snapshot: `tocar_idx 3` (elemento `[3]` do TXT mais recente).
- Por coordenada do dump ATUAL: `X,Y=$(centro "(x1,y1)-(x2,y2)")` e `tocar $X $Y`.
- Verificação: VER seguinte mostra o efeito. Fallback: nada mudou? re-VER, recalcular, máx. 2 retentativas. NUNCA tap cego em cadeia (antipadrão A1).

## R4 — Digitar texto (anti-corrupção em campos Compose)
- Pré-requisito: campo focado (VER confirmou).
- Comandos: `"$ADB_CMD" shell input text "texto%scom%sespacios"` — espaço é SEMPRE `%s`; aspas duplas obrigatórias; caracteres proibidos: `& < > ; " ' ( ) * \` — reescrever sem eles ou digitar em trechos; em Compose, digitar em TREÇOS CURTOS com VER entre eles.
- Preferencial (com acentos, atômico): se o ADBKeyboard estiver instalado e ativo (`ime set com.android.adbkeyboard/.AdbIME`): `"$ADB_CMD" shell am broadcast -a ADB_INPUT_TEXT --es msg 'Texto com acentos'`.
- Verificação: VER mostra o texto exato no campo (comparar trecho por trecho).
- Fallback: sobra/falta de char → `keyevent 123` (fim) + `keyevent 67` (del) por caractere; PROIBIDO apagar tudo e redigitar em rajada (foi o que corrompeu o campo na demo).

## R5 — Enviar mensagem no WhatsApp (receita principal)
- Pré-requisitos: conversa aberta ("Ikcous" no pessoal; bot roda no `com.whatsapp.w4b`).
- Ciclo: VER → tocar campo de mensagem → `input text` (R4) → `keyevent 111` (ESC fecha teclado) → VER → tocar botão ENVIAR (ENTER/66 NÃO envia).
- Verificação: campo vazio + a mensagem no fim da conversa (VER final).
- Fallback: botão enviar sumiu? tocar o campo de novo e repetir; máx. 3 ciclos.

## R6 — Teclas utilitárias
- 67 = del | 123 = fim da linha | 111 = ESC (fechar teclado/diálogo) | 66 = ENTER (só onde ENTER confirma, ex.: busca do WhatsApp — NUNCA para enviar mensagem).

## R7 — Reativar listener de notificações do projeto
- Comandos: `"$ADB_CMD" shell cmd notification disallow_listener "$LISTENER"`; sleep 2; `"$ADB_CMD" shell cmd notification allow_listener "$LISTENER"`
- Verificação: `"$ADB_CMD" shell settings get secure enabled_notification_listeners` contém `com.barberflow.app/...WhatsAppNotificationService` E `dumpsys activity services com.barberflow.app` mostra `ServiceRecord`.
- Nota: às vezes o primeiro ciclo não rebinda na HyperOS — repetir uma vez (confiado em 20/09).

## R8 — Instalar o APK debug do projeto
- Comandos: `bash scripts/install-debug-apk.sh` (já exige 1 dispositivo e usa `install -r`).
- Verificação: `dumpsys package com.barberflow.app | grep -m1 versionName` + R2 abre a versão nova + `firstInstallTime` intacto.
- Fallback: falha de assinatura → relatar ao dono. PROIBIDO resolver com uninstall.

## R9 — Reabrir app após atualização (regra do listener)
- Após TODO `install -r`: R2 + verificar listener (dumpsys) → se 0 ServiceRecord: R7. Documentado em docs/VALIDATION_2026-09-19.md.
