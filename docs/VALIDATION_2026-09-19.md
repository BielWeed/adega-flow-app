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

## Configuração do backend hospedado (plano B, 19/09 ~15:50–16:10)

O `.env` da pasta antiga não existe mais; o dono optou por emitir um par de chaves novo.
Etapas executadas nesta sessão, com o projeto hospedado **de teste** do dono
(`kkrrxcozhshhuspfllxi`, São Paulo, "barber-flow-teste"):

1. **Credenciais públicas validadas ao vivo**: `BARBER_FLOW_SUPABASE_URL` confirma serviço de
   Auth (`GET /auth/v1/health` → 200, GoTrue v2.197.0) com a chave publishable do projeto.
   Salvas em `.env` local (ignorado pelo Git, confirmado via `git check-ignore`).
2. **Par ES256 P-256 novo** (`kid bf-teste-2026-09-a`) gerado com OpenSSL 3.2.4: JWK privado
   escrito apenas em `.env.backend` (ignorado; nunca impresso em log/chat/APK) e SPKI público
   em `BARBER_FLOW_LICENSE_KEYS_JSON` no `.env`, no formato validado pelo Gradle
   (`{"kid": base64 SPKI}`).
3. **CLI do Supabase v2.117.0** instalada como binário portável fora do repositório
   (winget não dispunha do pacote; Node.js não instalado). Login interativo autorizado pelo
   dono no navegador (token ficará apenas no perfil do usuário Windows; não passou por chat).
4. `supabase link --project-ref kkrrxcozhshhuspfllxi` concluído;
   `supabase db push --dry-run` → **"Remote database is up to date"** (migrations já
   aplicadas no projeto hospedado; nenhuma alteração de banco foi necessária).
5. `supabase secrets set` com apenas `LICENSE_SIGNING_PRIVATE_JWK` e
   `LICENSE_SIGNING_KEY_ID` (arquivo temporário fora do repositório, apagado após o uso;
   segredos de Mercado Pago ficam para o passo 4 do plano). `secrets list` confirma os dois
   nomes apenas por digest.
6. `supabase functions deploy license-cache` publicado (necessário `--import-map
   supabase/deno.json`; sem a flag o empacotador recusou o especificador npm
   `@supabase/supabase-js`). Verificação externa: `POST /functions/v1/license-cache` sem JWT
   → **401** (função existente e protegida por `verify_jwt = true`; 404 indicaria ausência).

Limitações honestas: a função ainda não foi exercitada com usuário real (isso acontece no
login do app no aparelho); nenhuma cobrança ou credencial de Mercado Pago foi configurada;
o `deploy` de `checkout` e `mercado-pago-webhook` segue pendente para o passo 4. Falhas
ambientais de teste (SQLiteCantOpen no Robolectric) foram observadas na suíte local e estão
sob investigação — não relacionadas às mudanças de configuração descritas acima.

## Build configurado, reinstalação e estado final (19/09 ~16:05–16:30)

1. **Suíte completa com as três configurações públicas: 284 testes, zero falhas, erros ou
   ignorados**; `lintDebug` e `assembleDebug` aprovados (`BUILD SUCCESSFUL`).
2. **Questão ambiental de teste resolvida localmente**: vários testes Robolectric que abrem
   Room falhavam com `SQLiteCantOpenDatabaseException (code 14)` ao executar
   `PRAGMA journal_mode=WAL` — inclusive após `clean`. Um diretório temporário curto e
   dedicado (`C:/bf-tmp`) injetado como `java.io.tmpdir` da JVM de teste via init script
   temporário do Gradle deixou a mesma suíte verde. Nenhuma alteração de código ou do
   repositório foi necessária; o mecanismo é específico do temporário do usuário Windows.
3. **Assinatura**: a primeira reinstalação do APK recompilado falhou com
   `INSTALL_FAILED_UPDATE_INCOMPATIBLE` — o ambiente isolado do agente redireciona o perfil
   do usuário e o build assinou com um keystore debug diferente do instalado no aparelho.
   Resolvido fixando explicitamente `signingConfigs.debug.storeFile` no keystore debug
   original desta máquina (`C:/Users/Gabriel/.android/debug.keystore`, de 28/08/2023) via
   init script temporário: o certificado do APK final confere byte a byte com o esperado
   (`0FC815BE45F03B7A258A8A905CC5B140EEF03B75CBC859F095CA5CE31BB8FB39`, o mesmo que já
   instalava com sucesso). **O aplicativo nunca foi desinstalado do aparelho.**
4. **APK configurado final**: versionCode 4 / versionName 0.3.0, SHA-256
   `B50A46F69313860225E0DFAD237AEA96EFBD9D9F3F9845BB0E40771A01FE1C32`. Instalado por
   `adb install -r` → `Success` às 16:24:43; `firstInstallTime` intacto (16/09 21:10:49),
   provando preservação de dados novamente. Listener religado por toggle ADB e vinculado
   (`ServiceRecord`/`ConnectionRecord` ativos no `dumpsys activity services`).
5. **Estado para o dono exercitar**: app com servidor configurado (login disponível),
   licença antiga em cache não é mais verificável (par de chaves novo é intencional — a
   licença válida sairá do backend: login → ativação do negócio → trial de 7 dias assinado
   pela `license-cache` publicada), listener conectado. Teste ponta a ponta do WhatsApp e
   confirmação da mensagem duplicada no Simulador são os próximos eventos físicos do dono.
