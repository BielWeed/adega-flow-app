package com.barberflow.app.adega.conversation

import androidx.room.withTransaction
import com.barberflow.app.adega.data.storeRegistered
import com.barberflow.app.adega.domain.OrderRules
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.HumanWaiting
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.messaging.InboundConversationCoordinator
import com.barberflow.app.messaging.InboundConversationEngine
import com.barberflow.app.messaging.InboundTurn
import com.barberflow.app.messaging.InboundTurnResult
import com.barberflow.app.messaging.MediaKind

private val WHITESPACE_COLLAPSE = Regex("\\s+")

/**
 * Motor de entrada da adega plugado na porta [InboundConversationEngine] da Fase 1.
 * Encaminha para o coordenador todas as mídias exceto [MediaKind.TEXT] (tratado como texto
 * comum pelo processador) e [MediaKind.DELETED] (ignorado em silêncio).
 */
class OrderInboundEngine(
    private val runnerFactory: (AppDatabase) -> OrderTurnRunner,
) : InboundConversationEngine {

    override fun handlesMedia(kind: MediaKind): Boolean =
        kind != MediaKind.TEXT && kind != MediaKind.DELETED

    /**
     * Cliente anonimizado pelo APAGAR (`eraseClient` grava `anonymizedAt`) está aposentado: o
     * processador religa o chat a um cliente provisório NOVO no início do lote seguinte.
     */
    override suspend fun clientRetired(db: AppDatabase, clientId: String): Boolean =
        db.adegaCustomers().client(clientId)?.anonymizedAt != null

    /** Loja sem cadastro (sem linha ou nome em branco): o robô fica calado. */
    override suspend fun acceptsTurns(db: AppDatabase): Boolean = storeRegistered(db)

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

        val timedOut = stored != null && (turn.now - stored.updatedAt) > timeoutMinutes.toLong() * 60_000L
        val pendingPrompt = if (preservePendingPrompt && stored != null && !timedOut) {
            dao.pendingOutboxForConversation(turn.conversationId)
                .lastOrNull {
                    !it.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX) &&
                        it.attempts < MAX_OUTBOX_ATTEMPTS
                }
        } else {
            null
        }

        // Mensagem apagada não responde nem cancela um prompt pendente.
        if (turn.mediaKind == MediaKind.DELETED) {
            return@withTransaction InboundTurnResult(
                duplicate = false,
                reply = null,
                outboxId = pendingPrompt?.id,
                unrecognizedInput = false,
            )
        }

        // f. Prompt pendente preservado durante rajadas antes do envio.
        if (pendingPrompt != null && stored != null && turn.mediaKind == MediaKind.TEXT) {
            val state = stored.state
            val normalized = normalizeCommand(turn.body)

            // (1) ASK_NAME sem nenhuma resposta do robô desta fase que tenha SAÍDO: engole texto que não é comando global.
            if (state.step == OrderStep.ASK_NAME &&
                !isGlobalCommand(normalized) &&
                !nameQuestionReachedClient(turn.conversationId)
            ) {
                return@withTransaction InboundTurnResult(
                    duplicate = false,
                    reply = null,
                    outboxId = pendingPrompt.id,
                    unrecognizedInput = false,
                )
            }

            // (2) Rajada de endereço: anexa complemento ao endereço digitado somente enquanto a pergunta
            // de pagamento nascida daquele turno do endereço ainda estiver PENDING.
            if (state.step == OrderStep.PAYMENT &&
                state.address != null &&
                !state.addressLocked &&
                state.addressPromptOutboxId == pendingPrompt.id &&
                !isValidOptionForPayment(state, turn.body, normalized)
            ) {
                val addition = turn.body.trim().replace(WHITESPACE_COLLAPSE, " ")
                if (addition.isNotEmpty()) {
                    val mergedAddress = "${state.address}, $addition".take(OrderRules.MAX_TEXT_CHARS)
                    runner.saveSession(
                        conversationId = turn.conversationId,
                        clientId = turn.clientId,
                        state = state.copy(address = mergedAddress),
                        now = turn.now,
                    )
                }
                return@withTransaction InboundTurnResult(
                    duplicate = false,
                    reply = null,
                    outboxId = pendingPrompt.id,
                    unrecognizedInput = false,
                )
            }

            // (3) Entrada de texto não efetiva para o passo atual (incluindo opções numéricas de
            // ASK_AGE_18 e REVIEW enquanto o prompt ainda não saiu): mantém o prompt pendente sem contar erro.
            if (!isEffectiveInputForStep(state, turn.body, normalized)) {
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
            (previousStep == OrderStep.ADDRESS_TEXT || previousStep == OrderStep.ADDRESS_LOCATION_COMPLEMENT)

        // g. Transição normal: cancela prompts antigos não-confirmação e executa o turno.
        // O resumo da chave atual precisa ter SAÍDO (SENT/UNCERTAIN) para o "1" gravar o pedido:
        // mídia, STATUS, pausa global ou falha de envio podem ter cancelado o resumo pendente.
        val reviewUndelivered = stored != null && !timedOut && stored.state.step == OrderStep.REVIEW &&
            stored.state.reviewOutboxId.let { id ->
                id == null || dao.outboxForConversation(turn.conversationId, OUTBOX_HISTORY_LIMIT)
                    .none { it.id == id && (it.state == OUTBOX_STATE_SENT || it.state == OUTBOX_STATE_UNCERTAIN) }
            }
        // Aviso "loja fechada" só silencia a conversa se a mensagem dele SAIU; senão o próximo turno repete o aviso.
        val closedNoticeDelivered = stored != null &&
            stored.state.closedNoticeOutboxId.let { id ->
                id != null && dao.outboxForConversation(turn.conversationId, OUTBOX_HISTORY_LIMIT)
                    .any { it.id == id && (it.state == OUTBOX_STATE_SENT || it.state == OUTBOX_STATE_UNCERTAIN) }
            }
        val previousOrderKey = stored?.state?.orderKey
        dao.cancelSupersededOutbox(turn.conversationId)
        val outcome = runner.executeWithSession(
            stored = stored,
            conversationId = turn.conversationId,
            clientId = turn.clientId,
            input = OrderInput(text = turn.body, mediaKind = turn.mediaKind),
            now = turn.now,
            withEmojis = withEmojis,
            timeoutMinutes = timeoutMinutes,
            reviewUndelivered = reviewUndelivered,
            closedNoticeDelivered = closedNoticeDelivered,
        )

        val reply = outcome.reply?.takeIf { it.isNotBlank() }
        val outboxId = reply?.let { text ->
            val id = "$REPLY_ID_PREFIX${turn.eventId}"
            val deduplicationKey = when {
                // Aviso do pedido de uma pessoa da loja: a hora vai na chave (a fila não tem coluna de hora) e é uma das
                // duas únicas linhas que saem enquanto a conversa espera a loja (ver HumanWaiting).
                outcome.humanRequested -> HumanWaiting.handoffKey(turn.conversationId, turn.now, turn.eventId)
                !outcome.isConfirmation -> id
                !outcome.orderId.isNullOrBlank() ->
                    "$CONFIRMATION_DEDUP_PREFIX${turn.eventId}$CONFIRMATION_ORDER_MARKER${outcome.orderId}"
                else -> "$CONFIRMATION_DEDUP_PREFIX${turn.eventId}"
            }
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

            fromTypedAddress &&
                outcome.step == OrderStep.PAYMENT &&
                !outcome.state.addressLocked &&
                outcome.state.address != null &&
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
        val finalState = if (outcome.closedNoticeIssued && outboxId != null) {
            reviewTrackedState.copy(closedNoticeOutboxId = outboxId)
        } else {
            reviewTrackedState
        }
        runner.saveSession(
            conversationId = turn.conversationId,
            clientId = turn.clientId,
            state = finalState,
            now = turn.now,
        )

        InboundTurnResult(
            duplicate = false,
            reply = reply,
            outboxId = outboxId,
            unrecognizedInput = reply != null && outcome.unrecognizedInput,
            humanRequested = outcome.humanRequested,
            orderCreatedId = outcome.createdOrderId,
        )
    }

    private fun isGlobalCommand(normalized: String): Boolean =
        isApagarCommand(normalized) ||
            isStatusCommand(normalized) ||
            isHumanCommand(normalized) ||
            isMenuCommand(normalized)

    private fun isValidOptionForPayment(
        state: OrderConversationState,
        text: String,
        normalized: String,
    ): Boolean {
        if (isGlobalCommand(normalized) || isBackCommand(normalized)) return true
        val choice = parseMenuNumber(text)
        return choice != null && state.menu.getOrNull(choice - 1) != null
    }

    private fun isEffectiveInputForStep(
        state: OrderConversationState,
        text: String,
        normalized: String,
    ): Boolean {
        if (isGlobalCommand(normalized)) return true
        val choice = parseMenuNumber(text)
        return when (state.step) {
            OrderStep.START,
            OrderStep.ASK_NAME,
            OrderStep.QUANTITY,
            OrderStep.ADDRESS_TEXT,
            OrderStep.ADDRESS_LOCATION_COMPLEMENT,
            OrderStep.COMPLETE,
            -> true

            // Passos que comprometem (18+ e criação/alteração a partir do resumo) não aceitam escolha
            // numérica enquanto o prompt ainda está PENDING; apenas comandos globais passam acima.
            OrderStep.ASK_AGE_18,
            OrderStep.REVIEW,
            -> false

            OrderStep.MAIN_MENU -> choice != null && choice in 1..4
            OrderStep.CATEGORY -> choice != null && state.menu.getOrNull(choice - 1) != null
            OrderStep.PRODUCT -> isBackCommand(normalized) ||
                (choice != null && state.menu.getOrNull(choice - 1) != null)

            OrderStep.CART -> {
                val cmd = normalized.trimEnd { it in "?!.,;:" }.trim()
                (cmd == "ver mais" && "more" in state.menu) ||
                    (cmd == "anteriores" && "prev" in state.menu) ||
                    (choice != null && (choice in 1..3 || (choice >= 4 && state.menu.getOrNull(choice - 4) != null)))
            }

            OrderStep.RETURNABLE_BOTTLE -> isBackCommand(normalized) || (choice != null && choice in 1..2)
            OrderStep.REPEAT_ADDRESS -> choice != null && choice in 1..3
            OrderStep.ADDRESS_CHOICE -> isBackCommand(normalized) || (choice != null && choice in 1..2)
            OrderStep.NEIGHBORHOOD -> isBackCommand(normalized) ||
                (choice != null && state.menu.getOrNull(choice - 1) != null)

            OrderStep.PAYMENT -> isBackCommand(normalized) ||
                (choice != null && state.menu.getOrNull(choice - 1) != null)

            OrderStep.CHANGE -> isBackCommand(normalized) || parseCashChange(text) != CashAnswer.Invalid
            OrderStep.LGPD_CONFIRM -> choice != null && choice in 1..2
            OrderStep.HANDOFF -> false
        }
    }

    /**
     * Alguma resposta do robô desta fase da conversa já chegou ao cliente (SENT, ou UNCERTAIN: pode ter chegado)? Só vale o que
     * saiu DEPOIS do último pedido da loja, e o aviso/lembrete desse pedido não conta: o cliente que pediu a loja na primeira
     * mensagem, ou que voltou com "0", nunca viu a pergunta do nome só porque o robô lhe disse "já avisei a loja".
     * A fila vem da linha mais nova para a mais antiga.
     */
    private suspend fun nameQuestionReachedClient(conversationId: String): Boolean =
        db.dao().outboxForConversation(conversationId, OUTBOX_HISTORY_LIMIT)
            .takeWhile { !it.deduplicationKey.startsWith(HumanWaiting.HANDOFF_PREFIX) }
            .any { !HumanWaiting.isNotice(it.deduplicationKey) && (it.state == OUTBOX_STATE_SENT || it.state == OUTBOX_STATE_UNCERTAIN) }

    companion object {
        internal const val REPLY_ID_PREFIX: String = "reply:"
        internal const val CONFIRMATION_DEDUP_PREFIX: String = "confirm:"
        internal const val CONFIRMATION_ORDER_MARKER: String = "|o:"
        private const val OUTBOX_STATE_PENDING: String = "PENDING"
        private const val OUTBOX_STATE_SENT: String = "SENT"
        private const val OUTBOX_STATE_UNCERTAIN: String = "UNCERTAIN"
        private const val MAX_OUTBOX_ATTEMPTS: Int = 3
        private const val OUTBOX_HISTORY_LIMIT: Int = 100
    }
}
