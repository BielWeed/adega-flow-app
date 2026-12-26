package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Cents
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderItem
import com.barberflow.app.adega.domain.OrderRejection
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Temperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testes focados de recotacao de preco/casco congelados, pedido minimo apos mudanca de catalogo/estoque
 * e limites de [Cents.MAX] (adicao, edicao, repeticao e troco em dinheiro).
 */
class OrderPricingAndLimitsTest {
    private var keySeq = 0
    private val machine = OrderStateMachine { "pr-${++keySeq}" }

    private fun heinekenLine(qty: Int = 1, priceCents: Long = 6490L) = toCartLine(
        AdegaTestFixture.catalog.offer("p-heineken", "v-heineken-fardo", Temperature.COLD)!!,
        quantity = qty,
    ).copy(unitPriceCents = priceCents)

    private fun geloLine(qty: Int = 1, priceCents: Long = 2200L) = toCartLine(
        AdegaTestFixture.catalog.offer("p-gelo-filtrado", "v-gelo-5kg", Temperature.NONE)!!,
        quantity = qty,
    ).copy(unitPriceCents = priceCents)

    private fun litraoLine(qty: Int = 3, depositCents: Long = 500L) = toCartLine(
        AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!,
        quantity = qty,
    ).copy(depositUnitCents = depositCents)

    private fun catalogWithHeinekenPrice(coldPriceCents: Long) = AdegaTestFixture.catalog.copy(
        variants = AdegaTestFixture.catalog.variants.map {
            if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = coldPriceCents) else it
        },
    )

    private fun catalogWithGeloPrice(priceCents: Long) = AdegaTestFixture.catalog.copy(
        variants = AdegaTestFixture.catalog.variants.map {
            if (it.id == "v-gelo-5kg") it.copy(naturalPriceCents = priceCents) else it
        },
    )

    private fun catalogWithLitraoDeposit(depositCents: Long) = AdegaTestFixture.catalog.copy(
        variants = AdegaTestFixture.catalog.variants.map {
            if (it.id == "v-skol-1l") it.copy(depositPriceCents = depositCents) else it
        },
    )

    @Test
    fun `openCart and handleCart option 1 requote frozen prices against current catalog`() {
        val baseState = OrderConversationState(step = OrderStep.CART, orderKey = "req-1")

        // Preco subiu de R$ 22 para R$ 35: deixa fechar pedido acima do minimo (R$ 30).
        val raisedCtx = AdegaTestFixture.context(catalog = catalogWithGeloPrice(3500L))
        val opened = openCart(baseState, listOf(geloLine(priceCents = 2200L)), raisedCtx, feedback = "")
        assertEquals(3500L, opened.next.cart.single().unitPriceCents)
        assertTrue(opened.next.cart.single().priceUpdated)
        assertEquals(0L, (opened.reply as OrderReply.CartSummary).minOrderMissingCents)

        val closeRaised = machine.handle(
            baseState.copy(cart = listOf(geloLine(priceCents = 2200L))),
            OrderInput("1"),
            raisedCtx,
        ) as OrderDecision.Reply
        assertEquals(OrderStep.NEIGHBORHOOD, closeRaised.next.step)
        assertEquals(3500L, closeRaised.next.cart.single().unitPriceCents)
        assertTrue(closeRaised.next.cart.single().priceUpdated)

        // Preco caiu de R$ 35 para R$ 20: bloqueia no CART com MinOrderNotMet.
        val loweredCtx = AdegaTestFixture.context(catalog = catalogWithGeloPrice(2000L))
        val closeLowered = machine.handle(
            baseState.copy(cart = listOf(geloLine(priceCents = 3500L))),
            OrderInput("1"),
            loweredCtx,
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, closeLowered.next.step)
        assertTrue("MinOrderNotMet em handleCart deve marcar menuRebuilt", closeLowered.menuRebuilt)
        val minReply = closeLowered.reply as OrderReply.MinOrderNotMet
        assertEquals(3000L, minReply.minOrderCents)
        assertEquals(1000L, minReply.missingCents)
        assertEquals(2000L, closeLowered.next.cart.single().unitPriceCents)
    }

    @Test
    fun `editing quantity requotes item and hands off when subtotal exceeds Cents MAX`() {
        val state = OrderConversationState(
            step = OrderStep.QUANTITY,
            orderKey = "edit-1",
            cart = listOf(heinekenLine(qty = 1, priceCents = 6490L)),
        )
        val updated = machine.handle(
            state,
            OrderInput("2"),
            AdegaTestFixture.context(catalog = catalogWithHeinekenPrice(7000L)),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, updated.next.step)
        assertEquals(7000L, updated.next.cart.single().unitPriceCents)
        assertTrue(updated.next.cart.single().priceUpdated)

        val hugeCtx = AdegaTestFixture.context(catalog = catalogWithHeinekenPrice(60_000_000L))
        val editOverflow = machine.handle(state, OrderInput("2"), hugeCtx) as OrderDecision.Reply
        assertEquals(OrderStep.HANDOFF, editOverflow.next.step)

        val addOverflowState = OrderConversationState(
            step = OrderStep.QUANTITY,
            orderKey = "add-1",
            cart = emptyList(),
            selectedProductId = "p-heineken",
            selectedVariantId = "v-heineken-fardo",
            selectedTemperature = Temperature.COLD,
        )
        val addOverflow = machine.handle(addOverflowState, OrderInput("2"), hugeCtx) as OrderDecision.Reply
        assertEquals(OrderStep.HANDOFF, addOverflow.next.step)
    }

    @Test
    fun `startRepeatLastOrder hands off when rebuilt subtotal exceeds Cents MAX`() {
        val lastOrder = OrderWithItems(
            order = AdegaTestFixture.sampleOrder(status = OrderStatus.DELIVERED),
            items = listOf(
                OrderItem(
                    id = "oi-1",
                    orderId = "ord-14",
                    productId = "p-heineken",
                    variantId = "v-heineken-fardo",
                    productNameSnapshot = "Heineken",
                    variantLabelSnapshot = "350 ml (fardo c/ 12)",
                    temperature = Temperature.COLD,
                    quantity = 2,
                    unitPriceCents = 6490L,
                    lineTotalCents = 12_980L,
                    isAlcoholicSnapshot = true,
                    hasReturnableDepositSnapshot = false,
                    customerBringsDeposit = null,
                    depositUnitCentsSnapshot = 0L,
                    depositLineTotalCents = 0L,
                ),
            ),
        )
        val ctx = AdegaTestFixture.context(
            catalog = catalogWithHeinekenPrice(60_000_000L),
            lastOrder = lastOrder,
        )
        val d = OrderCheckout.startRepeatLastOrder(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "rep-max"),
            ctx,
        )
        assertEquals(OrderStep.HANDOFF, d.next.step)
    }

    @Test
    fun `openReview, emitPlaceOrder and handleStockShortage return to CART when below minimum`() {
        val loweredCtx = AdegaTestFixture.context(catalog = catalogWithGeloPrice(2000L))

        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "min-rev",
            cart = listOf(geloLine(qty = 1, priceCents = 3500L)),
            menu = listOf("pay:PIX", "pay:CARD"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val fromPayment = machine.handle(inPayment, OrderInput("1"), loweredCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, fromPayment.next.step)
        assertTrue(fromPayment.menuRebuilt)
        assertEquals(1000L, (fromPayment.reply as OrderReply.MinOrderNotMet).missingCents)

        val inReview = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "min-place",
            cart = listOf(geloLine(qty = 1, priceCents = 3500L)),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 4000L,
        )
        val fromReview = machine.handle(inReview, OrderInput("1"), loweredCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, fromReview.next.step)
        assertTrue(fromReview.menuRebuilt)
        assertEquals(1000L, (fromReview.reply as OrderReply.MinOrderNotMet).missingCents)

        val stockState = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "min-stock",
            cart = listOf(geloLine(qty = 2, priceCents = 2200L)),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 4900L,
        )
        val draft = OrderDraft(
            orderKey = "min-stock",
            clientId = AdegaTestFixture.confirmedCustomer().clientId,
            conversationId = null,
            items = emptyList(),
            customerBringsDeposit = null,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            deliveryAddress = "Rua das Flores, 120",
            deliveryReference = "",
            hasLocationPin = false,
            paymentMethod = PaymentMethod.PIX,
            cashChangeForCents = null,
            expectedTotalCents = 4900L,
        )
        val afterShortage = machine.afterOrder(
            stockState,
            draft,
            CreateOrderResult.Rejected(
                OrderRejection.StockShortage("p-gelo-filtrado", "v-gelo-5kg", requested = 2, available = 1),
            ),
            AdegaTestFixture.context(),
        )
        assertEquals(OrderStep.CART, afterShortage.next.step)
        assertTrue(afterShortage.menuRebuilt)
        assertEquals(800L, (afterShortage.reply as OrderReply.MinOrderNotMet).missingCents)
    }

    @Test
    fun `askBottleReturn and RETURNABLE_BOTTLE prompt read current deposit without mutating state cart`() {
        val state = OrderConversationState(
            step = OrderStep.RETURNABLE_BOTTLE,
            orderKey = "dep-1",
            cart = listOf(litraoLine(qty = 3, depositCents = 500L)),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val ctx = AdegaTestFixture.context(catalog = catalogWithLitraoDeposit(800L))

        val asked = OrderCheckout.askBottleReturn(state, ctx)
        assertEquals(OrderReply.AskBottleReturn(3, listOf("Skol Litrão 1 L"), 2400L), asked.reply)
        assertEquals("state.cart deve manter o deposito congelado", 500L, asked.next.cart.single().depositUnitCents)

        val prompt = currentPromptOptions(state, ctx)
        assertTrue("opcoes devem refletir casco atual (R$ 24,00): $prompt", prompt.contains("24,00"))
    }

    @Test
    fun `order at Cents MAX hands off instead of trapping CASH_CHANGE or ChangeTooLow`() {
        val maxTotalCtx = AdegaTestFixture.context(
            catalog = catalogWithHeinekenPrice(Cents.MAX - AdegaTestFixture.nbCentro.deliveryFeeCents),
        )
        val line = heinekenLine(qty = 1, priceCents = Cents.MAX - AdegaTestFixture.nbCentro.deliveryFeeCents)
        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "max-pay",
            cart = listOf(line),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val payChange = machine.handle(inPayment, OrderInput("4"), maxTotalCtx) as OrderDecision.Reply
        assertEquals(OrderStep.HANDOFF, payChange.next.step)

        val inChange = inPayment.copy(step = OrderStep.CHANGE, paymentMethod = PaymentMethod.CASH, menu = emptyList())
        val amountReply = machine.handle(inChange, OrderInput("1000000"), maxTotalCtx) as OrderDecision.Reply
        assertEquals(OrderStep.HANDOFF, amountReply.next.step)
    }

    @Test
    fun `returning to cart after deposit change preserves PriceChangedConfirm at review`() {
        // Caso 1: valor do casco muda de R$ 5,00 para R$ 8,00 com customerBringsDeposit = false.
        val raisedDepositCtx = AdegaTestFixture.context(catalog = catalogWithLitraoDeposit(800L))
        val reviewWithDeposit = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "dep-upd-1",
            cart = listOf(litraoLine(qty = 3, depositCents = 500L)),
            customerBringsDeposit = false,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            addressLocked = true,
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 5_270L,
        )
        val backToCart1 = machine.handle(reviewWithDeposit, OrderInput("2"), raisedDepositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, backToCart1.next.step)
        assertTrue("openCart deve preservar priceUpdatePending quando casco muda", backToCart1.next.priceUpdatePending)
        val toBottle1 = machine.handle(backToCart1.next, OrderInput("1"), raisedDepositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, toBottle1.next.step)
        assertTrue(toBottle1.next.priceUpdatePending)
        val toPay1 = machine.handle(toBottle1.next, OrderInput("2"), raisedDepositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, toPay1.next.step)
        val review1 = machine.handle(toPay1.next, OrderInput("1"), raisedDepositCtx) as OrderDecision.Reply
        assertTrue("REVIEW deve exigir PriceChangedConfirm: ${review1.reply}", review1.reply is OrderReply.PriceChangedConfirm)

        // Caso 2: item sem casco passa a ter casco (hasReturnableDeposit false -> true) com customerBringsDeposit = false.
        val addedDepositCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(hasReturnableDeposit = true, depositPriceCents = 500L) else it
            },
        )
        val addedDepositCtx = AdegaTestFixture.context(catalog = addedDepositCatalog)
        val reviewWithoutDeposit = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "dep-upd-2",
            cart = listOf(heinekenLine(qty = 1, priceCents = 6490L)),
            customerBringsDeposit = false,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            addressLocked = true,
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 6_990L,
        )
        val backToCart2 = machine.handle(reviewWithoutDeposit, OrderInput("2"), addedDepositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, backToCart2.next.step)
        assertTrue("openCart deve preservar priceUpdatePending quando casco e adicionado", backToCart2.next.priceUpdatePending)
        val toBottle2 = machine.handle(backToCart2.next, OrderInput("1"), addedDepositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, toBottle2.next.step)
        val toPay2 = machine.handle(toBottle2.next, OrderInput("2"), addedDepositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, toPay2.next.step)
        val review2 = machine.handle(toPay2.next, OrderInput("1"), addedDepositCtx) as OrderDecision.Reply
        assertTrue("REVIEW deve exigir PriceChangedConfirm: ${review2.reply}", review2.reply is OrderReply.PriceChangedConfirm)
    }

    @Test
    fun `promptForStep on RETURNABLE_BOTTLE falls back to zero when deposit exceeds Cents MAX`() {
        val state = OrderConversationState(
            step = OrderStep.RETURNABLE_BOTTLE,
            orderKey = "dep-max",
            cart = listOf(litraoLine(qty = 2, depositCents = 500L)),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val overflowDepositCtx = AdegaTestFixture.context(catalog = catalogWithLitraoDeposit(Cents.MAX))
        val prompt = currentPromptOptions(state, overflowDepositCtx)
        assertTrue("deposito acima de Cents.MAX deve cair em R$ 0,00: $prompt", prompt.contains("R$ 0,00"))
    }

    @Test
    fun `paused or removed returnable item in cart is removed before bottle return or address prompt`() {
        val pausedLitraoCatalog = AdegaTestFixture.catalog.copy(
            products = AdegaTestFixture.catalog.products.map {
                if (it.id == "p-skol-litrao") it.copy(inStock = false) else it
            },
        )
        val pausedCtx = AdegaTestFixture.context(catalog = pausedLitraoCatalog)
        val onlyPaused = OrderConversationState(
            step = OrderStep.CART,
            orderKey = "miss-1",
            cart = listOf(litraoLine(qty = 3)),
        )
        assertTrue(currentDepositLines(onlyPaused.cart, pausedCtx).isEmpty())

        val closeOnlyPaused = machine.handle(onlyPaused, OrderInput("1"), pausedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CATEGORY, closeOnlyPaused.next.step)
        assertTrue(closeOnlyPaused.next.cart.isEmpty())
        assertTrue(closeOnlyPaused.reply is OrderReply.CartEmptied)
        assertTrue(closeOnlyPaused.menuRebuilt)

        // Com outro item válido, remove o indisponível no CART e não pergunta troca de casco nem endereço.
        val mixed = OrderConversationState(
            step = OrderStep.CART,
            orderKey = "miss-2",
            cart = listOf(litraoLine(qty = 2), geloLine(qty = 1)),
        )
        val closeMixed = machine.handle(mixed, OrderInput("1"), pausedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, closeMixed.next.step)
        assertEquals(listOf("p-gelo-filtrado"), closeMixed.next.cart.map { it.productId })
        val summary = closeMixed.reply as OrderReply.CartSummary
        assertEquals(CartVariant.OUT_OF_STOCK_CONFIRM, summary.variant)
        assertEquals(listOf("Skol Litrão 1 L · gelada"), summary.removedItems)
        assertTrue(closeMixed.menuRebuilt)

        // Chamar askBottleReturn direto com linha ausente também remove em vez de seguir para endereço.
        val fromBottle = OrderCheckout.askBottleReturn(mixed, pausedCtx)
        assertEquals(OrderStep.CART, fromBottle.next.step)
        assertEquals(listOf("p-gelo-filtrado"), fromBottle.next.cart.map { it.productId })
        assertTrue(fromBottle.menuRebuilt)
    }

    @Test
    fun `BelowMinimum rejection from createOrder marks menuRebuilt`() {
        val state = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "below-min-rej",
            cart = listOf(geloLine(qty = 1, priceCents = 2200L)),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 2700L,
        )
        val draft = OrderDraft(
            orderKey = "below-min-rej",
            clientId = AdegaTestFixture.confirmedCustomer().clientId,
            conversationId = null,
            items = emptyList(),
            customerBringsDeposit = null,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            deliveryAddress = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.PIX,
            expectedTotalCents = 2700L,
        )
        val rejected = machine.afterOrder(
            state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.BelowMinimum(subtotalCents = 2200L, minimumCents = 3000L)),
            AdegaTestFixture.context(),
        )
        assertEquals(OrderStep.CART, rejected.next.step)
        assertTrue(rejected.reply is OrderReply.MinOrderNotMet)
        assertTrue(rejected.menuRebuilt)
    }

    @Test
    fun `minOrder uses subtotal instead of total when deposit and delivery fee push total above minimum`() {
        // 2x Skol litrao = subtotal 2180 (< 3000), casco 1000 + taxa 500 -> total 3680 (>= 3000).
        val ctx = AdegaTestFixture.context()

        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "min-sub-rev",
            cart = listOf(litraoLine(qty = 2, depositCents = 500L)),
            customerBringsDeposit = false,
            menu = listOf("pay:PIX", "pay:CARD"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val fromPayment = machine.handle(inPayment, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, fromPayment.next.step)
        assertTrue(fromPayment.menuRebuilt)
        val revReply = fromPayment.reply as OrderReply.MinOrderNotMet
        assertEquals(3000L, revReply.minOrderCents)
        assertEquals(820L, revReply.missingCents)

        val inReview = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "min-sub-place",
            cart = listOf(litraoLine(qty = 2, depositCents = 500L)),
            customerBringsDeposit = false,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 3680L,
        )
        val fromReview = machine.handle(inReview, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, fromReview.next.step)
        assertTrue(fromReview.menuRebuilt)
        val placeReply = fromReview.reply as OrderReply.MinOrderNotMet
        assertEquals(3000L, placeReply.minOrderCents)
        assertEquals(820L, placeReply.missingCents)

        val stockState = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "min-sub-stock",
            cart = listOf(litraoLine(qty = 3, depositCents = 500L)),
            customerBringsDeposit = false,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 5270L,
        )
        val draft = OrderDraft(
            orderKey = "min-sub-stock",
            clientId = AdegaTestFixture.confirmedCustomer().clientId,
            conversationId = null,
            items = emptyList(),
            customerBringsDeposit = false,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            deliveryAddress = "Rua das Flores, 120",
            deliveryReference = "",
            hasLocationPin = false,
            paymentMethod = PaymentMethod.PIX,
            cashChangeForCents = null,
            expectedTotalCents = 5270L,
        )
        val afterShortage = machine.afterOrder(
            stockState,
            draft,
            CreateOrderResult.Rejected(
                OrderRejection.StockShortage("p-skol-litrao", "v-skol-1l", requested = 3, available = 2),
            ),
            ctx,
        )
        assertEquals(OrderStep.CART, afterShortage.next.step)
        assertTrue(afterShortage.menuRebuilt)
        val stockReply = afterShortage.reply as OrderReply.MinOrderNotMet
        assertEquals(3000L, stockReply.minOrderCents)
        assertEquals(820L, stockReply.missingCents)
    }

    @Test
    fun `deposit change directly between REVIEW and confirm returns PriceChangedConfirm with new orderKey`() {
        val raisedDepositCtx = AdegaTestFixture.context(catalog = catalogWithLitraoDeposit(800L))
        val reviewWithDeposit = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "dep-emit-1",
            cart = listOf(litraoLine(qty = 3, depositCents = 500L)),
            customerBringsDeposit = false,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            addressLocked = true,
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 5_270L,
        )
        val decision1 = machine.handle(reviewWithDeposit, OrderInput("1"), raisedDepositCtx)
        assertTrue("mudanca apenas de casco nao pode emitir PlaceOrder: $decision1", decision1 is OrderDecision.Reply)
        val reply1 = decision1 as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, reply1.next.step)
        assertTrue("nova orderKey deve ser gerada", reply1.next.orderKey != "dep-emit-1")
        assertTrue(reply1.next.priceUpdatePending)
        val changed1 = reply1.reply as OrderReply.PriceChangedConfirm
        assertEquals(6_170L, changed1.review.totalCents)

        val addedDepositCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(hasReturnableDeposit = true, depositPriceCents = 500L) else it
            },
        )
        val addedDepositCtx = AdegaTestFixture.context(catalog = addedDepositCatalog)
        val reviewWithoutDeposit = OrderConversationState(
            step = OrderStep.REVIEW,
            orderKey = "dep-emit-2",
            cart = listOf(heinekenLine(qty = 1, priceCents = 6490L)),
            customerBringsDeposit = false,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            addressLocked = true,
            paymentMethod = PaymentMethod.PIX,
            reviewedTotalCents = 6_990L,
        )
        val decision2 = machine.handle(reviewWithoutDeposit, OrderInput("1"), addedDepositCtx)
        assertTrue("item que ganhou casco nao pode emitir PlaceOrder: $decision2", decision2 is OrderDecision.Reply)
        val reply2 = decision2 as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, reply2.next.step)
        assertTrue("nova orderKey deve ser gerada", reply2.next.orderKey != "dep-emit-2")
        assertTrue(reply2.next.priceUpdatePending)
        val changed2 = reply2.reply as OrderReply.PriceChangedConfirm
        assertEquals(7_490L, changed2.review.totalCents)
    }
}
