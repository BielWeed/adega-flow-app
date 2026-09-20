# Passagem para o ZCode — Barber Flow

## SESSÃO 20/09/2026 (tarde/noite) — moldura visual 24 col CONCLUÍDA até o passo 2 + validação no emulador

Continuação da feature de moldura que estava pela metade (mudanças sem commit na árvore).
Commits desta sessão, em ordem: `e196816` (passo 1: caixa fechada), `53ad592` (infra ADB
R10–R15), `ab1deb7` (experimento R16 Termux), `cccbdae` (passo 2: anatomia A4), `db3f0cc`
(simulador mono + docs). Estado:

- **Passo 1 FEITO** — MessageFrameRenderer desenha caixa fechada de 24 colunas dentro de
  bloco mono (```), título embutido na régua, linhas só de traços viram separadores `├─┤`,
  emoji removido dentro da moldura, quebra manual por palavra. Testes de integração
  atualizados ao novo formato ( StyledConversationTest, PresetPreviewTest ).
- **Passo 2 FEITO** — `joinBands` no coordenador: com moldura ativa, pergunta/opções/instrução
  saem em faixas separadas por `───` (renderiza `├─┤`); **sem moldura, byte a byte igual ao
  texto validado fisicamente** (ConversationFrozenCopyTest verde). Prévia do painel e
  Simulador local espelham a anatomia em mono.
- **Suíte: 359 testes JVM verdes, lint e assembleDebug aprovados** (com os exports do .env
  via `grep|cut` — ver `docs/solutions/2026-09-20-source-env-bash-quebra-json.md`; o
  `source .env` do bash stripa as aspas do JSON de licenças).
- **Validação no emulador (regime do dono: dev 100% no emulador)** — APK instalado por
  `install -r` em `emulator-5554`; no Simulador local, fluxo real com "Moldura: Clássica"
  mostrou menu principal, serviços, profissionais e o invalid path moldurados, com o
  separador na posição certa e quebras exatamente nas 24 colunas. Evidências em
  `.adb/ver-emulador-*.png` (ignoradas pelo git).
- **Limitação conhecida (cosmética)**: na fonte mono do app os glifos de régua (U+2500) caem
  em fallback e podem desalinhar na prévia/simulador; as quebras e a anatomia ficam corretas.
  O juiz visual é o WhatsApp mono (pesquisa A1). Polimento futuro, se o dono quiser:
  empacotar uma fonte mono com cobertura de U+2500.
- Mockup A4 completo das 9 telas NÃO está no repositório (ficou na sessão perdida); TELA 1 e
  as regras estão em `docs/DESIGN_MOLDURA.md`. Desvios registrados lá (numeração "1 —",
  sem linha em branco, grades 2 colunas e dot leaders de preço adiados).

### Próximo passo (requer o dono)

Passo 3 do pipeline: validação física no celular do Gabriel — avisar antes, instalar o APK
por `install -r` (R8/R9/R7), conferir a moldura no WhatsApp real (o dono envia "oi" de um
número real). Com o celular conectado, pedir a decisão pelo painel HTML (R13). Depois disso,
as pendências antigas em ordem de valor: C3/C1 da matriz (ou feature "Atender números novos
automaticamente"), polimento da redundância template+corpo, D1-reteste, onboarding guiado,
passos 4–7 do plano.

## SESSÃO 20/09/2026 (feature-dev) — mensagens congeladas promovidas a templates editáveis

O dono autorizou retomar a feature que ele próprio havia colocado "para depois do piloto"
(prova física 15/15 PASS foi concluída antes). Fluxo /feature-dev completo: exploração por 3
agentes, perguntas de escopo (dono escolheu famílias A+D+B+C: perguntas dos menus, instruções
de resposta, resumos de resultado com etiquetas, CTAs e avisos + prévia considerando edições),
3 desenhos de arquitetura (dono aprovou o minimalista) e implementação:

- **Catálogo 14 → 34 mensagens editáveis** (19+1 novas: perguntas dos menus, instruções de
  data/horário nos dois modos, resumos de confirmação/cancelamento/reagendamento com etiquetas,
  CTAs de confirmação/cancelamento/ação nos dois modos, avisos de horário ocupado/dia
  indisponível/dia sem horários — incluindo a variante curta da corrida de confirmação).
- **Precedência preservada**: linha salva (≠ fábrica) > preset de estilo > fábrica; restauração
  = gravar o corpo de fábrica; etiqueta sem valor cai na fábrica sem vazar `{{`
  (`MessageTemplates.render` endurecido — semanticamente idêntico para as chaves antigas).
- **Zero mudança no texto enviado com fábrica**: teste de ouro novo
  (`ConversationFrozenCopyTest`) foi escrito ANTES da mudança e permaneceu verde — prova
  byte a byte contra o fluxo validado fisicamente (15/15 em 20/09).
- **Prévia do "Preset de atendimento" agora considera as edições do dono** (antes mostrava só o
  estilo), incluindo a pergunta do menu que faltava.
- **Sem migração de banco** (tabela `message_templates` chave-valor, versão 10 intocada);
  backup/restore já porta as linhas novas.
- Revisores independentes (3) encontraram e foram corrigidos: literais gêmeas nos erros de
  data/horário em modo menus (que duplicariam instrução antiga + editada), catálogo vazio
  ignorando pergunta editada, variante curta congelada, teste instrumentado com contagem
  antiga, código morto e nomes desatualizados. Documentação viva atualizada
  (MESSAGES_USER_GUIDE, ADR 0013).
- Suíte: **346 testes JVM verdes, zero falhas**; lint e assembleDebug aprovados.
Pendências deixadas registradas (não executar sem o dono): validação física desta feature no
aparelho (instalar novo APK e conferir no WhatsApp real, como no passo 1); avisos raros de
salvaguarda continuam congelados (onda 2 se o dono sentir falta); duplicação de instrução em
erro de data/horário do modo híbrido (revisores apontaram o caso do modo menus, corrigido).

## SESSÃO 20/09/2026 (~02:55) — prova do modo menus no WhatsApp real: APROVADA

Conforme pedido do dono (validação física antes de qualquer feature nova): APK novo
compilado de `4d68925` (326 testes verdes, certificado original, SHA-256
`DB5F4A10F42A7E4F8CEBA995BA29E29E8903FF3ACC4D731DF8BD5ADE027487B4`), instalado por
`install -r` às 02:24 com `firstInstallTime` intacto, preset "Somente menus numerados"
ligado pelo painel e prova conduzida pelo ADB na conversa real: agendamento ponta a ponta
por números (com correção de horário na revisão), consulta, cancelamento com confirmação e
persistência na Agenda — **15/15 PASS, zero falhas funcionais**. Evidência completa:
`docs/VALIDATION_2026-09-20.md` (prints em `.galeria-suporte/menus-*.png`, ignorados pelo
git). Ajustes pendentes confirmados ao vivo (cosméticos): redundância template+corpo na
revisão, na lista de agendamentos e no cancelamento — mesma família do polimento do passo 2.

Notas de ambiente desta execução: (a) o JDK resolve `user.home` para `C:\Users\Gabriel` e o
AGP busca o keystore em `perfil/verificador/home/config/.android/debug.keystore` — manter a
cópia do keystore original do dono nesse caminho + init script `C:/bf-tmp/bf-sign.gradle`
(fixar storeFile dentro de `plugins.withId`, não em `afterEvaluate`); (b) `.env` recriado
com as três variáveis públicas (ver "Reconstrução do ambiente" abaixo); (c) ENTER não envia
mensagem no WhatsApp — enviar pelo botão; teclado expandido da MIUI em paisagem engole
toques; (d) preset ficou **ligado** no aparelho (desligar em Configurações → Preset de
atendimento, se o dono quiser). Fora de escopo por decisão do dono: templates editáveis e
onboarding (para depois do piloto).

## FECHAMENTO DA SESSÃO 19/09/2026 (~20:05) — leia isto primeiro na próxima sessão

Sessão física de ~5h com o dono e o celular dele conectado (USB + Wi-Fi). **13 commits na
branch `codex/jornada-navegacao`** (de `2aae634` a `d4385aa`). Estado dos passos do plano
(`docs/plano/plano.md`):

1. **Passo 1 CONCLUÍDO** — APK 0.3.0 instalado por atualização (dados preservados,
   `firstInstallTime` 16/09 intacto), UI validada pelo dono, conserto da mensagem duplicada
   confirmado no WhatsApp real.
2. **Passo 2 CONCLUÍDO** — fluxo real completo (agendar/reagendar/cancelar) com **menus
   numerados de data e horários livres** (feature nova pedida pelo dono; commit `1c02eba`,
   suíte 290→297 testes verdes). Aba Agenda confirmada pelo dono.
3. **Passo 3 EM ANDAMENTO (matriz executada)** — `docs/PHYSICAL_SESSION_2026-09-19.md`:
   16 células PASS, D1/D2 FAIL (limitação MIUI documentada com causa e mitigação), C1
   BLOQUEADA (exige segundo número), C3 PENDENTE. Correções enviadas na sessão: auto-refresh
   de licença pós-boot (confirmado fisicamente), aviso vermelho de listener desconectado,
   `requestRebind` na abertura, auto-religamento via WRITE_SECURE_SETTINGS (inerte neste
   aparelho — a HyperOS bloqueou até o `pm grant`; ver sessão física).
4. Backend hospedado do dono configurado e no ar: projeto `kkrrxcozhshhuspfllxi`
   (barber-flow-teste), migrations já aplicadas, `license-cache` deployada com
   `--import-map supabase/deno.json`, segredos de assinatura do par novo
   (`kid bf-teste-2026-09-a`) gravados. Trial emitida por esse backend autoriza a automação.

### Pendências em ordem de valor (próxima sessão)

1. C3 da matriz (confirmação armada através de pausa/reativação) e C1 (segundo número) ou
   implementar a feature aprovada pelo dono "Atender números novos automaticamente"
   (interruptor, desligado por padrão, com guardas existentes).
2. Polimento de textos (redundância template+corpo na revisão e no cancelamento — mesma
   família do que já corrigimos).
3. D1-reteste com a correção (fechar das recentes → reabrir → mensagem).
4. Alavanca opcional a critério do dono para D2 no Xiaomi dele: "Otimização MIUI" OFF.
5. Onboarding guiado sem ADB (requisito de produto do dono, abaixo) — desenhar antes.
6. Passos 4–7 do plano (Mercado Pago sandbox → assinatura release → jurídico → portão F).

### Requisito de produto do dono (19/09/2026, sessão física)

"Esse app deve ser totalmente instalado por um futuro barbeiro no celular dele; não haverá
ADB. Tudo tem que ser configurado no celular do barbeiro pelo app: ao abrir pela primeira
vez, o app instala/configura tudo que precisa, de forma simples, com passo a passo
certinho, para o barbeiro não ter dificuldades."

Implicações registradas: o assistente de primeira configuração (onboarding guiado: conta,
acesso a notificações, WhatsApp Business, licença/checkout) é requisito para o piloto; o
auto-religamento via WRITE_SECURE_SETTINGS (decisão B, aplicada no aparelho do dono via
`pm grant`) é um reforço **específico do aparelho do dono** — em aparelhos de futuros
barbeiros a permissão não existirá e vale o rebind padrão do Android (que funciona na
maioria dos fabricantes) + o aviso guiado no painel Conversas para OEMs problemáticos
(MIUI). Nenhum bypass de consentimento: o acesso a notificações continua sendo concedido
na tela oficial do Android.

## Estado atual (19/09/2026 ~17:25)

**Passos 1 e 2 do plano CONCLUÍDOS** (`docs/plano/plano.md`):
- Passo 1: APK 0.3.0 instalado por atualização com dados preservados; UI validada pelo dono;
  automação exercida no WhatsApp real; conserto da mensagem duplicada confirmado pelo dono.
- Passo 2: fluxo real completo com menus numerados de data/horários livres (commit 1c02eba,
  290 testes verdes) — agendamento confirmado e persistido, reagendado e cancelado pelo dono,
  com catálogo e expediente reais; aba Agenda confirmada pelo dono.
- Backend hospedado do dono (`kkrrxcozhshhuspfllxi`, projeto de teste) com `license-cache`
  publicada e par de chaves novo (`kid bf-teste-2026-09-a`) emitindo trial que autoriza a
  automação.

**Próximo: passo 3 — matriz física completa das mensagens WhatsApp** (cc-sdd), seguindo
`docs/PHYSICAL_TEST_PLAN.md`, encerrando `PENDING_PHYSICAL_VALIDATION`.

Notas de ambiente desta sessão: ADB Wi-Fi ativo no aparelho (`192.168.1.100:5555` no fim da
sessão; IP muda a cada reboot — reconectar cabo e `adb tcpip 5555`). O APK só atualiza com o
keystore debug original (`C:/Users/Gabriel/.android/debug.keystore`, fixado por init script
— o ambiente isolado do agente redireciona o perfil). Suíte Robolectric exige `java.io.tmpdir`
curto (`C:/bf-tmp` via init script). Após **todo** `adb install -r`, verificar o listener
(`dumpsys activity services com.barberflow.app`) e religar se preciso.

## Reconstrução do ambiente (gitignored/efêmero — NÃO está no Git)

Se uma nova execução começar de uma cópia limpa do repositório, reconstruir assim:

1. **`.env`** (na raiz; ignorado) — valores públicos, seguros de documentar:
   `BARBER_FLOW_SUPABASE_URL=https://kkrrxcozhshhuspfllxi.supabase.co`,
   `BARBER_FLOW_PUBLIC_SUPABASE_KEY=sb_publishable_ftRhEkrt9KofvgABAyU8wQ_6J8nCISp`,
   `BARBER_FLOW_LICENSE_KEYS_JSON={"bf-teste-2026-09-a":"MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEuJt3+f74n0f6g6/dY6OolWEd+LF0AIbPNuGzNRW0KBilXpnnghviqCflMPxB76MgWqcaxXwseC4WZH/BuYtyjg=="}
   (copiar de `.env.example` e preencher estas três linhas).
2. **`.env.backend`** — o **JWK privado ES256** do par `bf-teste-2026-09-a`. NUNCA em
   commit/chat/APK. A casa protegida dele é o **Supabase secrets** (já gravado nesta
   sessão via `supabase secrets set`); se a cópia local se perder e for preciso trocar a
   chave, gerar par novo e reemitir licença. O JWK local desta execução está em
   `.env.backend` desta pasta, se ela for preservada.
3. **Init scripts do Gradle** (efêmeros em /tmp; recriar se precisar de testes/build):
   `bf-init.gradle`: `allprojects { tasks.withType(Test).configureEach { systemProperty "java.io.tmpdir", "C:/bf-tmp" } }` (criar `C:/bf-tmp` antes);
   `bf-sign.gradle`: fixa `android.signingConfigs.debug.storeFile = file("C:/Users/Gabriel/.android/debug.keystore")`
   em `afterEvaluate` do projeto com plugin com.android.application. Usar com
   `--init-script` no `gradlew.bat`.
4. **CLI do Supabase** portável em `../ferramentas/supabase.exe` (v2.117.0; fora do
   repositório, recriável via release do GitHub). Login persiste no perfil do usuário do
   Windows (`perfil/verificador/home`); se expirar, o dono roda `supabase login` no
   PowerShell e autoriza no navegador.
5. **Deploy da função** (se precisar republicar): `supabase functions deploy license-cache
   --import-map supabase/deno.json` a partir da raiz, com o projeto linkado
   (`supabase link --project-ref kkrrxcozhshhuspfllxi`).
6. **Build do APK configurado**: exportar as três `BARBER_FLOW_*` (item 1) +
   `JAVA_HOME='C:/Program Files/Android/Android Studio/jbr'` e
   `ANDROID_HOME='C:/Users/Gabriel/Documents/android_RN14/android'` antes do
   `./gradlew.bat :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug`.

## Repositório e branch

Pasta local: `C:/Users/Gabriel/Documents/Codex/2026-09-15/prior-conversation-with-codex-conversation-role/outputs/barber-flow`.
Branch de trabalho: `codex/jornada-navegacao`. O commit que contém este arquivo encerra a etapa; consulte `git log -1 --oneline`.
Nenhum merge ou deploy. Remoto origin: https://github.com/BielWeed/bgod.git, informado pelo Gabriel no fechamento. Branch de trabalho enviada. A main existente no remoto foi preservada; a branch local tem histórico próprio, não houve integração entre os históricos.

## Concluído nesta etapa

- Jornada semanal com chips de dias, seleção de horas 24h, intervalo opcional e seções expansíveis.
- Calendário e datas dd/MM/yyyy para folgas/bloqueios; dia inteiro respeitando o fuso local.
- Validação de sobreposição e salvamento atômico de vários dias; edição preserva janelas irmãs. Sem migração de banco.
- Menu lateral com todos os destinos; atalhos Painel, Agenda e Conversas no topo.
- Entrada de login antes da área operacional, sessão persistida reaproveitada e opção explícita de agenda local sem login.
- Transição de login/logout aguarda a operação de conta; não alterado protocolo de licença/autenticação.
- Versão preparada 0.3.0/código 4. Não instalada no telefone nesta etapa.
- Retificado o relato da 0.2.1: o runner instrumentado desinstalou o app e perdeu dados. A licença e o cliente foram recuperados pelo usuário; nunca repetir esse procedimento no aparelho de uso.

## Pendências (não iniciar automaticamente)

1. Validar visualmente menu, login, calendário, relógio, teclado, rotação e fonte ampliada. Não há declaração de teste visual completo.
2. Conferir preservação de conta, licença e registros ao instalar o APK com `adb install -r`; se falhar, investigar, nunca desinstalar para contornar.
3. A saudação com nome do cliente foi confirmada pelo usuário na 0.2.1. Repetir fluxo de reserva com catálogo/horários reais após validar a nova UI.
4. Mensagem de seleção de serviço duplicada e orientação numérica sem opções: CONSERTADO no código (18/09, causa: template padrão repetia a pergunta do menu; instrução "Responda com o número" permanecia com catálogo vazio — 4 testes novos em PromptDefectsTest, 284 testes JVM verdes, lint e build OK). Falta a confirmação visual do dono no aparelho; templates já editados pelo dono não são alterados.
5. Mercado Pago sandbox, matriz física completa, assinatura de release, revisão jurídica e piloto continuam pendentes. Não declarar produto comercial pronto.
6. Continuar somente na branch de trabalho; não integrar à main sem revisão dos históricos e autorização.

## Ambiente e execução — PowerShell

Este é um aplicativo Android Kotlin/Compose. Não existe package.json, npm install nem npm run dev para iniciar o app. Node.js é opcional para executar a CLI do Supabase; não substitui JDK/Android SDK/Gradle. Nenhum frontend Node foi criado.

Abra a pasta acima no ZCode. Para obter outra cópia usando Git:

```powershell
git clone --branch codex/jornada-navegacao https://github.com/BielWeed/bgod.git barber-flow
Set-Location barber-flow
```

Nesta máquina:

```powershell
$env:JAVA_HOME = 'C:/Program Files/Android/Android Studio/jbr'
$env:ANDROID_HOME = 'C:/Users/Gabriel/Documents/android_RN14/android'
.\scripts\barber-flow.ps1 prerequisites
.\gradlew.bat --no-daemon --max-workers=1 :android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug
```

Instalar e abrir manualmente, depois de conferir dispositivo e dados (comandos fornecidos, não executados nesta etapa):

```powershell
$adb = Join-Path $env:ANDROID_HOME 'platform-tools/adb.exe'
& $adb devices
& $adb install -r 'android-app/build/outputs/apk/debug/android-app-debug.apk'
& $adb shell am start -n com.barberflow.app/.MainActivity
```

NÃO usar `connectedDebugAndroidTest` neste telefone: o runner observado configura uninstall_after_test:true. Teste instrumentado exige emulador/aparelho descartável. Não usar uninstall, pm clear ou reset de dados do aparelho de uso.

Backend local via Node.js, se necessário e com Docker disponível (não executado nesta etapa):

```powershell
node --version
npm --version
npx supabase --version
npx supabase start
npx supabase test db
npx supabase functions serve
```

Esses comandos usam a CLI via npx; podem baixar pacote e imagens. Não criam deploy hospedado. Confira a versão da CLI disponível antes de usar. Edge Functions usam Deno, não um servidor Node. O Supabase local estava indisponível em 127.0.0.1:54322; não presumir que o stack está ativo. Evitar db reset em ambientes com dados a preservar.

## Variáveis de ambiente — nomes, sem valores

Configure as variáveis públicas BARBER_FLOW_* antes do Gradle para integrar login/licença. Sem elas o APK compila em modo local. Arquivos .env não são carregados automaticamente pelo Gradle. Nunca incluir segredo do backend no APK ou no Git.

- `JAVA_HOME`
- `ANDROID_HOME`
- `SUPABASE_URL`
- `SUPABASE_ANON_KEY`
- `SUPABASE_DB_URL`
- `SUPABASE_SERVICE_ROLE_KEY`
- `LICENSE_SIGNING_PRIVATE_JWK`
- `LICENSE_SIGNING_KEY_ID`
- `MERCADO_PAGO_ACCESS_TOKEN`
- `MERCADO_PAGO_COLLECTOR_ID`
- `MERCADO_PAGO_WEBHOOK_SECRET`
- `MERCADO_PAGO_MONTHLY_PLAN_ID`
- `MERCADO_PAGO_LIFETIME_PRODUCT_ID`
- `CHECKOUT_RETURN_URL`
- `MONTHLY_PRICE_CENTS`
- `LIFETIME_PRICE_CENTS`
- `LICENSE_VERIFY_PUBLIC_KEY`
- `BARBER_FLOW_SUPABASE_URL`
- `BARBER_FLOW_PUBLIC_SUPABASE_KEY`
- `BARBER_FLOW_LICENSE_KEYS_JSON`
- `PUBLIC_WEBHOOK_BASE_URL`
- `BARBER_FLOW_UPDATE_MANIFEST_URL`
- `BARBER_FLOW_UPDATE_PUBLIC_KEY`

A cópia local possui arquivos ignorados de configuração; não copiar seus valores para este documento, chat ou commit. Configuração global de agente foi simplificada por pedido do Gabriel; não há central, fila ou despacho para aguardar.

## Verificações

- Gradle final: `:android-app:testDebugUnitTest :android-app:lintDebug :android-app:assembleDebug` → BUILD SUCCESSFUL in 2m 9s.
- 280 testes JVM/Robolectric: zero falhas, erros ou ignorados (11 novos nesta etapa). RED registrado para regras de entrada/jornada e persistência antes da implementação.
- Lint: zero erros, 12 avisos e 1 informação. Novo aviso AppBundleLocaleChanges no calendário pt-BR: distribuição futura em AAB precisa tratar empacotamento de idiomas; entrega atual é APK, sem Play Store.
- `bash scripts/check.sh`: Android passou; comando integral falhou porque Supabase local recusou conexão em 127.0.0.1:54322. Nenhuma mudança backend nesta etapa.
- APK debug assinado/verificado, não instalado: `android-app/build/outputs/apk/debug/android-app-debug.apk`; cópia ao lado do repositório `../BarberFlow-0.3.0-debug.apk`.
- SHA-256: EC47649576EADBDA96848075BD524629E65EB72101063CD1BDDAD4115005A3FD.
- Logs locais: ../../work/ux-rules-red.log, ux-persistence-red.log, ux-final.log e ux-check.log. Não confundir esses logs com testes remotos de CI.
- Revisão de diff/segredos executada antes do commit; resultados registrados no fechamento da sessão.

Revisão independente: corrida de transição de conta, encoding e mensagens de validação corrigidos; revisão final sem novos achados acionáveis. Testes host não comprovam renderização/gestos no Android físico.
