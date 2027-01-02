package com.barberflow.app.adega.conversation

import androidx.room.withTransaction
import com.barberflow.app.adega.data.storeRegistered
import com.barberflow.app.adega.domain.OrderRules
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PICKUP_ADDRESS
import com.barberflow.app.clientes.SEARCH_WHITESPACE
import com.barberflow.app.clientes.trimUnicodeSpaces
import com.barberflow.app.contatos.stripIgnoredNameProbeCodePoints
import com.barberflow.app.contatos.takeCodePointsSafe
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.HumanWaiting
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.data.OUTBOX_LEFT_BEHIND
import com.barberflow.app.data.mayHaveArrived
import com.barberflow.app.messaging.FUTURE_GENERATION_TOLERANCE_MS
import com.barberflow.app.messaging.InboundConversationCoordinator
import com.barberflow.app.messaging.InboundConversationEngine
import com.barberflow.app.messaging.InboundTurn
import com.barberflow.app.messaging.InboundTurnResult
import com.barberflow.app.messaging.ManualNotifyEcho
import com.barberflow.app.messaging.MediaKind

private val ADDRESS_EXPLICIT_HOUSE_NUMBER = Regex(
    "(?i)(?:,\\s*\\d|\\b(?:n[º°.]|n[uú]m(?:ero)?\\.?|casa|cs|ap(?:to?)?\\.?|bl(?:oco)?\\.?|lote|lt)\\s*\\d)",
)
private val ADDRESS_TRAILING_HOUSE_NUMBER = Regex("\\s+\\d+[a-zA-Z]?$")
private val ADDRESS_BARE_NUMBERED_PREFIX = Regex(
    "(?i)^(?:rua|r\\.?|av\\.?|avenida|alameda|al\\.?|travessa|tv\\.?|estrada|est\\.?|rodovia|rod\\.?|praca|praça|p[cç]a\\.?|largo|quadra|qd\\.?|conjunto|conj\\.?|setor|st\\.?|bloco|bl\\.?)\\s+\\d+[a-zA-Z]?$",
)
private val ADDRESS_TRAILING_QUADRA = Regex("(?i)\\b(?:quadra|qd\\.?)\\s+\\d+[a-zA-Z]?$")

/**
 * Indica se a sessão expirou por inatividade ou ficou presa no futuro além de [FUTURE_GENERATION_TOLERANCE_MS].
 * Relógios negativos não expiram sessão.
 */
internal fun isOrderSessionTimedOut(updatedAt: Long, now: Long, timeoutMinutes: Int): Boolean =
    updatedAt >= 0L &&
        now >= 0L &&
        if (now >= updatedAt) {
            now - updatedAt > timeoutMinutes.toLong() * 60_000L
        } else {
            updatedAt - now > FUTURE_GENERATION_TOLERANCE_MS
        }

private fun segmentHasTrailingHouseNumber(segment: String): Boolean {
    val trimmed = segment.trim()
    if (trimmed.isEmpty()) return false
    if (ADDRESS_BARE_NUMBERED_PREFIX.matches(trimmed)) return false
    if (ADDRESS_TRAILING_QUADRA.containsMatchIn(trimmed)) return false
    return ADDRESS_TRAILING_HOUSE_NUMBER.containsMatchIn(trimmed)
}

private fun addressHasHouseNumber(address: String): Boolean {
    val trimmed = address.trim()
    if (trimmed.isEmpty()) return false
    if (ADDRESS_EXPLICIT_HOUSE_NUMBER.containsMatchIn(trimmed)) return true
    if (segmentHasTrailingHouseNumber(trimmed)) return true
    // Complemento já anexado pela rajada (ex.: "Rua das Flores 120, portão azul"): avalia o logradouro base.
    val firstComma = trimmed.indexOf(',')
    return firstComma > 0 && segmentHasTrailingHouseNumber(trimmed.substring(0, firstComma))
}

/**
 * Motor de entrada da adega plugado na porta [InboundConversationEngine] da Fase 1.
 * Encaminha para o coordenador todas as mídias exceto [MediaKind.TEXT] (tratado como texto
 * comum pelo processador), [MediaKind.DELETED] e [MediaKind.REACTION] (ignorados em silêncio).
 */
class OrderInboundEngine(
    private val runnerFactory: (AppDatabase) -> OrderTurnRunner,
) : InboundConversationEngine {

    override fun handlesMedia(kind: MediaKind): Boolean =
        kind != MediaKind.TEXT && kind != MediaKind.DELETED && kind != MediaKind.REACTION

    /**
     * Cliente anonimizado pelo APAGAR (`eraseClient` grava `anonymizedAt`) está aposentado: o
     * processador religa o chat a um cliente provisório NOVO no início do lote seguinte.
     */
    override suspend fun clientRetired(db: AppDatabase, clientId: String): Boolean =
        db.adegaCustomers().client(clientId)?.anonymizedAt != null

    /** Loja sem cadastro (sem linha ou nome em branco): o robô fica calado. */
    override suspend fun acceptsTurns(db: AppDatabase): Boolean = storeRegistered(db)

    /**
     * O "1" repetido só é descartado em DOIS pontos, onde processá-lo de novo não muda nada e só geraria uma segunda mensagem:
     * - no resumo do pedido (REVIEW), com a anterior ainda neste lote: o primeiro "1" grava o pedido e o segundo cairia em
     *   COMPLETE, que só reabriria o menu principal;
     * - logo depois do pedido gravado (COMPLETE), com a confirmação dele ainda na fila: mesma coisa.
     * NUNCA em passo que escolhe ou soma algo (menu principal, categoria, produto, embalagem, temperatura, quantidade, carrinho,
     * casco, endereço, pagamento, troco, 18+, exclusão de dados): ali o cliente que digita adiantado pode estar escolhendo DOIS
     * passos seguidos com o mesmo número, ou duas unidades, e descartar o segundo perderia item do pedido. Só o número "1".
     * Conversa vencida (tempo limite) também não conta: o próximo "1" recomeça a conversa em vez de confirmar.
     */
    override suspend fun isRedundantRepeat(
        db: AppDatabase,
        conversationId: String,
        body: String,
        priorReplyDedupKey: String?,
        now: Long,
    ): Boolean {
        if (parseMenuNumber(body) != 1) return false
        val dao = db.dao()
        val session = dao.conversation(conversationId) ?: return false
        val timeoutMinutes = (dao.conversationPreferences() ?: ConversationPreferencesEntity()).timeoutMinutes
        if (isOrderSessionTimedOut(session.updatedAt, now, timeoutMinutes)) return false
        return when (session.step) {
            OrderStep.REVIEW.name -> priorReplyDedupKey == null
            OrderStep.COMPLETE.name ->
                priorReplyDedupKey != null && priorReplyDedupKey.startsWith(OrderConversationCoordinator.CONFIRMATION_DEDUP_PREFIX)
            else -> false
        }
    }

    override fun open(
        db: AppDatabase,
        isBlocked: suspend (conversationId: String) -> Boolean,
    ): InboundConversationCoordinator =
        OrderConversationCoordinator(db, runnerFactory(db), isBlocked)
}

/**
 * Coordenador Room da conversa de pedidos da adega na porta [InboundConversationCoordinator].
 * Reivindica eventos em `inbound_events`, respeita [isBlocked], trata despedida pendente em
 * `HANDOFF`, rajadas antes do envio (nome e complemento de endereço) e enfileira somente linhas
 * `PENDING` na `outbox` (prefixo `confirm:` para confirmação de pedido, `reply:` para o resto).
 */
class OrderConversationCoordinator(
    private val db: AppDatabase,
    private val runner: OrderTurnRunner,
    private val isBlocked: suspend (String) -> Boolean,
) : InboundConversationCoordinator {

    /**
     * Telas que nasceram neste lote de uma escolha do cliente (o processador abre um coordenador por lote): a mensagem
     * seguinte do MESMO lote é digitação adiantada e vale, mesmo com a tela ainda na fila.
     */
    private val typedAheadScreens = mutableSetOf<String>()

    /** Telas refeitas ou reapresentadas neste lote: também não saíram ainda, mas não valem como digitação adiantada. */
    private val heldScreens = mutableSetOf<String>()

    /** A tela do passo atual: chegou (ou é a digitação adiantada), está presa na fila, ou não vai sair mais. */
    private enum class Screen { REACHED, QUEUED, LOST }

    override suspend fun process(
        turn: InboundTurn,
        preservePendingPrompt: Boolean,
    ): InboundTurnResult = db.withTransaction {
        require(turn.eventId.isNotBlank() && turn.conversationId.isNotBlank() && turn.clientId.isNotBlank())
        val dao = db.dao()

        // a. Reivindica o evento de entrada; duplicado sai sem escrever mais nada.
        if (dao.insertEvent(InboundEventEntity(turn.eventId, turn.now)) == -1L) {
            return@withTransaction InboundTurnResult(
                duplicate = true,
                reply = null,
                outboxId = null,
                unrecognizedInput = false,
            )
        }

        // b. Conversa bloqueada/pausada/snapshot obsoleto: cancela fila pendente e silencia.
        if (isBlocked(turn.conversationId)) {
            dao.cancelPendingOutbox(turn.conversationId)
            return@withTransaction InboundTurnResult(
                duplicate = false,
                reply = null,
                outboxId = null,
                unrecognizedInput = false,
            )
        }

        // b2. Loja não cadastrada (sem store_settings ou storeName em branco): cancela fila pendente e silencia.
        if (!storeRegistered(db)) {
            dao.cancelPendingOutbox(turn.conversationId)
            return@withTransaction InboundTurnResult(
                duplicate = false,
                reply = null,
                outboxId = null,
                unrecognizedInput = false,
            )
        }

        // c. Telefone detectado na notificação.
        if (turn.detectedPhone != null) {
            runner.setDetectedPhone(turn.conversationId, turn.detectedPhone)
        }

        // d. Preferências da conversa (emojis decorativos e tempo limite).
        val preferences = dao.conversationPreferences() ?: ConversationPreferencesEntity()
        val withEmojis = ConversationStyles.usesDecorativeEmojis(preferences.stylePresetId)
        val timeoutMinutes = preferences.timeoutMinutes

        val stored = runner.loadSession(turn.conversationId)

        // e. Estado em HANDOFF: devolve a despedida ainda PENDING para entrega; depois, silêncio.
        if (stored != null && stored.state.step == OrderStep.HANDOFF) {
            val farewellPending = stored.state.handoffOutboxId?.let { farewellId ->
                dao.outboxMessage(farewellId)?.takeIf {
                    it.conversationId == turn.conversationId &&
                        it.state == OUTBOX_STATE_PENDING &&
                        it.attempts < MAX_OUTBOX_ATTEMPTS
                }
            }
            return@withTransaction InboundTurnResult(
                duplicate = false,
                reply = null,
                outboxId = farewellPending?.id,
                unrecognizedInput = false,
            )
        }

        val timedOut = stored != null && isOrderSessionTimedOut(stored.updatedAt, turn.now, timeoutMinutes)
        val pendingPrompt = if (preservePendingPrompt && stored != null && !timedOut) {
            dao.pendingOutboxForConversation(turn.conversationId)
                .lastOrNull {
                    !it.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX) &&
                        it.attempts < MAX_OUTBOX_ATTEMPTS
                }
        } else {
            null
        }

        // Mensagem apagada ou reação não responde nem cancela um prompt pendente.
        if (turn.mediaKind == MediaKind.DELETED || turn.mediaKind == MediaKind.REACTION) {
            return@withTransaction InboundTurnResult(
                duplicate = false,
                reply = null,
                outboxId = pendingPrompt?.id,
                unrecognizedInput = false,
            )
        }

        // e-bis. Comprovante Pix ainda esperando para sair: o turno seguinte (áudio, foto, figurinha, "paguei", "1"...) não o
        // cancela nem responde por cima dele. Só APAGAR, status e loja, digitados como texto, passam. Fora da janela de
        // [PIX_RECEIPT_SWALLOW_WINDOW_MS] (comprovante preso) vale o comportamento de antes.
        if (pendingPrompt != null && stored != null &&
            pendingPrompt.deduplicationKey.startsWith(pendingPrompt.id + PIX_RECEIPT_MARKER) &&
            (turn.now - stored.updatedAt) in 0L..PIX_RECEIPT_SWALLOW_WINDOW_MS &&
            !cutsThroughPixReceiptGuard(turn, stored.state) &&
            pixReceiptOrderStillOpen(pendingPrompt.deduplicationKey.substringAfter(PIX_RECEIPT_MARKER))
        ) {
            return@withTransaction InboundTurnResult(
                duplicate = false,
                reply = null,
                outboxId = pendingPrompt.id,
                unrecognizedInput = false,
            )
        }

        // A entrega da tela se confere ANTES de cancelar a fila (abaixo), pelo id da linha.
        var screen = if (preservePendingPrompt && stored != null && !timedOut) {
            screenOf(turn.conversationId, stored.state)
        } else {
            Screen.REACHED
        }
        // Loja que fechou com a tela ainda na fila: ela não sai mais (é cancelada abaixo) e quem responde é o aviso.
        if (screen == Screen.QUEUED && stored != null && stored.state.step.answersAScreen() &&
            !stored.state.step.runsWithStoreClosed() && !runner.storeOpen(turn.now)
        ) {
            screen = Screen.LOST
        }

        // Menu que o cliente não viu, mas uma resposta que saiu depois dele mandou "responda N": esse número, e só ele, vale.
        if (screen == Screen.LOST && stored != null && stored.state.step == OrderStep.MAIN_MENU &&
            turn.mediaKind == MediaKind.TEXT &&
            parseMenuNumber(turn.body)?.let { suggestedSinceScreen(turn.conversationId, stored.state, it) } == true
        ) {
            screen = Screen.REACHED
        }

        // "Oi" e logo "tem skol?": o pedido passa na frente do menu que ainda não saiu. Só quando o texto diz um produto do cardápio e
        // a fila é o menu puro; o resto da rajada ("tudo bem?") continua recebendo um menu só.
        val requestOverMenu = pendingPrompt != null && stored != null && turn.mediaKind == MediaKind.TEXT && screen != Screen.LOST &&
            stored.state.step == OrderStep.MAIN_MENU && pendingPrompt.deduplicationKey == pendingPrompt.id &&
            isPlainMenu(pendingPrompt.body) && runner.storeOpen(turn.now) &&
            runner.requestsAProduct(turn.clientId, turn.body, turn.now)
        if (requestOverMenu) screen = Screen.REACHED

        // "Rua X, 10" e em seguida "cancelar" ou "na verdade são dois": não é endereço nem some; a máquina responde.
        var notAddress = false

        // f. Prompt pendente preservado durante rajadas antes do envio. Tela que não vai mais sair segue para a máquina,
        // que a reapresenta.
        if (pendingPrompt != null && stored != null && !requestOverMenu && turn.mediaKind == MediaKind.TEXT && screen != Screen.LOST) {
            val state = stored.state
            val normalized = normalizeCommand(turn.body)

            // (1) ASK_NAME: engole enquanto a pergunta do nome DESTA fase ainda não chegou ao cliente, ou enquanto há um
            // "não entendi" na fila e o balão seguinte também não é nome: o nome válido continua passando.
            if (state.step == OrderStep.ASK_NAME &&
                !isGlobalCommand(normalized, turn.body) &&
                (!nameQuestionReachedClient(turn.conversationId, turn.clientId, state.orderKey) ||
                    parseOrderClientName(turn.body) == null)
            ) {
                return@withTransaction InboundTurnResult(
                    duplicate = false,
                    reply = null,
                    outboxId = pendingPrompt.id,
                    unrecognizedInput = false,
                )
            }

            // (2) Rajada de endereço: anexa complemento ao endereço digitado somente enquanto a pergunta
            // seguinte (pagamento ou troca de casco) nascida daquele turno do endereço ainda estiver PENDING.
            if (acceptsAddressBurst(state) &&
                state.addressPromptOutboxId == pendingPrompt.id &&
                !isValidOptionAfterAddress(state, turn.body, normalized)
            ) {
                val addition = stripIgnoredNameProbeCodePoints(turn.body)
                    .replace(SEARCH_WHITESPACE, " ")
                    .trimUnicodeSpaces()
                // "Rua X, 10" e em seguida "obrigado": não faz parte do endereço.
                val belongs = addition.isNotEmpty() && !isSmallTalk(addition)
                notAddress = belongs && runner.cannotBeAddress(turn.clientId, state, addition, turn.now)
                if (belongs && !notAddress) {
                    val mergedAddress = takeCodePointsSafe("${state.address}, $addition", OrderRules.MAX_TEXT_CHARS)
                    runner.saveSession(
                        conversationId = turn.conversationId,
                        clientId = turn.clientId,
                        state = state.copy(address = mergedAddress),
                        now = turn.now,
                    )
                }
                if (!notAddress) {
                    return@withTransaction InboundTurnResult(
                        duplicate = false,
                        reply = null,
                        outboxId = pendingPrompt.id,
                        unrecognizedInput = false,
                    )
                }
                // A resposta toma o lugar da tela que não saiu, e o número dela vale.
                state.screenOutboxId?.let { heldScreens += it }
                screen = Screen.REACHED
            }

            // (2-bis) A tela deste passo ainda está na fila, de um lote anterior (ou foi reapresentada): o que o cliente
            // mandou responde a tela velha. Não escolhe nem grava nada, e a MESMA linha é entregue agora.
            if (!notAddress && screen == Screen.QUEUED && state.step.answersAScreen() && !isGlobalCommand(normalized, turn.body)) {
                return@withTransaction InboundTurnResult(
                    duplicate = false,
                    reply = null,
                    outboxId = state.screenOutboxId,
                    unrecognizedInput = false,
                )
            }

            // (3) Entrada de texto não efetiva para o passo atual (incluindo opções numéricas de
            // ASK_AGE_18 e REVIEW enquanto o prompt ainda não saiu): mantém o prompt pendente sem contar erro.
            // "1" mandado antes de a pergunta "de qual item?" sair não escolhe item nenhum; a rua passa.
            val unseenChoice = quantityQuestion(state) != null && parseMenuNumber(turn.body)?.let { it > 0 } == true
            if (!notAddress && (unseenChoice || !isEffectiveInputForStep(state, turn.body, normalized))) {
                return@withTransaction InboundTurnResult(
                    duplicate = false,
                    reply = null,
                    outboxId = pendingPrompt.id,
                    unrecognizedInput = false,
                )
            }
        }

        val previousStep = stored?.state?.step
        val fromTypedAddress = !timedOut &&
            turn.mediaKind == MediaKind.TEXT &&
            (previousStep == OrderStep.ADDRESS_TEXT || previousStep == OrderStep.ADDRESS_LOCATION_COMPLEMENT) &&
            !isBackCommand(normalizeCommand(turn.body))

        // g. Transição normal: cancela prompts antigos não-confirmação e executa o turno.
        // O resumo da chave atual precisa ter SAÍDO (SENT/UNCERTAIN) para o "1" gravar o pedido:
        // mídia, STATUS, pausa global ou falha de envio podem ter cancelado o resumo pendente.
        val reviewUndelivered = stored != null && !timedOut && stored.state.step == OrderStep.REVIEW &&
            stored.state.reviewOutboxId.let { id ->
                id == null || dao.outboxForConversation(turn.conversationId, OUTBOX_HISTORY_LIMIT)
                    .none { it.id == id && it.mayHaveArrived() }
            }
        // "Sim" escrito só confirma o que o cliente acabou de receber: o resumo tem de ser a última mensagem que saiu (contando
        // o "Avisar cliente" do dono) e a resposta tem de ser mais nova que ele.
        val lastReceived = dao.outboxForConversation(turn.conversationId, OUTBOX_HISTORY_LIMIT)
            .firstOrNull { it.mayHaveArrived() || it.state == ManualNotifyEcho.STATE }
        val answersReview = lastReceived != null && lastReceived.state == "SENT" &&
            lastReceived.id == stored?.state?.reviewOutboxId &&
            lastReceived.nextAttemptAt > 0L && turn.sentAt >= lastReceived.nextAttemptAt
        // Depois do resumo o cliente mandou outra coisa ("tira uma cerveja") e ela ficou sem resposta, ou a resposta só saiu depois
        // de ele escrever esta: nem o "ok" nem o 1 fecham o pedido sem a mudança. O resumo volta, e o próximo confirma.
        // A confirmação de outro pedido, ainda na fila, não responde a mudança nenhuma.
        val latest = dao.outboxForConversation(turn.conversationId, OUTBOX_HISTORY_LIMIT)
            .firstOrNull { it.id.startsWith(REPLY_ID_PREFIX) && !it.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX) }
        val unansweredSinceReview = stored?.state?.step == OrderStep.REVIEW && latest != null && when {
            latest.state == "SENT" && latest.nextAttemptAt == OUTBOX_LEFT_BEHIND -> true
            latest.id == stored.state.reviewOutboxId -> false
            else -> !latest.mayHaveArrived() || (latest.state == "SENT" && turn.sentAt < latest.nextAttemptAt)
        }
        // Aviso "loja fechada" só silencia a conversa se a mensagem dele SAIU; senão o próximo turno repete o aviso.
        val closedNoticeDelivered = stored != null &&
            stored.state.closedNoticeOutboxId.let { id ->
                id != null && dao.outboxForConversation(turn.conversationId, OUTBOX_HISTORY_LIMIT)
                    .any { it.id == id && it.mayHaveArrived() }
            }
        // Aviso de privacidade escrito e nunca enviado (rajada, falha): o cliente não o viu, mesmo com a marca no cadastro.
        val privacyNoticeUndelivered = dao.outboxForConversation(turn.conversationId, OUTBOX_HISTORY_LIMIT)
            .filter { PRIVACY_NOTICE in it.body }
            .let { notices -> notices.isNotEmpty() && notices.none { it.mayHaveArrived() } }
        val previousOrderKey = stored?.state?.orderKey
        dao.cancelSupersededOutbox(turn.conversationId)
        // OrderTurnRunner recomputa timedOut apenas por `(now - stored.updatedAt) > timeoutMinutes * 60_000L`;
        // para sessão presa no futuro além da tolerância, ajusta a cópia passada ao runner sem alterar o armazenamento.
        // A pergunta "de qual item?" que não saiu (falhou, cancelada) não foi vista: o número que vier não responde a ela.
        val questionLost = stored != null && quantityQuestion(stored.state) != null &&
            latest != null && latest.state != OUTBOX_STATE_PENDING && !latest.mayHaveArrived()
        val storedForRunner = if (timedOut && stored != null && stored.updatedAt > turn.now) {
            val expiredAgeMs = timeoutMinutes.coerceAtLeast(0).toLong() * 60_000L + 1L
            stored.copy(updatedAt = turn.now - expiredAgeMs)
        } else if (stored != null && questionLost) {
            stored.copy(state = stored.state.withoutQuantityQuestion())
        } else {
            stored
        }
        val outcome = runner.executeWithSession(
            stored = storedForRunner,
            conversationId = turn.conversationId,
            clientId = turn.clientId,
            input = OrderInput(text = turn.body, mediaKind = turn.mediaKind),
            now = turn.now,
            withEmojis = withEmojis,
            timeoutMinutes = timeoutMinutes,
            reviewUndelivered = reviewUndelivered || unansweredSinceReview,
            closedNoticeDelivered = closedNoticeDelivered,
            screenUndelivered = screen != Screen.REACHED,
            privacyNoticeUndelivered = privacyNoticeUndelivered,
            answersReview = answersReview && !unansweredSinceReview,
        )

        val reply = outcome.reply?.takeIf { it.isNotBlank() }
        val outboxId = reply?.let { text ->
            val id = "$REPLY_ID_PREFIX${turn.eventId}"
            val deduplicationKey = when {
                // Aviso do pedido de uma pessoa da loja: a hora vai na chave (a fila não tem coluna de hora) e é uma das
                // duas únicas linhas que saem enquanto a conversa espera a loja (ver HumanWaiting).
                outcome.humanRequested -> HumanWaiting.handoffKey(turn.conversationId, turn.now, turn.eventId)
                // Comprovante Pix: o id da linha não muda; a chave leva o marcador que a guarda e-bis reconhece.
                outcome.pixReceiptOrderId != null -> "$id$PIX_RECEIPT_MARKER${outcome.pixReceiptOrderId}"
                outcome.suggestsStoreNumber -> "$id$STORE_NUMBER_MARKER"
                // Pergunta do nome: a chave leva o cliente e a chave do pedido, para só ELA valer como "pergunta que saiu".
                outcome.step == OrderStep.ASK_NAME && !outcome.isConfirmation ->
                    "${askNamePrefix(turn.clientId, outcome.state.orderKey)}${turn.eventId}"
                !outcome.isConfirmation -> id
                !outcome.orderId.isNullOrBlank() ->
                    "$CONFIRMATION_DEDUP_PREFIX${turn.eventId}$CONFIRMATION_ORDER_MARKER${outcome.orderId}"
                else -> "$CONFIRMATION_DEDUP_PREFIX${turn.eventId}"
            }
            // O pedido sai na linha do menu: se o cliente apagar o balão do pedido antes do envio, o "oi" continua com resposta.
            if (requestOverMenu && deduplicationKey == id && dao.replaceQueuedReply(pendingPrompt!!.id, text) == 1) return@let pendingPrompt.id
            check(
                dao.enqueue(
                    OutboxEntity(
                        id = id,
                        conversationId = turn.conversationId,
                        body = text,
                        deduplicationKey = deduplicationKey,
                        state = OUTBOX_STATE_PENDING,
                        attempts = 0,
                        nextAttemptAt = 0L,
                    ),
                ) != -1L,
            ) { "Reply key already exists" }
            id
        }

        val trackedState = when {
            outcome.step == OrderStep.HANDOFF && outboxId != null ->
                outcome.state.copy(handoffOutboxId = outboxId, addressPromptOutboxId = null)

            // Depois de responder ao "cancelar", o "portão azul" que vier ainda é do endereço.
            (fromTypedAddress || notAddress) &&
                acceptsAddressBurst(outcome.state) &&
                outboxId != null ->
                outcome.state.copy(addressPromptOutboxId = outboxId)

            outcome.state.addressPromptOutboxId != null ->
                outcome.state.copy(addressPromptOutboxId = null)

            else -> outcome.state
        }
        // Resumo novo exibido (REVIEW com chave nova): guarda a outbox que o carrega.
        val summaryShown = outcome.step == OrderStep.REVIEW &&
            outcome.state.reviewedTotalCents != null &&
            outcome.state.orderKey != previousOrderKey
        val reviewTrackedState = if (summaryShown) trackedState.copy(reviewOutboxId = outboxId) else trackedState
        // Aviso "loja fechada" novo: guarda a outbox que o carrega (a janela só vale quando ela sair).
        val closedTrackedState = if (outcome.closedNoticeIssued && outboxId != null) {
            reviewTrackedState.copy(closedNoticeOutboxId = outboxId)
        } else {
            reviewTrackedState
        }
        // Qual mensagem leva a tela do passo que ficou gravado.
        val finalState = when {
            // Lista refeita ou tela reapresentada: só vale depois de SAIR, nem como digitação adiantada. Sem outbox, id
            // que nunca sai: segura até reenviar.
            outcome.menuRebuilt -> {
                outboxId?.let {
                    // A linha pode ser a do menu, que valia como digitação adiantada (ver requestOverMenu): a lista nova não vale.
                    typedAheadScreens -= it
                    heldScreens += it
                }
                closedTrackedState.copy(screenOutboxId = outboxId ?: SCREEN_UNSENT)
            }
            // Mídia ou localização sobre um carrinho que não chegou: a resposta traz só as opções, sem os itens, mesmo
            // quando refaz as categorias. O carrinho continua por ver.
            screen != Screen.REACHED && turn.mediaKind != MediaKind.TEXT && stored != null &&
                stored.state.step == OrderStep.CART && outcome.state.step == OrderStep.CART ->
                closedTrackedState.copy(screenOutboxId = stored.state.screenOutboxId)
            // Resposta lateral (status, "não entendi", mídia) ou silêncio na mesma tela: a tela continua sendo a de antes,
            // entregue ou não. Exceção: ela tomou o lugar de uma tela deste lote que ainda não saiu (a fila antiga é
            // cancelada acima) e traz o que o cliente precisa para responder: aí é ela que leva a tela, como a anterior.
            stored != null && (
                screenIdentity(stored.state) == screenIdentity(outcome.state) || stillAsksTheAddress(stored.state, outcome.state)
                ) -> {
                val before = stored.state.screenOutboxId
                val replaced = listOf(typedAheadScreens, heldScreens).firstOrNull { before != null && before in it }
                // Mesmo sem levar a tela, ela conta como deste lote: o número que ela sugere pode vir na mesma rajada.
                if (outboxId != null) replaced?.add(outboxId)
                val carries = replaced != null && outboxId != null && outcome.showsWhatToAnswer
                closedTrackedState.copy(screenOutboxId = if (carries) outboxId else before)
            }
            // Tela nova, nascida da mensagem do cliente.
            else -> {
                outboxId?.let { typedAheadScreens += it }
                closedTrackedState.copy(screenOutboxId = outboxId)
            }
        }
        if (!outcome.erased) {
            runner.saveSession(
                conversationId = turn.conversationId,
                clientId = turn.clientId,
                state = finalState,
                now = turn.now,
            )
        }

        InboundTurnResult(
            duplicate = false,
            reply = reply,
            outboxId = outboxId,
            unrecognizedInput = reply != null && outcome.unrecognizedInput,
            humanRequested = outcome.humanRequested,
            robotGaveUp = outcome.robotGaveUp,
            orderCreatedId = outcome.createdOrderId,
            erasedExclusiveConversationIds = outcome.erasedExclusiveConversationIds,
            erasedOrderIds = outcome.erasedOrderIds,
            erasedClientId = if (outcome.erased) turn.clientId else null,
        )
    }

    /**
     * O texto fura a guarda do comprovante pendente? Só `TEXT` que seja APAGAR, status ("status"/"meu pedido", ou "3" com o
     * atalho do menu valendo) ou loja ("loja"/"atendente", ou "4" com o atalho valendo). Mídia nunca fura, nem com legenda
     * que pareça comando; "0"/"menu", "1" e "2" também não. As mesmas funções da máquina, para as duas nunca divergirem.
     */
    private suspend fun cutsThroughPixReceiptGuard(turn: InboundTurn, state: OrderConversationState): Boolean {
        if (turn.mediaKind != MediaKind.TEXT) return false
        val normalized = normalizeCommand(turn.body)
        if (isApagarCommand(normalized)) return true
        val number = parseMenuNumber(turn.body)
        val menuNumbers = (number == 3 || number == 4) &&
            runner.shortcutsActiveFor(turn.clientId, state, turn.now)
        return isStatusRequest(normalized, menuNumbers, turn.body) || isHumanRequest(normalized, menuNumbers, turn.body)
    }

    private fun isGlobalCommand(normalized: String, text: String): Boolean =
        isApagarCommand(normalized) ||
            isStatusCommand(normalized) ||
            isHumanCommand(normalized) ||
            isMenuCommand(normalized, text)

    // Em RETURNABLE_BOTTLE nascido de endereço digitado, addressLocked fica false e returnToPaymentAfterBottle é true;
    // quem distingue do endereço salvo reaproveitado é addressPromptOutboxId, gravado só com fromTypedAddress.
    private fun acceptsAddressBurst(state: OrderConversationState): Boolean =
        state.address != null && state.address != PICKUP_ADDRESS && (
            (state.step == OrderStep.PAYMENT && !state.addressLocked) ||
                state.step == OrderStep.RETURNABLE_BOTTLE
        )

    private fun isValidOptionAfterAddress(
        state: OrderConversationState,
        text: String,
        normalized: String,
    ): Boolean {
        if (isGlobalCommand(normalized, text) || isBackCommand(normalized)) return true
        val choice = parsePlainMenuNumber(text)
        // "Rua das Flores" ou "Rua 15 de Novembro" e em seguida "2": sem número da casa, o dígito que chega antes da pergunta seguinte é a casa.
        val hasHouseNumber = state.address?.let(::addressHasHouseNumber) == true
        if (choice != null && !hasHouseNumber) return false
        return when (state.step) {
            OrderStep.PAYMENT -> choice != null && state.menu.getOrNull(choice - 1) != null
            OrderStep.RETURNABLE_BOTTLE -> choice != null && choice in 1..2
            else -> false
        }
    }

    private fun isEffectiveInputForStep(
        state: OrderConversationState,
        text: String,
        normalized: String,
    ): Boolean {
        if (isGlobalCommand(normalized, text)) return true
        val choice = parseMenuNumber(text)
        return when (state.step) {
            OrderStep.ASK_NAME,
            OrderStep.QUANTITY,
            OrderStep.ADDRESS_TEXT,
            OrderStep.ADDRESS_LOCATION_COMPLEMENT,
            OrderStep.COMPLETE,
            -> true

            // Passos que comprometem (18+, criação/alteração a partir do resumo e exclusão LGPD) não aceitam escolha
            // numérica enquanto o prompt ainda está PENDING; apenas comandos globais passam acima.
            OrderStep.ASK_AGE_18,
            OrderStep.REVIEW,
            OrderStep.LGPD_CONFIRM,
            -> false

            OrderStep.MAIN_MENU -> choice != null && choice in 1..4
            OrderStep.CATEGORY -> choice != null && state.menu.getOrNull(choice - 1) != null
            OrderStep.PRODUCT,
            OrderStep.VARIANT,
            OrderStep.TEMPERATURE,
            -> isBackCommand(normalized) ||
                (choice != null && state.menu.getOrNull(choice - 1) != null)

            OrderStep.CART -> {
                val cmd = normalized.trimEnd { it in "?!.,;:" }.trim()
                (cmd == "ver mais" && "more" in state.menu) ||
                    (cmd == "anteriores" && "prev" in state.menu) ||
                    (choice != null && (choice in 1..3 || (choice >= 4 && state.menu.getOrNull(choice - 4) != null)))
            }

            OrderStep.RETURNABLE_BOTTLE -> isBackCommand(normalized) || (choice != null && choice in 1..2)
            OrderStep.REPEAT_ADDRESS -> choice != null && choice in 1..3
            // O 3 (retirar na loja) só existe com a retirada ligada; sem ela a máquina recusa.
            OrderStep.ADDRESS_CHOICE -> isBackCommand(normalized) || (choice != null && choice in 1..3)
            OrderStep.NEIGHBORHOOD -> isBackCommand(normalized) ||
                (choice != null && state.menu.getOrNull(choice - 1) != null)

            OrderStep.PAYMENT -> isBackCommand(normalized) ||
                (choice != null && state.menu.getOrNull(choice - 1) != null)

            OrderStep.CHANGE -> isBackCommand(normalized) || parseCashChange(text) != CashAnswer.Invalid
            OrderStep.START, OrderStep.HANDOFF -> false
        }
    }

    /**
     * O pedido do comprovante ainda está em andamento? Se o dono o cancelou (ou já entregou) enquanto o comprovante esperava
     * para sair, a mensagem seguinte do cliente não pode ser engolida: ela segue o caminho normal, como na 0.3.4.
     */
    private suspend fun pixReceiptOrderStillOpen(orderId: String): Boolean {
        val status = db.orders().order(orderId)?.status ?: return false
        return runCatching { OrderStatus.valueOf(status) }.getOrNull()?.isOpen == true
    }

    /**
     * Alguma resposta do robô desta fase da conversa já chegou ao cliente (SENT, ou UNCERTAIN: pode ter chegado)? Só vale o que
     * saiu DEPOIS do último pedido da loja, e o aviso/lembrete desse pedido não conta: o cliente que pediu a loja na primeira
     * mensagem, ou que voltou com "0", nunca viu a pergunta do nome só porque o robô lhe disse "já avisei a loja".
     * A fila vem da linha mais nova para a mais antiga.
     */
    private suspend fun nameQuestionReachedClient(conversationId: String, clientId: String, orderKey: String): Boolean {
        val prefix = askNamePrefix(clientId, orderKey)
        return db.dao().outboxForConversation(conversationId, OUTBOX_HISTORY_LIMIT)
            .takeWhile { !it.deduplicationKey.startsWith(HumanWaiting.HANDOFF_PREFIX) }
            .any { it.deduplicationKey.startsWith(prefix) && it.mayHaveArrived() }
    }

    /**
     * Situação da tela do passo (`screenOutboxId`), pela linha dela. Sem o dado (estado de antes dele) conta como
     * entregue; UNCERTAIN também (pode ter chegado), mesmo depois do "Já conferi". Linha de outra conversa ou que sumiu
     * não chegou.
     */
    private suspend fun screenOf(conversationId: String, state: OrderConversationState): Screen {
        val id = state.screenOutboxId ?: return Screen.REACHED
        val row = db.dao().outboxMessage(id)?.takeIf { it.conversationId == conversationId } ?: return Screen.LOST
        return when {
            row.mayHaveArrived() -> Screen.REACHED
            row.state != OUTBOX_STATE_PENDING || row.attempts >= MAX_OUTBOX_ATTEMPTS -> Screen.LOST
            id in typedAheadScreens -> Screen.REACHED
            else -> Screen.QUEUED
        }
    }

    /** Depois da tela de [state] saiu uma resposta que manda responder [number]? (O comprovante Pix pede "3"; o STATUS, "4".) */
    private suspend fun suggestedSinceScreen(conversationId: String, state: OrderConversationState, number: Int): Boolean =
        db.dao().outboxForConversation(conversationId, OUTBOX_HISTORY_LIMIT)
            .takeWhile { it.id != state.screenOutboxId }
            .any { row ->
                val suggested = when {
                    row.deduplicationKey.startsWith(row.id + PIX_RECEIPT_MARKER) -> 3
                    row.deduplicationKey == row.id + STORE_NUMBER_MARKER -> 4
                    else -> null
                }
                suggested == number && screenOf(conversationId, state.copy(screenOutboxId = row.id)) == Screen.REACHED
            }

    /** Quantidade mudada ou "de qual item?" na hora do endereço: o cliente já viu a pergunta da rua, e a rua que vier logo depois vale. */
    private fun stillAsksTheAddress(before: OrderConversationState, after: OrderConversationState): Boolean =
        (before.step == OrderStep.ADDRESS_TEXT || before.step == OrderStep.ADDRESS_LOCATION_COMPLEMENT) &&
            before.step == after.step && before.orderKey == after.orderKey && before.neighborhoodId == after.neighborhoodId

    /** O que faz uma tela ser outra: passo, pedido, itens e lista. Contadores e marcas não contam. */
    private fun screenIdentity(state: OrderConversationState): List<Any?> = listOf(
        state.step,
        state.orderKey,
        state.cart,
        state.menu,
        state.page,
        state.categoryId,
        state.selectedProductId,
        state.selectedVariantId,
        state.selectedTemperature,
    )

    companion object {
        internal const val REPLY_ID_PREFIX: String = "reply:"
        internal const val CONFIRMATION_DEDUP_PREFIX: String = "confirm:"
        internal const val CONFIRMATION_ORDER_MARKER: String = "|o:"

        /** Marcador da chave de dedup do comprovante Pix: `reply:<evento>|p:<pedido>` (o id da linha continua `reply:<evento>`). */
        internal const val PIX_RECEIPT_MARKER: String = "|p:"

        /** Marcador da chave de dedup do STATUS que manda responder "4". */
        internal const val STORE_NUMBER_MARKER: String = "|n4"

        /**
         * Quanto tempo depois do turno do comprovante a guarda ainda engole o turno seguinte: espera máxima do envio (6 s) mais
         * as novas tentativas (1 s e 5 s), mais folga. Sem esse limite um comprovante preso (o dono abriu a conversa e a
         * notificação sumiu) engoliria tudo até o tempo limite da conversa.
         */
        internal const val PIX_RECEIPT_SWALLOW_WINDOW_MS: Long = 20_000L

        /**
         * Prefixo da chave de dedup da pergunta do nome: leva o cliente e a chave do pedido (com o tamanho de cada um, para
         * a chave ser inequívoca), para que resposta de OUTRO cadastro da mesma conversa nunca conte como "a pergunta saiu".
         */
        internal fun askNamePrefix(clientId: String, orderKey: String): String =
            "askname:${clientId.length}:$clientId:${orderKey.length}:$orderKey:"
        private const val OUTBOX_STATE_PENDING: String = "PENDING"
        private const val MAX_OUTBOX_ATTEMPTS: Int = 3
        private const val OUTBOX_HISTORY_LIMIT: Int = 100

        /** Marca "tela refeita sem outbox": nunca existe na fila, então o gate só cai quando uma tela nova sair. */
        private const val SCREEN_UNSENT: String = "screen:unsent"
    }
}
