# Adega Flow — Fase 1: porta fina, leitor de mídia/telefone e eco MANUAL_NOTIFY

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Deixar o núcleo anti-banimento pronto para o motor de pedidos (Fase 3) sem mudar nenhum
comportamento de hoje: o leitor de notificação passa a dizer *qual* mídia chegou e o telefone do
cliente quando a notificação o traz; o processador fala com o motor por uma porta fina; e o texto
do "Avisar cliente" fica reconhecido como eco, para não pausar o robô.

**Architecture:** Caminho (B) do desenho. `OperationalMessageProcessor` deixa de instanciar
`PersistentConversationCoordinator` direto e passa a pedir um `InboundConversationCoordinator` a um
`InboundConversationEngine` injetado (padrão = agenda atual, atrás de um adaptador). O parser
acrescenta `mediaKind` a cada evento e `detectedPhone` ao lote (só em memória). A outbox ganha o
estado de texto `MANUAL_NOTIFY`, gravado numa coluna que já existe (`outbox.state`, TEXT livre).

**Tech Stack:** Kotlin, Android, Room, Robolectric 4.14 (sdk 28), JUnit 4.

**Spec:** `docs/superpowers/specs/2026-12-17-adega-flow-design.md` (§3, §4.1, D8, §7-bis) e
`docs/adega/arquitetura-tecnica.md` (§1, §3.1, §3.6, §4.2–4.3, linha da Fase 1 em §5).

## Global Constraints

- **Esquema do banco congelado:** nenhuma mudança em versão, entidade, coluna, índice ou migração
  (`data/AppDatabase.kt` só pode ser LIDO). A Fase 2 é a dona do esquema nesta janela.
  `MANUAL_NOTIFY` é um VALOR na coluna `outbox.state` que já existe — não precisa de esquema.
- **`detectedPhone` nunca é persistido** (nem em `clients.phone`, nem em binding, nem em log/diagnóstico).
  Nunca entra no `identityHash` nem no `eventKey`.
- **Comportamento idêntico:** `OperationalMessageProcessorTest` inteiro e os demais testes de
  `messaging/` e `conversation/` continuam verdes SEM editar nenhum teste existente.
- `event.media` continua com exatamente o mesmo valor de hoje para todo corpo/anexo; `mediaKind` é
  informação extra. Invariante: `mediaKind == TEXT` ⇔ `media == false`.
- Mídia **enviada pelo dono** (`own && media`) continua pausando a conversa, sempre (trava anti-ban).
- Pacote continua `com.barberflow.app.*` (D9: a Fase 0 não troca pacote).
- Robolectric só em worktree de caminho curto (`C:\wt\af1`), senão SQLite dá CANTOPEN.
- Sem push, sem merge em `main`. Commits na branch da sessão.

## Decisões técnicas tomadas aqui (e por quê)

1. **`MediaKind` tem 9 valores, não 7:** `TEXT, AUDIO, IMAGE, IMAGE_WITH_CAPTION, STICKER, LOCATION,
   DOCUMENT, DELETED, OTHER`. Os 7 do pedido + `DOCUMENT` (comprovante Pix em PDF, arquitetura §3.6)
   + `DELETED` (mensagem apagada continua ignorada em silêncio na Fase 3; sem esse valor o motor
   responderia "não consigo ouvir áudio" a uma mensagem apagada). Vídeo, GIF e contato → `OTHER`.
2. **A porta decide também a mídia:** `InboundConversationEngine.handlesMedia(kind)`. O processador
   troca cada teste de entrada `!event.media` por `routable(event) = !event.media ||
   engine.handlesMedia(event.mediaKind)`. Com a agenda, `handlesMedia` é sempre `false`, então
   `routable == !media` em todos os pontos — prova de identidade por construção. A Fase 3 só
   responde `true` para os tipos que trata e não precisa mexer no processador.
3. **Onde mora o eco manual:** `ManualNotifyEcho.record(db, conversationId, body)` grava a linha
   (`id = deduplicationKey = "manual:<uuid>"`, `state = "MANUAL_NOTIFY"`, `attempts = 0`). A tela da
   Fase 4 chama isso antes de abrir o WhatsApp. Nenhuma consulta de envio toca essa linha (todas
   filtram `PENDING`/`UNCERTAIN`), e a cópia local (`LocalDataTransfer`) exporta a outbox mas nunca a
   restaura.

## Review Focus

1. Número que o WhatsApp embrulha em marcas invisíveis de direção (`\u202A+55 34 99999-0000\u202C`):
   o telefone deve ser lido igual.
2. Nome que *parece* telefone mas tem letra ("Bar 3499") ou poucos dígitos ("190"): nunca vira telefone.
3. Foto com legenda vinda como anexo (`image/jpeg` + texto): `IMAGE_WITH_CAPTION`; figurinha vem como
   `image/webp`: `STICKER`, não foto.
4. Dono repete exatamente o texto do "Avisar cliente" duas vezes: as duas são eco (não pausa); dono
   digita texto DIFERENTE logo depois: pausa como hoje.
5. Mídia chegando com o motor padrão (agenda): nada chega ao coordenador, o evento é marcado como visto,
   e nenhuma resposta sai (igual a hoje).

Cada linha tem teste na tarefa dona (Tasks 1, 1, 1, 2, 3).

---

## File Structure

| Arquivo | Responsabilidade |
|---|---|
| Create `android-app/src/main/java/com/barberflow/app/messaging/MediaKind.kt` | enum `MediaKind` |
| Modify `.../messaging/OperationalNotificationParser.kt` | classificar mídia, extrair telefone |
| Create `.../messaging/ManualNotifyEcho.kt` | gravar o eco `MANUAL_NOTIFY` |
| Create `.../messaging/InboundConversationCoordinator.kt` | porta: `InboundTurn`, `InboundTurnResult`, `InboundConversationCoordinator`, `InboundConversationEngine`, `AgendaInboundEngine` |
| Modify `.../messaging/OperationalMessageProcessor.kt` | usar a porta, `routable`, `MANUAL_NOTIFY` em `isRobotEcho` |
| Modify `android-app/src/test/.../messaging/OperationalNotificationParserTest.kt` | testes novos (só acrescentar) |
| Create `android-app/src/test/.../messaging/ManualNotifyEchoTest.kt` | eco manual não pausa |
| Create `android-app/src/test/.../messaging/InboundConversationPortTest.kt` | roteamento pela porta |

---

### Task 1: Parser informa `mediaKind` e `detectedPhone`

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/messaging/MediaKind.kt`
- Modify: `android-app/src/main/java/com/barberflow/app/messaging/OperationalNotificationParser.kt`
- Test: `android-app/src/test/java/com/barberflow/app/messaging/OperationalNotificationParserTest.kt` (acrescentar testes; não alterar os existentes)

**Interfaces:**
- Produces:
  - `enum class MediaKind { TEXT, AUDIO, IMAGE, IMAGE_WITH_CAPTION, STICKER, LOCATION, DOCUMENT, DELETED, OTHER }`
  - `OperationalEvent(eventKey, body, timestamp, own, media: Boolean = false, mediaKind: MediaKind = if (media) MediaKind.OTHER else MediaKind.TEXT)` com `init { require((mediaKind == MediaKind.TEXT) == !media) }`. Campo NOVO no fim (construção posicional existente continua valendo).
  - `OperationalBatch(identityHash, identitySource, displayLabel, events, detectedPhone: String? = null)` — só dígitos, formato `wa.me` (ex.: `"5534999990000"`).

**Regras de `mediaKind`** (só quando `media == true`; senão `TEXT`). `mime = message.dataMimeType ?: rawMime`. Ordem:
1. `DELETED`: corpo começa com 🚫 ou está nos corpos exatos de "apagada" (`NON_TEXT_EXACT_BODIES` menos `gif`/`👾 gif`).
2. `LOCATION`: prefixo 📍.
3. `AUDIO`: prefixo 🎤 ou 🎵, ou `mime` começa com `audio/`.
4. `STICKER`: prefixo 💟, ou `mime == "image/webp"`.
5. `IMAGE` / `IMAGE_WITH_CAPTION`: prefixo 📷 ou `mime` começa com `image/`. Legenda = corpo sem o 📷,
   sem `\uFE0F` e espaços; se o corpo é o próprio mime/`"media"` (anexo sem texto) ou a legenda é vazia
   ou é `foto`/`photo`/`imagem`/`image` (sem diferenciar maiúscula) → `IMAGE`; senão `IMAGE_WITH_CAPTION`.
6. `DOCUMENT`: prefixo 📄, ou `mime` começa com `application/`.
7. Qualquer outro (🎥 📹 🎞 👤, GIF, `video/*`, sem mime) → `OTHER`.
Antes de comparar prefixo, remover do começo espaços e `\uFE0F \u200E \u200F \uFEFF` (mesma limpeza de `isNonTextBody`).

**Regras de `detectedPhone`** (primeiro que der certo; só de mensagens do cliente, nunca das nossas):
1. `shortcutId` terminando em `@s.whatsapp.net` → parte antes do `@`, **já internacional: só dígitos, 8..15, sem prefixar 55** (corrigido depois da revisão Opus; antes `14155551234` virava `5514155551234`). `@lid` e qualquer outro sufixo: ignorar (NUNCA vira telefone).
2. `person.uri` do cliente começando com `tel:` (sem diferenciar maiúscula) → o resto.
3. Nome do cliente (`person.name`) que é "só telefone": depois de tirar `\u200E \u200F \u202A-\u202E \u2066-\u2069`, contém apenas dígitos, espaço, `+ ( ) - .`.
Normalização do candidato: se começa com `+` → dígitos, válido com 10..15 dígitos; sem `+`: 10 ou 11
dígitos → prefixar `55`; 12 ou 13 dígitos começando com `55` → como está; outro caso → `null`.

- [ ] **Step 1: Escrever os testes que falham** (em `OperationalNotificationParserTest`):
  - `media kind classifies every whatsapp marker`: para cada par, `assertEquals(kind, parse(marker).events.single().mediaKind)`:
    `"📷 Foto"→IMAGE`, `"📷 Photo"→IMAGE`, `"📷 Olha a geladeira"→IMAGE_WITH_CAPTION`, `"🎤 Mensagem de voz"→AUDIO`, `"🎵 Áudio"→AUDIO`,
    `"💟 Figurinha"→STICKER`, `"📍 Localização"→LOCATION`, `"  \uFE0F📍 Localização"→LOCATION`, `"📄 comprovante.pdf"→DOCUMENT`,
    `"🎥 Vídeo"→OTHER`, `"GIF"→OTHER`, `"👤 Carlos"→OTHER`, `"🚫 Mensagem apagada"→DELETED`, `"Esta mensagem foi apagada"→DELETED`, `"Oi"→TEXT`, `"Foto"→TEXT`, `"1"→TEXT`.
  - `media kind reads attachment mime`: `image/jpeg`+`"Olha esse corte"`→IMAGE_WITH_CAPTION; `image/jpeg`+`""`→IMAGE; `image/webp`+`""`→STICKER; `audio/ogg`+`""`→AUDIO; `application/pdf`+`""`→DOCUMENT; `video/mp4`+`""`→OTHER. Em todos, `media == true`.
  - `media flag is unchanged and agrees with media kind`: para todos os corpos dos dois testes acima, `assertEquals(ev.mediaKind != MediaKind.TEXT, ev.media)`.
  - `event key does not depend on media kind`: o mesmo corpo/horário dá o mesmo `eventKey` de antes (comparar com `digest` indireto: dois parses iguais e um evento construído à mão com `media=false` ≠ quebra; basta `assertEquals(a.eventKey, b.eventKey)` entre dois parses da mesma notificação).
  - `detected phone comes from whatsapp jid shortcut`: shortcut `"5534999990000@s.whatsapp.net"` → `"5534999990000"`; e o `identityHash` é o mesmo que viria do mesmo shortcut (identidade não muda).
  - `lid shortcut never yields a phone`: shortcut `"90873639526453@lid"`, cliente `person("Joao Vitor","peer")` → `null`.
  - `phone only name yields phone even with lid shortcut`: shortcut `@lid`, cliente `person("+55 34 99999-0000","peer")` → `"5534999990000"`; com marcas `"\u202A+55 34 99999-0000\u202C"` → mesmo valor; `"(34) 99999-0000"` → `"5534999990000"`.
  - `tel uri yields phone`: cliente `person("Cliente","peer", uri = "tel:+5534999990000")` com shortcut `"chat"` → `"5534999990000"`.
  - `names that are not phones yield null`: `"Bar 3499"`, `"190"`, `"Joao"`, `"+1 23"` → `null`.
  - `own messages never yield a phone`: lote só com mensagem nossa (`sender = self` com nome `"+55 34 99999-0000"`) e shortcut `"chat"` → `null`.

- [ ] **Step 2: Rodar e ver falhar** — `.\gradlew.bat :android-app:testDebugUnitTest --tests "com.barberflow.app.messaging.OperationalNotificationParserTest"` em `C:\wt\af1`. Esperado: erro de compilação (`MediaKind`/`mediaKind`/`detectedPhone` não existem).

- [ ] **Step 3: Implementar** `MediaKind.kt` e, no parser, `private fun mediaKindOf(body: String, mime: String?, rawText: String?, media: Boolean): MediaKind` e `private fun detectedPhone(shortcut: String?, peerUri: String?, peerName: String?): String?` + `private fun normalizePhone(raw: String): String?`. `ParsedMessage` ganha `mediaKind`. O lote recebe `detectedPhone` calculado com o `shortcut` e o uri/nome do último remetente do cliente (o mesmo que define `label`). Não mexer em `media`, `eventKey`, `identityHash`, nem nas regras de recusa.

- [ ] **Step 4: Rodar** o mesmo comando. Esperado: `BUILD SUCCESSFUL`, todos os testes do parser verdes (antigos e novos).

- [ ] **Step 5: Commit** — `git add` dos 3 arquivos; mensagem `Adega Flow F1: parser informa mediaKind e detectedPhone`.

---

### Task 2: Eco `MANUAL_NOTIFY` não pausa o robô

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/messaging/ManualNotifyEcho.kt`
- Modify: `android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt` (só `isRobotEcho`, ~linha 529-542, e `companion`)
- Test: `android-app/src/test/java/com/barberflow/app/messaging/ManualNotifyEchoTest.kt`

**Interfaces:**
- Produces:
  - `object ManualNotifyEcho { const val STATE = "MANUAL_NOTIFY"; const val KEY_PREFIX = "manual:"; suspend fun record(db: AppDatabase, conversationId: String, body: String): String }` — devolve o id gravado; `require(conversationId.matches(Regex("wa:[0-9a-f]{64}")))`, `require(body.isNotBlank() && body.length <= 4096)`; grava via `db.dao().enqueue(OutboxEntity(id, conversationId, body, id, state = STATE))`.
  - Em `isRobotEcho`: `row.state == ManualNotifyEcho.STATE` passa a ser candidato a eco.

- [ ] **Step 1: Testes que falham** em `ManualNotifyEchoTest` (Robolectric sdk 28; copiar o `setup` de `OperationalMessageProcessorTest`: banco próprio `manual-notify-test.db`, cliente, binding ligado e retomado):
  - `manual notify text sent by owner does not pause robot`: `ManualNotifyEcho.record(db, chat, "Seu pedido *#12* saiu para entrega! 🛵")`; processar lote com `event("aviso", "Seu pedido #12 saiu para entrega! 🛵", own = true)` → `assertFalse(bindings.get(chat)!!.paused)`; `assertTrue(hasInboundEvent("aviso"))`; `assertTrue(fake.sent.isEmpty())`.
  - `repeated manual notify text is echo both times`: mesmo texto enviado duas vezes (eventos `aviso-1`, `aviso-2`, horários diferentes) → não pausa.
  - `different owner text still pauses`: grava o aviso, dono manda `"Já tô chegando aí"` → `assertTrue(bindings.get(chat)!!.paused)`.
  - `owner media still pauses even with manual notify`: grava o aviso, evento `own = true, media = true` com o mesmo corpo → pausa.
  - `manual notify row is never dispatched or cancelled`: depois de gravar, processar uma mensagem do cliente `"oi"`; a linha continua `state == "MANUAL_NOTIFY"`, `attempts == 0`, e `fake.sent` não contém o texto do aviso.
  - `record rejects bad input`: `assertThrows(IllegalArgumentException)` para conversa `"wa:xyz"` e corpo em branco.

- [ ] **Step 2: Rodar e ver falhar** — `--tests "com.barberflow.app.messaging.ManualNotifyEchoTest"`. Esperado: não compila (`ManualNotifyEcho` não existe).

- [ ] **Step 3: Implementar** `ManualNotifyEcho` e a linha nova em `isRobotEcho` (`|| row.state == ManualNotifyEcho.STATE`). Nada mais no processador.

- [ ] **Step 4: Rodar** `ManualNotifyEchoTest` e `OperationalMessageProcessorTest`. Esperado: ambos verdes (o teste existente `cancelled or pending outbox is not echo` continua verde).

- [ ] **Step 5: Commit** — `Adega Flow F1: eco MANUAL_NOTIFY do Avisar cliente nao pausa o robo`.

---

### Task 3: Porta fina `InboundConversationCoordinator` no processador

**Files:**
- Create: `android-app/src/main/java/com/barberflow/app/messaging/InboundConversationCoordinator.kt`
- Modify: `android-app/src/main/java/com/barberflow/app/messaging/OperationalMessageProcessor.kt`
- Test: `android-app/src/test/java/com/barberflow/app/messaging/InboundConversationPortTest.kt`

**Interfaces:**
- Consumes: `MediaKind`, `OperationalEvent.mediaKind`, `OperationalBatch.detectedPhone` (Task 1).
- Produces:
  ```kotlin
  data class InboundTurn(
      val eventId: String, val conversationId: String, val clientId: String,
      val body: String, val mediaKind: MediaKind, val now: Long,
      val detectedPhone: String? = null,
  )
  data class InboundTurnResult(
      val duplicate: Boolean, val reply: String?, val outboxId: String?, val unrecognizedInput: Boolean,
  )
  interface InboundConversationCoordinator {
      suspend fun process(turn: InboundTurn, preservePendingPrompt: Boolean): InboundTurnResult
  }
  interface InboundConversationEngine {
      /** false = o processador ignora esse tipo de mídia em silêncio, como hoje. */
      fun handlesMedia(kind: MediaKind): Boolean
      fun open(db: AppDatabase, isBlocked: suspend (conversationId: String) -> Boolean): InboundConversationCoordinator
  }
  object AgendaInboundEngine : InboundConversationEngine  // handlesMedia = false; open = adaptador sobre PersistentConversationCoordinator(db, operational = true, isBlocked)
  ```
  O adaptador chama `coordinator.process(turn.eventId, turn.conversationId, turn.clientId, turn.body, turn.now, preservePendingPrompt = preservePendingPrompt)` e copia `duplicate/reply/outboxId/unrecognizedInput`. Ignora `mediaKind` e `detectedPhone`.
  - `OperationalMessageProcessor(..., conversationEngine: InboundConversationEngine = AgendaInboundEngine)` — parâmetro NOVO no fim, "pass by name only" como os outros. `WhatsAppNotificationService` não muda.

- [ ] **Step 1: Testes que falham** em `InboundConversationPortTest` (mesmo `setup` do processador; banco `inbound-port-test.db`; motor falso que grava os turnos recebidos e devolve `InboundTurnResult(false, null, null, false)`):
  - `default engine ignores media like before`: processador padrão, lote com `OperationalEvent("loc","📍 Localização",clock,false,media=true,mediaKind=LOCATION)` → `assertNull(db.dao().conversation(chat))`, `assertTrue(hasInboundEvent("loc"))`, `assertTrue(fake.sent.isEmpty())`.
  - `engine receives text turn with phone and kind`: motor falso com `handlesMedia = { false }`, lote com `event("t1","oi")` e `detectedPhone = "5534999990000"` → um turno recebido com `eventId=="t1"`, `body=="oi"`, `mediaKind==TEXT`, `detectedPhone=="5534999990000"`, `clientId=="client"`, `conversationId==chat`.
  - `engine that handles location receives location turn`: motor falso com `handlesMedia = { it == MediaKind.LOCATION }`, lote com LOCATION e AUDIO (horários diferentes) → recebe só o turno LOCATION; os dois eventos ficam marcados como vistos.
  - `owner media still pauses whatever the engine handles`: motor falso que aceita tudo; evento `own=true, media=true, mediaKind=IMAGE` → binding pausado e nenhum turno recebido.

- [ ] **Step 2: Rodar e ver falhar** — `--tests "com.barberflow.app.messaging.InboundConversationPortTest"`. Esperado: não compila.

- [ ] **Step 3: Implementar** o arquivo novo e, no processador:
  - `private fun routable(event: OperationalEvent) = !event.media || conversationEngine.handlesMedia(event.mediaKind)`;
  - trocar por `routable(...)` TODO teste de **entrada do cliente** `!it.media` / `!event.media` / `event.media` (hoje nas linhas ~39, 49, 61, 68, 84, 111, 167, 186, 358). O teste de mensagem **nossa** (`event.media || !isRobotEcho(...)`, linhas ~107 e ~140) NÃO muda;
  - linha ~292: `val coordinator = conversationEngine.open(db) { id -> if (!snapshotCurrent()) throw StaleBatchException(); blocked(id, clientId, generation) }`;
  - linha ~309: `coordinator.process(InboundTurn(event.eventKey, batch.identityHash, clientId, event.body, event.mediaKind, currentTime, batch.detectedPhone), preservePendingPrompt = true)`.
  - Os usos de `PersistentConversationCoordinator.CONFIRMATION_DEDUP_PREFIX` ficam (saem na Fase 5).

- [ ] **Step 4: Rodar** `InboundConversationPortTest`, `OperationalMessageProcessorTest`, `ManualNotifyEchoTest`, `OperationalNotificationParserTest`, `ConcurrentClientsTest`, `MessagingSafetyTest`, `NotificationObservationTest`, `OperationalAndroidAdapterTest`, `ReplyPacingTest`, e `com.barberflow.app.conversation.*`. Esperado: todos verdes.

- [ ] **Step 5: Commit** — `Adega Flow F1: porta fina InboundConversationCoordinator no processador`.

---

### Task 4: Verificação do conjunto

- [ ] **Step 1:** Suíte das classes tocadas (comando da Task 3, Step 4) e `.\gradlew.bat :android-app:testDebugUnitTest` inteiro em `C:\wt\af1`, saída colada. Conferir `git diff --stat main -- android-app/src/main/java/com/barberflow/app/data android-app/schemas` = vazio (esquema intacto).
- [ ] **Step 2:** `revisor` Opus sobre o diff inteiro da fase no SHA congelado (contrato entre módulos + travas anti-ban). Achado que bloqueia volta ao executor; nova revisão no SHA novo.
- [ ] **Step 3:** `diretor` (Claude): o conjunto ainda é o que foi pedido (porta fina, mídia, telefone, `MANUAL_NOTIFY`, esquema intacto, nada persistido)? Precisa devolver `SEGUE`.

---

## Pausa (17/12/2026 ~14:45, a pedido da sessão-mãe: reinício do Claude Code)

**Feito e commitado** (worktree curta `C:\wt\af1`, branch `adega-f1-curta`; a branch da sessão
`claude/adega-fase1-porta-fina-094a06` foi avançada até o mesmo ponto):
- Task 1 `3555800` (parser: `mediaKind` + `detectedPhone`), Task 2 `fef438b` (eco `MANUAL_NOTIFY`),
  Task 3 `ae7e47c` (porta `InboundConversationCoordinator` + `routable`), merge da main com a Fase 0 `d317dcc`.
- Desvio do patch do Gemini na Task 3, corrigido por mim: ele marcava o evento como visto no processador
  depois do coordenador; tirei e escrevi o contrato no KDoc (quem marca é o coordenador, como a agenda já faz).
- Verificado: `messaging.*` + `conversation.*` = 44 classes, 463 testes, 0 falhas (antes do merge da main).
  Prova de vermelho: sem a linha `MANUAL_NOTIFY`, 2/6 de `ManualNotifyEchoTest` falham; sem `routable`, 1/4 de
  `InboundConversationPortTest` falha. Esquema: `git diff main...HEAD -- .../data android-app/schemas` vazio.
- Robolectric no Windows: rodar SEMPRE com `JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=C:\rt"` (sem isso, 20/59 CANTOPEN).

**Em voo no momento da pausa (perdem-se no reinício; refazer):**
1. Suíte inteira do app no SHA `d317dcc` (`:android-app:testDebugUnitTest`, saída em `C:\rt\full.log`) — sem resultado ainda.
2. `revisor` Opus sobre `git diff refs/heads/main...d317dcc` — sem veredito ainda. Brief: as 5 perguntas
   (identidade com o motor padrão, `MANUAL_NOTIFY` sem efeito colateral, parser sem mudar `media`/hash/recusas,
   contrato de quem marca o evento, esquema intacto).
- Nenhum trabalho do Gemini em voo (as 3 tarefas já voltaram e foram aplicadas).

**Para retomar:** rodar de novo a suíte inteira e `messaging.*`+`conversation.*` em `C:\wt\af1`; redisparar o
`revisor` Opus no SHA do topo; corrigir o que bloquear; depois o `diretor` (Task 4, Step 3); por fim
`git -C <worktree da sessão> merge --ff-only adega-f1-curta`. Equipe até aqui: 3 Gemini (executores) / 0 Claude executor.

### Chegou durante a pausa: veredito do `revisor` Opus no SHA `d317dcc` = **CORRIGE** (1 achado)

**Bloqueia (dormente hoje, porque nada chama `record` ainda):**
- Arquivo: `android-app/src/main/java/com/barberflow/app/diagnostics/DiagnosticReport.kt:80`.
- O problema: a consulta conta como `unknown` todo estado `NOT IN ('PENDING','SENT','FAILED','UNCERTAIN','CANCELLED')`.
- O efeito: cada "Avisar cliente" sobe `outbox.unknown` para sempre. `InstalacaoLogic.kt:170` põe o app em ATENÇÃO, e `HealthPanel.kt:206` mostra "registro não reconhecido".
- Conferido por mim no código.
- **Correção:**
  - acrescentar `'MANUAL_NOTIFY'` (usar `ManualNotifyEcho.STATE`) à lista do `NOT IN`;
  - criar o teste "depois de `ManualNotifyEcho.record`, o diagnóstico tem `outbox.unknown == 0`".
- A Decisão técnica 3 acima ("nenhuma consulta toca essa linha") estava incompleta: ela olhou só as consultas de envio.

**Respondidas sem defeito:**
- identidade com o motor padrão nas 9 trocas `routable`;
- os testes de mensagem do dono intactos;
- o adaptador repassa os mesmos argumentos;
- `media`, `eventKey`, `identityHash` e as recusas inalterados;
- telefone não persistido nem logado;
- contrato de quem marca o evento coerente;
- esquema intacto.

**Notas para depois (não bloqueiam esta fase):**
- **Antes do 1º uso real do telefone:** um JID `@s.whatsapp.net` já vem em formato internacional e não pode ganhar `55`. Exemplo: `14155551234@s.whatsapp.net` vira `5514155551234`. O erro vem da regra do plano; tratar esse caminho como "com +". Barato: dá para fazer junto com a correção acima.
- **Fase 3:** `WhatsAppNotificationService.kt:211` (`findOperationalPendingRetryAt`) ainda filtra `!it.media`. Precisa usar a mesma decisão de `routable` quando o motor aceitar mídia.
- **Fase 3:** o motor decide se a mídia conta para o `unrecognizedInput`.
- **Teste fraco:** "media flag is unchanged and agrees with media kind" é tautológico, porque o `init` já garante a igualdade.

**Retomada atualizada:**
1. corrigir o diagnóstico e o JID, com testes;
2. rodar a suíte tocada e a inteira;
3. redisparar o `revisor` Opus no SHA novo;
4. chamar o `diretor`;
5. fazer `merge --ff-only`.

A suíte inteira no `d317dcc` ainda rodava na hora da pausa (sem falha até ali, segundo o log).

**Suíte inteira no SHA `d317dcc` (terminou depois da pausa):** `:android-app:testDebugUnitTest` = BUILD SUCCESSFUL em 13m26s, 138 classes, 1200 testes, 0 falhas (com `-Djava.io.tmpdir=C:\rt`). Depois da correção do diagnóstico, basta rodar de novo a suíte tocada (`messaging.*`, `conversation.*`, `diagnostics.*`, `instalacao.*`).

## Retomada concluída (17/12, depois do reinício)

### Correções do veredito do `d317dcc` — commit `7040f2b`
- **Diagnóstico:** o `NOT IN` passou a incluir `ManualNotifyEcho.STATE`. Teste: "manual notify echo is a known outbox state and never raises attention".
- **JID:** um JID `@s.whatsapp.net` volta só com os dígitos (8 a 15), sem acrescentar `55`. Teste com número dos EUA, de Portugal, do Brasil e casos inválidos.
- **Prova vermelha:** os 2 testes falharam antes da correção.
- **Verificação:**
  - suíte tocada: 537 testes, 0 falhas;
  - suíte inteira: 138 classes, 1202 testes, 0 falhas.
- **Revisor Opus:** APROVO, sem achado que bloqueie.

### Lacuna do APAGAR (avisada pela sessão-mãe, achada pela Fase 3) — commits `49b3bfb` e `988ee6a`

**O defeito.** O `eraseClient` da Fase 2 anonimiza o cliente e mantém `binding.clientId`. O processador só criava cliente provisório quando `clientId == null`. Resultado: depois do APAGAR, a conversa ficava presa ao cliente anonimizado, e `createOrder` respondia `UnknownClient` para sempre.

**Por que não trouxe a Fase 2 para cá.** A branch dela tem cerca de 7 mil linhas, com a migração de esquema que esta fase proíbe, e a Tarefa 4 dela ainda estava "em teste".

**A correção, sem esquema novo:**
- **O gancho:** `InboundConversationEngine.clientRetired(db, clientId)`, com padrão `false`. O motor da agenda não muda.
- **No processador**, no INÍCIO do lote, um cliente aposentado é tratado como binding sem cliente:
  - antes de tudo, a mesma limpeza do `ConversationBindings.separate()`: `cancelPendingOutbox`, `deleteConversation` e `menus().delete`;
  - depois, nasce o cliente provisório novo.
- **O lote do próprio APAGAR não troca o cliente.** Trocar ali dispararia um `StaleBatchException`, que desfaria o APAGAR.
- **O que a Fase 3 precisa fazer**, uma linha no motor da adega: `override suspend fun clientRetired(db, id) = db.adegaCustomers().client(id)?.anonymizedAt != null`.

**Revisão Opus:**
- Rodada 1, no `49b3bfb`: **CORRIGE**. A sessão da conversa, gravada com o cliente antigo, fazia `externallyBlocked()` (linha 595) desfazer todo lote seguinte, e a conversa ficava muda, sem aviso. O teste não pegou porque o motor falso não gravava sessão.
- Correção no `988ee6a`: a limpeza acima. O motor falso agora grava sessão como os motores reais fazem.

**Provas vermelhas:**
- `49b3bfb`: sem a troca de cliente, o teste falha (o cliente continua `client`).
- `988ee6a`: sem a limpeza, o teste com sessão falha do mesmo jeito.

**Verificação:**
- suíte tocada: 539 testes, 0 falhas;
- suíte inteira no `49b3bfb`: 1204 testes, 0 falhas.

**Decisão anotada para a Fase 3:** a resposta "dados apagados" só pode sair no próprio lote do APAGAR. Se ela ficar pendente para reenvio e chegar uma mensagem nova, a limpeza (e o portão de envio, porque o vínculo mudou) a cancela.

### Notas para a Fase 3 (não bloqueiam a Fase 1)
- `WhatsAppNotificationService.kt:211` (`findOperationalPendingRetryAt`) ainda filtra `!it.media`. Precisa usar a regra `routable` quando o motor aceitar mídia.
- O motor decide se uma mídia conta para o `unrecognizedInput`.
- `normalizePhone` acrescenta `55` a um NOME de contato com 10 ou 11 dígitos sem `+`. É um melhor esforço; rever antes do primeiro uso real do telefone (como no "Avisar cliente" e no link wa.me).
- `ManualNotifyEcho.record` ainda não tem chamador em produção. Quem chama é o botão "Avisar cliente", da Fase 4.

### Fechamento (veredito do `diretor`: CORRIGE, só passos de fechamento)
- **Conferência de esquema, de agora em diante:** comparar contra `4c86933`, a base do merge com a Fase 0. Às 16:08 a `main` recebeu a Fase 2 (`60b5bfb`, banco 14), e por isso `git diff main 988ee6a -- data schemas` deixou de dar vazio. Contra `4c86933` continua vazio. A Fase 1 não muda o esquema, e nenhum arquivo foi tocado pelos dois lados.
- **A lacuna do APAGAR só fecha na Fase 3.** Ela precisa: (1) trazer o SHA final da Fase 1; (2) no motor da adega, `clientRetired = db.adegaCustomers().client(id)?.anonymizedAt != null`; (3) um teste com banco real e `eraseClient` de verdade (a ordem "oi", APAGAR, mensagem nova termina num cliente novo no binding). O teste da Fase 1 prova só o processador, com um motor falso.
- **O KDoc do `eraseClient`** (Fase 2, já na `main`) diz que o processador lê `anonymizedAt`. Não lê: o processador pergunta ao motor (`clientRetired`). Quem acerta o texto é a sessão-mãe ou a Fase 3.

**Suíte inteira no `988ee6a` (SHA final do código):** BUILD SUCCESSFUL em 11m52s, 138 classes, 1204 testes, 0 falhas. É a condição que o Opus pôs para aprovar, e ela está cumprida. Diretor: os passos de fechamento acima foram feitos.
