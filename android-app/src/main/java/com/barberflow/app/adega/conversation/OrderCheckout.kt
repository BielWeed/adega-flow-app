package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CITY_NEIGHBORHOOD_ID
import com.barberflow.app.adega.domain.Cents
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.MenuOffer
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OpenOrderPolicy
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderDraftItem
import com.barberflow.app.adega.domain.OrderQuote
import com.barberflow.app.adega.domain.OrderRejection
import com.barberflow.app.adega.domain.OrderRules
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PICKUP_ADDRESS
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.conversation.paginateMenuItems
import java.util.UUID

internal const val LOCATION_PLACEHOLDER: String = "Localização na conversa"

/** Endereço que só se completa com a localização enviada na conversa; continua assim quando é reaproveitado noutro pedido. */
private fun dependsOnLocationPin(address: String): Boolean =
    address == LOCATION_PLACEHOLDER || address.startsWith("$LOCATION_PLACEHOLDER — ")

/** Resultado da cotação oficial do carrinho via [OrderRules.quote]. */
internal sealed interface CartQuote {
    data class Ok(val quote: OrderQuote, val refreshedCart: List<CartLine>) : CartQuote
    data class Missing(val line: CartLine) : CartQuote
    data object Overflow : CartQuote
}

/**
 * Resolve cada linha do carrinho no catálogo atual e calcula os totais exclusivamente por
 * [OrderRules.quote], devolvendo o carrinho atualizado com os preços vigentes.
 */
internal fun quoteCart(
    state: OrderConversationState,
    ctx: OrderTurnContext,
    deliveryFeeCents: Long,
): CartQuote {
    val pairs = ArrayList<Pair<MenuOffer, Int>>(state.cart.size)
    val refreshed = ArrayList<CartLine>(state.cart.size)
    for (line in state.cart) {
        val offer = ctx.catalog.offer(line.productId, line.variantId, line.temperature)
            ?: return CartQuote.Missing(line)
        pairs += offer to line.quantity
        refreshed += line.copy(
            unitPriceCents = offer.unitPriceCents,
            productName = offer.product.name,
            variantLabel = offer.variant.label,
            isAlcoholic = offer.product.isAlcoholic,
            hasReturnableDeposit = offer.variant.hasReturnableDeposit,
            depositUnitCents = offer.depositUnitCents,
            priceUpdated = line.priceUpdated || line.unitPriceCents != offer.unitPriceCents,
        )
    }
    val quote = OrderRules.quote(pairs, state.customerBringsDeposit, deliveryFeeCents)
        ?: return CartQuote.Overflow
    return CartQuote.Ok(quote = quote, refreshedCart = refreshed)
}

private const val ADDRESS_MIN_LEN = 5
private const val ADDRESS_MAX_LEN = 240
private const val COMPLEMENT_MIN_LEN = 2

/** Token de menu do "Outro bairro" (o id sintético nunca vai ao estado salvo da conversa). */
internal const val CITY_TOKEN = "city"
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

    /**
     * Bairro ativo, ou o "Outro bairro" sintético quando [neighborhoodId] é o [CITY_NEIGHBORHOOD_ID] e a loja
     * AINDA tem a taxa do resto da cidade (taxa tirada no meio da conversa = bairro inativo = volta à escolha).
     */
    fun activeNeighborhood(ctx: OrderTurnContext, neighborhoodId: String?): Neighborhood? {
        if (neighborhoodId.isNullOrBlank()) return null
        if (neighborhoodId == CITY_NEIGHBORHOOD_ID) return ctx.settings.cityNeighborhood()
        return ctx.neighborhoods.firstOrNull { it.id == neighborhoodId && it.active }
    }

    /** Como [activeNeighborhood], mas também devolve bairro pausado (o `createOrder` é quem recusa). */
    private fun knownNeighborhood(ctx: OrderTurnContext, neighborhoodId: String?): Neighborhood? {
        if (neighborhoodId == CITY_NEIGHBORHOOD_ID) return ctx.settings.cityNeighborhood()
        return ctx.neighborhoods.firstOrNull { it.id == neighborhoodId }
    }

    /** Loja sem bairro ativo mas com taxa para o resto da cidade: o robô nem pergunta o bairro. */
    private fun isCityOnly(ctx: OrderTurnContext): Boolean =
        activeNeighborhoods(ctx).isEmpty() && ctx.settings.cityNeighborhood() != null

    /** A loja oferece retirar: quem tem endereço salvo precisa saber disso sem abrir a lista de bairros. */
    fun offersPickup(ctx: OrderTurnContext): Boolean = ctx.neighborhoods.any { it.active && it.isPickup }

    /** O passo antes de escolher o bairro (usado também pelo "voltar" no modo só-cidade, que pula a lista). */
    private fun backFromNeighborhood(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply =
        when {
            !state.hasLocationPin && savedAddressAndNeighborhood(ctx) != null -> openAddressChoice(state, ctx)
            state.bottleQuantity > 0 -> askBottleReturn(state, ctx)
            else -> openCart(state, state.cart, ctx, feedback = "")
        }

    /** Escolhe o "Outro bairro": cobra a taxa da cidade e segue ao endereço (ou ao complemento do pin). */
    private fun selectCity(state: OrderConversationState, city: Neighborhood): OrderDecision.Reply =
        if (state.hasLocationPin) {
            OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.ADDRESS_LOCATION_COMPLEMENT,
                    neighborhoodId = city.id,
                    address = LOCATION_PLACEHOLDER,
                    hasLocationPin = true,
                    addressLocked = false,
                    returnToPaymentAfterBottle = false,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.LocationReceivedAskComplement,
            )
        } else {
            OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.ADDRESS_TEXT,
                    neighborhoodId = city.id,
                    address = null,
                    hasLocationPin = false,
                    addressLocked = false,
                    returnToPaymentAfterBottle = false,
                    reviewedTotalCents = null,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.AskAddressText(city.name, askNeighborhood = true),
            )
        }

    /** Escolheu retirar na loja: não há endereço a pedir, e a localização mandada antes não vale para este pedido. */
    private fun selectPickup(
        state: OrderConversationState,
        pickup: Neighborhood,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply = proceedAfterAddressEntry(
        state.copy(
            neighborhoodId = pickup.id,
            address = PICKUP_ADDRESS,
            hasLocationPin = false,
            addressLocked = false,
            returnToPaymentAfterBottle = false,
            reviewedTotalCents = null,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        ),
        ctx,
    )

    /** Retirada nunca leva endereço digitado nem localização, venha de onde vier (a dona pode ligar a chave no meio da conversa). */
    private fun OrderConversationState.alignedWith(neighborhood: Neighborhood): OrderConversationState =
        if (neighborhood.isPickup) {
            copy(address = PICKUP_ADDRESS, hasLocationPin = false, addressLocked = false)
        } else {
            this
        }

    /**
     * O cliente escolheu retirar e, no meio da conversa, a dona passou a opção a entrega cobrada: "Retirada na loja" não
     * é endereço de entrega, então ele escolhe de novo. Só com taxa: numa opção grátis o pedido segue como retirada.
     */
    private fun reaskIfPickupBecameDelivery(
        state: OrderConversationState,
        neighborhood: Neighborhood,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply? {
        if (neighborhood.deliveryFeeCents == 0L || state.address != PICKUP_ADDRESS) return null
        return openNeighborhoods(
            state.copy(
                neighborhoodId = null,
                address = null,
                hasLocationPin = false,
                addressLocked = false,
                returnToPaymentAfterBottle = false,
                reviewedTotalCents = null,
            ),
            ctx,
            page = 0,
            afterLocation = false,
        ).asRebuiltMenu()
    }

    fun savedAddressAndNeighborhood(ctx: OrderTurnContext): Pair<String, Neighborhood>? {
        val baseAddress = ctx.customer.savedAddress?.trim()?.takeIf { it.isNotBlank() } ?: return null
        // "vou retirar" salvo como endereço por versões antigas não é endereço de entrega.
        val neighborhood = activeNeighborhood(ctx, ctx.customer.savedNeighborhoodId)?.takeUnless { it.isPickup } ?: return null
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

    private fun bottleLineForQuote(quote: OrderQuote, customerBringsDeposit: Boolean?): BottleLine? {
        val qty = quote.lines.filter { it.offer.variant.hasReturnableDeposit }.sumOf { it.quantity }
        if (qty <= 0) return null
        return when (customerBringsDeposit) {
            true -> BottleLine.Exchange(qty)
            false -> BottleLine.Charge(qty, quote.depositTotalCents)
            null -> null
        }
    }

    private fun detectChangedPrices(oldCart: List<CartLine>, refreshedCart: List<CartLine>): List<String> =
        oldCart.zip(refreshedCart).mapNotNull { (old, updated) ->
            if (old.unitPriceCents != updated.unitPriceCents) updated.label else null
        }.distinct()

    private fun markedChangedPrices(cart: List<CartLine>): List<String> =
        cart.filter { it.priceUpdated }.map { it.label }.distinct()

    private fun detectChangedDeposits(
        oldCart: List<CartLine>,
        refreshedCart: List<CartLine>,
        customerBringsDeposit: Boolean?,
    ): Boolean = hasDepositChanged(oldCart, refreshedCart, customerBringsDeposit)

    private fun minOrderNotMetDecision(
        state: OrderConversationState,
        cart: List<CartLine>,
        subtotalCents: Long,
        minOrderCents: Long,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val catPage = cartCategoryPage(state, ctx, page = 0)
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.CART,
                cart = cart,
                reviewedTotalCents = null,
                menu = catPage.tokens,
                page = catPage.page,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
            ),
            reply = OrderReply.MinOrderNotMet(
                minOrderCents = minOrderCents,
                missingCents = (minOrderCents - subtotalCents).coerceAtLeast(0L),
                cart = cart,
                categoriesFrom4 = catPage.names,
                hasMore = catPage.hasMore,
                hasPrevious = catPage.hasPrevious,
            ),
        )
    }

    private fun changeTooLowDecision(
        state: OrderConversationState,
        typedCents: Long,
        totalCents: Long,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        // Em Cents.MAX (ou acima) não existe nota válida maior que o total: encaminha à loja em vez de travar.
        if (totalCents >= Cents.MAX) return handoffHuman(state, ctx)
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.CHANGE,
                paymentMethod = PaymentMethod.CASH,
                cashChangeForCents = null,
                reviewedTotalCents = null,
                menu = emptyList(),
                page = 0,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 1,
            ),
            reply = OrderReply.ChangeTooLow(
                typedCents = typedCents,
                totalCents = totalCents,
                suggestedCents = suggestBillCents(totalCents),
            ),
            isConfirmation = false,
            orderId = null,
            menuRebuilt = true,
        )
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
        val remainingStockByVariant = mutableMapOf<String, Int>()
        var reducedByStock = false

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
            val requestedQty = item.quantity.coerceIn(1, ctx.settings.maxUnitsPerItem)
            val stockCount = offer.variant.stockCount
            val existingIdx = rebuilt.indexOfFirst {
                it.productId == offer.product.id &&
                    it.variantId == offer.variant.id &&
                    it.temperature == offer.temperature
            }
            if (stockCount != null) {
                val remaining = remainingStockByVariant.getOrPut(offer.variant.id) { stockCount }
                if (remaining <= 0) {
                    if (existingIdx < 0) {
                        removed += formatItemLabel(item.productNameSnapshot, item.variantLabelSnapshot, item.temperature)
                        reducedByStock = true
                    } else if (rebuilt[existingIdx].quantity < ctx.settings.maxUnitsPerItem) {
                        reducedByStock = true
                    }
                    continue
                }
                if (existingIdx >= 0) {
                    val already = rebuilt[existingIdx].quantity
                    val targetTotal = (already.toLong() + requestedQty.toLong())
                        .coerceAtMost(ctx.settings.maxUnitsPerItem.toLong())
                        .toInt()
                    val needed = (targetTotal - already).coerceAtLeast(0)
                    val addQty = needed.coerceAtMost(remaining)
                    if (addQty < needed) {
                        reducedByStock = true
                    }
                    if (addQty > 0) {
                        rebuilt[existingIdx] = toCartLine(offer, quantity = already + addQty)
                        remainingStockByVariant[offer.variant.id] = remaining - addQty
                    }
                } else if (rebuilt.size < OrderConversationState.MAX_CART_LINES) {
                    val qty = requestedQty.coerceAtMost(remaining)
                    if (qty < requestedQty) {
                        reducedByStock = true
                    }
                    rebuilt += toCartLine(offer, quantity = qty)
                    remainingStockByVariant[offer.variant.id] = remaining - qty
                }
            } else if (existingIdx >= 0) {
                val mergedQty = (rebuilt[existingIdx].quantity + requestedQty).coerceAtMost(ctx.settings.maxUnitsPerItem)
                rebuilt[existingIdx] = toCartLine(offer, quantity = mergedQty)
            } else if (rebuilt.size < OrderConversationState.MAX_CART_LINES) {
                rebuilt += toCartLine(offer, quantity = requestedQty)
            }
        }

        val cleanBase = state.copy(
            customerBringsDeposit = null,
            neighborhoodId = null,
            address = null,
            hasLocationPin = state.hasLocationPin,
            addressLocked = false,
            returnToPaymentAfterBottle = false,
            paymentMethod = null,
            cashChangeForCents = null,
            reviewedTotalCents = null,
            priceUpdatePending = false,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
            firstContact = false,
        )

        if (rebuilt.isEmpty()) {
            val cutoffBlocked = !state.minorThisSession && !ctx.storeStatus.alcoholAllowed &&
                last.items.any { it.isAlcoholicSnapshot }
            return if (cutoffBlocked) {
                handleAlcoholCutoff(cleanBase, emptyList(), removed, ctx)
            } else {
                openCartEmptied(cleanBase, removed.joinToString(", "), ctx).asRebuiltMenu()
            }
        }

        if (removed.isNotEmpty()) {
            return openCart(
                state = cleanBase,
                cart = rebuilt,
                ctx = ctx,
                feedback = if (reducedByStock) "Ajustamos as quantidades ao estoque de agora" else "",
                removedItems = removed,
                variant = CartVariant.REPEAT_PARTIAL,
            ).asRebuiltMenu()
        }

        if (reducedByStock) {
            return openCart(
                state = cleanBase,
                cart = rebuilt,
                ctx = ctx,
                feedback = "Ajustamos as quantidades ao estoque de agora",
            ).asRebuiltMenu()
        }

        val subtotal = try {
            Cents.sum(rebuilt.map { it.lineTotalCents })
        } catch (_: ArithmeticException) {
            return handoffHuman(cleanBase, ctx)
        }
        if (!Cents.isValid(subtotal)) {
            return handoffHuman(cleanBase, ctx)
        }
        val minOrder = ctx.settings.minOrderCents
        val saved = savedAddressAndNeighborhood(ctx)
        if (state.hasLocationPin || saved == null || (minOrder > 0L && subtotal < minOrder)) {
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
            returnToPaymentAfterBottle = false,
        )
        return OrderDecision.Reply(
            next = next,
            reply = OrderReply.RepeatLastOrder(
                cart = rebuilt,
                savedAddress = savedAddr,
                neighborhood = savedNb.name,
                feeCents = savedNb.deliveryFeeCents,
                offersPickup = offersPickup(ctx),
            ),
        )
    }

    private fun openRepeatNoHistory(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val includeAlcohol = !state.minorThisSession && ctx.storeStatus.alcoholAllowed
        val allCategories = ctx.catalog.visibleCategories(includeAlcohol = includeAlcohol)
        if (allCategories.isEmpty()) {
            return OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.MAIN_MENU,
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
                menu = tokens,
                page = 0,
                categoryId = null,
                reviewedTotalCents = null,
                priceUpdatePending = false,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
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
                        state.copy(
                            neighborhoodId = null,
                            address = null,
                            addressLocked = false,
                            returnToPaymentAfterBottle = false,
                            reviewedTotalCents = null,
                        ),
                        ctx,
                        page = 0,
                        afterLocation = false,
                    ).asRebuiltMenu()
                }
                val locked = state.copy(
                    neighborhoodId = nb.id,
                    address = addr,
                    hasLocationPin = false,
                    addressLocked = true,
                    returnToPaymentAfterBottle = false,
                    reviewedTotalCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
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
                    hasLocationPin = state.hasLocationPin,
                    addressLocked = false,
                    returnToPaymentAfterBottle = false,
                    reviewedTotalCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                )
                openNeighborhoods(unlocked, ctx, page = 0, afterLocation = state.hasLocationPin)
            }

            3 -> openCart(
                state = state.copy(
                    addressLocked = false,
                    returnToPaymentAfterBottle = false,
                    reviewedTotalCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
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
        return proceedAfterBottle(state.copy(customerBringsDeposit = null, reviewedTotalCents = null, softErrorCount = 0), ctx)
    }

    fun askBottleReturn(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val missingLines = state.cart.filter {
            ctx.catalog.offer(it.productId, it.variantId, it.temperature) == null
        }
        if (missingLines.isNotEmpty()) {
            return removeUnavailableLines(state, missingLines, ctx)
        }
        val currentDeposits = currentDepositLines(state.cart, ctx)
        if (currentDeposits.isEmpty()) {
            return proceedAfterBottle(state.copy(customerBringsDeposit = null, reviewedTotalCents = null, softErrorCount = 0), ctx)
        }
        val totalDeposit = try {
            Cents.sum(currentDeposits.map { (line, depositUnitCents) -> Cents.times(depositUnitCents, line.quantity) })
        } catch (_: ArithmeticException) {
            return handoffHuman(state, ctx)
        }
        if (!Cents.isValid(totalDeposit)) {
            return handoffHuman(state, ctx)
        }
        val items = currentDeposits.map { it.first.labelWithoutTemperature }.distinct()
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.RETURNABLE_BOTTLE,
                reviewedTotalCents = null,
                menu = emptyList(),
                page = 0,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
            ),
            reply = OrderReply.AskBottleReturn(
                quantity = currentDeposits.sumOf { it.first.quantity },
                items = items,
                totalCents = totalDeposit,
                isPickup = state.address == PICKUP_ADDRESS,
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
            1 -> proceedAfterBottle(
                state.copy(customerBringsDeposit = true, reviewedTotalCents = null, invalidCount = 0, mediaCount = 0, softErrorCount = 0),
                ctx,
            )
            2 -> proceedAfterBottle(
                state.copy(customerBringsDeposit = false, reviewedTotalCents = null, invalidCount = 0, mediaCount = 0, softErrorCount = 0),
                ctx,
            )
            else -> invalidForCurrentStep(state, ctx)
        }
    }

    private fun proceedAfterBottle(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val cleared = state.copy(returnToPaymentAfterBottle = false)
        if ((state.addressLocked || state.returnToPaymentAfterBottle) &&
            !state.address.isNullOrBlank() &&
            activeNeighborhood(ctx, state.neighborhoodId) != null
        ) {
            return openPayment(cleared, ctx)
        }
        if (!state.hasLocationPin && savedAddressAndNeighborhood(ctx) != null) {
            return openAddressChoice(cleared, ctx)
        }
        return openNeighborhoods(cleared, ctx, page = 0, afterLocation = state.hasLocationPin)
    }

    fun openAddressChoice(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        val saved = savedAddressAndNeighborhood(ctx)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin)
        val (savedAddr, savedNb) = saved
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.ADDRESS_CHOICE,
                returnToPaymentAfterBottle = false,
                reviewedTotalCents = null,
                menu = emptyList(),
                page = 0,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
            ),
            reply = OrderReply.AddressChoice(
                savedAddress = savedAddr,
                neighborhood = savedNb.name,
                feeCents = savedNb.deliveryFeeCents,
                offersPickup = offersPickup(ctx),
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
                    ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = false).asRebuiltMenu()
                val (savedAddr, savedNb) = saved
                val next = state.copy(
                    neighborhoodId = savedNb.id,
                    address = savedAddr,
                    hasLocationPin = false,
                    addressLocked = true,
                    returnToPaymentAfterBottle = false,
                    reviewedTotalCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                )
                openPayment(next, ctx)
            }

            2 -> openNeighborhoods(
                state.copy(
                    neighborhoodId = null,
                    address = null,
                    hasLocationPin = false,
                    addressLocked = false,
                    returnToPaymentAfterBottle = false,
                    reviewedTotalCents = null,
                ),
                ctx,
                page = 0,
                afterLocation = false,
            )

            // Só existe na tela quando a loja oferece retirada: quem tem endereço salvo não passa pela lista de bairros.
            3 -> ctx.neighborhoods.firstOrNull { it.active && it.isPickup }?.let { selectPickup(state, it, ctx) }
                ?: invalidForCurrentStep(state, ctx)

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
        val city = ctx.settings.cityNeighborhood()
        if (active.isEmpty()) {
            // Só a taxa da cidade: não há o que perguntar, cobra a taxa da cidade e vai ao endereço.
            return if (city != null) selectCity(state, city) else handoffHuman(state, ctx)
        }
        // "Outro bairro" é o ÚLTIMO item da lista e entra na paginação como um item comum: nunca passa de 10
        // opções por tela e nunca cai em cima de "Ver mais"/"Anteriores" nem do "0" (menu).
        val items = if (city != null) active + city else active
        val pages = paginateMenuItems(items)
        val effectivePage = page.coerceIn(0, pages.lastIndex)
        val pageItems = pages[effectivePage]
        val hasMore = effectivePage < pages.lastIndex
        val hasPrevious = effectivePage > 0
        val tokens = buildList {
            pageItems.forEach { add(if (it.id == CITY_NEIGHBORHOOD_ID) CITY_TOKEN else "nb:${it.id}") }
            if (hasMore) add("more")
            if (hasPrevious) add("prev")
        }
        return OrderDecision.Reply(
            next = state.copy(
                step = OrderStep.NEIGHBORHOOD,
                menu = tokens,
                page = effectivePage,
                neighborhoodId = null,
                returnToPaymentAfterBottle = false,
                reviewedTotalCents = null,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
            ),
            reply = OrderReply.ChooseNeighborhood(
                neighborhoods = pageItems.map {
                    NeighborhoodLine(
                        it.name,
                        it.deliveryFeeCents,
                        isCityFallback = it.id == CITY_NEIGHBORHOOD_ID,
                        isPickup = it.isPickup,
                    )
                },
                afterLocation = afterLocation,
                hasMore = hasMore,
                hasPrevious = hasPrevious,
                hasCityOption = city != null,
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
            return backFromNeighborhood(state, ctx)
        }
        val choice = parseMenuNumber(input.text) ?: return invalidForCurrentStep(state, ctx)
        val token = state.menu.getOrNull(choice - 1) ?: return invalidForCurrentStep(state, ctx)
        return when {
            token == CITY_TOKEN -> {
                // Taxa tirada depois que a lista foi mostrada: não cobra nada, mostra a lista de novo.
                val city = ctx.settings.cityNeighborhood()
                    ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
                selectCity(state, city)
            }

            token == "more" -> openNeighborhoods(state, ctx, page = state.page + 1, afterLocation = state.hasLocationPin)
                .asPageChangeFrom(state)
            token == "prev" -> openNeighborhoods(
                state,
                ctx,
                page = (state.page - 1).coerceAtLeast(0),
                afterLocation = state.hasLocationPin,
            ).asPageChangeFrom(state)

            token.startsWith("nb:") -> {
                val nbId = token.removePrefix("nb:")
                val nb = activeNeighborhood(ctx, nbId)
                    ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
                if (nb.isPickup) {
                    selectPickup(state, nb, ctx)
                } else if (state.hasLocationPin) {
                    OrderDecision.Reply(
                        next = state.copy(
                            step = OrderStep.ADDRESS_LOCATION_COMPLEMENT,
                            neighborhoodId = nb.id,
                            address = LOCATION_PLACEHOLDER,
                            hasLocationPin = true,
                            addressLocked = false,
                            returnToPaymentAfterBottle = false,
                            reviewedTotalCents = null,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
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
                            returnToPaymentAfterBottle = false,
                            reviewedTotalCents = null,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
                        ),
                        reply = OrderReply.AskAddressText(nb.name),
                    )
                }
            }

            else -> invalidForCurrentStep(state, ctx)
        }
    }

    fun handleAddressText(
        asked: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            // Modo só-cidade não tem lista de bairros para onde voltar: volta ao passo antes dela.
            if (isCityOnly(ctx)) return backFromNeighborhood(asked, ctx)
            return openNeighborhoods(asked, ctx, page = 0, afterLocation = asked.hasLocationPin)
        }
        activeNeighborhood(ctx, asked.neighborhoodId)?.takeIf { it.isPickup }?.let { return selectPickup(asked, it, ctx) }
        answerBesideTheAddress(asked, input, ctx)?.let { return it }
        // A pergunta "de qual item?" termina aqui: o que vier agora é o endereço.
        val state = asked.withoutQuantityQuestion()
        if (isNotAnAddress(input.text, ctx)) return invalidForCurrentStep(state, ctx).explainingGivingUp(state.step, givesUpAtAddress(input.text), ctx)
        val cleaned = input.text.trim().replace(WHITESPACE_COLLAPSE, " ")
        if (cleaned.length !in ADDRESS_MIN_LEN..ADDRESS_MAX_LEN) {
            return invalidFreeText(state, OrderReply.AddressInvalid, ctx)
        }
        val next = state.copy(
            address = cleaned,
            hasLocationPin = false,
            addressLocked = false,
            returnToPaymentAfterBottle = false,
            reviewedTotalCents = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        return proceedAfterAddressEntry(next, ctx)
    }

    fun handleAddressLocationComplement(
        asked: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            if (isCityOnly(ctx)) return backFromNeighborhood(asked, ctx)
            return openNeighborhoods(asked, ctx, page = 0, afterLocation = true)
        }
        activeNeighborhood(ctx, asked.neighborhoodId)?.takeIf { it.isPickup }?.let { return selectPickup(asked, it, ctx) }
        answerBesideTheAddress(asked, input, ctx)?.let { return it }
        // A pergunta "de qual item?" termina aqui: o que vier agora é o endereço.
        val state = asked.withoutQuantityQuestion()
        if (isNotAnAddress(input.text, ctx)) return invalidForCurrentStep(state, ctx).explainingGivingUp(state.step, givesUpAtAddress(input.text), ctx)
        val cleaned = input.text.trim().replace(WHITESPACE_COLLAPSE, " ")
        if (cleaned.length !in COMPLEMENT_MIN_LEN..COMPLEMENT_MAX_LEN) {
            return invalidFreeText(state, OrderReply.AddressInvalid, ctx)
        }
        val combined = "$LOCATION_PLACEHOLDER — $cleaned"
        val next = state.copy(
            address = combined,
            hasLocationPin = true,
            addressLocked = false,
            returnToPaymentAfterBottle = false,
            reviewedTotalCents = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        return proceedAfterAddressEntry(next, ctx)
    }

    /** Quem desiste não pode ver só as opções de seguir ("1 Confirmar pedido"). Continua contando como não entendida. */
    private fun OrderDecision.Reply.explainingGivingUp(step: OrderStep, givingUp: Boolean, ctx: OrderTurnContext): OrderDecision.Reply {
        val options = reply as? OrderReply.InvalidInput
        if (options == null || next.step != step || !givingUp) return this
        return copy(reply = options.copy(givingUp = true, hasOpenOrder = ctx.openOrders.isNotEmpty()))
    }

    private fun proceedAfterAddressEntry(state: OrderConversationState, ctx: OrderTurnContext): OrderDecision.Reply {
        if (state.bottleQuantity > 0 && state.customerBringsDeposit == null) {
            return askBottleReturn(state.copy(returnToPaymentAfterBottle = true), ctx)
        }
        return openPayment(state, ctx)
    }

    fun openPayment(
        state: OrderConversationState,
        ctx: OrderTurnContext,
        forcePixOnlyNewClient: Boolean = false,
    ): OrderDecision.Reply {
        if (state.cart.isEmpty()) {
            return openCategories(state, ctx, page = 0)
        }
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        reaskIfPickupBecameDelivery(state, nb, ctx)?.let { return it }
        val totalCents = when (val quoted = quoteCart(state, ctx, nb.deliveryFeeCents)) {
            is CartQuote.Missing -> return removeUnavailableLine(state, quoted.line, ctx)
            CartQuote.Overflow -> return handoffHuman(state, ctx)
            is CartQuote.Ok -> quoted.quote.totalCents
        }
        val pixOnly = forcePixOnlyNewClient || (ctx.settings.newNumberPixFirst && ctx.isNewCustomer)
        if (pixOnly) {
            if (!ctx.settings.accepts(PaymentMethod.PIX)) {
                return handoffHuman(state, ctx)
            }
            return OrderDecision.Reply(
                next = state.alignedWith(nb).copy(
                    step = OrderStep.PAYMENT,
                    menu = listOf("pay:PIX"),
                    page = 0,
                    returnToPaymentAfterBottle = false,
                    paymentMethod = null,
                    cashChangeForCents = null,
                    reviewedTotalCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.ChoosePayment(
                    totalCents = totalCents,
                    methods = listOf(PaymentMethod.PIX),
                    pixOnlyNewClient = true,
                    isPickup = nb.isPickup,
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
            next = state.alignedWith(nb).copy(
                step = OrderStep.PAYMENT,
                menu = tokens,
                page = 0,
                returnToPaymentAfterBottle = false,
                paymentMethod = null,
                cashChangeForCents = null,
                reviewedTotalCents = null,
                invalidCount = 0,
                mediaCount = 0,
                softErrorCount = 0,
            ),
            reply = OrderReply.ChoosePayment(
                totalCents = totalCents,
                methods = methods,
                pixOnlyNewClient = false,
                isPickup = nb.isPickup,
            ),
        )
    }

    fun handlePayment(
        state: OrderConversationState,
        input: OrderInput,
        normalized: String,
        ctx: OrderTurnContext,
        newOrderKey: () -> String,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return when {
                // Retirada não tem passo de endereço para onde voltar: volta à escolha (a do endereço salvo, para quem tem um).
                activeNeighborhood(ctx, state.neighborhoodId)?.isPickup == true -> openAddressChoice(
                    state.copy(neighborhoodId = null, address = null, hasLocationPin = false, reviewedTotalCents = null),
                    ctx,
                )

                state.addressLocked && savedAddressAndNeighborhood(ctx) != null -> openAddressChoice(state, ctx)
                state.hasLocationPin -> OrderDecision.Reply(
                    next = state.copy(
                        step = OrderStep.ADDRESS_LOCATION_COMPLEMENT,
                        reviewedTotalCents = null,
                        menu = emptyList(),
                        invalidCount = 0,
                        mediaCount = 0,
                        softErrorCount = 0,
                    ),
                    reply = OrderReply.LocationReceivedAskComplement,
                )

                else -> {
                    val nb = activeNeighborhood(ctx, state.neighborhoodId)
                    if (nb != null) {
                        OrderDecision.Reply(
                            next = state.copy(
                                step = OrderStep.ADDRESS_TEXT,
                                reviewedTotalCents = null,
                                menu = emptyList(),
                                invalidCount = 0,
                                mediaCount = 0,
                                softErrorCount = 0,
                            ),
                            reply = OrderReply.AskAddressText(nb.name, askNeighborhood = nb.id == CITY_NEIGHBORHOOD_ID),
                        )
                    } else {
                        openNeighborhoods(state, ctx, page = 0, afterLocation = false)
                    }
                }
            }
        }
        val choice = parseMenuNumber(input.text)
            ?: return invalidForCurrentStep(state, ctx).explainingGivingUp(OrderStep.PAYMENT, givesUp(input.text), ctx)
        val token = state.menu.getOrNull(choice - 1) ?: return invalidForCurrentStep(state, ctx)
        val pixOnly = ctx.settings.newNumberPixFirst && ctx.isNewCustomer
        return when (token) {
            "pay:PIX" -> {
                if (!ctx.settings.accepts(PaymentMethod.PIX)) {
                    openPayment(state, ctx).asRebuiltMenu()
                } else {
                    openReview(
                        state.copy(paymentMethod = PaymentMethod.PIX, cashChangeForCents = null, reviewedTotalCents = null, softErrorCount = 0),
                        ctx,
                        newOrderKey,
                    )
                }
            }

            "pay:CARD" -> {
                if (pixOnly || !ctx.settings.accepts(PaymentMethod.CARD)) {
                    openPayment(state, ctx).asRebuiltMenu()
                } else {
                    openReview(
                        state.copy(paymentMethod = PaymentMethod.CARD, cashChangeForCents = null, reviewedTotalCents = null, softErrorCount = 0),
                        ctx,
                        newOrderKey,
                    )
                }
            }

            "pay:CASH" -> {
                if (pixOnly || !ctx.settings.accepts(PaymentMethod.CASH)) {
                    openPayment(state, ctx).asRebuiltMenu()
                } else {
                    openReview(
                        state.copy(paymentMethod = PaymentMethod.CASH, cashChangeForCents = null, reviewedTotalCents = null, softErrorCount = 0),
                        ctx,
                        newOrderKey,
                    )
                }
            }

            "pay:CASH_CHANGE" -> {
                if (pixOnly || !ctx.settings.accepts(PaymentMethod.CASH)) {
                    openPayment(state, ctx).asRebuiltMenu()
                } else {
                    val nb = activeNeighborhood(ctx, state.neighborhoodId)
                        ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
                    reaskIfPickupBecameDelivery(state, nb, ctx)?.let { return it }
                    val totalCents = when (val quoted = quoteCart(state, ctx, nb.deliveryFeeCents)) {
                        is CartQuote.Missing -> return removeUnavailableLine(state, quoted.line, ctx)
                        CartQuote.Overflow -> return handoffHuman(state, ctx)
                        is CartQuote.Ok -> quoted.quote.totalCents
                    }
                    if (totalCents >= Cents.MAX) {
                        return handoffHuman(state, ctx)
                    }
                    OrderDecision.Reply(
                        next = state.copy(
                            step = OrderStep.CHANGE,
                            paymentMethod = PaymentMethod.CASH,
                            cashChangeForCents = null,
                            reviewedTotalCents = null,
                            menu = emptyList(),
                            page = 0,
                            invalidCount = 0,
                            mediaCount = 0,
                            softErrorCount = 0,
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
        newOrderKey: () -> String,
    ): OrderDecision.Reply {
        if (isBackCommand(normalized)) {
            return openPayment(state, ctx)
        }
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        reaskIfPickupBecameDelivery(state, nb, ctx)?.let { return it }
        val totalCents = when (val quoted = quoteCart(state, ctx, nb.deliveryFeeCents)) {
            is CartQuote.Missing -> return removeUnavailableLine(state, quoted.line, ctx)
            CartQuote.Overflow -> return handoffHuman(state, ctx)
            is CartQuote.Ok -> quoted.quote.totalCents
        }
        return when (val answer = parseCashChange(input.text)) {
            CashAnswer.NoChange ->
                openReview(
                    state.copy(paymentMethod = PaymentMethod.CASH, cashChangeForCents = null, reviewedTotalCents = null, softErrorCount = 0),
                    ctx,
                    newOrderKey,
                )

            is CashAnswer.Amount -> {
                if (answer.cents <= totalCents) {
                    if (totalCents >= Cents.MAX) {
                        return handoffHuman(state, ctx)
                    }
                    if (state.softErrorCount >= 1) {
                        val nextInvalid = state.invalidCount + 1
                        if (nextInvalid >= 3) {
                            return loopBreaker(state, ctx)
                        }
                        OrderDecision.Reply(
                            next = state.copy(
                                reviewedTotalCents = null,
                                invalidCount = nextInvalid,
                                mediaCount = 0,
                                softErrorCount = state.softErrorCount + 1,
                            ),
                            reply = OrderReply.ChangeTooLow(
                                typedCents = answer.cents,
                                totalCents = totalCents,
                                suggestedCents = suggestBillCents(totalCents),
                            ),
                            unrecognizedInput = true,
                        )
                    } else {
                        OrderDecision.Reply(
                            next = state.copy(
                                reviewedTotalCents = null,
                                mediaCount = 0,
                                softErrorCount = 1,
                            ),
                            reply = OrderReply.ChangeTooLow(
                                typedCents = answer.cents,
                                totalCents = totalCents,
                                suggestedCents = suggestBillCents(totalCents),
                            ),
                            unrecognizedInput = false,
                        )
                    }
                } else {
                    openReview(
                        state.copy(
                            paymentMethod = PaymentMethod.CASH,
                            cashChangeForCents = answer.cents,
                            reviewedTotalCents = null,
                            softErrorCount = 0,
                        ),
                        ctx,
                        newOrderKey,
                    )
                }
            }

            CashAnswer.Invalid -> invalidFreeText(state, OrderReply.ChangeInvalid, ctx)
        }
    }

    fun openReview(
        state: OrderConversationState,
        ctx: OrderTurnContext,
        newOrderKey: () -> String = { UUID.randomUUID().toString() },
    ): OrderDecision.Reply {
        if (state.cart.isEmpty()) {
            return openCategories(state, ctx, page = 0)
        }
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        reaskIfPickupBecameDelivery(state, nb, ctx)?.let { return it }
        val payment = state.paymentMethod ?: return openPayment(state, ctx)
        val address = state.alignedWith(nb).address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        val quoted = when (val result = quoteCart(state, ctx, nb.deliveryFeeCents)) {
            is CartQuote.Missing -> return removeUnavailableLine(state, result.line, ctx)
            CartQuote.Overflow -> return handoffHuman(state, ctx)
            is CartQuote.Ok -> result
        }
        val refreshedCart = quoted.refreshedCart
        val quote = quoted.quote
        val depositChanged = detectChangedDeposits(state.cart, refreshedCart, state.customerBringsDeposit)
        val priceUpdatePending = state.priceUpdatePending || depositChanged
        if (refreshedCart.any { it.hasReturnableDeposit } && state.customerBringsDeposit == null) {
            return askBottleReturn(
                state.copy(
                    cart = refreshedCart,
                    reviewedTotalCents = null,
                    priceUpdatePending = priceUpdatePending,
                    returnToPaymentAfterBottle = true,
                ),
                ctx,
            ).copy(menuRebuilt = true)
        }
        val minOrder = ctx.settings.minOrderCents
        if (minOrder > 0L && quote.subtotalCents < minOrder) {
            return minOrderNotMetDecision(
                state = state.copy(cart = refreshedCart, priceUpdatePending = priceUpdatePending),
                cart = refreshedCart,
                subtotalCents = quote.subtotalCents,
                minOrderCents = minOrder,
                ctx = ctx,
            ).asRebuiltMenu()
        }
        val changeFor = state.cashChangeForCents
        if (payment == PaymentMethod.CASH && changeFor != null && changeFor <= quote.totalCents) {
            return changeTooLowDecision(
                state = state.copy(cart = refreshedCart, priceUpdatePending = priceUpdatePending),
                typedCents = changeFor,
                totalCents = quote.totalCents,
                ctx = ctx,
            )
        }
        val changedItems = markedChangedPrices(refreshedCart)
        val review = buildReviewReply(quote, refreshedCart, state.customerBringsDeposit, nb, address, payment, changeFor, ctx)
        val nextState = state.alignedWith(nb).copy(
            step = OrderStep.REVIEW,
            orderKey = newOrderKey(),
            cart = refreshedCart,
            reviewedTotalCents = quote.totalCents,
            priceUpdatePending = priceUpdatePending,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        val reply: OrderReply = if (changedItems.isNotEmpty() || priceUpdatePending) {
            OrderReply.PriceChangedConfirm(changedItems = changedItems, review = review)
        } else {
            review
        }
        return OrderDecision.Reply(
            next = nextState,
            reply = reply,
        )
    }

    private fun buildReviewReply(
        quote: OrderQuote,
        refreshedCart: List<CartLine>,
        customerBringsDeposit: Boolean?,
        nb: Neighborhood,
        address: String,
        payment: PaymentMethod,
        cashChangeForCents: Long?,
        ctx: OrderTurnContext,
    ): OrderReply.Review {
        val bottle = bottleLineForQuote(quote, customerBringsDeposit)
        val safeChange = cashChangeForCents?.takeIf { payment == PaymentMethod.CASH && it > quote.totalCents }
        return OrderReply.Review(
            cart = refreshedCart,
            neighborhood = nb.name,
            deliveryFeeCents = quote.deliveryFeeCents,
            addressDisplay = if (nb.isPickup) PICKUP_ADDRESS else "$address — ${nb.name}",
            paymentMethod = payment,
            eta = ctx.settings.estimatedDeliveryLabel,
            bottle = bottle,
            cashChangeForCents = safeChange,
            isPickup = nb.isPickup,
        )
    }

    fun handleReview(
        state: OrderConversationState,
        input: OrderInput,
        ctx: OrderTurnContext,
        newOrderKey: () -> String,
    ): OrderDecision {
        val yes = isClearYes(input.text)
        // "Ok" que pode ser resposta a outra mensagem: mostra o resumo de novo, e o próximo "ok" confirma.
        if (yes && !ctx.answersReview) {
            val errors = state.invalidCount + 1
            if (errors >= 3) return invalidForCurrentStep(state, ctx)
            val again = openReview(state, ctx, newOrderKey)
            return if (again.next.step == OrderStep.REVIEW) again.copy(next = again.next.copy(invalidCount = errors)) else again
        }
        // Um "sim" claro vale o 1: passa pelas mesmas travas (resumo que ainda não saiu, preço ou estoque que mudou).
        return when (if (yes) 1 else parseMenuNumber(input.text)) {
            1 -> if (ctx.reviewUndelivered) {
                openReview(state, ctx, newOrderKey)
            } else {
                emitPlaceOrder(state, ctx, newOrderKey)
            }
            // Alterar itens, pagamento ou endereço a partir do resumo reabre uma lista numerada: segura números até a tela sair.
            2 -> openCart(state, state.cart, ctx, feedback = "").asRebuiltMenu()
            3 -> openPayment(state, ctx).asRebuiltMenu()
            4 -> {
                // Trocar o endereço: a localização mandada antes não vale mais (igual à opção 2 do endereço salvo).
                if (savedAddressAndNeighborhood(ctx) != null) {
                    val base = if (state.hasLocationPin) {
                        state.copy(
                            address = null,
                            hasLocationPin = false,
                            addressLocked = false,
                            returnToPaymentAfterBottle = false,
                        )
                    } else {
                        state
                    }
                    openAddressChoice(base, ctx).asRebuiltMenu()
                } else {
                    openNeighborhoods(
                        state.copy(
                            address = null,
                            hasLocationPin = false,
                            addressLocked = false,
                            returnToPaymentAfterBottle = false,
                        ),
                        ctx,
                        page = 0,
                        afterLocation = false,
                    ).asRebuiltMenu()
                }
            }

            else -> invalidForCurrentStep(state, ctx).explainingGivingUp(OrderStep.REVIEW, givesUp(input.text), ctx)
        }
    }

    private fun emitPlaceOrder(
        state: OrderConversationState,
        ctx: OrderTurnContext,
        newOrderKey: () -> String,
    ): OrderDecision {
        if (state.cart.isEmpty()) {
            return openCategories(state, ctx, page = 0)
        }
        val reviewedTotal = state.reviewedTotalCents ?: return openReview(state, ctx, newOrderKey)
        val nb = knownNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        val address = state.address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        reaskIfPickupBecameDelivery(state, nb, ctx)?.let { return it }
        // O cliente conferiu um resumo de entrega e a opção virou retirada: ele confere o resumo novo antes de confirmar.
        if (nb.isPickup && address != PICKUP_ADDRESS) return openReview(state, ctx, newOrderKey).asRebuiltMenu()
        val payment = state.paymentMethod ?: return openPayment(state, ctx)
        val quoted = when (val result = quoteCart(state, ctx, nb.deliveryFeeCents)) {
            is CartQuote.Missing -> return removeUnavailableLine(state, result.line, ctx)
            CartQuote.Overflow -> return handoffHuman(state, ctx)
            is CartQuote.Ok -> result
        }
        val refreshedCart = quoted.refreshedCart
        val quote = quoted.quote
        val depositChanged = detectChangedDeposits(state.cart, refreshedCart, state.customerBringsDeposit)
        val priceUpdatePending = state.priceUpdatePending || depositChanged
        val hasDeposit = refreshedCart.any { it.hasReturnableDeposit }
        if (hasDeposit && state.customerBringsDeposit == null) {
            return askBottleReturn(
                state.copy(
                    cart = refreshedCart,
                    reviewedTotalCents = null,
                    priceUpdatePending = priceUpdatePending,
                    returnToPaymentAfterBottle = true,
                ),
                ctx,
            ).copy(menuRebuilt = true)
        }
        val minOrder = ctx.settings.minOrderCents
        if (minOrder > 0L && quote.subtotalCents < minOrder) {
            return minOrderNotMetDecision(
                state = state.copy(cart = refreshedCart, priceUpdatePending = priceUpdatePending),
                cart = refreshedCart,
                subtotalCents = quote.subtotalCents,
                minOrderCents = minOrder,
                ctx = ctx,
            ).asRebuiltMenu()
        }
        val changeFor = state.cashChangeForCents
        if (payment == PaymentMethod.CASH && changeFor != null && changeFor <= quote.totalCents) {
            return changeTooLowDecision(
                state = state.copy(cart = refreshedCart, priceUpdatePending = priceUpdatePending),
                typedCents = changeFor,
                totalCents = quote.totalCents,
                ctx = ctx,
            )
        }
        val newlyChangedItems = detectChangedPrices(state.cart, refreshedCart)
        if (newlyChangedItems.isNotEmpty() || depositChanged) {
            val changedItems = markedChangedPrices(refreshedCart).ifEmpty { newlyChangedItems }
            val review = buildReviewReply(quote, refreshedCart, state.customerBringsDeposit, nb, address, payment, changeFor, ctx)
            return OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.REVIEW,
                    orderKey = newOrderKey(),
                    cart = refreshedCart,
                    reviewedTotalCents = quote.totalCents,
                    priceUpdatePending = priceUpdatePending,
                    menu = emptyList(),
                    page = 0,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                ),
                reply = OrderReply.PriceChangedConfirm(changedItems = changedItems, review = review),
                isConfirmation = false,
                orderId = null,
            )
        }
        val draft = OrderDraft(
            orderKey = state.orderKey,
            clientId = ctx.customer.clientId,
            conversationId = null,
            items = refreshedCart.map { line ->
                OrderDraftItem(
                    productId = line.productId,
                    variantId = line.variantId,
                    temperature = line.temperature,
                    quantity = line.quantity,
                    expectedUnitPriceCents = line.unitPriceCents,
                )
            },
            customerBringsDeposit = if (hasDeposit) state.customerBringsDeposit else null,
            neighborhoodId = nb.id,
            deliveryAddress = address,
            deliveryReference = "",
            hasLocationPin = !nb.isPickup && (state.hasLocationPin || dependsOnLocationPin(address)),
            paymentMethod = payment,
            cashChangeForCents = if (payment == PaymentMethod.CASH) changeFor else null,
            expectedTotalCents = reviewedTotal,
        )
        return OrderDecision.PlaceOrder(
            state = state.copy(cart = refreshedCart, invalidCount = 0, mediaCount = 0, softErrorCount = 0),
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
            returnToPaymentAfterBottle = false,
            paymentMethod = null,
            cashChangeForCents = null,
            reviewedTotalCents = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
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
            ).asRebuiltMenu()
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
                    priceUpdatePending = false,
                    menu = tokens,
                    page = 0,
                    categoryId = null,
                ),
                reply = OrderReply.AlcoholCutoffMidOrder(
                    cutoff = cutoff,
                    removed = removed,
                    next = nextReply,
                ),
            ).asRebuiltMenu()
        }
        return OrderDecision.Reply(
            next = cleanBase.copy(
                step = OrderStep.START,
                cart = emptyList(),
                priceUpdatePending = false,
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
        val addressDisplay = if (order.isPickup) PICKUP_ADDRESS else "$baseAddress — ${order.neighborhoodName}"
        val pixKey = if (order.paymentMethod == PaymentMethod.PIX) {
            ctx.settings.pixKey.trim().takeIf { it.isNotBlank() }
        } else {
            null
        }
        val pixHolder = if (pixKey != null) {
            ctx.settings.pixHolderName.trim().takeIf { it.isNotBlank() }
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
            pixHolder = pixHolder,
            isPickup = order.isPickup,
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
        is OrderRejection.PriceChanged -> handlePriceChanged(state, reason, ctx, newOrderKey)
        is OrderRejection.TotalChanged -> handleTotalChanged(state, reason, ctx, newOrderKey)
        is OrderRejection.ItemUnavailable -> handleItemUnavailable(state, reason, ctx)
        is OrderRejection.StockShortage -> handleStockShortage(state, reason, ctx, newOrderKey)

        OrderRejection.AlcoholCutoff -> {
            val refreshedCart = refreshCartLines(state.cart, ctx)
            val depositChanged = hasDepositChanged(state.cart, refreshedCart, state.customerBringsDeposit)
            val priceUpdatePending = state.priceUpdatePending || depositChanged
            val removed = refreshedCart.filter { it.isAlcoholic }.map { it.label }
            val remaining = refreshedCart.filterNot { it.isAlcoholic }
            handleAlcoholCutoff(
                state.copy(cart = refreshedCart, priceUpdatePending = priceUpdatePending),
                remaining,
                removed,
                ctx,
            )
        }

        OrderRejection.AgeNotConfirmed -> {
            val refreshedCart = refreshCartLines(state.cart, ctx)
            val depositChanged = hasDepositChanged(state.cart, refreshedCart, state.customerBringsDeposit)
            val priceUpdatePending = state.priceUpdatePending || depositChanged
            val remaining = refreshedCart.filterNot { it.isAlcoholic }
            OrderDecision.Reply(
                next = state.copy(
                    step = OrderStep.ASK_AGE_18,
                    cart = remaining,
                    menu = emptyList(),
                    page = 0,
                    categoryId = null,
                    selectedProductId = null,
                    selectedVariantId = null,
                    selectedTemperature = null,
                    minorThisSession = false,
                    customerBringsDeposit = null,
                    returnToPaymentAfterBottle = false,
                    paymentMethod = null,
                    cashChangeForCents = null,
                    reviewedTotalCents = null,
                    invalidCount = 0,
                    mediaCount = 0,
                    softErrorCount = 0,
                    firstContact = remaining.isEmpty(),
                    // Carrinho esvaziado: o aviso "valor atualizado" não vale para o próximo carrinho.
                    priceUpdatePending = priceUpdatePending && remaining.isNotEmpty(),
                ),
                reply = OrderReply.AskAge18(ctx.customer.name),
                isConfirmation = false,
                orderId = null,
            )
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
            // O aviso de verdade já veio no menu; aqui é a rede de segurança (corrida, ou pedido que entrou por outro caminho).
            reply = OrderReply.OpenOrdersLimit(
                reason.orderNumber ?: OpenOrderPolicy.latestCounting(ctx.openOrders, ctx.now)?.orderNumber,
            ),
        )

        is OrderRejection.BelowMinimum -> {
            val missing = (reason.minimumCents - reason.subtotalCents).coerceAtLeast(0L)
            val catPage = cartCategoryPage(state, ctx, page = 0)
            OrderDecision.Reply(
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
                    minOrderCents = reason.minimumCents,
                    missingCents = missing,
                    cart = state.cart,
                    categoriesFrom4 = catPage.names,
                    hasMore = catPage.hasMore,
                    hasPrevious = catPage.hasPrevious,
                ),
            ).asRebuiltMenu()
        }

        is OrderRejection.NeighborhoodUnavailable -> openNeighborhoods(
            state.copy(
                neighborhoodId = null,
                address = null,
                addressLocked = false,
                returnToPaymentAfterBottle = false,
                paymentMethod = null,
                cashChangeForCents = null,
                reviewedTotalCents = null,
            ),
            ctx,
            page = 0,
            afterLocation = state.hasLocationPin,
        ).asRebuiltMenu()

        is OrderRejection.PaymentNotAccepted -> openPayment(
            state.copy(paymentMethod = null, cashChangeForCents = null, reviewedTotalCents = null),
            ctx,
            forcePixOnlyNewClient = false,
        ).asRebuiltMenu()

        OrderRejection.PixPrepayRequired -> openPayment(
            state.copy(paymentMethod = null, cashChangeForCents = null, reviewedTotalCents = null),
            ctx,
            forcePixOnlyNewClient = true,
        ).asRebuiltMenu()

        is OrderRejection.InsufficientCash -> changeTooLowDecision(
            state = state,
            typedCents = reason.cashChangeForCents,
            totalCents = reason.totalCents,
            ctx = ctx,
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
        newOrderKey: () -> String,
    ): OrderDecision.Reply {
        if (!Cents.isValid(reason.currentUnitPriceCents)) {
            return handoffHuman(state, ctx)
        }
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: knownNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        val address = state.address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        val payment = state.paymentMethod ?: return openPayment(state, ctx)

        val baseOk = when (val quoted = quoteCart(state, ctx, nb.deliveryFeeCents)) {
            is CartQuote.Missing -> return removeUnavailableLine(state, quoted.line, ctx)
            CartQuote.Overflow -> return handoffHuman(state, ctx)
            is CartQuote.Ok -> quoted
        }
        val needsReasonOverride = baseOk.quote.lines.any { priced ->
            priced.offer.product.id == reason.productId &&
                priced.offer.variant.id == reason.variantId &&
                priced.offer.temperature == reason.temperature &&
                priced.offer.unitPriceCents != reason.currentUnitPriceCents
        }
        val (quote, refreshedCart) = if (needsReasonOverride) {
            val patchedPairs = baseOk.quote.lines.map { priced ->
                val isTarget = priced.offer.product.id == reason.productId &&
                    priced.offer.variant.id == reason.variantId &&
                    priced.offer.temperature == reason.temperature
                val offer = if (isTarget) priced.offer.copy(unitPriceCents = reason.currentUnitPriceCents) else priced.offer
                offer to priced.quantity
            }
            val patchedQuote = OrderRules.quote(patchedPairs, state.customerBringsDeposit, nb.deliveryFeeCents)
                ?: return handoffHuman(state, ctx)
            val patchedCart = baseOk.refreshedCart.map { line ->
                val isTarget = line.productId == reason.productId &&
                    line.variantId == reason.variantId &&
                    line.temperature == reason.temperature
                if (isTarget) line.copy(unitPriceCents = reason.currentUnitPriceCents, priceUpdated = true) else line
            }
            patchedQuote to patchedCart
        } else {
            baseOk.quote to baseOk.refreshedCart
        }

        val markedCart = refreshedCart.map { line ->
            val isTarget = line.productId == reason.productId &&
                line.variantId == reason.variantId &&
                line.temperature == reason.temperature
            if (isTarget) line.copy(priceUpdated = true) else line
        }
        val changedItems = markedChangedPrices(markedCart).toMutableList()
        val targetLabel = markedCart.firstOrNull {
            it.productId == reason.productId &&
                it.variantId == reason.variantId &&
                it.temperature == reason.temperature
        }?.label ?: ctx.catalog.product(reason.productId)?.let { p ->
            formatItemLabel(p.name, ctx.catalog.variant(reason.variantId)?.label.orEmpty(), reason.temperature)
        }
        if (targetLabel != null && targetLabel !in changedItems) {
            changedItems.add(0, targetLabel)
        }

        val changeFor = state.cashChangeForCents
        if (payment == PaymentMethod.CASH && changeFor != null && changeFor <= quote.totalCents) {
            return changeTooLowDecision(
                state = state.copy(cart = markedCart),
                typedCents = changeFor,
                totalCents = quote.totalCents,
                ctx = ctx,
            )
        }

        val updatedState = state.copy(
            step = OrderStep.REVIEW,
            orderKey = newOrderKey(),
            cart = markedCart,
            reviewedTotalCents = quote.totalCents,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        val review = buildReviewReply(quote, markedCart, updatedState.customerBringsDeposit, nb, address, payment, changeFor, ctx)
        return OrderDecision.Reply(
            next = updatedState,
            reply = OrderReply.PriceChangedConfirm(changedItems = changedItems, review = review),
            isConfirmation = false,
            orderId = null,
        )
    }

    private fun handleTotalChanged(
        state: OrderConversationState,
        @Suppress("UNUSED_PARAMETER") reason: OrderRejection.TotalChanged,
        ctx: OrderTurnContext,
        newOrderKey: () -> String,
    ): OrderDecision.Reply {
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: knownNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        val address = state.address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        val payment = state.paymentMethod ?: return openPayment(state, ctx)

        val quoted = when (val result = quoteCart(state, ctx, nb.deliveryFeeCents)) {
            is CartQuote.Missing -> return removeUnavailableLine(state, result.line, ctx)
            CartQuote.Overflow -> return handoffHuman(state, ctx)
            is CartQuote.Ok -> result
        }
        val refreshedCart = quoted.refreshedCart
        val quote = quoted.quote
        val changedItems = markedChangedPrices(refreshedCart)

        val changeFor = state.cashChangeForCents
        if (payment == PaymentMethod.CASH && changeFor != null && changeFor <= quote.totalCents) {
            return changeTooLowDecision(
                state = state.copy(cart = refreshedCart, priceUpdatePending = true),
                typedCents = changeFor,
                totalCents = quote.totalCents,
                ctx = ctx,
            )
        }

        val updatedState = state.copy(
            step = OrderStep.REVIEW,
            orderKey = newOrderKey(),
            cart = refreshedCart,
            reviewedTotalCents = quote.totalCents,
            priceUpdatePending = true,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        val review = buildReviewReply(quote, refreshedCart, updatedState.customerBringsDeposit, nb, address, payment, changeFor, ctx)
        return OrderDecision.Reply(
            next = updatedState,
            reply = OrderReply.PriceChangedConfirm(changedItems = changedItems, review = review),
            isConfirmation = false,
            orderId = null,
        )
    }

    private fun handleStockShortage(
        state: OrderConversationState,
        reason: OrderRejection.StockShortage,
        ctx: OrderTurnContext,
        newOrderKey: () -> String,
    ): OrderDecision.Reply {
        if (reason.available <= 0) {
            return removeUnavailableVariant(state, reason.productId, reason.variantId, ctx)
        }
        val nb = activeNeighborhood(ctx, state.neighborhoodId)
            ?: knownNeighborhood(ctx, state.neighborhoodId)
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        val address = state.address?.takeIf { it.isNotBlank() }
            ?: return openNeighborhoods(state, ctx, page = 0, afterLocation = state.hasLocationPin).asRebuiltMenu()
        val payment = state.paymentMethod ?: return openPayment(state, ctx)

        var remainingBudget = reason.available
        val adjustedCart = mutableListOf<CartLine>()
        for (line in state.cart) {
            if (line.productId == reason.productId && line.variantId == reason.variantId) {
                if (remainingBudget > 0) {
                    val keptQty = minOf(
                        line.quantity,
                        remainingBudget,
                        ctx.settings.maxUnitsPerItem,
                        CartLine.MAX_QUANTITY,
                    )
                    if (keptQty > 0) {
                        adjustedCart += line.copy(quantity = keptQty)
                        remainingBudget -= keptQty
                    }
                }
            } else {
                adjustedCart += line
            }
        }
        if (adjustedCart.isEmpty()) {
            return removeUnavailableVariant(state, reason.productId, reason.variantId, ctx)
        }

        val adjustedState = state.copy(cart = adjustedCart)
        val quoted = when (val result = quoteCart(adjustedState, ctx, nb.deliveryFeeCents)) {
            is CartQuote.Missing -> return removeUnavailableLine(adjustedState, result.line, ctx)
            CartQuote.Overflow -> return handoffHuman(state, ctx)
            is CartQuote.Ok -> result
        }
        val refreshedCart = quoted.refreshedCart
        val quote = quoted.quote
        val minOrder = ctx.settings.minOrderCents
        if (minOrder > 0L && quote.subtotalCents < minOrder) {
            return minOrderNotMetDecision(
                state = state.copy(cart = refreshedCart),
                cart = refreshedCart,
                subtotalCents = quote.subtotalCents,
                minOrderCents = minOrder,
                ctx = ctx,
            ).asRebuiltMenu()
        }

        val changeFor = state.cashChangeForCents
        if (payment == PaymentMethod.CASH && changeFor != null && changeFor <= quote.totalCents) {
            return changeTooLowDecision(
                state = state.copy(cart = refreshedCart),
                typedCents = changeFor,
                totalCents = quote.totalCents,
                ctx = ctx,
            )
        }

        val updatedState = state.copy(
            step = OrderStep.REVIEW,
            orderKey = newOrderKey(),
            cart = refreshedCart,
            reviewedTotalCents = quote.totalCents,
            menu = emptyList(),
            page = 0,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        val review = buildReviewReply(quote, refreshedCart, updatedState.customerBringsDeposit, nb, address, payment, changeFor, ctx)
        return OrderDecision.Reply(
            next = updatedState,
            reply = OrderReply.StockShortageConfirm(available = reason.available, review = review),
            isConfirmation = false,
            orderId = null,
        )
    }

    private fun handleItemUnavailable(
        state: OrderConversationState,
        reason: OrderRejection.ItemUnavailable,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply = removeUnavailableItem(
        state = state,
        productId = reason.productId,
        variantId = reason.variantId,
        temperature = reason.temperature,
        fallbackLabel = null,
        ctx = ctx,
    )

    internal fun removeUnavailableLine(
        state: OrderConversationState,
        line: CartLine,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply = removeUnavailableItem(
        state = state,
        productId = line.productId,
        variantId = line.variantId,
        temperature = line.temperature,
        fallbackLabel = line.label,
        ctx = ctx,
    )

    internal fun removeUnavailableLines(
        state: OrderConversationState,
        lines: List<CartLine>,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val keys = lines.map { Triple(it.productId, it.variantId, it.temperature) }.toSet()
        val removedLabels = lines.map { it.label }.distinct()
        val remaining = state.cart.filterNot { Triple(it.productId, it.variantId, it.temperature) in keys }
        val cleanBase = state.copy(
            customerBringsDeposit = null,
            returnToPaymentAfterBottle = false,
            paymentMethod = null,
            cashChangeForCents = null,
            reviewedTotalCents = null,
            selectedProductId = null,
            selectedVariantId = null,
            selectedTemperature = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        if (remaining.isEmpty()) {
            return openCartEmptied(cleanBase, removedLabels.joinToString(", "), ctx).asRebuiltMenu()
        }
        return openCart(
            state = cleanBase,
            cart = remaining,
            ctx = ctx,
            feedback = "",
            removedItems = removedLabels,
            variant = CartVariant.OUT_OF_STOCK_CONFIRM,
        ).asRebuiltMenu()
    }

    private fun removeUnavailableVariant(
        state: OrderConversationState,
        productId: String,
        variantId: String,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val matched = state.cart.filter { it.productId == productId && it.variantId == variantId }
        val removedLabels = if (matched.isNotEmpty()) {
            matched.map { it.label }
        } else {
            val fallback = ctx.catalog.product(productId)?.let { p ->
                val vLabel = ctx.catalog.variant(variantId)?.label.orEmpty()
                if (vLabel.isBlank()) p.name else "${p.name} $vLabel"
            } ?: "Item indisponível"
            listOf(fallback)
        }
        val remaining = state.cart.filterNot { it.productId == productId && it.variantId == variantId }
        val cleanBase = state.copy(
            customerBringsDeposit = null,
            returnToPaymentAfterBottle = false,
            paymentMethod = null,
            cashChangeForCents = null,
            reviewedTotalCents = null,
            selectedProductId = null,
            selectedVariantId = null,
            selectedTemperature = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        if (remaining.isEmpty()) {
            return openCartEmptied(cleanBase, removedLabels.joinToString(", "), ctx).asRebuiltMenu()
        }
        return openCart(
            state = cleanBase,
            cart = remaining,
            ctx = ctx,
            feedback = "",
            removedItems = removedLabels,
            variant = CartVariant.OUT_OF_STOCK_CONFIRM,
        ).asRebuiltMenu()
    }

    private fun removeUnavailableItem(
        state: OrderConversationState,
        productId: String,
        variantId: String,
        temperature: Temperature,
        fallbackLabel: String?,
        ctx: OrderTurnContext,
    ): OrderDecision.Reply {
        val removedLine = state.cart.firstOrNull {
            it.productId == productId &&
                it.variantId == variantId &&
                it.temperature == temperature
        }
        val removedLabel = removedLine?.label ?: fallbackLabel ?: ctx.catalog.product(productId)?.let { p ->
            formatItemLabel(p.name, ctx.catalog.variant(variantId)?.label.orEmpty(), temperature)
        } ?: "Item indisponível"
        val remaining = state.cart.filterNot {
            it.productId == productId &&
                it.variantId == variantId &&
                it.temperature == temperature
        }
        val cleanBase = state.copy(
            customerBringsDeposit = null,
            returnToPaymentAfterBottle = false,
            paymentMethod = null,
            cashChangeForCents = null,
            reviewedTotalCents = null,
            selectedProductId = null,
            selectedVariantId = null,
            selectedTemperature = null,
            invalidCount = 0,
            mediaCount = 0,
            softErrorCount = 0,
        )
        if (remaining.isEmpty()) {
            return openCartEmptied(cleanBase, removedLabel, ctx).asRebuiltMenu()
        }
        return openCart(
            state = cleanBase,
            cart = remaining,
            ctx = ctx,
            feedback = "",
            removedItems = listOf(removedLabel),
            variant = CartVariant.OUT_OF_STOCK_CONFIRM,
        ).asRebuiltMenu()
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
            next = state.copy(invalidCount = nextInvalid, mediaCount = 0, softErrorCount = 0),
            reply = specificReply,
            unrecognizedInput = true,
        )
    }
}
