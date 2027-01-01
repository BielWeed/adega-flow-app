package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.adega.domain.CatalogRepository
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.CustomerProfile
import com.barberflow.app.adega.domain.CustomerRepository
import com.barberflow.app.adega.domain.EraseResult
import com.barberflow.app.adega.domain.OrderRepository
import com.barberflow.app.adega.domain.StoreAvailability
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreRepository
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.StoreStatus
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Sessão de conversa persistida por conversa para retomar o estado entre turnos. */
data class StoredOrderSession(
    val clientId: String,
    val state: OrderConversationState,
    val updatedAt: Long,
)

/** Armazenamento da sessão de pedido por conversa (em memória ou Room). */
interface OrderSessionStore {
    suspend fun load(conversationId: String): StoredOrderSession?
    suspend fun save(
        conversationId: String,
        clientId: String,
        state: OrderConversationState,
        now: Long,
    )
}

/** Escritas de cadastro fora do contrato do domínio (confirmação do nome no 1º contato). */
interface OrderCustomerWrites {
    suspend fun confirmName(clientId: String, name: String): Boolean
}

/** Provedor do status atual da loja (aberta/fechada e permissão de álcool). */
fun interface StoreStatusProvider {
    suspend fun status(
        settings: StoreSettings,
        hours: List<StoreHours>,
        now: Long,
        zone: ZoneId,
    ): StoreStatus
}

/** Implementação padrão baseada diretamente em [StoreAvailability.evaluate]. */
object DefaultStoreStatusProvider : StoreStatusProvider {
    override suspend fun status(
        settings: StoreSettings,
        hours: List<StoreHours>,
        now: Long,
        zone: ZoneId,
    ): StoreStatus = StoreAvailability.evaluate(settings, hours, Instant.ofEpochMilli(now), zone)
}

/** Resultado completo da execução de um turno de conversa. */
data class OrderTurnOutcome(
    val step: OrderStep,
    val reply: String?,
    val unrecognizedInput: Boolean,
    val isConfirmation: Boolean,
    val orderId: String?,
    val state: OrderConversationState,
    /** true quando a resposta é um aviso "loja fechada" novo (o coordenador grava o id da outbox no estado). */
    val closedNoticeIssued: Boolean = false,
    /** A resposta traz uma lista refeita do catálogo de agora (o coordenador grava o id da outbox em `screenOutboxId`). */
    val menuRebuilt: Boolean = false,
    /** A resposta traz o que o cliente precisa para responder o passo que ficou (ver `showsWhatToAnswer`). */
    val showsWhatToAnswer: Boolean = false,
    /** O STATUS com pedidos escondidos, ou o aviso a quem quer cancelar, manda responder "4" para falar com a loja. */
    val suggestsStoreNumber: Boolean = false,
    /** O turno levou a conversa ao atendimento da loja a pedido do cliente (efeito `MarkAttention(HUMAN)`). */
    val humanRequested: Boolean = false,
    /** O robô desistiu neste turno por não entender (efeito `MarkAttention(LOOP)`): ninguém pediu a loja. */
    val robotGaveUp: Boolean = false,
    /** Id do pedido gravado AGORA por este turno (`CreateOrderResult.Created`); `AlreadyCreated` e recusas ficam null. */
    val createdOrderId: String? = null,
    /**
     * Id do pedido Pix do comprovante quando a resposta é [OrderReply.MediaPixReceipt] (senão null). O coordenador marca a
     * linha da outbox com ele: enquanto o comprovante espera para sair, o turno seguinte não o cancela (ver
     * `OrderConversationCoordinator.PIX_RECEIPT_SWALLOW_WINDOW_MS`).
     */
    val pixReceiptOrderId: String? = null,
    /** true quando o cliente foi apagado (`APAGAR`): o coordenador não deve recriar sessão vazia para ele. */
    val erased: Boolean = false,
    /** Conversas exclusivas do cliente apagado (`APAGAR`) para limpeza pós-commit de avisos na bandeja (LGPD). */
    val erasedExclusiveConversationIds: List<String> = emptyList(),
    /** Todos os pedidos do cliente apagado (`APAGAR`) para limpeza pós-commit de `OrderAlerts` (LGPD). */
    val erasedOrderIds: List<String> = emptyList(),
)

/**
 * Executa um turno completo da conversa da adega: carrega a sessão, monta [OrderTurnContext]
 * pelos repositórios, delega à [OrderStateMachine], executa `PlaceOrder` e efeitos colaterais,
 * persiste o novo estado e formata a resposta no estilo escolhido.
 */
class OrderTurnRunner(
    private val catalog: CatalogRepository,
    private val store: StoreRepository,
    private val orders: OrderRepository,
    private val customers: CustomerRepository,
    private val writes: OrderCustomerWrites,
    private val sessions: OrderSessionStore,
    private val storeStatus: StoreStatusProvider = DefaultStoreStatusProvider,
    private val newOrderKey: () -> String = { UUID.randomUUID().toString() },
) {
    private val machine = OrderStateMachine(newOrderKey)

    /** A loja está aberta em [now]? A mesma conta do contexto do turno. */
    suspend fun storeOpen(now: Long): Boolean =
        storeStatus.status(store.settings(), store.hours(), now, store.timeZone()).open

    /** [OrderStateMachine.requestsAProduct] com o cardápio de agora. */
    internal suspend fun requestsAProduct(clientId: String, text: String, now: Long): Boolean = machine.requestsAProduct(
        text,
        buildContext(clientId, OrderStep.MAIN_MENU, now, withEmojis = false, timedOut = false, reviewUndelivered = false),
    )

    /** [isNotAnAddress] com o cardápio de agora. */
    internal suspend fun cannotBeAddress(clientId: String, state: OrderConversationState, text: String, now: Long): Boolean =
        isNotAnAddress(text, buildContext(clientId, state.step, now, withEmojis = false, timedOut = false, reviewUndelivered = false))

    suspend fun run(
        conversationId: String,
        clientId: String,
        input: OrderInput,
        now: Long,
        withEmojis: Boolean,
        timeoutMinutes: Int,
        reviewUndelivered: Boolean = false,
    ): OrderTurnOutcome {
        val stored = sessions.load(conversationId)
        val outcome = executeWithSession(
            stored = stored,
            conversationId = conversationId,
            clientId = clientId,
            input = input,
            now = now,
            withEmojis = withEmojis,
            timeoutMinutes = timeoutMinutes,
            reviewUndelivered = reviewUndelivered,
        )
        if (!outcome.erased) {
            sessions.save(conversationId, clientId, outcome.state, now)
        }
        return outcome
    }

    /**
     * Executa o turno sem gravar a sessão no [OrderSessionStore], permitindo ao coordenador Room
     * anexar identificadores de outbox (`handoffOutboxId`, `addressPromptOutboxId`, `reviewOutboxId`)
     * e persistir o estado final uma única vez na transação.
     */
    internal suspend fun executeWithSession(
        stored: StoredOrderSession?,
        conversationId: String,
        clientId: String,
        input: OrderInput,
        now: Long,
        withEmojis: Boolean,
        timeoutMinutes: Int,
        reviewUndelivered: Boolean = false,
        closedNoticeDelivered: Boolean = false,
        screenUndelivered: Boolean = false,
        privacyNoticeUndelivered: Boolean = false,
        answersReview: Boolean = false,
    ): OrderTurnOutcome {
        val currentState = stored?.state ?: OrderConversationState(orderKey = newOrderKey())
        val timedOut = stored != null && (now - stored.updatedAt) > timeoutMinutes.toLong() * 60_000L

        val ctx = buildContext(
            clientId = clientId,
            currentStep = currentState.step,
            now = now,
            withEmojis = withEmojis,
            timedOut = timedOut,
            reviewUndelivered = reviewUndelivered,
            closedNoticeDelivered = closedNoticeDelivered,
            screenUndelivered = screenUndelivered,
            privacyNoticeUndelivered = privacyNoticeUndelivered,
            answersReview = answersReview,
        )

        val decision = machine.handle(currentState, input, ctx)
        var createdOrderId: String? = null
        val replyDecision = when (decision) {
            is OrderDecision.Reply -> decision
            is OrderDecision.PlaceOrder -> {
                val draft = decision.draft.copy(conversationId = conversationId)
                val result = orders.createOrder(draft, now)
                // Só `Created` é pedido novo: `AlreadyCreated` (mesma confirmação repetida) e recusas nunca avisam o dono.
                if (result is CreateOrderResult.Created) createdOrderId = result.order.order.id
                val afterCtx = if (result is CreateOrderResult.Rejected) {
                    buildContext(
                        clientId = clientId,
                        currentStep = decision.state.step,
                        now = now,
                        withEmojis = withEmojis,
                        timedOut = false,
                        reviewUndelivered = false,
                    )
                } else {
                    ctx
                }
                machine.afterOrder(decision.state, draft, result, afterCtx)
            }
        }

        var erased = false
        var erasedExclusiveConversationIds: List<String> = emptyList()
        var erasedOrderIds: List<String> = emptyList()
        var finalReply = replyDecision.reply
        for (effect in replyDecision.effects) {
            when (effect) {
                is OrderEffect.ConfirmName -> writes.confirmName(clientId, effect.name)
                OrderEffect.ConfirmAge18 -> customers.confirmAge18(clientId, now)
                OrderEffect.MarkLgpdNoticeShown -> customers.markLgpdNoticeShown(clientId, now)
                is OrderEffect.MarkAttention -> customers.markAttention(conversationId, effect.reason, now)
                is OrderEffect.MarkOrderLocation -> orders.markLocation(effect.orderId)
                OrderEffect.EraseCustomer -> {
                    val eraseResult: EraseResult
                    if (customers is RoomCustomerRepository) {
                        val eraseOutcome = customers.eraseClientWithConversations(clientId, now)
                        eraseResult = eraseOutcome.result
                        if (eraseResult is EraseResult.Erased) {
                            if (eraseOutcome.exclusiveConversationIds.isNotEmpty()) {
                                erasedExclusiveConversationIds =
                                    (erasedExclusiveConversationIds + eraseOutcome.exclusiveConversationIds).distinct()
                            }
                            if (eraseOutcome.orderIds.isNotEmpty()) {
                                erasedOrderIds = (erasedOrderIds + eraseOutcome.orderIds).distinct()
                            }
                        }
                    } else {
                        eraseResult = customers.eraseClient(clientId, now)
                    }
                    erased = true
                    if (eraseResult is EraseResult.Erased &&
                        eraseResult.openOrdersKept == 0 &&
                        finalReply is OrderReply.LgpdDeleted
                    ) {
                        finalReply = OrderReply.LgpdDeleted(openOrderNumber = null)
                    }
                }
            }
        }

        val finalState = if (erased) {
            OrderConversationState(step = OrderStep.START, orderKey = newOrderKey())
        } else {
            replyDecision.next
        }

        val formattedReply = finalReply?.let { OrderReplyFormatter(withEmojis, ctx.catalog).format(it) }
        return OrderTurnOutcome(
            step = finalState.step,
            reply = formattedReply,
            unrecognizedInput = replyDecision.unrecognizedInput,
            isConfirmation = replyDecision.isConfirmation,
            orderId = replyDecision.orderId,
            state = finalState,
            closedNoticeIssued = replyDecision.closedNoticeIssued && !erased,
            menuRebuilt = replyDecision.menuRebuilt && !erased,
            showsWhatToAnswer = finalReply?.showsWhatToAnswer(finalState.step) == true,
            suggestsStoreNumber = (finalReply as? OrderReply.OrderStatusReply)?.let { (it.hiddenCount > 0 || it.askedToCancel) && it.menuShortcuts } == true,
            humanRequested = replyDecision.effects.any { it is OrderEffect.MarkAttention && it.reason == AttentionReason.HUMAN },
            robotGaveUp = replyDecision.effects.any { it is OrderEffect.MarkAttention && it.reason == AttentionReason.LOOP },
            createdOrderId = createdOrderId,
            pixReceiptOrderId = (finalReply as? OrderReply.MediaPixReceipt)?.let { receipt ->
                // O comprovante nasce de um pedido aberto de `ctx.openOrders`; sem achá-lo pelo número, o número serve de marca.
                ctx.openOrders.firstOrNull { it.orderNumber == receipt.orderNumber }?.id ?: receipt.orderNumber.toString()
            },
            erased = erased,
            erasedExclusiveConversationIds = erasedExclusiveConversationIds,
            erasedOrderIds = erasedOrderIds,
        )
    }

    /**
     * Devolve a conversa ao robô após atendimento humano (`HANDOFF` → `START`).
     * Retorna `true` se a conversa estava em `HANDOFF`, `false` caso contrário.
     */
    suspend fun resume(conversationId: String, now: Long): Boolean {
        val stored = sessions.load(conversationId) ?: return false
        if (stored.state.step != OrderStep.HANDOFF) return false
        val resumedState = machine.resumed(stored.state)
        sessions.save(conversationId, stored.clientId, resumedState, now)
        customers.clearAttention(conversationId)
        return true
    }

    /** Registra o telefone detectado na notificação do WhatsApp no repositório de clientes já injetado. */
    suspend fun setDetectedPhone(conversationId: String, phone: String?): Boolean =
        customers.setDetectedPhone(conversationId, phone)

    internal suspend fun loadSession(conversationId: String): StoredOrderSession? =
        sessions.load(conversationId)

    /**
     * "3" e "4" são atalho do menu neste estado para este cliente? Mesma regra e mesmo cadastro (inclusive o de cliente
     * anonimizado) que a máquina usa no turno, sem montar o contexto inteiro.
     */
    internal suspend fun shortcutsActiveFor(clientId: String, state: OrderConversationState, now: Long): Boolean =
        menuNumberShortcutsActive(state, customerForContext(clientId, customers.profile(clientId), state.step, timedOut = false, now))

    internal suspend fun saveSession(
        conversationId: String,
        clientId: String,
        state: OrderConversationState,
        now: Long,
    ) {
        sessions.save(conversationId, clientId, state, now)
    }

    private suspend fun buildContext(
        clientId: String,
        currentStep: OrderStep,
        now: Long,
        withEmojis: Boolean,
        timedOut: Boolean,
        reviewUndelivered: Boolean,
        closedNoticeDelivered: Boolean = false,
        screenUndelivered: Boolean = false,
        privacyNoticeUndelivered: Boolean = false,
        answersReview: Boolean = false,
    ): OrderTurnContext {
        val catalogSnapshot = catalog.snapshot()
        val settings = store.settings()
        val hours = store.hours()
        val neighborhoods = store.neighborhoods()
        val zone = store.timeZone()
        val status = storeStatus.status(settings, hours, now, zone)
        val rawCustomer = customers.profile(clientId)
        val anonymized = rawCustomer?.anonymizedAt != null
        val customer = customerForContext(clientId, rawCustomer, currentStep, timedOut, now)
        val isNewCustomer = if (anonymized) true else customers.isNewCustomer(clientId)
        val openOrders = if (anonymized) emptyList() else orders.openOrdersForClient(clientId)
        val lastOrder = if (anonymized) null else orders.lastOrderForClient(clientId)
        return OrderTurnContext(
            catalog = catalogSnapshot,
            settings = settings,
            storeStatus = status,
            hours = hours,
            neighborhoods = neighborhoods,
            customer = customer,
            isNewCustomer = isNewCustomer,
            openOrders = openOrders,
            lastOrder = lastOrder,
            now = now,
            zone = zone,
            timedOut = timedOut,
            reviewUndelivered = reviewUndelivered,
            closedNoticeDelivered = closedNoticeDelivered,
            screenUndelivered = screenUndelivered,
            privacyNoticeUndelivered = privacyNoticeUndelivered,
            answersReview = answersReview,
            withEmojis = withEmojis,
        )
    }

    private fun customerForContext(
        clientId: String,
        rawCustomer: CustomerProfile?,
        currentStep: OrderStep,
        timedOut: Boolean,
        now: Long,
    ): CustomerProfile = when {
        rawCustomer == null -> emptyCustomerProfile(clientId, now)
        rawCustomer.anonymizedAt != null -> sanitizeAnonymizedCustomer(rawCustomer, currentStep, timedOut, now)
        else -> rawCustomer
    }

    private fun sanitizeAnonymizedCustomer(
        raw: CustomerProfile,
        currentStep: OrderStep,
        timedOut: Boolean,
        now: Long,
    ): CustomerProfile {
        val beforeNameConfirmed = timedOut ||
            currentStep == OrderStep.START ||
            currentStep == OrderStep.ASK_NAME ||
            currentStep == OrderStep.COMPLETE
        // Defesa em profundidade: registro com anonymizedAt != null nunca expõe nome nem nameConfirmed residuais.
        return CustomerProfile(
            clientId = raw.clientId,
            name = "",
            phone = "",
            nameConfirmed = false,
            savedAddress = null,
            savedReference = null,
            savedNeighborhoodId = null,
            age18ConfirmedAt = if (beforeNameConfirmed) null else raw.age18ConfirmedAt,
            // O apagar zera a marca: se ela existe, o aviso saiu depois disso.
            lgpdNoticeShownAt = raw.lgpdNoticeShownAt,
            createdAt = now,
            lastOrderAt = null,
            anonymizedAt = raw.anonymizedAt,
        )
    }

    private fun emptyCustomerProfile(clientId: String, now: Long): CustomerProfile = CustomerProfile(
        clientId = clientId,
        name = "",
        phone = "",
        nameConfirmed = false,
        savedAddress = null,
        savedReference = null,
        savedNeighborhoodId = null,
        age18ConfirmedAt = null,
        lgpdNoticeShownAt = null,
        createdAt = now,
        lastOrderAt = null,
        anonymizedAt = null,
    )
}
