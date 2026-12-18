# Adega Flow — Fase 5: corte da agenda, banco v1, backup v1 e sobras — Plano

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** o Adega Flow passa a atender o WhatsApp só com o robô de pedidos; a barbearia some do
código, das telas, dos testes e do banco; o banco nasce `adega-flow.db` versão 1; a cópia de
segurança v1 leva pedidos, cardápio, bairros, loja e clientes sem desfazer o APAGAR.

**Architecture:** quatro cortes em sequência, cada um com a suíte verde no fim: (1) virar a chave
do robô para o `OrderInboundEngine`; (2) apagar o código e os testes da agenda com as tabelas
ainda no banco (nada as lê mais); (3) tirar as tabelas, as migrações e selar o v1; (4) reescrever
a cópia de segurança para o v1. Textos e sobras de tela/motor correm em paralelo depois do corte 2,
em arquivos disjuntos.

**Tech Stack:** Kotlin, Jetpack Compose, Room 2.6.1 (KSP, `room.schemaLocation=android-app/schemas`),
Robolectric (`forkEvery=25`, heap 2 GB), JUnit 4.

**Spec:** `docs/superpowers/specs/2026-12-17-adega-flow-design.md` (D6, D9, §7-bis, §8) e
`docs/adega/arquitetura-tecnica.md` (§2 e a linha da Fase 5 na §5).

## Global Constraints

- Pacote Kotlin continua `com.barberflow.app` (D9). `applicationId` já é `com.adegaflow.app`.
- Banco: nome `"adega-flow.db"`, `version = 1`, `exportSchema = true`, nenhuma `Migration`.
- Cópia de segurança: `"application": "Adega Flow"`, `"databaseVersion": 1`; aceita só v1.
- Dinheiro em centavos `Long`, soma com `Math.addExact`.
- O caixa conta o pedido pela hora de CRIAÇÃO e o dia vira às 06:00 — **não mexer**.
- APAGAR (`CustomerRepository.eraseClient`) continua valendo depois de restaurar uma cópia.
- Testes do motor e do domínio: JUnit puro; Robolectric só onde precisa de Room/Compose.
- Shell: nunca `&&`; Gradle só com mais de 2 GB livres; nunca `gradlew --stop`; matar só PID próprio.
- Robolectric: worktree `C:\wt\af5`, `JAVA_TOOL_OPTIONS=-Djava.io.tmpdir=C:\rt`.
- Nunca ler `.pk8`, `keystore.properties`, `release.keystore`, `Documents\AdegaFlow-Licencas`.
- Sem push. Sem merge na main.

## Review Focus

1. Mensagem com foto/áudio/figurinha que espera reenvio: o lote não pode ficar "sem retry" porque
   o filtro de reenvio ignora mídia (`findOperationalPendingRetryAt` com `!media`) — Tarefa 1.
2. Contato salvo com nome só de dígitos ("34999990000"): não pode virar telefone do cliente nem
   do `wa.me` — Tarefa 1.
3. Cópia de segurança restaurada depois de um APAGAR: o cliente apagado continua anônimo, os
   pedidos dele continuam anônimos e a conversa continua aposentada — Tarefa 4.
4. Cópia de outro app/versão (Barber Flow, `databaseVersion` 14, JSON truncado): recusada sem
   apagar nada do banco atual — Tarefa 4.
5. Instalação nova (sem arquivo de banco): abre, grava um pedido pelo `OrderStore`, fecha, reabre
   e o pedido continua lá — Tarefa 3.

---

### Task 1: Robô do WhatsApp só com o motor da adega

**Files:**
- Modify: `android-app/src/main/java/com/barberflow/app/messaging/InboundConversationCoordinator.kt` (sai `AgendaInboundEngine`/`AgendaInboundCoordinator`)
- Modify: `.../messaging/OperationalMessageProcessor.kt` (padrão do `conversationEngine`)
- Modify: `.../messaging/WhatsAppNotificationService.kt` (passa o motor; linha ~211 `!media`)
- Modify: `.../messaging/OperationalNotificationParser.kt:240-260` (`normalizePhone` do nome)
- Create: `.../adega/conversation/OrderEngineFactory.kt`
- Test: `android-app/src/test/java/com/barberflow/app/adega/conversation/OrderProcessorSafetyTest.kt` (usar a fábrica), `.../messaging/OperationalNotificationParserTest.kt`, novo `.../messaging/OperationalRetryMediaTest.kt`

**Interfaces:**
- Produces: `fun roomOrderTurnRunner(db: AppDatabase, storeStatus: StoreStatusProvider = DefaultStoreStatusProvider, newOrderKey: () -> String = { UUID.randomUUID().toString() }): OrderTurnRunner` e `val ProductionOrderEngine: InboundConversationEngine = OrderInboundEngine(::roomOrderTurnRunner)` em `OrderEngineFactory.kt` (montados com `RoomCatalogRepository`, `RoomStoreRepository`, `OrderStore`, `RoomCustomerRepository`, `RoomOrderCustomerWrites`, `RoomOrderSessionStore` — exatamente como os testes da Fase 3 já montam).
- `OperationalMessageProcessor(conversationEngine = ProductionOrderEngine)` passa a ser o padrão; nenhum caminho de produção chega ao `PersistentConversationCoordinator`.
- `internal fun processorHandles(event: OperationalEvent, engine: InboundConversationEngine): Boolean` (= `!event.media || engine.handlesMedia(event.mediaKind)`), usado pelo processador E por `findOperationalPendingRetryAt`.

- [ ] Step 1: testes que falham — `OperationalRetryMediaTest.retryAtFoundForPendingReplyToMediaEvent` (lote com evento de áudio cuja resposta `reply:<eventKey>` está PENDING com `attempts=1`, `nextAttemptAt>0` → `findOperationalPendingRetryAt` devolve esse `nextAttemptAt`); `OperationalNotificationParserTest.contactNameWithOnlyDigitsIsNotAPhone` (`person.name="34999990000"` → `detectedPhone == null`; `"+55 34 99999-0000"` → `"5534999990000"`); `OperationalMessageProcessor` construído sem motor explícito grava pedido/abre cardápio da adega (reaproveitar um cenário do `OrderProcessorSafetyTest` sem passar o motor).
- [ ] Step 2: rodar e ver falhar.
- [ ] Step 3: implementar. Regra do nome do contato: só vale como telefone se contiver `+` e, depois de tirar `+ - ( ) espaço`, sobrarem 12–13 dígitos começando por `55`. URI `tel:` mantém a regra atual.
- [ ] Step 4: mídia que o motor trata não conta como "não entendi" no processador: se `turn.mediaKind != TEXT` o `invalidStreak` não sobe (teste `mediaTurnDoesNotRaiseInvalidStreak` no `OrderProcessorSafetyTest`: 3 áudios seguidos não pausam a conversa).
- [ ] Step 5: apagar `AgendaInboundEngine` e ajustar quem o usava nos testes de `messaging/` para `ProductionOrderEngine` ou para um motor falso local ao teste; rodar `testDebugUnitTest --tests "com.barberflow.app.messaging.*" --tests "com.barberflow.app.adega.*"` — verde.
- [ ] Step 6: commit `Adega Flow Fase 5: robô do WhatsApp só com o motor da adega`.

**Revisão:** Opus (messaging).

### Task 2: Apagar o código, as telas e os testes da agenda (tabelas ainda no banco)

**Regra de corte:** um arquivo de `main/` sai se só serve à agenda/barbearia; um símbolo usado pela
adega ou pela infraestrutura (mensageria, ativação, atualização, instalação, cópia) fica, movido
para um arquivo de nome neutro se o arquivo original sair. Um teste sai se testa comportamento de
agenda; se ele é a única prova de uma trava anti-ban/infra (eco, pausa manual, rajada, outbox
incerta, freios 90/h por conversa e 300/h global, snapshot velho), a trava tem de estar provada em
`OrderProcessorSafetyTest` ou ser portada para lá — listar no commit cada teste apagado e onde a
garantia dele mora agora.

**Files (sair):** `agenda/*`, `barbearia/BarbeariaPresentation.kt`, `screens/AgendaScreen.kt`,
`screens/HojeScreen.kt`, `screens/BarbeariaScreen.kt`, `screens/NovoAgendamentoFab.kt`,
`ScheduleDraft.kt`, `TeamSchedulePanel.kt`, `OperationsHistoryPanel.kt`, `MessagingPanel.kt`,
`history/*`, `today/*` (depois de mover `formatTodayDateHeader` para `adega/ui/`),
`domain/Models.kt`, `data/RoomAppointmentRepository.kt`, `activation/LegacyAccountMigration.kt`,
`conversation/ConversationEngine.kt`, `conversation/PersistentConversationCoordinator.kt`,
`SettingsPanel.kt` e o que de `mensagens/` só ele usa (ficam `PixKey.kt` e `parseWhatsAppMarkdown`),
`OnboardingPanel.kt`/`OnboardingProgress.kt` da barbearia (a orientação da adega é a Tarefa 6).
Os testes correspondentes em `test/` (agenda, barbearia, conversation antigo, history, today,
domain, ScheduleDraft*, SchedulePersistence*, Onboarding*, telas da barbearia em `ui/`).

**Files (ficar, com cirurgia):** `conversation/` mantém só o que a adega importa
(`ConversationStyles`, `paginateMenuItems`, `ConversationMenuEntity/Dao`, `MenuCopy`,
`joinBlocks/joinBands`, `parseClientName`, `OutboxDispatcher`, `MessageTemplates` se usado); a
constante `CONFIRMATION_DEDUP_PREFIX` muda para `messaging/`. `barbearia/ClientPresentation.kt`
vira `clientes/ClientPresentation.kt` só com o que `ClientesScreen` e
`OperationalConversationsPanel` usam. `ui/shell/AppShell.kt`: `AppMode` deixa de existir (a casca
é só a da adega); `MainTab` = `PEDIDOS, CARDAPIO, CLIENTES, ADEGA`; somem `Destination.NovoAgendamento`,
`BarbeariaSection`, `InstallItem.MENSAGENS`, `InstallItem.HISTORICO`. `OperationalApp.kt`,
`AppEntry.kt`, `screens/AppData.kt`, `screens/InstalacaoScreen.kt`, `AppStartup.kt`,
`diagnostics/DiagnosticReport.kt`, `ActivationRuntime.kt` sem nada de agenda.

**Interfaces:**
- Produces: `AppDatabase` ainda com as tabelas antigas (a Tarefa 3 as tira); nenhum código de
  `main/` lê `appointments`, `reminders`, `services`, `professionals`, `working_hours`,
  `time_blocks`, `booking_operations`, `local_audit_events` (exceto `LocalDataTransfer`, que a
  Tarefa 4 reescreve; nesta tarefa ele só perde o que não compila).
- `ShellHarness`/`ShellScreensTest` continuam abrindo as 4 abas da adega.

- [ ] Step 1: `git rm` da lista "sair"; compilar `compileDebugUnitTestKotlin`; corrigir até verde
  movendo símbolos, nunca recriando agenda.
- [ ] Step 2: `grep -rniE "agend|barbear|barbeiro|corte de cabelo|profission|lembrete" android-app/src/main` — sobra só o que for nome histórico explicado em comentário ou texto da Tarefa 5.
- [ ] Step 3: suíte de `testDebugUnitTest` inteira verde (pelos lotes de `--tests`, um pacote por vez).
- [ ] Step 4: commit com a lista "teste apagado → onde mora a garantia".

**Revisão:** Opus (toca messaging e dado de cliente).

### Task 3: Banco v1 selado (`adega-flow.db`)

**Files:**
- Modify: `android-app/src/main/java/com/barberflow/app/data/AppDatabase.kt`
- Modify: `.../adega/conversation/RoomOrderSessionStore.kt`, `.../adega/data/AdegaDaos.kt` (coluna `orderKey`)
- Delete: `android-app/schemas/com.barberflow.app.data.AppDatabase/{1..14}.json`; Create: `.../1.json` (gerado pelo KSP)
- Delete: testes de migração em `test/.../data/*Migration*Test.kt`, `BookingStoreTest`, `BookingCatalogTest`, `BookingCancelDropsConfirmationTest`, `LocalHistoryTest`
- Create: `android-app/src/test/java/com/barberflow/app/data/FreshInstallDatabaseTest.kt`

**Decisões:**
- Saem 8 tabelas: `appointments`, `reminders`, `services`, `professionals`, `working_hours`,
  `time_blocks`, `booking_operations`, `local_audit_events` (esta é a auditoria da agenda; os
  eventos de pedido moram em `order_events`). Saem as entidades, os DAOs e as funções de
  `BarberDao` que as liam (`ReminderStore`, `BookingStore`, `effectivePriceCents`,
  `cancelConfirmationsForAppointment`, `LocalConversationSettings.savePayment`...).
- `BarberDao` vira `AppDao` (acessor `dao()` igual).
- `conversation_sessions` = `conversationId` PK, `clientId`, `step`, `paused`, `updatedAt`,
  `orderKey` (era `bookingKey`), mais `Index("clientId")`. Saem `service`, `professional`, `date`,
  `time`, `mode`, `targetAppointmentId`.
- `conversation_preferences`: saem `frameStyle`, `frameTitle`, `menusOnly`, `paymentMode`, `pixKey`
  (Pix mora em `store_settings`). Ficam timeout, greeting, invalidInput, metricsConsent e o estilo.
- `Room.databaseBuilder(..., "adega-flow.db")` sem `addMigrations`; `version = 1`.
- O arquivo antigo `barber-flow.db` dos aparelhos de teste NÃO é apagado pelo app (é só sobra de
  teste; apagar dado fica com o dono).

- [ ] Step 1: teste `FreshInstallDatabaseTest.newInstallOpensRecordsAndKeepsOrder` (Robolectric):
  banco em arquivo `"adega-flow.db"` num contexto limpo → cadastra categoria, produto, variação,
  bairro e loja pelos repositórios Room → `OrderStore.createOrder` → fecha → reabre pelo mesmo nome
  → `orders().order(id)` com total e itens iguais; e `openHelper.readableDatabase.version == 1`.
- [ ] Step 2: `FreshInstallDatabaseTest.schemaHasNoAgendaTables`: `sqlite_master` sem nenhuma das 8 tabelas.
- [ ] Step 3: implementar; apagar os `.json` antigos; `kspDebugKotlin` gera só o `1.json`.
- [ ] Step 4: suíte inteira verde; commit `Adega Flow Fase 5: banco v1 selado (adega-flow.db)`.

**Revisão:** Opus (migração/banco).

### Task 4: Cópia de segurança v1

**Files:**
- Modify (reescrever): `android-app/src/main/java/com/barberflow/app/LocalDataTransfer.kt`
- Test: `android-app/src/test/java/com/barberflow/app/LocalDataTransferTest.kt` (reescrever), `ExportBackupTempCleanupTest.kt`, `RestoreCompletionTest.kt` (ajustar)

**Decisões:**
- Cabeçalho: `application="Adega Flow"`, `databaseVersion=1`, só v1 aceito
  (`MIN=MAX=1`); qualquer outro → `BackupValidationError` existente, banco intacto.
- Tabelas exportadas e restauradas: `clients` (todas as colunas, inclusive `anonymizedAt`,
  `age18ConfirmedAt`, `savedAddress`...), `categories`, `products`, `product_variants`,
  `neighborhoods`, `store_settings`, `store_hours`, `orders`, `order_items`, `order_events`,
  `messaging_bindings`, `bot_settings`, `conversation_preferences`, `conversation_metrics`.
  Não vão: `inbound_events`, `outbox`, `conversation_sessions`, `conversation_menus`,
  `message_templates` (estado de conversa em curso).
- Restaurar = uma transação: valida tudo primeiro (limites `MAX_RESTORE_BYTES`,
  `MAX_RESTORE_RECORDS` atuais, chaves estrangeiras resolvidas dentro da própria cópia, valores
  com os mesmos `require` das entidades), só então apaga e grava. Falha → nada muda.
- Mantém `DataMaintenanceLock`, o streaming (`JsonReader`) e `erase()`.

- [ ] Step 1: testes — `roundTripKeepsOrdersCatalogStoreAndClients` (exporta banco com 2 pedidos,
  cardápio com variação gelada/natural, 2 bairros, loja com Pix e horários, restaura num banco
  vazio, compara linha a linha); `restoreAfterEraseKeepsClientAnonymous` (cliente apagado por
  `eraseClient`, exporta, restaura: `anonymizedAt != null`, nome/telefone/endereço anônimos, pedido
  anônimo, `clientRetired == true` no `ProductionOrderEngine`); `rejectsBarberFlowV14Backup`;
  `rejectsTruncatedJsonWithoutTouchingDb`; `rejectsOrderItemPointingToMissingOrder`.
- [ ] Step 2: ver falhar; implementar; ver passar; suíte inteira verde.
- [ ] Step 3: commit `Adega Flow Fase 5: cópia de segurança v1`.

**Revisão:** Opus (backup + dado de cliente).

### Task 5: Textos da Instalação sem agenda nem barbearia

**Files:** `instalacao/FuncionamentoPresentation.kt`, `messaging/RobotStatus.kt`,
`instalacao/InstalacaoLogic.kt`, `screens/InstalacaoScreen.kt`, `instalacao/*Screen.kt` (o que
tiver texto), e os testes de texto deles (`FuncionamentoPresentationTest`, `RobotStatusTest`,
`InstalacaoLogicTest`).

- [ ] Step 1: trocar "agenda/agendamento/horário marcado/barbearia/cliente marcar" por pedido/loja
  ("o robô anota os pedidos", "a adega", "pedidos de hoje"); a Instalação lista só Ativação,
  Conversas, Funcionamento, Cópia de segurança, Atualizações e Ajuda.
- [ ] Step 2: testes de texto atualizados com as frases novas exatas; `grep -rniE "agend|barbear"`
  em `instalacao/` e `messaging/RobotStatus.kt` vazio.
- [ ] Step 3: commit.

**Revisão:** Sonnet.

### Task 6: Sobras de tela — Clientes da adega, Bloquear número, orientação inicial

**Files:** `screens/ClientesScreen.kt` (+ `clientes/ClientPresentation.kt`), `adega/ui/OrderDetailSheet.kt`,
Create `adega/ui/AdegaOnboarding.kt` (painel da Ajuda), `screens/InstalacaoScreen.kt` (liga a Ajuda).

- Clientes: cada linha mostra nome, telefone, "Último pedido: dd/MM" (ou "Ainda sem pedido"),
  endereço salvo, selo "18+ confirmado" quando `age18ConfirmedAt != null`; a folha do cliente tem
  "Apagar dados" que pede confirmação e chama `CustomerRepository.eraseClient(clientId, now)`;
  cliente anonimizado não aparece na lista. Somem "Veio/Volta" e tudo de agendamento.
- Bloquear número: botão na folha do pedido com confirmação; grava `messaging_bindings.blocked=true`
  da conversa do pedido (mesmo caminho do bloqueio da tela Conversas); se o pedido não tem conversa,
  o botão não aparece.
- Orientação inicial (item Ajuda): checklist de 5 passos com atalho — Ativar o aparelho, Ligar o
  robô, Cadastrar o cardápio, Bairros e taxas, Pagamento/Pix — cada um marcado pelo estado real.
- Testes Compose (ShellHarness) para os três; commit.

**Revisão:** Opus (dado de cliente: APAGAR e bloqueio).

### Task 7: Sobras do motor da adega

**Files:** `adega/conversation/*` e testes em `test/.../adega/conversation/`.

- Resumo reaberto mantém o destaque "preço atualizado" das linhas cujo preço mudou (teste:
  preço muda, cliente volta ao resumo duas vezes, o destaque continua nas duas).
- Estado salvo uma vez por turno (teste conta escritas em `RoomOrderSessionStore` por turno = 1).
- Decidido NÃO mexer (justificado no relatório): envio `UNCERTAIN` conta como enviado para o "1"
  — o "1" do cliente logo depois do resumo é a prova de que ele o recebeu; exigir `SENT` perderia
  pedido de verdade quando a confirmação do Android atrasa.
- Commit.

**Revisão:** Opus (messaging/motor).

### Task 8: Conferir o conjunto (`diretor`)

- `check.sh` inteiro no SHA final, 1ª linha do log = SHA; revisão Opus do SHA final; `diretor`
  com o pedido original, a lista de tarefas e o log. SEGUE → avançar a branch da sessão.

---

## Revisão do crítico de desenho (Opus, 17/12) — o que mudou no plano

Estas decisões VENCEM o texto das tarefas acima quando os dois divergem.

1. **Tarefa 1:** o Passo 4 ("mídia não sobe `invalidStreak`") SAI. A §3.6 da arquitetura manda o
   corta-loop disparar na 3ª mídia, e o motor já faz isso (`OrderStateMachine.kt:229-232`, teste
   `order sticker loop sends farewell on third`). "Mídia como `unrecognizedInput`" fica como está,
   por desenho. O padrão do processador vira `ProductionOrderEngine`; os testes de `messaging/`
   que precisam da agenda passam o motor explicitamente até a Tarefa 2 portá-los.
2. **Tarefa 2:** ela também porta a suíte anti-ban que hoje roda sobre a agenda
   (`OperationalMessageProcessorTest`, `ConcurrentClientsTest`, `ReplyPacingTest`,
   `ManualNotifyEchoTest`...), com a regra "a garantia tem de morar em algum teste do motor da
   adega". Ela também tira de `ClientesScreen` a leitura de `appointments` e de
   `buildClientStatuses`/`buildClientVisitSummary`, e move `today.formatBrl` junto com
   `formatTodayDateHeader`.
3. **A ordem passa a ser 1 ∥ 2 ∥ 4 → 3 → (5 ∥ 7) → 6 → 8.** A Tarefa 4 (cópia v1) vem ANTES da 3
   (banco v1): a cópia v1 só fala das tabelas da adega, então a 3 pode apagar as entidades antigas
   sem quebrar o `LocalDataTransfer`.
4. **Tarefa 4, a cópia v1, ganha:**
   - **Lápide do APAGAR:** nova tabela `erased_clients(clientId TEXT PK, erasedAt INTEGER)`
     (`ErasedClientEntity`). O `eraseClient` grava a lápide na mesma transação. Ao restaurar,
     dentro da MESMA transação: lê as lápides do banco atual ANTES de limpar, junta com as da cópia
     e reaplica a anonimização a cada `clientId` com lápide que aparecer na cópia (cliente, pedidos
     FECHADOS, bindings `displayLabel="Conversa"`/`detectedPhone=null`). O pedido aberto segue a
     regra do `eraseClient`. Teste: exportar → APAGAR → restaurar o arquivo ANTIGO → o cliente e os
     pedidos fechados continuam anônimos e `clientRetired == true`.
   - **"Apagar dados" (`erase()`)** limpa TODAS as tabelas v1, inclusive as da adega. Teste:
     depois do apagar, toda tabela de `sqlite_master` está vazia, fora as de controle do Room e do
     SQLite.
   - **`conversation_metrics` sai da cópia.** O consentimento é ato do aparelho e nunca é importado.
   - **Invariantes atuais viram teste:** o binding restaurado volta com `paused=true`,
     `automationSince=now`, `lastProcessedAt=0` e `invalidStreak=0`, e perde o `clientId` se esse
     cliente não existir na cópia. Sem `bot_settings`, o robô volta pausado. `inbound_events`,
     `outbox`, `conversation_sessions` e `conversation_menus` ficam vazios depois de restaurar.
   - **Número do próximo pedido:** se a cópia traz `nextOrderNumber` menor ou igual ao maior
     `orderNumber`, ou não traz `store_settings`, a restauração acerta para o maior + 1.
     Teste: `nextOrderNumberBehindOrdersIsRepaired`.
5. **Tarefa 3, o banco v1, tira TAMBÉM:**
   - as tabelas `message_templates` e `conversation_metrics`;
   - as colunas sem leitor de `conversation_preferences`: fica só o que a adega lê, e o executor
     lista as que ficaram e quem as lê;
   - a coluna `conversation_sessions.paused`.

   O estado do pedido CONTINUA em `conversation_menus` com `kind="ORDER_STATE"`. Isso é um desvio
   da D6 (`stateJson` em `conversation_sessions`), registrado aqui de propósito: mover o estado
   mexeria no motor da Fase 3, que já está provado, sem ganho para quem usa.
   Entram também na lista de testes a ajustar: `OrderConversationCoordinatorTest`,
   `OpenOrdersAndEraseNotifyTest`, `OrderStoreTest` e `ConversasPresentationTest`.
6. **Tarefa 5 (revisão Opus, porque toca mensageria):**
   - **Conversa entregue ao dono.** O motor da adega grava `HANDOFF`, e a tela só reconhece
     `HUMAN`. `HANDOFF` passa a contar como "Precisa de você" em `conversationDisplayState`,
     `conversationStatusCounts`, `conversationAttention` e `RobotStatus`. "Devolver ao robô"
     (`bindings.resume`) limpa o `attentionReason`. NÃO mexer nos testes de `HUMAN` do processador
     nem do `OutboxDispatcher`. Teste: 3 figurinhas → cartão "Precisa de você" →
     "Devolver ao robô" → o próximo "oi" recebe o cardápio.
   - **Textos da barbearia em todo o `main/`.** O grep passa a cobrir `main/` inteiro, e cada texto
     ganha dono: `MessagingSettings.kt:455` (a resposta de teste que vai ao WhatsApp),
     `OperationalMessageProcessor.kt:536`, `UpdatePresentation.kt:11` e
     `WhatsAppNotificationService.kt:423`. NÃO tocar em `recordOperationalResult`,
     `onListenerConnected` nem no limite global: esses três consertos (V1–V3) vêm portados do
     Salão em Dia.
7. **Tarefa 7:**
   - `ConversationStyles` fica reduzido a PADRAO e ENXUTO + `usesDecorativeEmojis` (§7-bis:
     "com emojis"/"sem emojis"), e `MessageTemplates` sai.
   - "Estado salvo 2x por turno" se corrige no coordenador, sem quebrar o `RobotSimulator`, que
     depende de `runner.run` gravar.
   - Ela não toca em `RoomOrderSessionStore`, que já terá sido mudado pela Tarefa 3.
8. **Tarefa 6 roda depois da 5**, porque as duas mexem em `InstalacaoScreen` e a 6 usa o
   `InstalacaoLogic` da 5. A 6 também corrige o salvar da aba Clientes, que hoje monta um
   `ClientEntity` novo e zera endereço, 18+, `anonymizedAt`...: passa a usar
   `existing.copy(name, phone)` e recusa editar cliente anonimizado. Esse comportamento ganha teste.
