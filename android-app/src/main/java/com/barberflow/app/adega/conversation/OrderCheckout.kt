package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Cents
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderDraftItem
import com.barberflow.app.adega.domain.OrderRejection
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.conversation.paginateMenuItems

internal const val LOCATION_PLACEHOLDER: String = "Localização na conversa"

private const val ADDRESS_MIN_LEN = 5
private const val ADDRESS_MAX_LEN = 240
private const val COMPLEMENT_MIN_LEN = 2
private const val COMPLEMENT_MAX_LEN = 200

private val STANDARD_BILLS_CENTS = listOf(2_000L, 5_000L, 10_000L, 20_000L)
private val WHITESPACE_COLLAPSE = Regex("\\s+")

/**
 * Fluxos de fechamento, repetição, endereço/localização, pagamento, troco, revisão e
 * tradução do resultado de gravação do pedido (`CreateOrderResult`).
 */
internal object OrderCheckout {

    fun activeNeighborhoods(ctx: OrderTurnContext): List<Neighborhood> =
        ctx.neighborhoods.filter { it.active }.sortedBy { it.sortOrder }

    fun activeNeighborhood(ctx: OrderTurnContext, neighborhoodId: String?): Neighborhood? {
        if (neighborhoodId.isNullOrBlank()) return null
        return ctx.neighborhoods.firstOrNull { it.id == neighborhoodId && it.active }
    }

    fun savedAddressAndNeighborhood(ctx: OrderTurnContext): Pair<String, Neighborhood>? {
        val baseAddress = ctx.customer.savedAddress?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val neighborhood = activeNeighborhood(ctx, ctx.customer.savedNeighborhoodId) ?: return null
        val reference = ctx.customer.savedReference?.trim()?.takeIf { it.isNotBlank() }
        val fullAddress = if (reference != null && !baseAddress.contains(reference, ignoreCase = true)) {
            "$baseAddress, $reference"
        } else {
            baseAddress
        }
        return fullAddress to neighborhood
    }

    fun acceptedPaymentMethods(settings: StoreSettings): List<PaymentMethod> =
        listOf(PaymentMethod.PIX, PaymentMethod.CARD, PaymentMethod.CASH).filter(settings::accepts)

    fun orderTotalCents(state: OrderConversationState, neighborhood: Neighborhood): Long =
        Cents.sum(listOf(state.subtotalCents, state.depositCents, neighborhood.deliveryFeeCents))

    fun bottleLineFor(state: OrderConversationState): BottleLine? {
        val qty = state.bottleQuantity
        if (qty <= 0) return null
        return when (state.customerBringsDeposit) {
            true -> BottleLine.Exchange(qty)
            false -> BottleLine.Charge(qty, state.depositCents)
            null -> null
        }
    }

    /**
     * Sugere a menor nota padrão acima de [totalCents] (`20`, `50`, `100`, `200` reais),
     * ou o próximo múltiplo de `R$ 50,00` estritamente acima do total.
     */
    fun suggestBillCents(totalCents: Long): Long {
        STANDARD_BILLS_CENTS.firstOrNull { it > totalCents }?.let { return it }
        val nextMultiple = ((totalCents / 5_000L) + 1L) * 5_000L
        return nextMultiple.coerceAtMost(Cents.MAX)
    }

    fun startRepeatLastOrder(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val last = ctx.lastOrder
        if (last == null || last.items.isEmpty()) {
            return openRepeatNoHistory(state, ctx)
        }

        val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
        val rebuilt = mutableListOf<CartLine>()
        val removed = mutableListOf<String>()

        for (item in last.items) {
            val offer = if (item.productId != null && item.variantId != null) {
                ctx.catalog.offer(item.productId, item.variantId, item.temperature)
            } else {
                null
            }
            if (offer == null || (!includeAlcohol && offer.product.isAlcoholic)) {
                removed += formatItemLabel(item.productNameSnapshot, item.variantLabelSnapshot, item.temperature)
                continue
            }
            val qty = item.quantity.coerceIn(1, ctx.settings.maxUnitsPerItem)
            val existingIdx = rebuilt.indexOfFirst {
                it.productId == offer.product.id &&
                    it.variantId == offer.variant.id &&
                    it.temperature == offer.temperature
            }
            if (existingIdx >= 0) {
                val mergedQty = (rebuilt[existingIdx].quantity + qty).coerceAtMost(ctx.settings.maxUnitsPerItem)
                rebuilt[existingIdx] = toCartLine(offer, quantity = mergedQty)
            } else if (rebuilt.size < OrderConversationState.MAX_CART_LINES) {
                rebuilt += toCartLine(offer, quantity = qty)
            }
        }

        val cleanBase = state.copy(
            customerBringsDeposit = null,
            neighborhoodId = null,
            address = null,
            hasLocationPin = false,
            addressLocked = false,
            paymentMethod = null,
            cashChangeForCents = null,
            invalidCount = 0,
            mediaCount = 0,
            firstContact = false,
        )

        if (rebuilt.isEmpty()) {
            val cutoffBlocked = !state.minorThisSession && !ctx.storeStatus.alcoholAllowed &&
                last.items.any { it.isAlcoholicSnapshot }
            return if (cutoffBlocked) {
                handleAlcoholCutoff(cleanBase, emptyList(), removed, ctx)
            } else {
                openCartEmptied(cleanBase, removed.joinToString(", "), ctx)
            }
        }

        if (removed.isNotEmpty()) {
            return openCart(
                state = cleanBase,
                cart = rebuilt,
                ctx = ctx,
                feedback = "",
                removedItems = removed,
                variant = CartVariant.REPEAT_PARTIAL,
            )
        }

        val subtotal = try {
            Cents.sum(rebuilt.map { it.lineTotalCents })
        } catch (_: ArithmeticException) {
            return handoffHuman(cleanBase, ctx)
        }
        val minOrder = ctx.settings.minOrderCents
        val saved = savedAddressAndNeighborhood(ctx)
        if (saved == null || (minOrder > 0L && subtotal < minOrder)) {
            return openCart(
                state = cleanBase,
                cart = rebuilt,
                ctx = ctx,
                feedback = "Seu último pedido está no carrinho",
            )
        }

        val (savedAddr, savedNb) = saved
        val next = cleanBase.copy(
            step = OrderStep.REPEAT_ADDRESS,
            cart = rebuilt,
            menu = emptyList(),
            page = 0,
            categoryId = null,
            neighborhoodId = savedNb.id,
            address = savedAddr,
            hasLocationPin = false,
            addressLocked = false,
        )
        return OrderDecision.Reply(
            next = next,
            reply = OrderReply.RepeatLastOrder(
                cart = rebuilt,
                savedAddress = savedAddr,
                neighborhood = savedNb.name,
                feeCents = savedNb.deliveryFeeCents,
            ),
        )
    }

    private fun openRepeatNoHistory(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
        val allCategories = ctx.catalog.visibleCategories(includeAlcohol = includeAlcohol)
        if (allCategories.isEmpty()) {
            return if (state.minorThisSession) {
                OrderDecision.Reply(
                    next = state.copy(step = OrderStep.START, menu = emptyList(), page = 0, invalidCount = 0, mediaCount = 0),
                    reply = OrderReply.MinorNoItems,
                )
            } else {
                handoffHuman(state, ctx)
            }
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
                menu = tokens,
                page = 0,
                categoryId = null,
                invalidCount = 0,
                mediaCount = 0,
                firstContact = false,
            ),
            reply = OrderReply.RepeatNoHistory(
                categories = pageItems.map { it.name },
                hasMore = hasMore,
                hasPrevious = false,
            ),
        )
    }

    fun handleRepeatAddress(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        return when (parseMenuNumber(input.text)) {
            1 -> {
                val saved = savedAddressAndNeighborhood(ctx)
                val nb = saved?.second ?: activeNeighborhood(ctx, state.neighborhoodId)
                val addr = saved?.first ?: state.address?.takeIf { it.isNotBlank() }
                if (nb == null || addr == null) {
                    return openNeighborhoods(
                        state.copy(neighborhoodId = null, address = null, addressLocked = false),
                        ctx,
                        page = 0,
                        afterLocation = false,
                    )
                }
                val locked = state.copy(
                    neighborhoodId = nb.id,
                    address = addr,
                    hasLocationPin = false,
                    addressLocked = true,
                    invalidCount = 0,
                    mediaCount = 0,
                )
                if (locked.bottleQuantity > 0) {
                    askBottleReturn(locked, ctx)
                } else {
                    openPayment(locked.copy(customerBringsDeposit = null), ctx)
                }
            }

            2 -> {
                val unlocked = state.copy(
                    neighborhoodId = null,
                    address = null,
                    hasLocationPin = false,
                    addressLocked = false,
                    invalidCount = 0,
                    mediaCount = 0,
                )
                openNeighborhoods(unlocked, ctx, page = 0, afterLocation = false)
            }

            3 -> openCart(
                state = state.copy(addressLocked = false, invalidCount = 0, mediaCount = 0),
                cart = state.cart,
                ctx = ctx,
                feedback = "Seu último pedido está no carrinho",
            )

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    fun proceedFromCartToCheckout(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        if (state.bottleQuantity > 0) {
            return askBottleReturn(state, ctx)
        }
        return proceedAfterBottle(state.copy(customerBringsDeposit = null), ctx)
    }

    fun askBottleReturn(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val depositLines = state.cart.filter { it.hasReturnableDeposit }
        if (depositLines.isEmpty()) {
            return proceedAfterBottle(state.copy(customerBringsDeposit = null), ctx)
        }
        val totalDeposit = try {
            Cents.sum(depositLines.map { Cents.times(it.depositUnitCents, it.quantity) })
        } catch (_: ArithmeticException) {
            return handoffHuman(state, ctx)
        }
        val items = depositLines.map { it.labelWithoutTemperature }.distinct()
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.RETURNABLE_BOTTLE,
                menu = emptyList(),
                page = 0,
                invalidCount = 0,
                mediaCount = 0,
            ),
            reply = OrderReply.AskBottleReturn(
                quantity = state.bottleQuantity,
                items = items,
                totalCents = totalDeposit,
            ),
        )
    }

    fun handleReturnableBottle(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return openCart(state, state.cart, ctx, feedback = "")
        }
        return when (parseMenuNumber(input.text)) {
            1 -> proceedAfterBottle(state.copy(customerBringsDeposit = true, invalidCount = 0, mediaCount = 0), ctx)
            2 -> proceedAfterBottle(state.copy(customerBringsDeposit = false, invalidCount = 0, mediaCount = 0), ctx)
            else -> invalidForCurrentStep(state, ctx)
        }
    }

    private fun proceedAfterBottle(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        if (state.addressLocked && !state.address.isNullOrBlank() && activeNeighborhood(ctx, state.neighborhoodId) != null) {
            return openPayment(state, ctx)
        }
        if (!state.hasLocationPin && savedAddressAndNeighborhood(ctx) != null) {
            return openAddressChoice(state, ctx)
        }
        return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
    }

    fun openAddressChoice(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val saved = savedAddressAndNeighborhood(ctx)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        val (savedAddr, savedNb) = saved
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.ADDRESS_CHOICE,
                menu = emptyList(),
                page = 0,
                invalidCount = 0,
                mediaCount = 0,
            ),
            reply = OrderReply.AddressChoice(
                savedAddress = savedAddr,
                neighborhood = savedNb.name,
                feeCents = savedNb.deliveryFeeCents,
            ),
        )
    }

    fun handleAddressChoice(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return if (state.bottleQuantity > 0) {
                askBottleReturn(state, ctx)
            } else {
                openCart(state, state.cart, ctx, feedback = "")
            }
        }
        return when (parseMenuNumber(input.text)) {
            1 -> {
                val saved = savedAddressAndNeighborhood(ctx)
                    ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = false)
                val (savedAddr, savedNb) = saved
                val next = state.copy(
                    neighborhoodId = savedNb.id,
                    address = savedAddr,
                    hasLocationPin = false,
                    addressLocked = true,
                    invalidCount = 0,
                    mediaCount = 0,
                )
                openPayment(next, ctx)
            }

            2 -> openNeighborhoods(
                state.copy(
                    neighborhoodId = null,
                    address = null,
                    hasLocationPin = false,
                    addressLocked = false,
                ),
                ctx,
                page = 0,
                afterLocation = false,
            )

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    fun openNeighborhoods(
        state: OrderConversationState,
        ctx: OrderTurnContext,
        page: Int,
        afterLocation: Boolean,
    ): OrderDecision.Reply {
        val active = activeNeighborhoods(ctx)
        if (active.isEmpty()) {
            return handoffHuman(state, ctx)
        }
        val pages = paginateMenuItems(active)
        val effectivePage = page.coerceIn(0, pages.lastIndex)
        val pageItems = pages[effectivePage]
        val hasMore = effectivePage < pages.lastIndex
        val hasPrevious = effectivePage > 0
        val tokens = buildList {
            pageItems.forEach { add("nb:${it.id}") }
            if (hasMore) add("more")
            if (hasPrevious) add("prev")
        }
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.NEIGHBORHOOD,
                menu = tokens,
                page = effectivePage,
                neighborhoodId = null,
                invalidCount = 0,
                mediaCount = 0,
            ),
            reply = OrderReply.ChooseNeighborhood(
                neighborhoods = pageItems.map { NeighborhoodLine(it.name, it.deliveryFeeCents) },
                afterLocation = afterLocation,
                hasMore = hasMore,
                hasPrevious = hasPrevious,
            ),
        )
    }

    fun handleNeighborhood(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return when {
                !state.hasLocationPin && savedAddressAndNeighborhood(ctx) != null -> openAddressChoice(state, ctx)
                state.bottleQuantity > 0 -> askBottleReturn(state, ctx)
                else -> openCart(state, state.cart, ctx, feedback = "")
            }
        }
        val choice = parseMenuNumber(input.text) ?: return invalidForCurrentStep(state, ctx)
        val token = state.menu.getOrNull(choice - 1) ?: return invalidForCurrentStep(state, ctx)
        return when {
            token == "more" -> openNeighborhoods(state, ctx, page = state.page + 1, afterLocation = state.hasLocationPin)
            token == "prev" -> openNeighborhoods(
                state,
                ctx,
                page = (state.page - 1).coerceAtLeast(0),
                afterLocation = state.hasLocationPin,
            )

            token.startsWith("nb:") -> {
                val nbId = token.removePrefix("nb:")
                val nb = activeNeighborhood(ctx, nbId)
                    ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
                if (state.hasLocationPin) {
                    OrderDecision.Reply(
                        next = state.copy(
                            step = OrderStep.ADDRESS_LOCATION_COMPLEMENT,
                            neighborhoodId = nb.id,
                            address = LOCATION_PLACEHOLDER,
                            hasLocationPin = true,
                            addressLocked = false,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                        ),
                        reply = OrderReply.LocationReceivedAskComplement,
                    )
                } else {
                    OrderDecision.Reply(
                        next = state.copy(
                            step = OrderStep.ADDRESS_TEXT,
                            neighborhoodId = nb.id,
                            address = null,
                            hasLocationPin = false,
                            addressLocked = false,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                        ),
                        reply = OrderReply.AskAddressText(nb.name),
                    )
                }
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    fun handleAddressText(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        }
        val cleaned = input.text.trim().replace(WHITESPACE_COLLAPSE, " ")
        if (cleaned.length !in ADDRESS_MIN_LEN..ADDRESS_MAX_LEN) {
            return invalidFreeText(state, OrderReply.AddressInvalid, ctx)
        }
        val next = state.copy(
            address = cleaned,
            hasLocationPin = false,
            addressLocked = false,
            invalidCount = 0,
            mediaCount = 0,
        )
        return proceedAfterAddressEntry(next, ctx)
    }

    fun handleAddressLocationComplement(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return openNeighborhoods(state, ctx, page = 0, afterLocation = true)
        }
        val cleaned = input.text.trim().replace(WHITESPACE_COLLAPSE, " ")
        if (cleaned.length !in COMPLEMENT_MIN_LEN..COMPLEMENT_MAX_LEN) {
            return invalidFreeText(state, OrderReply.AddressInvalid, ctx)
        }
        val combined = "$LOCATION_PLACEHOLDER — $cleaned"
        val next = state.copy(
            address = combined,
            hasLocationPin = true,
            addressLocked = false,
            invalidCount = 0,
            mediaCount = 0,
        )
        return proceedAfterAddressEntry(next, ctx)
    }

    private fun proceedAfterAddressEntry(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        if (state.bottleQuantity > 0 && state.customerBringsDeposit == null) {
            return askBottleReturn(state.copy(addressLocked = true), ctx)
        }
        return openPayment(state, ctx)
    }

    fun openPayment(
        state: OrderConversationState,
        ctx: OrderTurnContext,
        forcePixOnlyNewClient: Boolean = false,
    ): OrderDecision.Reply {
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        val totalCents = try {
            orderTotalCents(state, nb)
        } catch (_: ArithmeticException) {
            return handoffHuman(state, ctx)
        }
        val pixOnly = forcePixOnlyNewClient || (ctx.settings.newNumberPixFirst && ctx.isNewCustomer)
        if (pixOnly) {
            if (!ctx.settings.accepts(PaymentMethod.PIX)) {
                return handoffHuman(state, ctx)
            }
            return OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.PAYMENT,
                    menu = listOf("pay:PIX"),
                    page = 0,
                    paymentMethod = null,
                    cashChangeForCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                ),
                reply = OrderReply.ChoosePayment(
                    totalCents = totalCents,
                    methods = listOf(PaymentMethod.PIX),
                    pixOnlyNewClient = true,
                ),
            )
        }
        val methods = acceptedPaymentMethods(ctx.settings)
        if (methods.isEmpty()) {
            return handoffHuman(state, ctx)
        }
        val tokens = buildList {
            for (method in methods) {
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
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.PAYMENT,
                menu = tokens,
                page = 0,
                paymentMethod = null,
                cashChangeForCents = null,
                invalidCount = 0,
                mediaCount = 0,
            ),
            reply = OrderReply.ChoosePayment(
                totalCents = totalCents,
                methods = methods,
                pixOnlyNewClient = false,
            ),
        )
    }

    fun handlePayment(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return when {
                state.addressLocked && savedAddressAndNeighborhood(ctx) != null -> openAddressChoice(state, ctx)
                state.hasLocationPin -> OrderDecision.Reply(
                    next = state.copy(step = OrderStep.ADDRESS_LOCATION_COMPLEMENT, menu = emptyList(), invalidCount = 0, mediaCount = 0),
                    reply = OrderReply.LocationReceivedAskComplement,
                )

                else -> {
                    val nb = activeNeighborhood(ctx, state.neighborhoodId)
                    if (nb != null) {
                        OrderDecision.Reply(
                            next = state.copy(step = OrderStep.ADDRESS_TEXT, menu = emptyList(), invalidCount = 0, mediaCount = 0),
                            reply = OrderReply.AskAddressText(nb.name),
                        )
                    } else {
                        openNeighborhoods(state, ctx, page = 0, afterLocation = false)
                    }
                }
            }
        }
        val choice = parseMenuNumber(input.text) ?: return invalidForCurrentStep(state, ctx)
        val token = state.menu.getOrNull(choice - 1) ?: return invalidForCurrentStep(state, ctx)
        val pixOnly = ctx.settings.newNumberPixFirst && ctx.isNewCustomer
        return when (token) {
            "pay:PIX" -> {
                if (!ctx.settings.accepts(PaymentMethod.PIX)) {
                    openPayment(state, ctx)
                } else {
                    openReview(state.copy(paymentMethod = PaymentMethod.PIX, cashChangeForCents = null), ctx)
                }
            }

            "pay:CARD" -> {
                if (pixOnly || !ctx.settings.accepts(PaymentMethod.CARD)) {
                    openPayment(state, ctx)
                } else {
                    openReview(state.copy(paymentMethod = PaymentMethod.CARD, cashChangeForCents = null), ctx)
                }
            }

            "pay:CASH" -> {
                if (pixOnly || !ctx.settings.accepts(PaymentMethod.CASH)) {
                    openPayment(state, ctx)
                } else {
                    openReview(state.copy(paymentMethod = PaymentMethod.CASH, cashChangeForCents = null), ctx)
                }
            }

            "pay:CASH_CHANGE" -> {
                if (pixOnly || !ctx.settings.accepts(PaymentMethod.CASH)) {
                    openPayment(state, ctx)
                } else {
                    val nb = activeNeighborhood(ctx, state.neighborhoodId)
                        ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
                    val totalCents = try {
                        orderTotalCents(state, nb)
                    } catch (_: ArithmeticException) {
                        return handoffHuman(state, ctx)
                    }
                    OrderDecision.Reply(
                        next = state.copy(
                            step = OrderStep.CHANGE,
                            paymentMethod = PaymentMethod.CASH,
                            cashChangeForCents = null,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                        ),
                        reply = OrderReply.AskChange(totalCents),
                    )
                }
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    fun handleChange(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return openPayment(state, ctx)
        }
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        val totalCents = try {
            orderTotalCents(state, nb)
        } catch (_: ArithmeticException) {
            return handoffHuman(state, ctx)
        }
        return when (val answer = parseCashChange(input.text)) {
            CashAnswer.NoChange ->
                openReview(state.copy(paymentMethod = PaymentMethod.CASH, cashChangeForCents = null), ctx)

            is CashAnswer.Amount -> {
                if (answer.cents <= totalCents) {
                    OrderDecision.Reply(
                        next = state.copy(mediaCount = 0),
                        reply = OrderReply.ChangeTooLow(
                            typedCents = answer.cents,
                            totalCents = totalCents,
                            suggestedCents = suggestBillCents(totalCents),
                        ),
                        unrecognizedInput = false,
                    )
                } else {
                    openReview(state.copy(paymentMethod = PaymentMethod.CASH, cashChangeForCents = answer.cents), ctx)
                }
            }

            CashAnswer.Invalid -> invalidFreeText(state, OrderReply.ChangeInvalid, ctx)
        }
    }

    fun openReview(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        val payment = state.paymentMethod ?: return openPayment(state, ctx)
        val address = state.address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        if (state.bottleQuantity > 0 && state.customerBringsDeposit == null) {
            return askBottleReturn(state, ctx)
        }
        val review = try {
            buildReviewReply(state, nb, address, payment, ctx)
        } catch (_: ArithmeticException) {
            return handoffHuman(state, ctx)
        }
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.REVIEW,
                menu = emptyList(),
                page = 0,
                invalidCount = 0,
                mediaCount = 0,
            ),
            reply = review,
        )
    }

    private fun buildReviewReply(
        state: OrderConversationState,
        nb: Neighborhood,
        address: String,
        payment: PaymentMethod,
        ctx: OrderTurnContext,
        overrideTotalCents: Long? = null,
    ): OrderReply.Review {
        val bottle = bottleLineFor(state)
        val subtotal = state.subtotalCents
        val computedTotal = Cents.sum(
            listOf(
                subtotal,
                (bottle as? BottleLine.Charge)?.totalCents ?: 0L,
                nb.deliveryFeeCents,
            ),
        )
        val total = overrideTotalCents ?: computedTotal
        val safeChange = state.cashChangeForCents?.takeIf { payment == PaymentMethod.CASH && it > total }
        return OrderReply.Review(
            cart = state.cart,
            neighborhood = nb.name,
            deliveryFeeCents = nb.deliveryFeeCents,
            addressDisplay = "$address — ${nb.name}",
            paymentMethod = payment,
            eta = ctx.settings.estimatedDeliveryLabel,
            bottle = bottle,
            cashChangeForCents = safeChange,
            containsAlcohol = state.containsAlcohol,
            subtotalCents = subtotal,
            totalCents = total,
        )
    }

    fun handleReview(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
    ): OrderDecision {
        return when (parseMenuNumber(input.text)) {
            1 -> emitPlaceOrder(state, ctx)
            2 -> openCart(state, state.cart, ctx, feedback = "")
            3 -> {
                if (savedAddressAndNeighborhood(ctx) != null) {
                    openAddressChoice(state, ctx)
                } else {
                    openNeighborhoods(state, ctx, page = 0, afterLocation = false)
                }
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    private fun emitPlaceOrder(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision {
        if (state.cart.isEmpty()) {
            return openCategories(state, ctx, page = 0)
        }
        val nb = ctx.neighborhoods.firstOrNull { it.id == state.neighborhoodId }
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        val address = state.address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        val payment = state.paymentMethod ?: return openPayment(state, ctx)
        if (state.bottleQuantity > 0 && state.customerBringsDeposit == null) {
            return askBottleReturn(state, ctx)
        }
        val expectedTotalCents = try {
            orderTotalCents(state, nb)
        } catch (_: ArithmeticException) {
            return handoffHuman(state, ctx)
        }
        val draft = OrderDraft(
            orderKey = state.orderKey,
            clientId = ctx.customer.clientId,
            conversationId = null,
            items = state.cart.map { line ->
                OrderDraftItem(
                    productId = line.productId,
                    variantId = line.variantId,
                    temperature = line.temperature,
                    quantity = line.quantity,
                    expectedUnitPriceCents = line.unitPriceCents,
                )
            },
            customerBringsDeposit = if (state.bottleQuantity > 0) state.customerBringsDeposit else null,
            neighborhoodId = nb.id,
            deliveryAddress = address,
            deliveryReference = "",
            hasLocationPin = state.hasLocationPin,
            paymentMethod = payment,
            cashChangeForCents = if (payment == PaymentMethod.CASH) state.cashChangeForCents else null,
            expectedTotalCents = expectedTotalCents,
        )
        return OrderDecision.PlaceOrder(
            state = state.copy(invalidCount = 0, mediaCount = 0),
            draft = draft,
        )
    }

    fun handleAlcoholCutoff(
        state: OrderConversationState,
        remaining: List<CartLine>,
        removed: List<String>,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val cutoff = OrderReplyFormatter.formatClockMinute(ctx.settings.alcoholEndMinute)
        val cleanBase = state.copy(
            customerBringsDeposit = null,
            paymentMethod = null,
            cashChangeForCents = null,
            invalidCount = 0,
            mediaCount = 0,
        )
        if (remaining.isNotEmpty()) {
            val cartDecision = openCart(
                state = cleanBase,
                cart = remaining,
                ctx = ctx,
                feedback = "",
                variant = CartVariant.CUTOFF,
            )
            return OrderDecision.Reply(
                next = cartDecision.next,
                reply = OrderReply.AlcoholCutoffMidOrder(
                    cutoff = cutoff,
                    removed = removed,
                    next = cartDecision.reply,
                ),
            )
        }
        val nonAlcCategories = ctx.catalog.visibleCategories(includeAlcohol = false)
        if (nonAlcCategories.isNotEmpty()) {
            val pages = paginateMenuItems(nonAlcCategories)
            val pageItems = pages[0]
            val hasMore = pages.size > 1
            val tokens = buildList {
                pageItems.forEach { add("cat:${it.id}") }
                if (hasMore) add("more")
            }
            val nextReply = OrderReply.ChooseCategory(
                storeName = storeDisplayName(ctx.settings),
                categories = pageItems.map { it.name },
                hasMore = hasMore,
                hasPrevious = false,
            )
            return OrderDecision.Reply(
                next = cleanBase.copy(
                    step = OrderStep.CATEGORY,
                    cart = emptyList(),
                    menu = tokens,
                    page = 0,
                    categoryId = null,
                ),
                reply = OrderReply.AlcoholCutoffMidOrder(
                    cutoff = cutoff,
                    removed = removed,
                    next = nextReply,
                ),
            )
        }
        return OrderDecision.Reply(
            next = cleanBase.copy(
                step = OrderStep.START,
                cart = emptyList(),
                menu = emptyList(),
                page = 0,
                categoryId = null,
            ),
            reply = OrderReply.AlcoholCutoffMidOrder(
                cutoff = cutoff,
                removed = removed,
                next = null,
            ),
        )
    }

    fun handleAfterOrder(
        state: OrderConversationState,
        @Suppress("UNUSED_PARAMETER") draft: OrderDraft,
        result: CreateOrderResult,
        ctx: OrderTurnContext,
        newOrderKey: () -> String,
    ): OrderDecision.Reply = when (result) {
        is CreateOrderResult.Created -> confirmOrder(state, result.order, ctx)
        is CreateOrderResult.AlreadyCreated -> confirmOrder(state, result.order, ctx)
        is CreateOrderResult.Rejected -> handleRejection(state, result.reason, ctx, newOrderKey)
    }

    private fun confirmOrder(
        state: OrderConversationState,
        orderWithItems: OrderWithItems,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val order = orderWithItems.order
        val confirmedCart = if (orderWithItems.items.isNotEmpty()) {
            orderWithItems.items.map { item ->
                CartLine(
                    productId = item.productId ?: "item",
                    variantId = item.variantId ?: "variant",
                    temperature = item.temperature,
                    quantity = item.quantity,
                    unitPriceCents = item.unitPriceCents,
                    productName = item.productNameSnapshot,
                    variantLabel = item.variantLabelSnapshot,
                    isAlcoholic = item.isAlcoholicSnapshot,
                    hasReturnableDeposit = item.hasReturnableDepositSnapshot,
                    depositUnitCents = item.depositUnitCentsSnapshot,
                )
            }
        } else {
            state.cart
        }
        val bottleQty = confirmedCart.filter { it.hasReturnableDeposit }.sumOf { it.quantity }
        val bottle = when {
            bottleQty <= 0 -> null
            order.needsBottleExchange -> BottleLine.Exchange(bottleQty)
            order.depositTotalCents > 0L -> BottleLine.Charge(bottleQty, order.depositTotalCents)
            else -> null
        }
        val baseAddress = if (order.deliveryReference.isNotBlank()) {
            "${order.deliveryAddress}, ${order.deliveryReference}"
        } else {
            order.deliveryAddress
        }
        val addressDisplay = "$baseAddress — ${order.neighborhoodName}"
        val pixKey = if (order.paymentMethod == PaymentMethod.PIX) {
            ctx.settings.pixKey.takeIf { it.isNotBlank() }
        } else {
            null
        }
        val customerName = order.customerNameSnapshot.ifBlank { ctx.customer.name }
        val reply = OrderReply.OrderConfirmed(
            orderNumber = order.orderNumber,
            name = customerName,
            cart = confirmedCart,
            totalCents = order.totalCents,
            paymentMethod = order.paymentMethod,
            addressDisplay = addressDisplay,
            eta = order.estimatedDeliveryLabel,
            bottle = bottle,
            cashChangeForCents = order.cashChangeForCents,
            containsAlcohol = order.containsAlcohol,
            pixKey = pixKey,
        )
        return OrderDecision.Reply(
            next = OrderConversationState(
                step = OrderStep.COMPLETE,
                orderKey = order.id,
                minorThisSession = state.minorThisSession,
            ),
            reply = reply,
            effects = emptyList(),
            unrecognizedInput = false,
            isConfirmation = true,
            orderId = order.id,
        )
    }

    private fun handleRejection(
        state: OrderConversationState,
        reason: OrderRejection,
        ctx: OrderTurnContext,
        newOrderKey: () -> String,
    ): OrderDecision.Reply = when (reason) {
        is OrderRejection.PriceChanged -> handlePriceChanged(state, reason, ctx)
        is OrderRejection.TotalChanged -> handleTotalChanged(state, reason, ctx)
        is OrderRejection.ItemUnavailable -> handleItemUnavailable(state, reason, ctx)

        OrderRejection.AlcoholCutoff,
        OrderRejection.AgeNotConfirmed,
        -> {
            val removed = state.cart.filter { it.isAlcoholic }.map { it.label }
            val remaining = state.cart.filterNot { it.isAlcoholic }
            handleAlcoholCutoff(state, remaining, removed, ctx)
        }

        is OrderRejection.StoreClosed -> OrderDecision.Reply(
            next = OrderConversationState(
                step = OrderStep.START,
                orderKey = newOrderKey(),
                minorThisSession = state.minorThisSession,
            ),
            reply = OrderReply.StoreClosed(OrderReplyFormatter.formatOpeningHours(ctx.hours)),
        )

        is OrderRejection.TooManyOpenOrders -> OrderDecision.Reply(
            next = OrderConversationState(
                step = OrderStep.MAIN_MENU,
                orderKey = newOrderKey(),
                minorThisSession = state.minorThisSession,
            ),
            reply = OrderReply.OpenOrdersLimit(reason.max),
        )

        is OrderRejection.BelowMinimum -> {
            val missing = (reason.minimumCents - reason.subtotalCents).coerceAtLeast(0L)
            val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
            val categories = ctx.catalog.visibleCategories(includeAlcohol = includeAlcohol)
            OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.CART,
                    menu = categories.map { "cat:${it.id}" },
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                ),
                reply = OrderReply.MinOrderNotMet(
                    minOrderCents = reason.minimumCents,
                    missingCents = missing,
                    cart = state.cart,
                    categoriesFrom4 = categories.map { it.name },
                ),
            )
        }

        is OrderRejection.NeighborhoodUnavailable -> openNeighborhoods(
            state.copy(
                neighborhoodId = null,
                address = null,
                addressLocked = false,
                paymentMethod = null,
                cashChangeForCents = null,
            ),
            ctx,
            page = 0,
            afterLocation = state.hasLocationPin,
        )

        is OrderRejection.PaymentNotAccepted -> openPayment(
            state.copy(paymentMethod = null, cashChangeForCents = null),
            ctx,
            forcePixOnlyNewClient = false,
        )

        OrderRejection.PixPrepayRequired -> openPayment(
            state.copy(paymentMethod = null, cashChangeForCents = null),
            ctx,
            forcePixOnlyNewClient = true,
        )

        is OrderRejection.InsufficientCash -> OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.CHANGE,
                paymentMethod = PaymentMethod.CASH,
                cashChangeForCents = null,
                menu = emptyList(),
                page = 0,
                invalidCount = 0,
                mediaCount = 0,
            ),
            reply = OrderReply.ChangeTooLow(
                typedCents = reason.cashChangeForCents,
                totalCents = reason.totalCents,
                suggestedCents = suggestBillCents(reason.totalCents),
            ),
        )

        OrderRejection.UnknownClient,
        is OrderRejection.InvalidDraft,
        OrderRejection.EmptyCart,
        is OrderRejection.TooManyLines,
        is OrderRejection.InvalidQuantity,
        OrderRejection.DepositAnswerMissing,
        OrderRejection.AmountOverflow,
        OrderRejection.OrderKeyConflict,
        -> handoffHuman(state, ctx)
    }

    private fun handlePriceChanged(
        state: OrderConversationState,
        reason: OrderRejection.PriceChanged,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val changedItems = mutableListOf<String>()
        val updatedCart = state.cart.map { line ->
            val isTarget = line.productId == reason.productId &&
                line.variantId == reason.variantId &&
                line.temperature == reason.temperature
            val newPrice = if (isTarget) {
                reason.currentUnitPriceCents
            } else {
                ctx.catalog.offer(line.productId, line.variantId, line.temperature)?.unitPriceCents
                    ?: line.unitPriceCents
            }
            if (isTarget || newPrice != line.unitPriceCents) {
                if (line.label !in changedItems) changedItems += line.label
                line.copy(unitPriceCents = newPrice)
            } else {
                line
            }
        }
        if (changedItems.isEmpty()) {
            val fallback = ctx.catalog.product(reason.productId)?.let { p ->
                formatItemLabel(p.name, ctx.catalog.variant(reason.variantId)?.label.orEmpty(), reason.temperature)
            }
            if (fallback != null) changedItems += fallback
        }
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: ctx.neighborhoods.firstOrNull { it.id == state.neighborhoodId }
            ?: return openNeighborhoods(state.copy(cart = updatedCart), ctx, page = 0, afterLocation = state.hasLocationPin)
        val address = state.address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state.copy(cart = updatedCart), ctx, page = 0, afterLocation = state.hasLocationPin)
        val payment = state.paymentMethod ?: return openPayment(state.copy(cart = updatedCart), ctx)

        val updatedStateBase = state.copy(cart = updatedCart)
        val newTotal = try {
            orderTotalCents(updatedStateBase, nb)
        } catch (_: ArithmeticException) {
            return handoffHuman(state, ctx)
        }
        val safeChange = updatedStateBase.cashChangeForCents?.takeIf { payment == PaymentMethod.CASH && it > newTotal }
        val updatedState = updatedStateBase.copy(
            step = OrderStep.REVIEW,
            cashChangeForCents = safeChange,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
        )
        val review = buildReviewReply(updatedState, nb, address, payment, ctx)
        return OrderDecision.Reply(
            next = updatedState,
            reply = OrderReply.PriceChangedConfirm(changedItems = changedItems, review = review),
            isConfirmation = false,
            orderId = null,
        )
    }

    private fun handleTotalChanged(
        state: OrderConversationState,
        reason: OrderRejection.TotalChanged,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val changedItems = mutableListOf<String>()
        val updatedCart = state.cart.map { line ->
            val offer = ctx.catalog.offer(line.productId, line.variantId, line.temperature)
            if (offer != null) {
                if (offer.unitPriceCents != line.unitPriceCents) {
                    changedItems += line.label
                }
                line.copy(
                    unitPriceCents = offer.unitPriceCents,
                    hasReturnableDeposit = offer.variant.hasReturnableDeposit,
                    depositUnitCents = offer.depositUnitCents,
                )
            } else {
                line
            }
        }
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: ctx.neighborhoods.firstOrNull { it.id == state.neighborhoodId }
            ?: return openNeighborhoods(state.copy(cart = updatedCart), ctx, page = 0, afterLocation = state.hasLocationPin)
        val address = state.address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state.copy(cart = updatedCart), ctx, page = 0, afterLocation = state.hasLocationPin)
        val payment = state.paymentMethod ?: return openPayment(state.copy(cart = updatedCart), ctx)

        val updatedBase = state.copy(cart = updatedCart)
        val safeChange = updatedBase.cashChangeForCents?.takeIf {
            payment == PaymentMethod.CASH && it > reason.currentTotalCents
        }
        val updatedState = updatedBase.copy(
            step = OrderStep.REVIEW,
            cashChangeForCents = safeChange,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
        )
        val review = try {
            buildReviewReply(updatedState, nb, address, payment, ctx, overrideTotalCents = reason.currentTotalCents)
        } catch (_: ArithmeticException) {
            return handoffHuman(state, ctx)
        }
        return OrderDecision.Reply(
            next = updatedState,
            reply = OrderReply.PriceChangedConfirm(changedItems = changedItems, review = review),
            isConfirmation = false,
            orderId = null,
        )
    }

    private fun handleItemUnavailable(
        state: OrderConversationState,
        reason: OrderRejection.ItemUnavailable,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val removedLine = state.cart.firstOrNull {
            it.productId == reason.productId &&
                it.variantId == reason.variantId &&
                it.temperature == reason.temperature
        }
        val removedLabel = removedLine?.label ?: ctx.catalog.product(reason.productId)?.let { p ->
            formatItemLabel(p.name, ctx.catalog.variant(reason.variantId)?.label.orEmpty(), reason.temperature)
        } ?: "Item indisponível"
        val remaining = state.cart.filterNot {
            it.productId == reason.productId &&
                it.variantId == reason.variantId &&
                it.temperature == reason.temperature
        }
        val cleanBase = state.copy(
            customerBringsDeposit = null,
            paymentMethod = null,
            cashChangeForCents = null,
            invalidCount = 0,
            mediaCount = 0,
        )
        if (remaining.isEmpty()) {
            return openCartEmptied(cleanBase, removedLabel, ctx)
        }
        return openCart(
            state = cleanBase,
            cart = remaining,
            ctx = ctx,
            feedback = "",
            removedItems = listOf(removedLabel),
            variant = CartVariant.OUT_OF_STOCK_CONFIRM,
        )
    }

    private fun invalidFreeText(
        state: OrderConversationState,
        specificReply: OrderReply,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val nextInvalid = state.invalidCount + 1
        if (nextInvalid >= 3) {
            return loopBreaker(state, ctx)
        }
        return OrderDecision.Reply(
            next = state.copy(invalidCount = nextInvalid, mediaCount = 0),
            reply = specificReply,
            unrecognizedInput = true,
        )
    }
}
