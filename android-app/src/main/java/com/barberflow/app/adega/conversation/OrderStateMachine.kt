package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.adega.domain.CITY_NEIGHBORHOOD_ID
import com.barberflow.app.adega.domain.Cents
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.MenuOffer
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.conversation.paginateMenuItems
import com.barberflow.app.messaging.MediaKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

private val CLOCK_TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

/** Quanto tempo o aviso de "loja fechada" já dado a uma conversa vale antes de repetir. */
private const val CLOSED_NOTICE_WINDOW_MS: Long = 60L * 60_000L

/**
 * Máquina de estados pura da conversa de pedido da adega.
 * Não acessa banco, relógio nem I/O; devolve [OrderDecision.Reply] ou [OrderDecision.PlaceOrder]
 * para o executor externo persistir e formatar. Nunca emite [OrderReply.OrderConfirmed] fora de
 * [afterOrder] com [CreateOrderResult.Created] ou [CreateOrderResult.AlreadyCreated].
 */
class OrderStateMachine(
    private val newOrderKey: () -> String = { UUID.randomUUID().toString() },
) {

    fun handle(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision {
        val decision = decide(state, input, ctx)
        return if (decision is OrderDecision.Reply) applyClosedNoticeWindow(state, decision, ctx) else decision
    }

    /**
     * Aviso de "loja fechada" uma vez por conversa. Sem isto, cada texto recebido com a loja fechada
     * devolvia o aviso e zerava o contador do loop-breaker (a resposta não conta como "não entendi"),
     * então outro robô do outro lado mantinha o laço até a trava de respostas por conversa.
     * Com o aviso já dado e a janela valendo, a resposta some (os efeitos, como confirmar nome e 18+,
     * continuam). Loja aberta num turno qualquer encerra a janela.
     */
    private fun applyClosedNoticeWindow(
        state: OrderConversationState,
        decision: OrderDecision.Reply,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val until = state.closedNoticeUntil
        val noticeId = state.closedNoticeOutboxId
        if (ctx.storeStatus.open) {
            return if (decision.next.closedNoticeUntil == null && decision.next.closedNoticeOutboxId == null) decision
            else decision.copy(next = decision.next.copy(closedNoticeUntil = null, closedNoticeOutboxId = null))
        }
        if (decision.reply !is OrderReply.StoreClosed) {
            // Loja fechada e outra resposta (status, atendente, nome...): a janela do aviso segue valendo.
            return if (decision.next.closedNoticeUntil == until && decision.next.closedNoticeOutboxId == noticeId) decision
            else decision.copy(next = decision.next.copy(closedNoticeUntil = until, closedNoticeOutboxId = noticeId))
        }
        if (until != null && ctx.now < until && ctx.closedNoticeDelivered) {
            return decision.copy(
                reply = null,
                next = decision.next.copy(closedNoticeUntil = until, closedNoticeOutboxId = noticeId),
            )
        }
        val windowEnd = ctx.now + CLOSED_NOTICE_WINDOW_MS
        val reopensAt = ctx.storeStatus.nextOpeningAt?.toInstant()?.toEpochMilli()
        val newUntil = if (reopensAt != null && reopensAt < windowEnd) reopensAt else windowEnd
        // O id da outbox do aviso novo só existe depois que o coordenador enfileira; ele grava em seguida.
        return decision.copy(
            next = decision.next.copy(closedNoticeUntil = newUntil, closedNoticeOutboxId = null),
            closedNoticeIssued = true,
        )
    }

    private fun decide(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision {
        // 1. HANDOFF: silêncio absoluto até o dono devolver via resumed().
        if (state.step == OrderStep.HANDOFF) {
            return OrderDecision.Reply(next = state, reply = null)
        }

        // Mensagem apagada ou reação é ignorada em silêncio sem alterar contadores nem disparar comandos.
        if (input.mediaKind == MediaKind.DELETED || input.mediaKind == MediaKind.REACTION) {
            return OrderDecision.Reply(next = state, reply = null)
        }

        val isText = input.mediaKind == MediaKind.TEXT
        val normalized = if (isText) normalizeCommand(input.text) else ""

        // 2. APAGAR (LGPD) — sempre tem prioridade máxima entre comandos.
        if (isText && isApagarCommand(normalized)) {
            return OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.LGPD_CONFIRM,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.LgpdConfirm,
            )
        }

        // 3. STATUS — funciona em qualquer passo e mesmo com a loja fechada.
        if (isText && (isStatusCommand(normalized) || (state.step == OrderStep.MAIN_MENU && normalized == "3"))) {
            return handleStatus(state, ctx)
        }

        // 4. Pedido de atendimento humano — funciona em qualquer passo e com a loja fechada.
        if (isText && (isHumanCommand(normalized) || (state.step == OrderStep.MAIN_MENU && normalized == "4"))) {
            return handoffHuman(state, ctx)
        }

        // 5. Mídia (localização, comprovante Pix, áudio/foto/figurinha/outros).
        if (!isText) {
            return handleMedia(state, input.mediaKind, ctx)
        }

        // 6. 0 / menu / reiniciar.
        if (isMenuCommand(normalized)) {
            return handleMenuReset(state, ctx)
        }

        // 7. Tempo esgotado (limpa rascunho e zera minorThisSession).
        if (ctx.timedOut) {
            return handleTimeout(state, ctx)
        }

        // Confirmação LGPD precisa funcionar mesmo com a loja fechada.
        if (state.step == OrderStep.LGPD_CONFIRM) {
            return handleLgpdConfirm(state, input, ctx)
        }

        // Cadastro de nome e pergunta de maioridade 18+ rodam antes do bloqueio de loja fechada,
        // permitindo salvar nome/18+ e avisar loja fechada logo após a resposta.
        if (state.step == OrderStep.ASK_NAME) {
            return handleAskName(state, input, ctx)
        }
        if (state.step == OrderStep.ASK_AGE_18) {
            return handleAskAge18(state, input, ctx)
        }
        if (state.step == OrderStep.START && (!ctx.customer.nameConfirmed || (ctx.customer.age18ConfirmedAt == null && !state.minorThisSession))) {
            return handleStart(state, ctx)
        }

        // 8. Loja fechada (bloqueia abertura de cardápio, navegação e fechamento).
        if (!ctx.storeStatus.open) {
            return storeClosedDecision(state, ctx)
        }

        // 8-bis. Lista refeita que ainda não SAIU: o número digitado vem da tela VELHA e cairia num item que o cliente
        // não viu. Não escolhe nada: reenvia a lista de agora (porte da corrida do menu do Barber Flow, 05a9e04).
        if (ctx.rebuiltMenuUndelivered && isListDependentChoice(state, input.text, normalized)) {
            return reprintCurrentList(state, ctx, unrecognized = false)
        }

        // 9. Passo atual.
        return when (state.step) {
            OrderStep.START -> handleStart(state, ctx)
            OrderStep.ASK_NAME -> handleAskName(state, input, ctx)
            OrderStep.ASK_AGE_18 -> handleAskAge18(state, input, ctx)
            OrderStep.MAIN_MENU -> handleMainMenu(state, input, ctx)
            OrderStep.CATEGORY -> handleCategory(state, input, ctx)
            OrderStep.PRODUCT -> handleProduct(state, input, normalized, ctx)
            OrderStep.CART -> handleCart(state, input, normalized, ctx)
            OrderStep.QUANTITY -> handleQuantity(state, input, normalized, ctx)
            OrderStep.RETURNABLE_BOTTLE -> OrderCheckout.handleReturnableBottle(state, input, normalized, ctx)
            OrderStep.REPEAT_ADDRESS -> OrderCheckout.handleRepeatAddress(state, input, ctx)
            OrderStep.ADDRESS_CHOICE -> OrderCheckout.handleAddressChoice(state, input, normalized, ctx)
            OrderStep.NEIGHBORHOOD -> OrderCheckout.handleNeighborhood(state, input, normalized, ctx)
            OrderStep.ADDRESS_TEXT -> OrderCheckout.handleAddressText(state, input, normalized, ctx)
            OrderStep.ADDRESS_LOCATION_COMPLEMENT -> OrderCheckout.handleAddressLocationComplement(state, input, normalized, ctx)
            OrderStep.PAYMENT -> OrderCheckout.handlePayment(state, input, normalized, ctx, newOrderKey)
            OrderStep.CHANGE -> OrderCheckout.handleChange(state, input, normalized, ctx, newOrderKey)
            OrderStep.REVIEW -> OrderCheckout.handleReview(state, input, ctx, newOrderKey)
            OrderStep.COMPLETE -> handleComplete(state, ctx)
            OrderStep.LGPD_CONFIRM -> handleLgpdConfirm(state, input, ctx)
            OrderStep.HANDOFF -> OrderDecision.Reply(next = state, reply = null)
        }
    }

    fun afterOrder(
        state: OrderConversationState,
        draft: OrderDraft,
        result: CreateOrderResult,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply = OrderCheckout.handleAfterOrder(state, draft, result, ctx, newOrderKey)

    /** Devolve a conversa ao robô após atendimento humano (`HANDOFF` → `START`, novo `orderKey`). */
    fun resumed(state: OrderConversationState): OrderConversationState =
        if (state.step == OrderStep.HANDOFF) {
            OrderConversationState(step = OrderStep.START, orderKey = newOrderKey())
        } else {
            state
        }

    private fun isRegistrationComplete(state: OrderConversationState, ctx: OrderTurnContext): Boolean =
        ctx.customer.nameConfirmed && (ctx.customer.age18ConfirmedAt != null || state.minorThisSession)

    private fun handleStatus(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val openOrders = openOrdersNewestFirst(ctx.openOrders)
        val latest = openOrders.firstOrNull()
        val nextState = when {
            state.step == OrderStep.START && isRegistrationComplete(state, ctx) ->
                state.copy(
                    step = OrderStep.MAIN_MENU,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                    firstContact = false,
                )

            state.step == OrderStep.COMPLETE && isRegistrationComplete(state, ctx) ->
                OrderConversationState(
                    step = OrderStep.MAIN_MENU,
                    orderKey = newOrderKey(),
                    minorThisSession = state.minorThisSession,
                )

            else -> state.copy(invalidCount = 0, mediaCount = 0, softErrorCount = 0)
        }

        if (latest == null) {
            return OrderDecision.Reply(next = nextState, reply = OrderReply.OrderStatusNone)
        }

        val hasOpenCart = state.cart.isNotEmpty() &&
            state.step !in setOf(OrderStep.START, OrderStep.MAIN_MENU, OrderStep.COMPLETE)
        val canReturnToMenu = !hasOpenCart &&
            isRegistrationComplete(nextState, ctx) &&
            ctx.storeStatus.open
        val others = openOrders.drop(1).map { order ->
            OrderStatusLine(
                orderNumber = order.orderNumber,
                status = order.status,
                paymentMethod = order.paymentMethod,
                totalCents = order.totalCents,
                eta = order.estimatedDeliveryLabel,
                deliveredAt = formatEpochTime(order.deliveredAt, ctx.zone),
            )
        }
        return OrderDecision.Reply(
            next = nextState,
            reply = OrderReply.OrderStatusReply(
                orderNumber = latest.orderNumber,
                status = latest.status,
                paymentMethod = latest.paymentMethod,
                totalCents = latest.totalCents,
                eta = latest.estimatedDeliveryLabel,
                deliveredAt = formatEpochTime(latest.deliveredAt, ctx.zone),
                resumeHint = hasOpenCart,
                others = others,
                menuHint = canReturnToMenu,
            ),
        )
    }

    private fun handleMedia(
        state: OrderConversationState,
        kind: MediaKind,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (kind == MediaKind.LOCATION) {
            return handleLocationMedia(state, ctx)
        }

        if (kind in setOf(MediaKind.IMAGE, MediaKind.IMAGE_WITH_CAPTION, MediaKind.DOCUMENT) &&
            state.step in setOf(OrderStep.START, OrderStep.MAIN_MENU, OrderStep.COMPLETE)
        ) {
            val openPix = ctx.openOrders
                .filter {
                    it.paymentMethod == PaymentMethod.PIX &&
                        (it.status == OrderStatus.NEW || it.status == OrderStatus.ACCEPTED)
                }
                .maxByOrNull { it.createdAt }
            if (openPix != null) {
                return OrderDecision.Reply(
                    next = state.copy(invalidCount = 0, mediaCount = 0, softErrorCount = 0),
                    reply = OrderReply.MediaPixReceipt(openPix.orderNumber),
                    effects = listOf(OrderEffect.MarkAttention(AttentionReason.PIX_RECEIPT)),
                    unrecognizedInput = false,
                )
            }
        }

        val nextInvalid = state.invalidCount + 1
        if (nextInvalid >= 3) {
            return loopBreaker(state, ctx)
        }

        val unrecognized = state.mediaCount >= 1
        val nextMedia = state.mediaCount + 1
        val extraEffects = mutableListOf<OrderEffect>(OrderEffect.MarkAttention(AttentionReason.MEDIA))
        val targetState = when {
            state.step == OrderStep.START && !ctx.customer.nameConfirmed -> {
                extraEffects += OrderEffect.MarkLgpdNoticeShown
                state.copy(
                    step = OrderStep.ASK_NAME,
                    firstContact = true,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = nextInvalid,
                    mediaCount = nextMedia,
                    softErrorCount = 0,
                )
            }

            state.step == OrderStep.START && ctx.customer.age18ConfirmedAt == null && !state.minorThisSession ->
                state.copy(
                    step = OrderStep.ASK_AGE_18,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = nextInvalid,
                    mediaCount = nextMedia,
                    softErrorCount = 0,
                )

            state.step == OrderStep.START ->
                state.copy(
                    step = OrderStep.MAIN_MENU,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = nextInvalid,
                    mediaCount = nextMedia,
                    softErrorCount = 0,
                    firstContact = false,
                )

            state.step == OrderStep.COMPLETE ->
                OrderConversationState(
                    step = OrderStep.MAIN_MENU,
                    orderKey = newOrderKey(),
                    minorThisSession = state.minorThisSession,
                    invalidCount = nextInvalid,
                    mediaCount = nextMedia,
                )

            else -> state.copy(invalidCount = nextInvalid, mediaCount = nextMedia, softErrorCount = 0)
        }

        // A lista reapresentada sai do catálogo de agora: item que deixou de valer não aparece nem renumera o que vem depois.
        val stale = staleMenuRebuild(targetState, ctx)
        if (stale != null) {
            if (stale.next.step != targetState.step) {
                return stale.copy(effects = extraEffects + stale.effects, unrecognizedInput = unrecognized).asRebuiltMenu()
            }
            val refreshed = stale.next.copy(
                invalidCount = targetState.invalidCount,
                mediaCount = targetState.mediaCount,
                softErrorCount = 0,
            )
            return OrderDecision.Reply(
                next = refreshed,
                reply = OrderReply.MediaNotSupported(OrderReplyFormatter(ctx.withEmojis).options(requireNotNull(stale.reply))),
                effects = extraEffects,
                unrecognizedInput = unrecognized,
            ).asRebuiltMenu()
        }
        val optionsText = currentPromptOptions(targetState, ctx)
        return OrderDecision.Reply(
            next = targetState,
            reply = OrderReply.MediaNotSupported(optionsText),
            effects = extraEffects,
            unrecognizedInput = unrecognized,
            menuRebuilt = ctx.rebuiltMenuUndelivered && targetState.hasSelectableMenu(),
        )
    }

    private fun handleLocationMedia(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        return when (state.step) {
            OrderStep.ADDRESS_TEXT -> OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.ADDRESS_LOCATION_COMPLEMENT,
                    hasLocationPin = true,
                    address = LOCATION_PLACEHOLDER,
                    addressLocked = false,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.LocationReceivedAskComplement,
            )

            OrderStep.ADDRESS_CHOICE, OrderStep.NEIGHBORHOOD -> OrderCheckout.openNeighborhoods(
                state.copy(
                    hasLocationPin = true,
                    address = LOCATION_PLACEHOLDER,
                    addressLocked = false,
                    reviewedTotalCents = null,
                ),
                ctx,
                page = 0,
                afterLocation = true,
            ).let { opened ->
                // Já havia uma lista de bairros na tela do cliente e a nova pode ser outra: segura os números até ela sair.
                if (state.step == OrderStep.NEIGHBORHOOD && opened.next.menu != state.menu) opened.asRebuiltMenu() else opened
            }

            else -> {
                val effects = mutableListOf<OrderEffect>()
                val nextState = when {
                    state.step == OrderStep.START && !ctx.customer.nameConfirmed -> {
                        effects += OrderEffect.MarkLgpdNoticeShown
                        state.copy(
                            step = OrderStep.ASK_NAME,
                            firstContact = true,
                            hasLocationPin = true,
                            reviewedTotalCents = null,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
                        )
                    }

                    state.step == OrderStep.START && ctx.customer.age18ConfirmedAt == null && !state.minorThisSession ->
                        state.copy(
                            step = OrderStep.ASK_AGE_18,
                            hasLocationPin = true,
                            reviewedTotalCents = null,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
                        )

                    state.step == OrderStep.START ->
                        state.copy(
                            step = OrderStep.MAIN_MENU,
                            hasLocationPin = true,
                            reviewedTotalCents = null,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
                            firstContact = false,
                        )

                    state.step == OrderStep.COMPLETE ->
                        OrderConversationState(
                            step = OrderStep.MAIN_MENU,
                            orderKey = newOrderKey(),
                            hasLocationPin = true,
                            minorThisSession = state.minorThisSession,
                        )

                    else -> state.copy(hasLocationPin = true, invalidCount = 0, mediaCount = 0, softErrorCount = 0)
                }
                val stale = staleMenuRebuild(nextState, ctx)
                if (stale != null) {
                    if (stale.next.step != nextState.step) {
                        stale.copy(effects = effects + stale.effects).asRebuiltMenu()
                    } else {
                        OrderDecision.Reply(
                            next = stale.next,
                            reply = OrderReply.LocationNoted(OrderReplyFormatter(ctx.withEmojis).options(requireNotNull(stale.reply))),
                            effects = effects,
                        ).asRebuiltMenu()
                    }
                } else {
                    OrderDecision.Reply(
                        next = nextState,
                        reply = OrderReply.LocationNoted(currentPromptOptions(nextState, ctx)),
                        effects = effects,
                        menuRebuilt = ctx.rebuiltMenuUndelivered && nextState.hasSelectableMenu(),
                    )
                }
            }
        }
    }

    private fun handleMenuReset(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        if (!ctx.customer.nameConfirmed) {
            val effects = if (state.step == OrderStep.START) listOf(OrderEffect.MarkLgpdNoticeShown) else emptyList()
            return OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.ASK_NAME,
                    firstContact = true,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.AskName(storeDisplayName(ctx.settings)),
                effects = effects,
            )
        }
        if (ctx.customer.age18ConfirmedAt == null && !state.minorThisSession) {
            return OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.ASK_AGE_18,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.AskAge18(ctx.customer.name),
            )
        }
        if (!ctx.storeStatus.open) {
            return storeClosedDecision(state, ctx)
        }
        return OrderDecision.Reply(
            next = OrderConversationState(
                step = OrderStep.MAIN_MENU,
                orderKey = newOrderKey(),
                minorThisSession = state.minorThisSession,
            ),
            reply = OrderReply.MainMenu(ctx.customer.name, expired = false),
        )
    }

    private fun handleTimeout(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val freshKey = newOrderKey()
        if (!ctx.customer.nameConfirmed) {
            return OrderDecision.Reply(
                next = OrderConversationState(
                    step = OrderStep.ASK_NAME,
                    orderKey = freshKey,
                    firstContact = true,
                ),
                reply = OrderReply.AskName(storeDisplayName(ctx.settings)),
                effects = listOf(OrderEffect.MarkLgpdNoticeShown),
            )
        }
        if (ctx.customer.age18ConfirmedAt == null) {
            return OrderDecision.Reply(
                next = OrderConversationState(
                    step = OrderStep.ASK_AGE_18,
                    orderKey = freshKey,
                    firstContact = false,
                ),
                reply = OrderReply.AskAge18(ctx.customer.name),
            )
        }
        if (!ctx.storeStatus.open) {
            return OrderDecision.Reply(
                next = OrderConversationState(step = OrderStep.START, orderKey = freshKey),
                reply = OrderReply.StoreClosed(OrderReplyFormatter.formatOpeningHours(ctx.hours)),
            )
        }
        val wasMidFlow = state.step != OrderStep.COMPLETE && state.step != OrderStep.START
        return OrderDecision.Reply(
            next = OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = freshKey),
            reply = OrderReply.MainMenu(ctx.customer.name, expired = wasMidFlow),
        )
    }

    private fun storeClosedDecision(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val key = if (state.step == OrderStep.COMPLETE || state.cart.isNotEmpty()) newOrderKey() else state.orderKey
        return OrderDecision.Reply(
            next = OrderConversationState(
                step = OrderStep.START,
                orderKey = key,
                minorThisSession = state.minorThisSession,
            ),
            reply = OrderReply.StoreClosed(OrderReplyFormatter.formatOpeningHours(ctx.hours)),
        )
    }

    private fun handleStart(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        if (!ctx.customer.nameConfirmed) {
            return OrderDecision.Reply(
                next = OrderConversationState(
                    step = OrderStep.ASK_NAME,
                    orderKey = state.orderKey,
                    firstContact = true,
                ),
                reply = OrderReply.AskName(storeDisplayName(ctx.settings)),
                effects = listOf(OrderEffect.MarkLgpdNoticeShown),
            )
        }
        if (ctx.customer.age18ConfirmedAt == null && !state.minorThisSession) {
            return OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.ASK_AGE_18,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.AskAge18(ctx.customer.name),
            )
        }
        if (!ctx.storeStatus.open) {
            return storeClosedDecision(state, ctx)
        }
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.MAIN_MENU,
                cart = emptyList(),
                reviewedTotalCents = null,
                priceUpdatePending = false,
                menu = emptyList(),
                page = 0,
                categoryId = null,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
                firstContact = false,
            ),
            reply = OrderReply.MainMenu(ctx.customer.name, expired = false),
        )
    }

    private fun handleAskName(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (ctx.customer.nameConfirmed) {
            return handleStart(state, ctx)
        }
        val parsed = parseOrderClientName(input.text)
        if (parsed == null) {
            val nextInvalid = state.invalidCount + 1
            if (nextInvalid >= 3) {
                return loopBreaker(state, ctx)
            }
            return OrderDecision.Reply(
                next = state.copy(invalidCount = nextInvalid, mediaCount = 0, softErrorCount = 0),
                reply = OrderReply.NameInvalid,
                unrecognizedInput = true,
            )
        }
        val effects = listOf(OrderEffect.ConfirmName(parsed))
        if (ctx.customer.age18ConfirmedAt == null && !state.minorThisSession) {
            return OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.ASK_AGE_18,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.AskAge18(parsed),
                effects = effects,
            )
        }
        if (!ctx.storeStatus.open) {
            return OrderDecision.Reply(
                next = OrderConversationState(
                    step = OrderStep.START,
                    orderKey = state.orderKey,
                    minorThisSession = state.minorThisSession,
                ),
                reply = OrderReply.StoreClosed(OrderReplyFormatter.formatOpeningHours(ctx.hours)),
                effects = effects,
            )
        }
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.MAIN_MENU,
                reviewedTotalCents = null,
                menu = emptyList(),
                page = 0,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
                firstContact = false,
            ),
            reply = OrderReply.MainMenu(parsed, expired = false),
            effects = effects,
        )
    }

    private fun handleAskAge18(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        return when (parseMenuNumber(input.text)) {
            1 -> {
                val effects = listOf(OrderEffect.ConfirmAge18)
                if (!ctx.storeStatus.open) {
                    return OrderDecision.Reply(
                        next = OrderConversationState(
                            step = OrderStep.START,
                            orderKey = state.orderKey,
                            minorThisSession = false,
                        ),
                        reply = OrderReply.StoreClosed(OrderReplyFormatter.formatOpeningHours(ctx.hours)),
                        effects = effects,
                    )
                }
                when {
                    state.cart.isNotEmpty() -> openCart(
                        state = state.copy(
                            minorThisSession = false,
                            firstContact = false,
                            reviewedTotalCents = null,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
                        ),
                        cart = state.cart,
                        ctx = ctx,
                        feedback = "",
                        extraEffects = effects,
                    )

                    state.firstContact -> openCategories(
                        state = state.copy(
                            minorThisSession = false,
                            firstContact = false,
                            reviewedTotalCents = null,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
                        ),
                        ctx = ctx,
                        page = 0,
                        firstContactName = ctx.customer.name,
                        extraEffects = effects,
                    )

                    else -> OrderDecision.Reply(
                        next = state.copy(
                            step = OrderStep.MAIN_MENU,
                            minorThisSession = false,
                            firstContact = false,
                            reviewedTotalCents = null,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
                        ),
                        reply = OrderReply.MainMenu(ctx.customer.name, expired = false),
                        effects = effects,
                    )
                }
            }

            2 -> {
                val minorState = state.copy(
                    minorThisSession = true,
                    firstContact = false,
                    reviewedTotalCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                )
                if (!ctx.storeStatus.open) {
                    return OrderDecision.Reply(
                        next = OrderConversationState(
                            step = OrderStep.START,
                            orderKey = state.orderKey,
                            minorThisSession = true,
                        ),
                        reply = OrderReply.StoreClosed(OrderReplyFormatter.formatOpeningHours(ctx.hours)),
                    )
                }
                val nonAlcCategories = ctx.catalog.visibleCategories(includeAlcohol = false)
                if (nonAlcCategories.isEmpty()) {
                    return OrderDecision.Reply(
                        next = minorState.copy(step = OrderStep.START, menu = emptyList(), page = 0),
                        reply = OrderReply.MinorNoItems,
                    )
                }
                val pages = paginateMenuItems(nonAlcCategories)
                val pageItems = pages[0]
                val hasMore = pages.size > 1
                val tokens = buildList {
                    pageItems.forEach { add("cat:${it.id}") }
                    if (hasMore) add("more")
                }
                OrderDecision.Reply(
                    next = minorState.copy(
                        step = OrderStep.CATEGORY,
                        menu = tokens,
                        page = 0,
                        categoryId = null,
                    ),
                    reply = OrderReply.MinorRestricted(
                        categories = pageItems.map { it.name },
                        hasMore = hasMore,
                        hasPrevious = false,
                    ),
                )
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    private fun handleMainMenu(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        return when (parseMenuNumber(input.text)) {
            1 -> openCategories(
                state = state.copy(
                    cart = emptyList(),
                    customerBringsDeposit = null,
                    neighborhoodId = null,
                    address = null,
                    addressLocked = false,
                    paymentMethod = null,
                    cashChangeForCents = null,
                    reviewedTotalCents = null,
                    priceUpdatePending = false,
                    firstContact = false,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                ctx = ctx,
                page = 0,
            )

            2 -> OrderCheckout.startRepeatLastOrder(state, ctx)
            3 -> handleStatus(state, ctx)
            4 -> handoffHuman(state, ctx)
            else -> invalidForCurrentStep(state, ctx)
        }
    }

    private fun handleCategory(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val choice = parseMenuNumber(input.text) ?: return invalidForCurrentStep(state, ctx)
        val token = state.menu.getOrNull(choice - 1) ?: return invalidForCurrentStep(state, ctx)
        return when {
            token == "more" -> openCategories(state, ctx, page = state.page + 1).asPageChangeFrom(state)
            token == "prev" -> openCategories(state, ctx, page = (state.page - 1).coerceAtLeast(0)).asPageChangeFrom(state)
            token.startsWith("cat:") -> {
                val categoryId = token.removePrefix("cat:")
                openProducts(state, ctx, categoryId = categoryId, page = 0).fallbackToCategoriesAsRebuilt()
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    private fun handleProduct(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return openCategories(state, ctx, page = 0)
        }
        val choice = parseMenuNumber(input.text) ?: return invalidForCurrentStep(state, ctx)
        val token = state.menu.getOrNull(choice - 1) ?: return invalidForCurrentStep(state, ctx)
        return when {
            token == "more" -> openProducts(state, ctx, categoryId = state.categoryId.orEmpty(), page = state.page + 1)
                .asPageChangeFrom(state)
            token == "prev" -> openProducts(
                state,
                ctx,
                categoryId = state.categoryId.orEmpty(),
                page = (state.page - 1).coerceAtLeast(0),
            ).asPageChangeFrom(state)

            token.startsWith("offer:") -> {
                val (productId, variantId, temperature) = decodeOfferToken(token)
                    ?: return invalidForCurrentStep(state, ctx)
                val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
                val offer = ctx.catalog.offer(productId, variantId, temperature)
                if (offer == null || (!includeAlcohol && offer.product.isAlcoholic)) {
                    val outOfStockLabel = ctx.catalog.product(productId)?.let { p ->
                        formatItemLabel(p.name, ctx.catalog.variant(variantId)?.label.orEmpty(), temperature)
                    } ?: "Esse item"
                    return openProducts(
                        state = state,
                        ctx = ctx,
                        categoryId = state.categoryId.orEmpty(),
                        page = state.page,
                        outOfStockItem = outOfStockLabel,
                    ).asRebuiltMenu()
                }
                addOfferToCart(state, offer, ctx)
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    private fun addOfferToCart(
        state: OrderConversationState,
        offer: MenuOffer,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val existingIdx = state.cart.indexOfFirst {
            it.productId == offer.product.id &&
                it.variantId == offer.variant.id &&
                it.temperature == offer.temperature
        }
        val addedLine = toCartLine(offer, quantity = 1)
        val updatedCart = if (existingIdx >= 0) {
            val existing = state.cart[existingIdx]
            val newQty = existing.quantity + 1
            if (newQty > ctx.settings.maxUnitsPerItem || newQty > CartLine.MAX_QUANTITY) {
                val movedToEnd = state.cart.filterIndexed { i, _ -> i != existingIdx } + existing
                return OrderDecision.Reply(
                    next = state.copy(
                        step = OrderStep.QUANTITY,
                        cart = movedToEnd,
                        reviewedTotalCents = null,
                        menu = emptyList(),
                        page = 0,
                        invalidCount = 0,
                        mediaCount = 0,
                        softErrorCount = 1,
                    ),
                    reply = OrderReply.QuantityTooHigh(ctx.settings.maxUnitsPerItem),
                    unrecognizedInput = false,
                )
            }
            val updatedLine = addedLine.copy(
                quantity = newQty,
                priceUpdated = existing.priceUpdated || existing.unitPriceCents != addedLine.unitPriceCents,
            )
            state.cart.filterIndexed { i, _ -> i != existingIdx } + updatedLine
        } else {
            if (state.cart.size >= OrderConversationState.MAX_CART_LINES) {
                return openCart(state, state.cart, ctx, feedback = "")
            }
            state.cart + addedLine
        }

        return openCart(
            state = state.copy(customerBringsDeposit = null, reviewedTotalCents = null, invalidCount = 0, mediaCount = 0, softErrorCount = 0),
            cart = updatedCart,
            ctx = ctx,
            feedback = "Adicionado: 1x ${addedLine.label}",
        )
    }

    private fun handleCart(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val textCommand = normalized.trimEnd { it in "?!.,;:" }.trim()
        if (textCommand == "ver mais" && "more" in state.menu) {
            return openCart(state, state.cart, ctx, feedback = "", page = state.page + 1).asPageChangeFrom(state)
        }
        if (textCommand == "anteriores" && "prev" in state.menu) {
            return openCart(state, state.cart, ctx, feedback = "", page = (state.page - 1).coerceAtLeast(0)).asPageChangeFrom(state)
        }
        val choice = parseMenuNumber(input.text) ?: return invalidForCurrentStep(state, ctx)
        return when {
            choice == 1 -> {
                if (state.cart.isEmpty()) {
                    return openCategories(state, ctx, page = 0)
                }
                if (!ctx.storeStatus.alcoholAllowed && state.containsAlcohol) {
                    val removed = state.cart.filter { it.isAlcoholic }.map { it.label }
                    val remaining = state.cart.filterNot { it.isAlcoholic }
                    return OrderCheckout.handleAlcoholCutoff(state, remaining, removed, ctx)
                }
                val subtotal = state.subtotalCents
                val minOrder = ctx.settings.minOrderCents
                if (minOrder > 0L && subtotal < minOrder) {
                    val catPage = cartCategoryPage(state, ctx, page = 0)
                    return OrderDecision.Reply(
                        next = state.copy(
                            step = OrderStep.CART,
                            reviewedTotalCents = null,
                            menu = catPage.tokens,
                            page = catPage.page,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
                        ),
                        reply = OrderReply.MinOrderNotMet(
                            minOrderCents = minOrder,
                            missingCents = minOrder - subtotal,
                            cart = state.cart,
                            categoriesFrom4 = catPage.names,
                            hasMore = catPage.hasMore,
                            hasPrevious = catPage.hasPrevious,
                        ),
                    )
                }
                OrderCheckout.proceedFromCartToCheckout(state, ctx)
            }

            choice == 2 -> {
                val last = state.cart.lastOrNull() ?: return openCategories(state, ctx, page = 0)
                OrderDecision.Reply(
                    next = state.copy(
                        step = OrderStep.QUANTITY,
                        reviewedTotalCents = null,
                        menu = emptyList(),
                        page = 0,
                        invalidCount = 0,
                        mediaCount = 0,
                        softErrorCount = 0,
                    ),
                    reply = OrderReply.AskQuantity(last.label),
                )
            }

            choice == 3 -> {
                val last = state.cart.lastOrNull() ?: return openCategories(state, ctx, page = 0)
                val remaining = state.cart.dropLast(1)
                val cleanState = state.copy(
                    customerBringsDeposit = null,
                    reviewedTotalCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                )
                if (remaining.isEmpty()) {
                    openCartEmptied(cleanState, last.label, ctx)
                } else {
                    openCart(cleanState, remaining, ctx, feedback = "Removido: ${last.label}")
                }
            }

            choice >= 4 -> {
                val token = state.menu.getOrNull(choice - 4) ?: return invalidForCurrentStep(state, ctx)
                when {
                    token == "more" -> openCart(state, state.cart, ctx, feedback = "", page = state.page + 1)
                        .asPageChangeFrom(state)
                    token == "prev" -> openCart(
                        state,
                        state.cart,
                        ctx,
                        feedback = "",
                        page = (state.page - 1).coerceAtLeast(0),
                    ).asPageChangeFrom(state)

                    token.startsWith("cat:") ->
                        openProducts(state, ctx, categoryId = token.removePrefix("cat:"), page = 0).fallbackToCategoriesAsRebuilt()

                    else -> invalidForCurrentStep(state, ctx)
                }
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    private fun handleQuantity(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return openCart(state, state.cart, ctx, feedback = "")
        }
        val last = state.cart.lastOrNull() ?: return openCategories(state, ctx, page = 0)
        val qty = parseQuantity(input.text)
        if (qty == null) {
            val nextInvalid = state.invalidCount + 1
            if (nextInvalid >= 3) {
                return loopBreaker(state, ctx)
            }
            return OrderDecision.Reply(
                next = state.copy(invalidCount = nextInvalid, mediaCount = 0, softErrorCount = 0),
                reply = OrderReply.QuantityInvalid,
                unrecognizedInput = true,
            )
        }
        if (qty > ctx.settings.maxUnitsPerItem || qty > CartLine.MAX_QUANTITY) {
            if (state.softErrorCount >= 1) {
                val nextInvalid = state.invalidCount + 1
                if (nextInvalid >= 3) {
                    return loopBreaker(state, ctx)
                }
                return OrderDecision.Reply(
                    next = state.copy(
                        reviewedTotalCents = null,
                        invalidCount = nextInvalid,
                        mediaCount = 0,
                        softErrorCount = state.softErrorCount + 1,
                    ),
                    reply = OrderReply.QuantityTooHigh(ctx.settings.maxUnitsPerItem),
                    unrecognizedInput = true,
                )
            }
            return OrderDecision.Reply(
                next = state.copy(
                    reviewedTotalCents = null,
                    mediaCount = 0,
                    softErrorCount = 1,
                ),
                reply = OrderReply.QuantityTooHigh(ctx.settings.maxUnitsPerItem),
                unrecognizedInput = false,
            )
        }
        val updatedLast = last.copy(quantity = qty)
        val updatedCart = state.cart.dropLast(1) + updatedLast
        val totalOk = try {
            Cents.sum(updatedCart.map { it.lineTotalCents })
            true
        } catch (_: ArithmeticException) {
            false
        }
        if (!totalOk) {
            return handoffHuman(state, ctx)
        }
        return openCart(
            state = state.copy(customerBringsDeposit = null, reviewedTotalCents = null, invalidCount = 0, mediaCount = 0, softErrorCount = 0),
            cart = updatedCart,
            ctx = ctx,
            feedback = "Quantidade atualizada: ${qty}x ${updatedLast.label}",
        )
    }

    private fun handleComplete(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val freshKey = newOrderKey()
        if (!ctx.customer.nameConfirmed) {
            return OrderDecision.Reply(
                next = OrderConversationState(
                    step = OrderStep.ASK_NAME,
                    orderKey = freshKey,
                    firstContact = true,
                ),
                reply = OrderReply.AskName(storeDisplayName(ctx.settings)),
                effects = listOf(OrderEffect.MarkLgpdNoticeShown),
            )
        }
        if (ctx.customer.age18ConfirmedAt == null && !state.minorThisSession) {
            return OrderDecision.Reply(
                next = OrderConversationState(step = OrderStep.ASK_AGE_18, orderKey = freshKey),
                reply = OrderReply.AskAge18(ctx.customer.name),
            )
        }
        return OrderDecision.Reply(
            next = OrderConversationState(
                step = OrderStep.MAIN_MENU,
                orderKey = freshKey,
                minorThisSession = state.minorThisSession,
            ),
            reply = OrderReply.MainMenu(ctx.customer.name, expired = false),
        )
    }

    private fun handleLgpdConfirm(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        return when (parseMenuNumber(input.text)) {
            1 -> {
                val openOrderNumber = latestOpenOrder(ctx.openOrders)?.orderNumber
                OrderDecision.Reply(
                    next = OrderConversationState(step = OrderStep.START, orderKey = newOrderKey()),
                    reply = OrderReply.LgpdDeleted(openOrderNumber = openOrderNumber),
                    effects = listOf(OrderEffect.EraseCustomer),
                )
            }

            2 -> {
                when {
                    !ctx.customer.nameConfirmed -> OrderDecision.Reply(
                        next = OrderConversationState(
                            step = OrderStep.ASK_NAME,
                            orderKey = state.orderKey,
                            firstContact = true,
                        ),
                        reply = OrderReply.AskName(storeDisplayName(ctx.settings)),
                    )

                    ctx.customer.age18ConfirmedAt == null && !state.minorThisSession -> OrderDecision.Reply(
                        next = OrderConversationState(step = OrderStep.ASK_AGE_18, orderKey = state.orderKey),
                        reply = OrderReply.AskAge18(ctx.customer.name),
                    )

                    else -> OrderDecision.Reply(
                        next = OrderConversationState(
                            step = OrderStep.MAIN_MENU,
                            orderKey = newOrderKey(),
                            minorThisSession = state.minorThisSession,
                        ),
                        reply = OrderReply.MainMenu(ctx.customer.name, expired = false),
                    )
                }
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }
}

internal fun storeDisplayName(settings: StoreSettings): String =
    settings.storeName.trim().ifEmpty { "loja" }

internal fun formatItemLabel(productName: String, variantLabel: String, temperature: Temperature): String {
    val base = if (variantLabel.isBlank()) productName else "$productName $variantLabel"
    return when (temperature) {
        Temperature.COLD -> "$base · gelada"
        Temperature.NATURAL -> "$base · natural"
        Temperature.NONE -> base
    }
}

internal fun toOfferLine(offer: MenuOffer): OfferLine = OfferLine(
    label = formatItemLabel(offer.product.name, offer.variant.label, offer.temperature),
    unitPriceCents = offer.unitPriceCents,
    hasReturnableDeposit = offer.variant.hasReturnableDeposit,
)

internal fun toCartLine(offer: MenuOffer, quantity: Int = 1): CartLine = CartLine(
    productId = offer.product.id,
    variantId = offer.variant.id,
    temperature = offer.temperature,
    quantity = quantity,
    unitPriceCents = offer.unitPriceCents,
    productName = offer.product.name,
    variantLabel = offer.variant.label,
    isAlcoholic = offer.product.isAlcoholic,
    hasReturnableDeposit = offer.variant.hasReturnableDeposit,
    depositUnitCents = offer.depositUnitCents,
)

internal fun encodeOfferToken(offer: MenuOffer): String =
    "offer:${offer.product.id}|${offer.variant.id}|${offer.temperature.name}"

internal fun decodeOfferToken(token: String): Triple<String, String, Temperature>? {
    if (!token.startsWith("offer:")) return null
    val parts = token.removePrefix("offer:").split("|")
    if (parts.size != 3) return null
    val temperature = runCatching { Temperature.valueOf(parts[2]) }.getOrNull() ?: return null
    return Triple(parts[0], parts[1], temperature)
}

internal fun openOrdersNewestFirst(openOrders: List<Order>): List<Order> =
    openOrders.filter { it.status.isOpen }.sortedByDescending { it.createdAt }

internal fun latestOpenOrder(openOrders: List<Order>): Order? =
    openOrdersNewestFirst(openOrders).firstOrNull()

internal fun formatEpochTime(epochMs: Long?, zone: ZoneId): String? =
    epochMs?.let { Instant.ofEpochMilli(it).atZone(zone).format(CLOCK_TIME_FORMATTER) }

internal fun openCategories(
    state: OrderConversationState,
    ctx: OrderTurnContext,
    page: Int,
    firstContactName: String? = null,
    extraEffects: List<OrderEffect> = emptyList(),
): OrderDecision.Reply {
    val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
    val allCategories = ctx.catalog.visibleCategories(includeAlcohol = includeAlcohol)
    if (allCategories.isEmpty()) {
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.START,
                menu = emptyList(),
                page = 0,
                categoryId = null,
                reviewedTotalCents = null,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
                firstContact = false,
            ),
            reply = if (state.minorThisSession) OrderReply.MinorNoItems else OrderReply.NoItemsAvailable,
            effects = extraEffects,
        )
    }

    val pages = paginateMenuItems(allCategories)
    val effectivePage = page.coerceIn(0, pages.lastIndex)
    val pageItems = pages[effectivePage]
    val hasMore = effectivePage < pages.lastIndex
    val hasPrevious = effectivePage > 0
    val tokens = buildList {
        pageItems.forEach { add("cat:${it.id}") }
        if (hasMore) add("more")
        if (hasPrevious) add("prev")
    }

    val alcoholCutoff = if (!state.minorThisSession && !ctx.storeStatus.alcoholAllowed &&
        ctx.catalog.offers(includeAlcohol = true).any { it.product.isAlcoholic }
    ) {
        OrderReplyFormatter.formatClockMinute(ctx.settings.alcoholEndMinute)
    } else {
        null
    }

    return OrderDecision.Reply(
        next = state.copy(
            step = OrderStep.CATEGORY,
            menu = tokens,
            page = effectivePage,
            categoryId = null,
            reviewedTotalCents = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
            firstContact = false,
        ),
        reply = OrderReply.ChooseCategory(
            storeName = storeDisplayName(ctx.settings),
            categories = pageItems.map { it.name },
            firstContactName = firstContactName,
            alcoholCutoff = alcoholCutoff,
            hasMore = hasMore,
            hasPrevious = hasPrevious,
        ),
        effects = extraEffects,
    )
}

internal fun openProducts(
    state: OrderConversationState,
    ctx: OrderTurnContext,
    categoryId: String,
    page: Int,
    outOfStockItem: String? = null,
): OrderDecision.Reply {
    val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
    val category = ctx.catalog.category(categoryId)
    val allOffers = ctx.catalog.offersInCategory(categoryId, includeAlcohol = includeAlcohol)
    if (category == null || allOffers.isEmpty()) {
        return openCategories(state, ctx, page = 0)
    }

    val pages = paginateMenuItems(allOffers)
    val effectivePage = page.coerceIn(0, pages.lastIndex)
    val pageOffers = pages[effectivePage]
    val hasMore = effectivePage < pages.lastIndex
    val hasPrevious = effectivePage > 0
    val tokens = buildList {
        pageOffers.forEach { add(encodeOfferToken(it)) }
        if (hasMore) add("more")
        if (hasPrevious) add("prev")
    }

    return OrderDecision.Reply(
        next = state.copy(
            step = OrderStep.PRODUCT,
            menu = tokens,
            page = effectivePage,
            categoryId = category.id,
            reviewedTotalCents = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
            firstContact = false,
        ),
        reply = OrderReply.ChooseProduct(
            categoryName = category.name,
            offers = pageOffers.map(::toOfferLine),
            outOfStockItem = outOfStockItem,
            hasMore = hasMore,
            hasPrevious = hasPrevious,
        ),
    )
}

private const val CART_MAX_CATEGORY_SLOTS = 7
private const val CART_FIRST_PAGE_SLOTS = 6
private const val CART_MIDDLE_PAGE_SLOTS = 5
private const val CART_LAST_PAGE_MAX_SLOTS = 6

internal data class CartCategoryPage(
    val names: List<String>,
    val tokens: List<String>,
    val page: Int,
    val hasMore: Boolean,
    val hasPrevious: Boolean,
)

/**
 * Pagina categorias no passo `CART` ocupando no máximo as teclas 4️⃣..🔟 (7 slots por página),
 * deixando 1️⃣..3️⃣ livres para as ações do carrinho e mantendo `Ver mais` / `Anteriores`.
 */
internal fun <T> paginateCartCategories(items: List<T>): List<List<T>> {
    if (items.isEmpty()) return emptyList()
    if (items.size <= CART_MAX_CATEGORY_SLOTS) return listOf(items.toList())
    val pages = mutableListOf<List<T>>()
    pages += items.subList(0, CART_FIRST_PAGE_SLOTS).toList()
    var cursor = CART_FIRST_PAGE_SLOTS
    while (cursor < items.size) {
        val remaining = items.size - cursor
        val take = if (remaining <= CART_LAST_PAGE_MAX_SLOTS) remaining else CART_MIDDLE_PAGE_SLOTS
        pages += items.subList(cursor, cursor + take).toList()
        cursor += take
    }
    return pages
}

internal fun cartCategoryPage(
    state: OrderConversationState,
    ctx: OrderTurnContext,
    page: Int = 0,
): CartCategoryPage {
    val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
    val allCategories = ctx.catalog.visibleCategories(includeAlcohol = includeAlcohol)
    if (allCategories.isEmpty()) {
        return CartCategoryPage(emptyList(), emptyList(), 0, hasMore = false, hasPrevious = false)
    }
    val pages = paginateCartCategories(allCategories)
    val effectivePage = page.coerceIn(0, pages.lastIndex)
    val pageItems = pages[effectivePage]
    val hasMore = effectivePage < pages.lastIndex
    val hasPrevious = effectivePage > 0
    val tokens = buildList {
        pageItems.forEach { add("cat:${it.id}") }
        if (hasMore) add("more")
        if (hasPrevious) add("prev")
    }
    return CartCategoryPage(
        names = pageItems.map { it.name },
        tokens = tokens,
        page = effectivePage,
        hasMore = hasMore,
        hasPrevious = hasPrevious,
    )
}

internal fun openCart(
    state: OrderConversationState,
    cart: List<CartLine>,
    ctx: OrderTurnContext,
    feedback: String,
    removedItems: List<String> = emptyList(),
    variant: CartVariant = CartVariant.NORMAL,
    page: Int = 0,
    extraEffects: List<OrderEffect> = emptyList(),
): OrderDecision.Reply {
    val catPage = cartCategoryPage(state, ctx, page = page)
    val subtotal = Cents.sum(cart.map { it.lineTotalCents })
    val minOrder = ctx.settings.minOrderCents
    val missing = if (minOrder > 0L && subtotal < minOrder) minOrder - subtotal else 0L
    return OrderDecision.Reply(
        next = state.copy(
            step = OrderStep.CART,
            cart = cart,
            reviewedTotalCents = null,
            menu = catPage.tokens,
            page = catPage.page,
            categoryId = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
            firstContact = false,
        ),
        reply = OrderReply.CartSummary(
            feedback = feedback,
            cart = cart,
            minOrderMissingCents = missing,
            minOrderCents = minOrder,
            categoriesFrom4 = catPage.names,
            removedItems = removedItems,
            variant = variant,
            hasMore = catPage.hasMore,
            hasPrevious = catPage.hasPrevious,
        ),
        effects = extraEffects,
    )
}

internal fun openCartEmptied(
    state: OrderConversationState,
    removedItem: String,
    ctx: OrderTurnContext,
): OrderDecision.Reply {
    val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
    val allCategories = ctx.catalog.visibleCategories(includeAlcohol = includeAlcohol)
    if (allCategories.isEmpty()) {
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.START,
                cart = emptyList(),
                menu = emptyList(),
                page = 0,
                categoryId = null,
                reviewedTotalCents = null,
                priceUpdatePending = false,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
                firstContact = false,
            ),
            reply = if (state.minorThisSession) OrderReply.MinorNoItems else OrderReply.NoItemsAvailable,
        )
    }
    val pages = paginateMenuItems(allCategories)
    val pageItems = pages[0]
    val hasMore = pages.size > 1
    val tokens = buildList {
        pageItems.forEach { add("cat:${it.id}") }
        if (hasMore) add("more")
    }
    return OrderDecision.Reply(
        next = state.copy(
            step = OrderStep.CATEGORY,
            cart = emptyList(),
            reviewedTotalCents = null,
            priceUpdatePending = false,
            menu = tokens,
            page = 0,
            categoryId = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
            firstContact = false,
        ),
        reply = OrderReply.CartEmptied(
            removedItem = removedItem,
            categories = pageItems.map { it.name },
            hasMore = hasMore,
            hasPrevious = false,
        ),
    )
}

internal fun handoffHuman(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply =
    OrderDecision.Reply(
        next = state.copy(
            step = OrderStep.HANDOFF,
            reviewedTotalCents = null,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        ),
        reply = OrderReply.HandoffHuman(storeDisplayName(ctx.settings)),
        effects = listOf(OrderEffect.MarkAttention(AttentionReason.HUMAN)),
        unrecognizedInput = false,
    )

internal fun loopBreaker(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply =
    OrderDecision.Reply(
        next = state.copy(
            step = OrderStep.HANDOFF,
            reviewedTotalCents = null,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        ),
        reply = OrderReply.LoopBreakerHandoff(storeDisplayName(ctx.settings)),
        effects = listOf(OrderEffect.MarkAttention(AttentionReason.LOOP)),
        unrecognizedInput = false,
    )

internal fun invalidForCurrentStep(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
    val nextInvalid = state.invalidCount + 1
    if (nextInvalid >= 3) {
        return loopBreaker(state, ctx)
    }
    return reprintCurrentList(
        state.copy(invalidCount = nextInvalid, mediaCount = 0, softErrorCount = 0),
        ctx,
        unrecognized = true,
    )
}

/**
 * Repete a lista do passo atual dentro de um "não entendi". Se algum item que a tela do cliente mostra deixou de valer
 * (produto sem estoque ou desativado, categoria vazia, bairro desativado, forma de pagamento recusada), a lista é REFEITA
 * do catálogo de agora e o estado passa a guardar os itens novos: o número que o cliente digitar a seguir bate com o que
 * acabou de ver, e não com o que o estado velho guardava (porte do Barber Flow 7cdb2ae/05a9e04). Lista que ainda vale
 * sai igual, sem renumerar (item novo ou preço novo não refaz a lista).
 */
private fun reprintCurrentList(
    state: OrderConversationState,
    ctx: OrderTurnContext,
    unrecognized: Boolean,
): OrderDecision.Reply {
    val rebuilt = staleMenuRebuild(state, ctx)
    if (rebuilt != null) {
        val rebuiltReply = rebuilt.reply
        if (rebuilt.next.step != state.step || rebuiltReply == null) return rebuilt.asRebuiltMenu()
        val refreshed = rebuilt.next.copy(invalidCount = state.invalidCount, mediaCount = 0, softErrorCount = 0)
        return OrderDecision.Reply(
            next = refreshed,
            reply = OrderReply.InvalidInput(OrderReplyFormatter(ctx.withEmojis).options(rebuiltReply)),
            unrecognizedInput = unrecognized,
        ).asRebuiltMenu()
    }
    return OrderDecision.Reply(
        next = state,
        reply = OrderReply.InvalidInput(currentPromptOptions(state, ctx)),
        unrecognizedInput = unrecognized,
        menuRebuilt = ctx.rebuiltMenuUndelivered && state.hasSelectableMenu(),
    )
}

/** Passos cujo número digitado escolhe um item de uma lista guardada em [OrderConversationState.menu]. */
internal fun OrderStep.isListStep(): Boolean = when (this) {
    OrderStep.CATEGORY, OrderStep.PRODUCT, OrderStep.CART, OrderStep.NEIGHBORHOOD, OrderStep.PAYMENT -> true
    else -> false
}

private fun OrderConversationState.hasSelectableMenu(): Boolean = step.isListStep() && menu.isNotEmpty()

/** Marca a resposta como "lista refeita" quando ela deixa uma lista numerada no estado (só aí há o que segurar). */
internal fun OrderDecision.Reply.asRebuiltMenu(): OrderDecision.Reply =
    if (next.hasSelectableMenu()) copy(menuRebuilt = true) else this

/**
 * Marca a paginação ("Ver mais"/"Anteriores") como lista refeita só quando a página ou a lista exibida
 * realmente mudar, para que um número digitado em rajada antes de a nova página sair nunca escolha um item
 * que o cliente não viu.
 */
internal fun OrderDecision.Reply.asPageChangeFrom(previous: OrderConversationState): OrderDecision.Reply =
    if (next.step != previous.step || next.page != previous.page || next.menu != previous.menu) {
        asRebuiltMenu()
    } else {
        this
    }

/** Categoria escolhida que sumiu: `openProducts` volta à lista de categorias, que é uma lista refeita. */
internal fun OrderDecision.Reply.fallbackToCategoriesAsRebuilt(): OrderDecision.Reply =
    if (next.step == OrderStep.CATEGORY) asRebuiltMenu() else this

/** O texto do cliente é a escolha de um item da lista numerada (e não um comando que não depende da lista)? */
internal fun isListDependentChoice(state: OrderConversationState, text: String, normalized: String): Boolean {
    if (!state.step.isListStep()) return false
    val choice = parseMenuNumber(text)
    return when (state.step) {
        OrderStep.CART -> {
            val cmd = normalized.trimEnd { it in "?!.,;:" }.trim()
            cmd == "ver mais" || cmd == "anteriores" || (choice != null && choice >= 4)
        }

        else -> choice != null
    }
}

/**
 * Se a lista guardada no estado tem item que o catálogo de agora não aceita mais, devolve a decisão do próprio abridor
 * da lista (que reconstrói tudo do catálogo); `null` = a lista ainda vale. Item NOVO e mudança só de preço/taxa não
 * contam: o token guarda só a identidade do item e a lista repetida mostra o preço de agora.
 */
internal fun staleMenuRebuild(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply? {
    if (!isMenuStale(state, ctx)) return null
    return when (state.step) {
        OrderStep.CATEGORY -> openCategories(state, ctx, page = state.page)
        OrderStep.PRODUCT -> openProducts(state, ctx, categoryId = state.categoryId.orEmpty(), page = state.page)
        OrderStep.CART -> openCart(state, state.cart, ctx, feedback = "", page = state.page)
        OrderStep.NEIGHBORHOOD -> OrderCheckout.openNeighborhoods(state, ctx, page = state.page, afterLocation = state.hasLocationPin)
        OrderStep.PAYMENT -> OrderCheckout.openPayment(state, ctx)
        else -> null
    }
}

private fun isMenuStale(state: OrderConversationState, ctx: OrderTurnContext): Boolean {
    val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
    return when (state.step) {
        OrderStep.CATEGORY -> {
            val categories = ctx.catalog.visibleCategories(includeAlcohol = includeAlcohol)
            val pages = paginateMenuItems(categories)
            listIsStale(state, valid = categories.map { "cat:${it.id}" }.toSet(), pageCount = pages.size, requireItems = true)
        }

        OrderStep.PRODUCT -> {
            val offers = ctx.catalog.offersInCategory(state.categoryId.orEmpty(), includeAlcohol = includeAlcohol)
            val pages = paginateMenuItems(offers)
            ctx.catalog.category(state.categoryId.orEmpty()) == null ||
                listIsStale(state, valid = offers.map(::encodeOfferToken).toSet(), pageCount = pages.size, requireItems = true)
        }

        OrderStep.CART -> {
            val categories = ctx.catalog.visibleCategories(includeAlcohol = includeAlcohol)
            val pages = paginateCartCategories(categories)
            listIsStale(state, valid = categories.map { "cat:${it.id}" }.toSet(), pageCount = pages.size, requireItems = false)
        }

        OrderStep.NEIGHBORHOOD -> {
            val active = OrderCheckout.activeNeighborhoods(ctx)
            val city = ctx.settings.cityNeighborhood()
            val items = if (city != null) active + city else active
            val valid = active.map { "nb:${it.id}" }.toSet() + listOfNotNull(city?.let { CITY_TOKEN })
            active.isEmpty() ||
                listIsStale(state, valid = valid, pageCount = paginateMenuItems(items).size, requireItems = true)
        }

        OrderStep.PAYMENT -> {
            val pixOnly = ctx.settings.newNumberPixFirst && ctx.isNewCustomer
            val valid = if (pixOnly) {
                if (ctx.settings.accepts(PaymentMethod.PIX)) setOf("pay:PIX") else emptySet()
            } else {
                buildSet {
                    for (method in OrderCheckout.acceptedPaymentMethods(ctx.settings)) {
                        when (method) {
                            PaymentMethod.PIX -> add("pay:PIX")
                            PaymentMethod.CARD -> add("pay:CARD")
                            PaymentMethod.CASH -> {
                                add("pay:CASH")
                                add("pay:CASH_CHANGE")
                            }
                        }
                    }
                }
            }
            listIsStale(state, valid = valid, pageCount = 1, requireItems = true)
        }

        else -> false
    }
}

/**
 * A lista guardada em [state] tem algo que não vale mais? Item mostrado fora do conjunto [valid]; "Ver mais" sem página
 * seguinte ou "Anteriores" sem página anterior no catálogo de agora; ou nada para escolher ([requireItems]).
 */
private fun listIsStale(
    state: OrderConversationState,
    valid: Set<String>,
    pageCount: Int,
    requireItems: Boolean,
): Boolean {
    if (requireItems && valid.isEmpty()) return true
    val shown = state.menu.filter { it != "more" && it != "prev" }
    if (requireItems && shown.isEmpty()) return true
    if (shown.any { it !in valid }) return true
    val lastIndex = (pageCount - 1).coerceAtLeast(0)
    if ("more" in state.menu && state.page >= lastIndex) return true
    if ("prev" in state.menu && state.page !in 1..lastIndex) return true
    return false
}

internal fun currentPromptOptions(state: OrderConversationState, ctx: OrderTurnContext): String =
    OrderReplyFormatter(ctx.withEmojis).options(promptForStep(state, ctx))

private fun promptForStep(state: OrderConversationState, ctx: OrderTurnContext): OrderReply = when (state.step) {
    OrderStep.START -> when {
        !ctx.customer.nameConfirmed -> OrderReply.AskName(storeDisplayName(ctx.settings))
        ctx.customer.age18ConfirmedAt == null && !state.minorThisSession -> OrderReply.AskAge18(ctx.customer.name)
        else -> OrderReply.MainMenu(ctx.customer.name)
    }

    OrderStep.ASK_NAME -> OrderReply.AskName(storeDisplayName(ctx.settings))
    OrderStep.ASK_AGE_18 -> OrderReply.AskAge18(ctx.customer.name)
    OrderStep.MAIN_MENU -> OrderReply.MainMenu(ctx.customer.name)

    // As listas abaixo saem SEMPRE dos tokens guardados em `state.menu` (a tela que o cliente tem), nunca da configuração de
    // agora: o número que ele digitar é lido nesses mesmos tokens. Lista que não bate mais com o catálogo é refeita antes
    // (`staleMenuRebuild`), e aí o estado guarda os tokens novos.
    OrderStep.CATEGORY -> {
        val names = state.menu.filter { it.startsWith("cat:") }
            .mapNotNull { ctx.catalog.category(it.removePrefix("cat:"))?.name }
        OrderReply.ChooseCategory(
            storeName = storeDisplayName(ctx.settings),
            categories = names,
            hasMore = "more" in state.menu,
            hasPrevious = "prev" in state.menu,
        )
    }

    OrderStep.PRODUCT -> {
        val offers = state.menu.filter { it.startsWith("offer:") }.mapNotNull { token ->
            decodeOfferToken(token)?.let { (p, v, t) -> ctx.catalog.offer(p, v, t)?.let(::toOfferLine) }
        }
        OrderReply.ChooseProduct(
            categoryName = ctx.catalog.category(state.categoryId.orEmpty())?.name.orEmpty(),
            offers = offers,
            hasMore = "more" in state.menu,
            hasPrevious = "prev" in state.menu,
        )
    }

    OrderStep.CART -> {
        val categories = state.menu.filter { it.startsWith("cat:") }
            .mapNotNull { ctx.catalog.category(it.removePrefix("cat:"))?.name }
        OrderReply.CartSummary(
            feedback = "",
            cart = state.cart,
            categoriesFrom4 = categories,
            hasMore = "more" in state.menu,
            hasPrevious = "prev" in state.menu,
        )
    }

    OrderStep.QUANTITY -> OrderReply.AskQuantity(state.cart.lastOrNull()?.label.orEmpty())

    OrderStep.RETURNABLE_BOTTLE -> {
        val depositLines = state.cart.filter { it.hasReturnableDeposit }
        val totalDeposit = Cents.sum(depositLines.map { Cents.times(it.depositUnitCents, it.quantity) })
        OrderReply.AskBottleReturn(
            quantity = state.bottleQuantity,
            items = depositLines.map { it.labelWithoutTemperature }.distinct(),
            totalCents = totalDeposit,
        )
    }

    OrderStep.REPEAT_ADDRESS -> {
        val saved = OrderCheckout.savedAddressAndNeighborhood(ctx)
        val nb = saved?.second ?: OrderCheckout.activeNeighborhood(ctx, state.neighborhoodId)
        OrderReply.RepeatLastOrder(
            cart = state.cart,
            savedAddress = saved?.first ?: state.address.orEmpty(),
            neighborhood = nb?.name.orEmpty(),
            feeCents = nb?.deliveryFeeCents ?: 0L,
        )
    }

    OrderStep.ADDRESS_CHOICE -> {
        val saved = OrderCheckout.savedAddressAndNeighborhood(ctx)
        OrderReply.AddressChoice(
            savedAddress = saved?.first.orEmpty(),
            neighborhood = saved?.second?.name.orEmpty(),
            feeCents = saved?.second?.deliveryFeeCents ?: 0L,
        )
    }

    OrderStep.NEIGHBORHOOD -> {
        val city = ctx.settings.cityNeighborhood()
        val lines = state.menu.mapNotNull { token ->
            when {
                token == CITY_TOKEN ->
                    city?.let { NeighborhoodLine(it.name, it.deliveryFeeCents, isCityFallback = true) }
                token.startsWith("nb:") -> {
                    val id = token.removePrefix("nb:")
                    ctx.neighborhoods.firstOrNull { it.id == id }?.let { NeighborhoodLine(it.name, it.deliveryFeeCents) }
                }
                else -> null
            }
        }
        OrderReply.ChooseNeighborhood(
            neighborhoods = lines,
            afterLocation = state.hasLocationPin,
            hasMore = "more" in state.menu,
            hasPrevious = "prev" in state.menu,
            // O rodapé acompanha a lista que o cliente RECEBEU, não a configuração de agora: "Outro bairro" na lista
            // mostrada, ou páginas ainda por vir (o "Ver mais" refaz a lista e ele fecha a última página).
            hasCityOption = lines.any { it.isCityFallback } || (city != null && "more" in state.menu),
        )
    }

    OrderStep.ADDRESS_TEXT -> {
        val nb = OrderCheckout.activeNeighborhood(ctx, state.neighborhoodId)
        OrderReply.AskAddressText(nb?.name.orEmpty(), askNeighborhood = nb?.id == CITY_NEIGHBORHOOD_ID)
    }

    OrderStep.ADDRESS_LOCATION_COMPLEMENT -> OrderReply.LocationReceivedAskComplement

    OrderStep.PAYMENT -> {
        val nb = OrderCheckout.activeNeighborhood(ctx, state.neighborhoodId)
        val total = nb?.let {
            (quoteCart(state, ctx, it.deliveryFeeCents) as? CartQuote.Ok)?.quote?.totalCents
        }
        // Os métodos saem dos tokens guardados (a lista que o cliente tem): se a loja passou a aceitar outro método depois,
        // ele só aparece quando a lista for refeita; e a lista só de Pix (primeiro pedido) continua só de Pix.
        val methods = state.menu.mapNotNull { token ->
            when (token) {
                "pay:PIX" -> PaymentMethod.PIX
                "pay:CARD" -> PaymentMethod.CARD
                "pay:CASH", "pay:CASH_CHANGE" -> PaymentMethod.CASH
                else -> null
            }
        }.distinct()
        val pixOnly = state.menu == listOf("pay:PIX")
        OrderReply.ChoosePayment(
            totalCents = total,
            methods = methods,
            pixOnlyNewClient = pixOnly,
        )
    }

    OrderStep.CHANGE -> {
        val nb = OrderCheckout.activeNeighborhood(ctx, state.neighborhoodId)
        val total = nb?.let {
            (quoteCart(state, ctx, it.deliveryFeeCents) as? CartQuote.Ok)?.quote?.totalCents
        }
        OrderReply.AskChange(total)
    }

    OrderStep.REVIEW -> {
        val nb = OrderCheckout.activeNeighborhood(ctx, state.neighborhoodId)
        OrderReply.Review(
            cart = state.cart,
            neighborhood = nb?.name.orEmpty(),
            deliveryFeeCents = nb?.deliveryFeeCents ?: 0L,
            addressDisplay = state.address.orEmpty(),
            paymentMethod = state.paymentMethod ?: PaymentMethod.PIX,
            eta = ctx.settings.estimatedDeliveryLabel,
        )
    }

    OrderStep.COMPLETE -> OrderReply.MainMenu(ctx.customer.name)
    OrderStep.LGPD_CONFIRM -> OrderReply.LgpdConfirm
    OrderStep.HANDOFF -> OrderReply.HandoffHuman(storeDisplayName(ctx.settings))
}
