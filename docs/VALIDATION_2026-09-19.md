# Evidência física: instalação da 0.3.0 por atualização e validação visual do dono

Registrado em 19/09/2026 a partir das 15:12 (horário local). Este é um registro de validação
física no aparelho de uso do dono, passo 1 do plano (`docs/plano/plano.md`). Não é declaração
de produto comercial pronto.

## Ambiente e aparelho

- Aparelho: Xiaomi 2311DRK48G (duchamp_global), serial `JFI7EMC6JJHULFXW`, estado `device`
  (autorizado). `adb devices -l` mostrou **exatamente um** aparelho antes da instalação.
- ADB: `C:/Users/Gabriel/Documents/android_RN14/android/platform-tools/adb.exe`.
- Nenhum uso de `connectedDebugAndroidTest`, `uninstall`, `pm clear` ou reset de dados,
  conforme regra do projeto para o aparelho de uso.

## Proveniência do APK

Arquivo: `android-app/build/outputs/apk/debug/android-app-debug.apk` (build de 18/09/2026 06:10,
presente no ambiente isolado desta sessão).

- `aapt dump badging`: `com.barberflow.app`, versionCode 4, versionName 0.3.0, minSdk 26,
  targetSdk 35.
- SHA-256: `DD0BAEAB3512A994B486A9D7BBC11E1D7CEAC8A31013E43F792C3DAA4AC24E27`.
- **Divergência honesta de hash**: `PROXIMO-PASSO.md` documentava
  `EC47649576EADBDA96848075BD524629E65EB72101063CD1BDDAD4115005A3FD` para o artefato de 18/09.
  O artefato original (pasta `Documents/Codex/...`, desativada) não existe mais para comparação
  byte a byte. Verificações independentes no binário atual confirmam consistência com a build
  da 0.3.0: versão correta pelo `aapt`, certificado debug válido pelo `apksigner` (CN=Android
  Debug, SHA-256 do certificado `0FC815BE45F03B7A258A8A905CC5B140EEF03B75CBC859F095CA5CE31BB8FB39`)
  e as strings da correção da pendência 4 presentes em `classes7.dex` ("Perfeito! Vamos agendar
  um horário.", "Boa escolha! Agora o profissional.", "Nenhum serviço disponível no momento.
  Digite atendente para pedir ajuda ou menu para voltar."), com a string antiga ("Qual serviço
  você gostaria de fazer?") ausente. O commit da correção (`eb77daf`, 18/09 06:11) sela o
  código que a build das 06:10 continha.

## Instalação e preservação de dados

- Antes: app instalado com versionCode 3 / versionName 0.2.1,
  `firstInstallTime=2026-09-16 21:10:49`.
- Comando: `adb install -r android-app-debug.apk` → `Success` (Streamed Install), 15:18:02.
- Depois: versionCode 4 / versionName 0.3.0, `lastUpdateTime=2026-09-19 15:18:02`,
  **`firstInstallTime` intacto em 2026-09-16 21:10:49** — o app não foi desinstalado em
  momento algum; dados locais (Room) permanecem no aparelho.
- Abertura por `adb shell am start -n com.barberflow.app/.MainActivity`: tela de entrada com o
  cartão "Entre na sua conta", aviso honesto de APK sem servidor configurado (build local, sem
  variáveis `BARBER_FLOW_*`) e a opção "Continuar com agenda local" — conforme desenhado para
  a 0.3.0.

## Confirmação do dono (19/09/2026, ~15:19–15:28)

O dono operou o aparelho e relatou, após navegar pela agenda com a conta local: **"aparentemente
os dados estão lá, tá tudo certo"** — catálogo, expediente e registros preservados após a
atualização, e validação visual da UI sem defeitos apontados. Print da tela de entrada anexado
pelo dono na sessão.

## Pendência remanescente do passo 1

- Confirmação visual pelo dono do conserto da mensagem de seleção de serviço duplicada em fluxo
  de reserva (simulador ou conversa real): a correção está comprovada no binário (strings
  acima) e nos 4 testes de `PromptDefectsTest`, mas o passo 1 exige a confirmação do dono no
  fluxo de reserva. Templates já editados pelo dono não devem ser alterados.
- Itens de borda (rotação, fonte ampliada, teclado) foram cobertos pela declaração geral do
  dono ("tudo certo"); defeitos que aparecerem em uso normal devem ser registrados como novos
  achados.

## Estado do passo 1

Instalação, preservação de dados e validação visual da UI: **confirmados com evidência datada**.
Passo 1 permanece **em andamento** apenas até a confirmação do dono no fluxo de reserva
(mensagem duplicada). Nenhuma integração à `main`, nenhum deploy, nenhuma cobrança e nenhuma
mensagem real enviada nesta etapa.

## Diagnóstico: ausência de resposta no WhatsApp (19/09 ~15:31)

Mensagem de teste do dono ("opa, quero cortar o cabelo", 15:31:59, chat do WhatsApp pessoal
com o número comercial) não recebeu resposta após a atualização. Investigação com evidências
do aparelho (dumpsys, run-as leitura-only, logcat, código-fonte):

1. **Causa imediata — listener não religado após a atualização.** A notificação do
   `com.whatsapp.w4b` foi postada pelo sistema às 15:31:59 (confirmada em
   `dumpsys notification --noredact`, com botão "Responder"), o acesso a notificações seguia
   habilitado nas configurações, mas o `WhatsAppNotificationService` **não estava vinculado**
   (`dumpsys activity services` vazio): o Android/MIUI não reconectou o listener após o
   `install -r` das 15:18. Prova de não entrega: banco Room sem escrita desde 16/09 22:06
   (mtime do `.db`/`.wal`) e `messaging_safety.xml` sem alteração desde 16/09 22:03 — ou seja,
   o diagnóstico "Notificação sem metadados seguros" registrado é antigo, da sessão de testes
   de 16/09, e nenhuma notificação chegou ao app depois disso.
2. **Causa estrutural — build local sem chaves públicas de licença.** Este APK foi compilado
   sem `.env`: `BARBER_FLOW_LICENSE_KEYS_JSON` vazio faz `publicKeys()` retornar mapa vazio e
   o `LicenseVerifier` rejeita qualquer licença em cache ("Untrusted key"), mantendo
   `automationAllowed=false`; sem `BARBER_FLOW_SUPABASE_URL` também não há login. Assim, mesmo
   com o listener vinculado, a automação operacional permanece pausada por design
   ("Null is a rejected cache. Callers must keep automation paused"). Prefs do aparelho
   confirmam estado saudável do restante: `paused=false`, `operational=true`,
   `op_failures=0`.

Ações executadas (reversíveis, sem perda de dados): religar o acesso de listener via
`cmd notification disallow_listener` + `allow_listener` (estado final idêntico ao anterior:
permitido). `dumpsys activity services` passou a mostrar o `ServiceRecord`/`ConnectionRecord`
do `WhatsAppNotificationService` vinculados. O sistema não repassa notificações antigas a um
listener recém-conectado; o teste de entrega exige mensagem nova.

Regras extraídas para próximas atualizações: (a) após **todo** `adb install -r`, verificar o
rebind do listener (`dumpsys activity services com.barberflow.app`); se ausente, religar o
acesso por ADB ou manualmente nas configurações; (b) automação real do WhatsApp exige build
configurado com os valores públicos `BARBER_FLOW_SUPABASE_URL`,
`BARBER_FLOW_PUBLIC_SUPABASE_KEY` e `BARBER_FLOW_LICENSE_KEYS_JSON` — somente valores
públicos/publishables vão no APK; segredos continuam fora.

O histórico da conversa do dono exibindo a pergunta duplicada é anterior à atualização
(mensagens de 16/09); o conserto da pendência 4 só se aplica a mensagens novas e pode ser
confirmado no painel **Simulador** do app, que roda o mesmo coordenador sem gate de licença
(`ConversationPanel` cria `PersistentConversationCoordinator(db)` diretamente).
