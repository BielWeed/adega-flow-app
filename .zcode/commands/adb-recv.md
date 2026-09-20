---
description: Reconecta o celular (USB ou Wi-Fi adb connect IP:5555) e valida exatamente 1 dispositivo
argument-hint: [IP do celular, opcional]
---

Converse exclusivamente em português do Brasil.

1. `source scripts/adb/_env.sh && adbc devices -l`
2. Se já houver exatamente 1 dispositivo (e sem ADB_SERIAL definido):
   `dizer "celular conectado"` e fim.
3. Se 0 dispositivos:
   - Se $ARGUMENTS contém um IP: `adbc connect <IP>:5555` (porta 5555 sempre),
     revalide `adbc devices -l`; se ainda 0, narre "não consegui reconectar"
     e oriente: desbloquear o celular, conferir cabo/porta e "Depuração USB".
   - Sem IP: pergunte o IP (Configurações → Wi-Fi → detalhes da rede) ou peça
     para conferir o cabo USB, e repita o passo 3.
4. Se 2+ dispositivos (ex.: USB + Wi-Fi simultâneos do mesmo celular):
   oriente desconectar um transporte (ex.: `adbc disconnect <ip>:5555`) ou
   exportar `ADB_SERIAL=<serial>` para fixar qual usar — NUNCA aja com 2.
   Revalide e narre o resultado.
