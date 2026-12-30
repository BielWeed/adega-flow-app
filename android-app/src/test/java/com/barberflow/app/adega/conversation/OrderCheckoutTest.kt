package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderItem
import com.barberflow.app.adega.domain.OrderRejection
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.StoreClosedReason
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.messaging.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderCheckoutTest {
    private var keyCounter = 0
    private val machine = OrderStateMachine { "chk-${++keyCounter}" }

    private fun heinekenLine(qty: Int = 1, priceCents: Long = 6490L) = toCartLine(
        AdegaTestFixture.catalog.offer("p-heineken", "v-heineken-fardo", Temperature.COLD)!!,
        quantity = qty,
    ).copy(unitPriceCents = priceCents)

    private fun geloLine(qty: Int = 1) = toCartLine(
        AdegaTestFixture.catalog.offer("p-gelo-filtrado", "v-gelo-5kg", Temperature.NONE)!!,
        quantity = qty,
    )

    private fun litraoLine(qty: Int = 3) = toCartLine(
        AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!,
        quantity = qty,
    )

    private fun defaultReviewedTotal(
        cart: List<CartLine>,
        customerBringsDeposit: Boolean?,
        neighborhoodId: String,
    ): Long {
        val subtotal = cart.sumOf { it.lineTotalCents }
        val deposit = if (customerBringsDeposit == false) {
            cart.filter { it.hasReturnableDeposit }.sumOf { it.depositUnitCents * it.quantity }
        } else {
            0L
        }
        val fee = AdegaTestFixture.neighborhoods.firstOrNull { it.id == neighborhoodId }?.deliveryFeeCents ?: 0L
        return subtotal + deposit + fee
    }

    private fun reviewState(
        cart: List<CartLine> = listOf(heinekenLine(), geloLine()),
        customerBringsDeposit: Boolean? = null,
        neighborhoodId: String = AdegaTestFixture.nbCentro.id,
        address: String = "Rua das Flores, 120, portão azul",
        paymentMethod: PaymentMethod = PaymentMethod.CASH,
        cashChangeForCents: Long? = 10_000L,
        reviewedTotalCents: Long? = defaultReviewedTotal(cart, customerBringsDeposit, neighborhoodId),
        orderKey: String = "ord-key-1",
    ) = OrderConversationState(
        step = OrderStep.REVIEW,
        orderKey = orderKey,
        cart = cart,
        customerBringsDeposit = customerBringsDeposit,
        neighborhoodId = neighborhoodId,
        address = address,
        paymentMethod = paymentMethod,
        cashChangeForCents = cashChangeForCents,
        reviewedTotalCents = reviewedTotalCents,
    )

    @Test
    fun `bottle question only with deposit items`() {
        val ctx = AdegaTestFixture.context()

        // Sem casco → pula direto para NEIGHBORHOOD (sem endereço salvo)
        val noDepositCart = OrderConversationState(
            step = OrderStep.CART,
            orderKey = "k-1",
            cart = listOf(heinekenLine()),
        )
        val dNoDeposit = machine.handle(noDepositCart, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.NEIGHBORHOOD, dNoDeposit.next.step)
        assertTrue(dNoDeposit.reply is OrderReply.ChooseNeighborhood)

        // Com casco → pergunta RETURNABLE_BOTTLE e cobra apenas se responder "2"
        val withDepositCart = OrderConversationState(
            step = OrderStep.CART,
            orderKey = "k-2",
            cart = listOf(litraoLine(3)),
        )
        val dBottle = machine.handle(withDepositCart, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, dBottle.next.step)
        assertEquals(OrderReply.AskBottleReturn(3, listOf("Skol Litrão 1 L"), 1500L), dBottle.reply)

        val dNoBottle = machine.handle(dBottle.next, OrderInput("2"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.NEIGHBORHOOD, dNoBottle.next.step)
        assertEquals(false, dNoBottle.next.customerBringsDeposit)
        assertEquals(1500L, dNoBottle.next.depositCents)
    }

    @Test
    fun `saved address offers reuse`() {
        val customer = AdegaTestFixture.confirmedCustomer(
            name = "Mariana",
            savedAddress = "Av. Brasil, 450, ap 32",
            savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
        )
        val ctx = AdegaTestFixture.context(customer = customer)
        val cartState = OrderConversationState(
            step = OrderStep.CART,
            orderKey = "k-addr",
            cart = listOf(heinekenLine()),
        )

        val dChoice = machine.handle(cartState, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.ADDRESS_CHOICE, dChoice.next.step)
        assertEquals(
            OrderReply.AddressChoice("Av. Brasil, 450, ap 32", "Vila Nova", 700L),
            dChoice.reply,
        )

        val dUseSaved = machine.handle(dChoice.next, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, dUseSaved.next.step)
        assertEquals("Av. Brasil, 450, ap 32", dUseSaved.next.address)
        assertEquals(AdegaTestFixture.nbVilaNova.id, dUseSaved.next.neighborhoodId)
        assertTrue(dUseSaved.next.addressLocked)
        val payReply = dUseSaved.reply as OrderReply.ChoosePayment
        assertEquals(7190L, payReply.totalCents)

        // Se o bairro salvo estiver inativo, cai direto em NEIGHBORHOOD
        val inactiveNeighborhoods = AdegaTestFixture.neighborhoods.map {
            if (it.id == AdegaTestFixture.nbVilaNova.id) it.copy(active = false) else it
        }
        val dInactive = machine.handle(
            cartState,
            OrderInput("1"),
            ctx.copy(neighborhoods = inactiveNeighborhoods),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.NEIGHBORHOOD, dInactive.next.step)
    }

    @Test
    fun `location in address text asks complement`() {
        val ctx = AdegaTestFixture.context()
        val inAddress = OrderConversationState(
            step = OrderStep.ADDRESS_TEXT,
            orderKey = "k-loc",
            cart = listOf(heinekenLine()),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
        )

        val dPin = machine.handle(inAddress, OrderInput("📍", MediaKind.LOCATION), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.ADDRESS_LOCATION_COMPLEMENT, dPin.next.step)
        assertTrue(dPin.next.hasLocationPin)
        assertEquals(LOCATION_PLACEHOLDER, dPin.next.address)
        assertEquals(OrderReply.LocationReceivedAskComplement, dPin.reply)

        val dComp = machine.handle(dPin.next, OrderInput("Casa 48, portão azul"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, dComp.next.step)
        assertEquals("Localização na conversa — Casa 48, portão azul", dComp.next.address)
        assertTrue(dComp.next.hasLocationPin)
        assertFalse(dComp.next.addressLocked)
    }

    @Test
    fun `reusing a saved address that was a location keeps the location flag on the new order`() {
        fun placeWithSaved(address: String): OrderDecision.PlaceOrder {
            val ctx = AdegaTestFixture.context(
                customer = AdegaTestFixture.confirmedCustomer(
                    name = "Mariana",
                    savedAddress = address,
                    savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
                ),
            )
            val cart = OrderConversationState(step = OrderStep.CART, orderKey = "k-pin", cart = listOf(heinekenLine()))
            val choice = machine.handle(cart, OrderInput("1"), ctx) as OrderDecision.Reply
            assertEquals(OrderStep.ADDRESS_CHOICE, choice.next.step)
            val payment = machine.handle(choice.next, OrderInput("1"), ctx) as OrderDecision.Reply
            assertEquals(OrderStep.PAYMENT, payment.next.step)
            val review = machine.handle(payment.next, OrderInput("2"), ctx) as OrderDecision.Reply
            assertEquals(OrderStep.REVIEW, review.next.step)
            return machine.handle(review.next, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        }

        val fromPin = placeWithSaved("Localização na conversa — Casa 48, portão azul").draft
        assertEquals("Localização na conversa — Casa 48, portão azul", fromPin.deliveryAddress)
        assertTrue("o entregador precisa saber que a localização está na conversa", fromPin.hasLocationPin)

        assertFalse("endereço escrito não ganha a marca", placeWithSaved("Av. Brasil, 450, ap 32").draft.hasLocationPin)
    }

    @Test
    fun `location before neighborhood asks neighborhood`() {
        val ctx = AdegaTestFixture.context()

        // Em NEIGHBORHOOD → guarda pin e reapresenta bairros com afterLocation = true
        val inNb = OrderConversationState(
            step = OrderStep.NEIGHBORHOOD,
            orderKey = "k-loc-nb",
            cart = listOf(heinekenLine()),
            menu = listOf("nb:nb-centro", "nb:nb-vila-nova"),
        )
        val dNb = machine.handle(inNb, OrderInput("📍", MediaKind.LOCATION), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.NEIGHBORHOOD, dNb.next.step)
        assertTrue(dNb.next.hasLocationPin)
        val nbReply = dNb.reply as OrderReply.ChooseNeighborhood
        assertTrue(nbReply.afterLocation)

        // Depois de escolher o bairro, vai direto para complemento (pula ADDRESS_TEXT)
        val dAfterNb = machine.handle(dNb.next, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.ADDRESS_LOCATION_COMPLEMENT, dAfterNb.next.step)
        assertEquals(OrderReply.LocationReceivedAskComplement, dAfterNb.reply)

        // Em passo anterior (CART) → LocationNoted mantendo o passo e guardando o pin
        val inCart = OrderConversationState(
            step = OrderStep.CART,
            orderKey = "k-loc-cart",
            cart = listOf(heinekenLine()),
            menu = listOf("cat:cat-cervejas"),
        )
        val dNoted = machine.handle(inCart, OrderInput("📍", MediaKind.LOCATION), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, dNoted.next.step)
        assertTrue(dNoted.next.hasLocationPin)
        assertTrue(dNoted.reply is OrderReply.LocationNoted)
    }

    @Test
    fun `change too low explains without counting error`() {
        val ctx = AdegaTestFixture.context()
        val inChange = OrderConversationState(
            step = OrderStep.CHANGE,
            orderKey = "k-chg",
            cart = listOf(heinekenLine(), geloLine()), // subtotal 8690 + taxa Centro 500 = 9190
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.CASH,
        )

        val dLow = machine.handle(inChange, OrderInput("50"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CHANGE, dLow.next.step)
        assertEquals(0, dLow.next.invalidCount)
        assertFalse(dLow.unrecognizedInput)
        assertEquals(
            OrderReply.ChangeTooLow(typedCents = 5_000L, totalCents = 9_190L, suggestedCents = 10_000L),
            dLow.reply,
        )

        // Valor exatamente igual ao total também é rejeitado sem contar erro na 1ª vez
        val dEqual = machine.handle(inChange, OrderInput("91,90"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CHANGE, dEqual.next.step)
        assertEquals(0, dEqual.next.invalidCount)
        assertFalse(dEqual.unrecognizedInput)

        // Sugestões de nota para faixas diferentes
        assertEquals(2_000L, OrderCheckout.suggestBillCents(1_500L))
        assertEquals(5_000L, OrderCheckout.suggestBillCents(2_000L))
        assertEquals(10_000L, OrderCheckout.suggestBillCents(9_190L))
        assertEquals(20_000L, OrderCheckout.suggestBillCents(10_000L))
        assertEquals(25_000L, OrderCheckout.suggestBillCents(20_000L))
        assertEquals(25_000L, OrderCheckout.suggestBillCents(21_500L))
        assertEquals(30_000L, OrderCheckout.suggestBillCents(25_000L))
    }

    @Test
    fun `only accepted payment methods listed`() {
        val settingsCashAndCardOnly = AdegaTestFixture.settings.copy(
            acceptPix = false,
            acceptCardOnDelivery = true,
            acceptCash = true,
        )
        val ctx = AdegaTestFixture.context(settings = settingsCashAndCardOnly)
        val inAddr = OrderConversationState(
            step = OrderStep.ADDRESS_TEXT,
            orderKey = "k-pay",
            cart = listOf(heinekenLine()),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
        )

        val dPay = machine.handle(inAddr, OrderInput("Rua A, 100, casa"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, dPay.next.step)
        val reply = dPay.reply as OrderReply.ChoosePayment
        assertFalse(reply.pixOnlyNewClient)
        assertEquals(listOf(PaymentMethod.CARD, PaymentMethod.CASH), reply.methods)
        assertEquals(listOf("pay:CARD", "pay:CASH", "pay:CASH_CHANGE"), dPay.next.menu)

        // "1" escolhe Cartão (e não Pix)
        val dCard = machine.handle(dPay.next, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, dCard.next.step)
        assertEquals(PaymentMethod.CARD, dCard.next.paymentMethod)
    }

    @Test
    fun `pix only for new client when switch on`() {
        val settings = AdegaTestFixture.settings.copy(newNumberPixFirst = true)
        val inAddr = OrderConversationState(
            step = OrderStep.ADDRESS_TEXT,
            orderKey = "k-pix-new",
            cart = listOf(heinekenLine()),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
        )

        val ctxNew = AdegaTestFixture.context(settings = settings, isNewCustomer = true)
        val dNew = machine.handle(inAddr, OrderInput("Rua A, 100, casa"), ctxNew) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, dNew.next.step)
        val newReply = dNew.reply as OrderReply.ChoosePayment
        assertTrue(newReply.pixOnlyNewClient)
        assertEquals(listOf(PaymentMethod.PIX), newReply.methods)
        assertEquals(listOf("pay:PIX"), dNew.next.menu)

        // Cliente recorrente vê todas as formas normalmente
        val ctxOld = AdegaTestFixture.context(settings = settings, isNewCustomer = false)
        val dOld = machine.handle(inAddr, OrderInput("Rua A, 100, casa"), ctxOld) as OrderDecision.Reply
        val oldReply = dOld.reply as OrderReply.ChoosePayment
        assertFalse(oldReply.pixOnlyNewClient)
        assertEquals(listOf(PaymentMethod.PIX, PaymentMethod.CARD, PaymentMethod.CASH), oldReply.methods)
    }

    @Test
    fun `review then confirm emits draft with shown total`() {
        val ctx = AdegaTestFixture.context()
        // 3 litrões (3270) + sem casco (1500) + entrega Centro (500) = 5270
        val state = reviewState(
            cart = listOf(litraoLine(3)),
            customerBringsDeposit = false,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua A, 10, portão verde",
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 10_000L,
            orderKey = "key-total-check",
        )

        val decision = machine.handle(state, OrderInput("1"), ctx)
        assertTrue("REVIEW 1 nunca confirma direto; deve emitir PlaceOrder", decision is OrderDecision.PlaceOrder)
        val place = decision as OrderDecision.PlaceOrder
        assertEquals("key-total-check", place.draft.orderKey)
        assertEquals(5270L, place.draft.expectedTotalCents)
        assertEquals(false, place.draft.customerBringsDeposit)
        assertEquals(10_000L, place.draft.cashChangeForCents)
        assertEquals(1, place.draft.items.size)
        assertEquals(1090L, place.draft.items[0].expectedUnitPriceCents)
        assertEquals(3, place.draft.items[0].quantity)
    }

    @Test
    fun `price changed shows new review and never confirms`() {
        val ctx = AdegaTestFixture.context()
        val state = reviewState(orderKey = "key-price")
        val place = machine.handle(state, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        assertEquals(9190L, place.draft.expectedTotalCents)

        val updatedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 6990L) else it
            },
        )
        val result = CreateOrderResult.Rejected(
            OrderRejection.PriceChanged(
                productId = "p-heineken",
                variantId = "v-heineken-fardo",
                temperature = Temperature.COLD,
                expectedUnitPriceCents = 6490L,
                currentUnitPriceCents = 6990L,
            ),
        )
        val after = machine.afterOrder(
            place.state,
            place.draft,
            result,
            ctx.copy(catalog = updatedCatalog),
        )
        assertEquals(OrderStep.REVIEW, after.next.step)
        assertFalse(after.isConfirmation)
        assertNull(after.orderId)
        val priceReply = after.reply as OrderReply.PriceChangedConfirm
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), priceReply.changedItems)
        assertEquals(9690L, priceReply.review.totalCents)
        assertEquals(6990L, after.next.cart[0].unitPriceCents)

        // Agora, ao mandar "1" novamente, o novo draft já usa o preço novo (9690)
        val secondPlace = machine.handle(after.next, OrderInput("1"), ctx.copy(catalog = updatedCatalog)) as OrderDecision.PlaceOrder
        assertEquals(9690L, secondPlace.draft.expectedTotalCents)
        assertEquals(6990L, secondPlace.draft.items[0].expectedUnitPriceCents)
    }

    @Test
    fun `item unavailable removes line`() {
        val ctx = AdegaTestFixture.context()
        val state = reviewState(cart = listOf(heinekenLine(), geloLine()))
        val place = machine.handle(state, OrderInput("1"), ctx) as OrderDecision.PlaceOrder

        val result = CreateOrderResult.Rejected(
            OrderRejection.ItemUnavailable("p-heineken", "v-heineken-fardo", Temperature.COLD),
        )
        val after = machine.afterOrder(place.state, place.draft, result, ctx)
        assertEquals(OrderStep.CART, after.next.step)
        assertFalse(after.isConfirmation)
        assertEquals(1, after.next.cart.size)
        assertEquals("p-gelo-filtrado", after.next.cart[0].productId)
        val summary = after.reply as OrderReply.CartSummary
        assertEquals(CartVariant.OUT_OF_STOCK_CONFIRM, summary.variant)
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), summary.removedItems)
        assertEquals(800L, summary.minOrderMissingCents)

        // Quando era o único item do carrinho → esvazia e vai para CATEGORY (CartEmptied)
        val singleState = reviewState(cart = listOf(heinekenLine()))
        val singlePlace = machine.handle(singleState, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        val emptied = machine.afterOrder(singlePlace.state, singlePlace.draft, result, ctx)
        assertEquals(OrderStep.CATEGORY, emptied.next.step)
        assertTrue(emptied.next.cart.isEmpty())
        assertTrue(emptied.reply is OrderReply.CartEmptied)
    }

    @Test
    fun `already created confirms same order`() {
        val ctx = AdegaTestFixture.context()
        val state = reviewState(orderKey = "idempotent-key")
        val place = machine.handle(state, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        val orderWithItems = AdegaTestFixture.orderFromDraft(place.draft, orderNumber = 22, ctx = ctx)

        val first = machine.afterOrder(place.state, place.draft, CreateOrderResult.Created(orderWithItems), ctx)
        val second = machine.afterOrder(place.state, place.draft, CreateOrderResult.AlreadyCreated(orderWithItems), ctx)

        assertEquals(OrderStep.COMPLETE, first.next.step)
        assertEquals(OrderStep.COMPLETE, second.next.step)
        assertTrue(first.isConfirmation)
        assertTrue(second.isConfirmation)
        assertEquals("idempotent-key", first.orderId)
        assertEquals(first.orderId, second.orderId)
        assertEquals(first.reply, second.reply)
    }

    @Test
    fun `unexpected rejection hands off`() {
        val ctx = AdegaTestFixture.context()
        val state = reviewState(orderKey = "key-err")
        val place = machine.handle(state, OrderInput("1"), ctx) as OrderDecision.PlaceOrder

        val unexpectedReasons = listOf(
            OrderRejection.UnknownClient,
            OrderRejection.InvalidDraft("deliveryAddress"),
            OrderRejection.EmptyCart,
            OrderRejection.TooManyLines(31, 30),
            OrderRejection.InvalidQuantity("p-heineken", "v-heineken-fardo", 99, 50),
            OrderRejection.DepositAnswerMissing,
            OrderRejection.AmountOverflow,
            OrderRejection.OrderKeyConflict,
        )
        for (reason in unexpectedReasons) {
            val after = machine.afterOrder(place.state, place.draft, CreateOrderResult.Rejected(reason), ctx)
            assertEquals("Esperado HANDOFF para $reason", OrderStep.HANDOFF, after.next.step)
            assertEquals(OrderReply.HandoffHuman("Adega do Zé"), after.reply)
            assertEquals(listOf(OrderEffect.MarkAttention(AttentionReason.HUMAN)), after.effects)
            assertFalse(after.isConfirmation)
            assertNull(after.orderId)
        }
    }

    @Test
    fun `repeat uses today price and drops missing`() {
        val customer = AdegaTestFixture.confirmedCustomer(
            name = "Mariana",
            savedAddress = "Av. Brasil, 450, ap 32",
            savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
        )
        // Último pedido tinha Heineken (preço antigo 5500) + Brahma (hoje em falta)
        val oldOrder = OrderWithItems(
            order = AdegaTestFixture.sampleOrder(id = "ord-old", orderNumber = 8, status = OrderStatus.DELIVERED),
            items = listOf(
                OrderItem(
                    id = "i-1",
                    orderId = "ord-old",
                    productId = "p-heineken",
                    variantId = "v-heineken-fardo",
                    productNameSnapshot = "Heineken",
                    variantLabelSnapshot = "350 ml (fardo c/ 12)",
                    temperature = Temperature.COLD,
                    quantity = 1,
                    unitPriceCents = 5500L,
                    lineTotalCents = 5500L,
                    isAlcoholicSnapshot = true,
                    hasReturnableDepositSnapshot = false,
                    customerBringsDeposit = null,
                    depositUnitCentsSnapshot = 0L,
                    depositLineTotalCents = 0L,
                ),
                OrderItem(
                    id = "i-2",
                    orderId = "ord-old",
                    productId = "p-brahma",
                    variantId = "v-brahma-fardo",
                    productNameSnapshot = "Brahma",
                    variantLabelSnapshot = "350 ml (fardo c/ 12)",
                    temperature = Temperature.COLD,
                    quantity = 1,
                    unitPriceCents = 4490L,
                    lineTotalCents = 4490L,
                    isAlcoholicSnapshot = true,
                    hasReturnableDepositSnapshot = false,
                    customerBringsDeposit = null,
                    depositUnitCentsSnapshot = 0L,
                    depositLineTotalCents = 0L,
                ),
            ),
        )
        val catalogWithoutBrahma = AdegaTestFixture.catalog.copy(
            products = AdegaTestFixture.catalog.products.map {
                if (it.id == "p-brahma") it.copy(inStock = false) else it
            },
        )
        val ctx = AdegaTestFixture.context(
            catalog = catalogWithoutBrahma,
            customer = customer,
            lastOrder = oldOrder,
        )

        val decision = machine.handle(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k-rep"),
            OrderInput("2"),
            ctx,
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, decision.next.step)
        assertEquals(1, decision.next.cart.size)
        // Preço de HOJE (6490), não o preço antigo (5500)
        assertEquals(6490L, decision.next.cart[0].unitPriceCents)
        val reply = decision.reply as OrderReply.CartSummary
        assertEquals(CartVariant.REPEAT_PARTIAL, reply.variant)
        assertEquals(listOf("Brahma 350 ml (fardo c/ 12) · gelada"), reply.removedItems)
    }

    @Test
    fun `repeat without history goes to categories`() {
        val ctx = AdegaTestFixture.context(lastOrder = null)
        val decision = machine.handle(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k-nohist"),
            OrderInput("2"),
            ctx,
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CATEGORY, decision.next.step)
        val reply = decision.reply as OrderReply.RepeatNoHistory
        assertEquals(5, reply.categories.size)
        assertEquals("cat:cat-cervejas", decision.next.menu[0])
    }

    @Test
    fun `apagar with open order keeps order line`() {
        val openOrder = AdegaTestFixture.sampleOrder(orderNumber = 14, status = OrderStatus.OUT_FOR_DELIVERY)
        val ctx = AdegaTestFixture.context(openOrders = listOf(openOrder))
        val inCart = OrderConversationState(
            step = OrderStep.CART,
            orderKey = "k-lgpd",
            cart = listOf(heinekenLine()),
        )

        val confirmPrompt = machine.handle(inCart, OrderInput("apagar meus dados"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.LGPD_CONFIRM, confirmPrompt.next.step)
        assertEquals(OrderReply.LgpdConfirm, confirmPrompt.reply)

        val erased = machine.handle(confirmPrompt.next, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.START, erased.next.step)
        assertEquals(OrderReply.LgpdDeleted(openOrderNumber = 14), erased.reply)
        assertEquals(listOf(OrderEffect.EraseCustomer), erased.effects)
    }

    @Test
    fun `afterOrder translates operational rejections to expected steps`() {
        val ctx = AdegaTestFixture.context()
        val state = reviewState(orderKey = "key-ops")
        val place = machine.handle(state, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        val draft: OrderDraft = place.draft

        val cutoff = machine.afterOrder(place.state, draft, CreateOrderResult.Rejected(OrderRejection.AlcoholCutoff), ctx)
        assertEquals(OrderStep.CART, cutoff.next.step)
        assertTrue(cutoff.reply is OrderReply.AlcoholCutoffMidOrder)
        assertEquals(1, cutoff.next.cart.size)
        assertFalse(cutoff.next.containsAlcohol)

        val closed = machine.afterOrder(
            place.state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.StoreClosed(StoreClosedReason.MANUALLY_CLOSED)),
            ctx,
        )
        assertEquals(OrderStep.START, closed.next.step)
        assertTrue(closed.reply is OrderReply.StoreClosed)

        val tooMany = machine.afterOrder(
            place.state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.TooManyOpenOrders(open = 1, max = 1, orderNumber = 12)),
            ctx,
        )
        assertEquals(OrderStep.MAIN_MENU, tooMany.next.step)
        assertEquals(OrderReply.OpenOrdersLimit(12), tooMany.reply)
        // O texto oferece 3 (ver pedido), 4 (loja) e 0 (menu): na conversa que cai aqui, os três valem.
        assertTrue(
            OrderReplyFormatter(withEmojis = true).format(tooMany.reply!!)
                .endsWith("3️⃣ 📦 Ver meu pedido\n4️⃣ 💬 Falar com a loja\n0️⃣ 🏠 Menu principal"),
        )
        val openCtx = AdegaTestFixture.context(openOrders = listOf(AdegaTestFixture.sampleOrder()))
        val tracked = machine.handle(tooMany.next, OrderInput("3"), openCtx) as OrderDecision.Reply
        assertTrue(tracked.reply is OrderReply.OrderStatusReply)
        val toStore = machine.handle(tooMany.next, OrderInput("4"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.HANDOFF, toStore.next.step)

        val belowMin = machine.afterOrder(
            place.state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.BelowMinimum(subtotalCents = 2200L, minimumCents = 3000L)),
            ctx,
        )
        assertEquals(OrderStep.CART, belowMin.next.step)
        val minReply = belowMin.reply as OrderReply.MinOrderNotMet
        assertEquals(800L, minReply.missingCents)

        val nbGone = machine.afterOrder(
            place.state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.NeighborhoodUnavailable(AdegaTestFixture.nbCentro.id)),
            ctx,
        )
        assertEquals(OrderStep.NEIGHBORHOOD, nbGone.next.step)

        val pixReq = machine.afterOrder(
            place.state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.PixPrepayRequired),
            ctx,
        )
        assertEquals(OrderStep.PAYMENT, pixReq.next.step)
        assertTrue((pixReq.reply as OrderReply.ChoosePayment).pixOnlyNewClient)

        val lowCash = machine.afterOrder(
            place.state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.InsufficientCash(totalCents = 9190L, cashChangeForCents = 5000L)),
            ctx,
        )
        assertEquals(OrderStep.CHANGE, lowCash.next.step)
        assertTrue(lowCash.reply is OrderReply.ChangeTooLow)

        val neighborhoodsHigherFee = AdegaTestFixture.neighborhoods.map {
            if (it.id == AdegaTestFixture.nbCentro.id) it.copy(deliveryFeeCents = 700L) else it
        }
        val totalChanged = machine.afterOrder(
            place.state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.TotalChanged(expectedTotalCents = 9190L, currentTotalCents = 9390L)),
            ctx.copy(neighborhoods = neighborhoodsHigherFee),
        )
        assertEquals(OrderStep.REVIEW, totalChanged.next.step)
        val totalReply = totalChanged.reply as OrderReply.PriceChangedConfirm
        assertEquals(9390L, totalReply.review.totalCents)
    }

    @Test
    fun `price rise between change and review sends customer back to change`() {
        // Cliente informou troco para R$ 100,00 quando total era R$ 91,90
        val reviewWith100 = reviewState(
            cart = listOf(heinekenLine(priceCents = 6490L), geloLine()),
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 10_000L,
        )
        // Dono sobe a Heineken de R$ 64,90 para R$ 75,00 → novo total = 7500 + 2200 + 500 = 10200 (>= 10000)
        val raisedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 7500L) else it
            },
        )
        val raisedCtx = AdegaTestFixture.context(catalog = raisedCatalog)

        // Ao entrar na REVIEW com troco já guardado (10000 <= 10200), volta para CHANGE com ChangeTooLow
        val reentered = OrderCheckout.openReview(reviewWith100, raisedCtx)
        assertEquals(OrderStep.CHANGE, reentered.next.step)
        assertNull(reentered.next.cashChangeForCents)
        assertEquals(7500L, reentered.next.cart[0].unitPriceCents)
        assertEquals(
            OrderReply.ChangeTooLow(typedCents = 10_000L, totalCents = 10_200L, suggestedCents = 20_000L),
            reentered.reply,
        )

        // Também volta para CHANGE ao confirmar "1" na REVIEW ou ao receber PriceChanged em afterOrder
        val confirmAttempt = machine.handle(reviewWith100, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CHANGE, confirmAttempt.next.step)
        assertFalse(confirmAttempt.isConfirmation)
        assertEquals(
            OrderReply.ChangeTooLow(typedCents = 10_000L, totalCents = 10_200L, suggestedCents = 20_000L),
            confirmAttempt.reply,
        )

        val placeOld = machine.handle(reviewWith100, OrderInput("1"), AdegaTestFixture.context()) as OrderDecision.PlaceOrder
        val afterPriceRise = machine.afterOrder(
            placeOld.state,
            placeOld.draft,
            CreateOrderResult.Rejected(
                OrderRejection.PriceChanged("p-heineken", "v-heineken-fardo", Temperature.COLD, 6490L, 7500L),
            ),
            raisedCtx,
        )
        assertEquals(OrderStep.CHANGE, afterPriceRise.next.step)
        assertFalse(afterPriceRise.isConfirmation)
        assertEquals(
            OrderReply.ChangeTooLow(typedCents = 10_000L, totalCents = 10_200L, suggestedCents = 20_000L),
            afterPriceRise.reply,
        )
    }

    @Test
    fun `catalog price change before entering review shows price changed confirm`() {
        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "k-cat-price",
            cart = listOf(heinekenLine(priceCents = 6490L), geloLine()),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val raisedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 6990L) else it
            },
        )
        val decision = machine.handle(inPayment, OrderInput("1"), AdegaTestFixture.context(catalog = raisedCatalog)) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, decision.next.step)
        val reply = decision.reply as OrderReply.PriceChangedConfirm
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), reply.changedItems)
        assertEquals(9690L, reply.review.totalCents)
        assertEquals(6990L, decision.next.cart[0].unitPriceCents)
    }

    @Test
    fun `quoteCart missing item removes line and overflow hands off to store`() {
        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "k-quote-edge",
            cart = listOf(heinekenLine(), geloLine()),
            menu = listOf("pay:PIX"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val catalogWithoutHeineken = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldInStock = false) else it
            },
        )
        val missingDecision = machine.handle(
            inPayment,
            OrderInput("1"),
            AdegaTestFixture.context(catalog = catalogWithoutHeineken),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, missingDecision.next.step)
        assertEquals(1, missingDecision.next.cart.size)
        val cartSummary = missingDecision.reply as OrderReply.CartSummary
        assertEquals(CartVariant.OUT_OF_STOCK_CONFIRM, cartSummary.variant)
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), cartSummary.removedItems)

        // Estouro (preço máximo * 2 > Cents.MAX) → HandoffHuman + HANDOFF + MarkAttention(HUMAN)
        val maxPriceCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 60_000_000L) else it
            },
        )
        val overflowState = inPayment.copy(cart = listOf(heinekenLine(qty = 2, priceCents = 60_000_000L)))
        val overflowDecision = machine.handle(
            overflowState,
            OrderInput("1"),
            AdegaTestFixture.context(catalog = maxPriceCatalog),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.HANDOFF, overflowDecision.next.step)
        assertEquals(OrderReply.HandoffHuman("Adega do Zé"), overflowDecision.reply)
        assertEquals(listOf(OrderEffect.MarkAttention(AttentionReason.HUMAN)), overflowDecision.effects)
    }

    @Test
    fun `fee change between review and confirm never confirms`() {
        val ctxFee500 = AdegaTestFixture.context()
        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "key-fee-change",
            cart = listOf(heinekenLine()),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )

        // Revisão exibida com Centro = 500 → total mostrado R$ 69,90
        val reviewed = machine.handle(inPayment, OrderInput("1"), ctxFee500) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, reviewed.next.step)
        assertEquals(6990L, reviewed.next.reviewedTotalCents)
        val initialReview = reviewed.reply as OrderReply.Review
        assertEquals(6990L, initialReview.totalCents)

        // Dono altera a taxa do Centro para R$ 8,00 entre a revisão e o "1"
        val neighborhoodsFee800 = AdegaTestFixture.neighborhoods.map {
            if (it.id == AdegaTestFixture.nbCentro.id) it.copy(deliveryFeeCents = 800L) else it
        }
        val ctxFee800 = AdegaTestFixture.context(neighborhoods = neighborhoodsFee800)

        // Ao responder "1", o draft leva o total ANTIGO mostrado (6990), nunca o recalculado (7290)
        val firstPlace = machine.handle(reviewed.next, OrderInput("1"), ctxFee800) as OrderDecision.PlaceOrder
        assertEquals(6990L, firstPlace.draft.expectedTotalCents)

        // OrderRules recusa com TotalChanged(6990 -> 7290) → PriceChangedConfirm em REVIEW, sem confirmar
        val rejected = machine.afterOrder(
            firstPlace.state,
            firstPlace.draft,
            CreateOrderResult.Rejected(OrderRejection.TotalChanged(expectedTotalCents = 6990L, currentTotalCents = 7290L)),
            ctxFee800,
        )
        assertEquals(OrderStep.REVIEW, rejected.next.step)
        assertFalse(rejected.isConfirmation)
        assertNull(rejected.orderId)
        assertEquals(7290L, rejected.next.reviewedTotalCents)
        val updatedReply = rejected.reply as OrderReply.PriceChangedConfirm
        assertEquals(7290L, updatedReply.review.totalCents)
        assertEquals(800L, updatedReply.review.deliveryFeeCents)

        // Depois de ver o novo resumo, "1" de novo emite o draft com o total NOVO (7290)
        val secondPlace = machine.handle(rejected.next, OrderInput("1"), ctxFee800) as OrderDecision.PlaceOrder
        assertEquals(7290L, secondPlace.draft.expectedTotalCents)
    }

    @Test
    fun `confirm without shown review reopens review`() {
        val ctx = AdegaTestFixture.context()
        val unshownReview = reviewState(reviewedTotalCents = null, orderKey = "key-unshown")

        val decision = machine.handle(unshownReview, OrderInput("1"), ctx)
        assertTrue("Sem reviewedTotalCents deve reabrir revisão em vez de emitir PlaceOrder", decision is OrderDecision.Reply)
        val replyDecision = decision as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, replyDecision.next.step)
        assertFalse(replyDecision.isConfirmation)
        assertNull(replyDecision.orderId)
        assertEquals(9190L, replyDecision.next.reviewedTotalCents)
        val review = replyDecision.reply as OrderReply.Review
        assertEquals(9190L, review.totalCents)

        // Agora que a revisão foi exibida, "1" emite PlaceOrder com o total mostrado
        val place = machine.handle(replyDecision.next, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        assertEquals(9190L, place.draft.expectedTotalCents)
    }

    @Test
    fun `change too low twice counts error`() {
        val ctx = AdegaTestFixture.context()
        val inChange = OrderConversationState(
            step = OrderStep.CHANGE,
            orderKey = "k-chg-repeat",
            cart = listOf(heinekenLine(), geloLine()), // total 9190
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.CASH,
        )

        // 1ª vez: não conta erro
        val d1 = machine.handle(inChange, OrderInput("50"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CHANGE, d1.next.step)
        assertEquals(0, d1.next.invalidCount)
        assertFalse(d1.unrecognizedInput)
        assertTrue(d1.reply is OrderReply.ChangeTooLow)

        // 2ª vez seguida: conta como entrada não reconhecida (invalidCount = 1, unrecognizedInput = true)
        val d2 = machine.handle(d1.next, OrderInput("60"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CHANGE, d2.next.step)
        assertEquals(1, d2.next.invalidCount)
        assertTrue(d2.unrecognizedInput)
        assertTrue(d2.reply is OrderReply.ChangeTooLow)

        // 3ª vez seguida: invalidCount = 2
        val d3 = machine.handle(d2.next, OrderInput("70"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CHANGE, d3.next.step)
        assertEquals(2, d3.next.invalidCount)
        assertTrue(d3.unrecognizedInput)
        assertTrue(d3.reply is OrderReply.ChangeTooLow)

        // 4ª vez seguida (3º erro acumulado): LoopBreakerHandoff
        val d4 = machine.handle(d3.next, OrderInput("80"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.HANDOFF, d4.next.step)
        assertEquals(OrderReply.LoopBreakerHandoff("Adega do Zé"), d4.reply)
        assertEquals(listOf(OrderEffect.MarkAttention(AttentionReason.LOOP)), d4.effects)
        assertFalse(d4.unrecognizedInput)

        // Vindo de InsufficientCash no afterOrder, a 1ª ChangeTooLow já foi enviada: próxima baixa já conta erro
        val state = reviewState(orderKey = "key-insuff")
        val place = machine.handle(state, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        val rejected = machine.afterOrder(
            place.state,
            place.draft,
            CreateOrderResult.Rejected(OrderRejection.InsufficientCash(totalCents = 9190L, cashChangeForCents = 5000L)),
            ctx,
        )
        assertEquals(OrderStep.CHANGE, rejected.next.step)
        assertEquals(0, rejected.next.invalidCount)
        assertFalse(rejected.unrecognizedInput)
        assertTrue(rejected.reply is OrderReply.ChangeTooLow)

        val repeatAfterReject = machine.handle(rejected.next, OrderInput("60"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CHANGE, repeatAfterReject.next.step)
        assertEquals(1, repeatAfterReject.next.invalidCount)
        assertTrue(repeatAfterReject.unrecognizedInput)
        assertTrue(repeatAfterReject.reply is OrderReply.ChangeTooLow)
    }

    @Test
    fun `age not confirmed asks age again`() {
        val unconfirmedCustomer = AdegaTestFixture.newCustomer(clientId = "c-unconfirmed")
            .copy(name = "Rafael", nameConfirmed = true, age18ConfirmedAt = null)
        val ctx = AdegaTestFixture.context(customer = unconfirmedCustomer)

        // 1) Carrinho misto (álcool + gelo): tira álcool, pergunta 18+ sem usar texto de corte de horário
        val mixedState = reviewState(cart = listOf(heinekenLine(), geloLine()), orderKey = "key-age-mixed")
        val mixedPlace = machine.handle(mixedState, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        val mixedAfter = machine.afterOrder(
            mixedPlace.state,
            mixedPlace.draft,
            CreateOrderResult.Rejected(OrderRejection.AgeNotConfirmed),
            ctx,
        )
        assertEquals(OrderStep.ASK_AGE_18, mixedAfter.next.step)
        assertEquals("ainda não viu o aviso", OrderReply.AskAge18("Rafael", showPrivacyNotice = true), mixedAfter.reply)
        assertEquals(listOf(OrderEffect.MarkLgpdNoticeShown), mixedAfter.effects)
        assertFalse(mixedAfter.reply is OrderReply.AlcoholCutoffMidOrder)
        assertFalse(mixedAfter.isConfirmation)
        assertNull(mixedAfter.orderId)
        assertNull(mixedAfter.next.reviewedTotalCents)
        assertEquals(1, mixedAfter.next.cart.size)
        assertFalse(mixedAfter.next.containsAlcohol)
        assertEquals("p-gelo-filtrado", mixedAfter.next.cart[0].productId)

        // Confirmando 18+ com gelo restante no carrinho → grava ConfirmAge18 e volta ao CART com o item
        val confirmedMixed = machine.handle(mixedAfter.next, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, confirmedMixed.next.step)
        assertEquals(listOf(OrderEffect.ConfirmAge18), confirmedMixed.effects)
        assertEquals(1, confirmedMixed.next.cart.size)

        // 2) Carrinho só com álcool: tira álcool (fica vazio), pergunta 18+ e ao confirmar volta às categorias
        val alcoholOnlyState = reviewState(cart = listOf(heinekenLine()), orderKey = "key-age-only")
        val alcoholOnlyPlace = machine.handle(alcoholOnlyState, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        val alcoholOnlyAfter = machine.afterOrder(
            alcoholOnlyPlace.state,
            alcoholOnlyPlace.draft,
            CreateOrderResult.Rejected(OrderRejection.AgeNotConfirmed),
            ctx.copy(customer = unconfirmedCustomer.copy(lgpdNoticeShownAt = AdegaTestFixture.NOW)),
        )
        assertEquals(OrderStep.ASK_AGE_18, alcoholOnlyAfter.next.step)
        assertEquals("já viu o aviso", OrderReply.AskAge18("Rafael"), alcoholOnlyAfter.reply)
        assertTrue(alcoholOnlyAfter.effects.isEmpty())
        assertTrue(alcoholOnlyAfter.next.cart.isEmpty())
        assertNull(alcoholOnlyAfter.next.reviewedTotalCents)

        val confirmedEmpty = machine.handle(alcoholOnlyAfter.next, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CATEGORY, confirmedEmpty.next.step)
        assertEquals(listOf(OrderEffect.ConfirmAge18), confirmedEmpty.effects)
        val categories = confirmedEmpty.reply as OrderReply.ChooseCategory
        assertTrue(categories.categories.contains("Cervejas"))
    }

    @Test
    fun `each shown review gets a new order key`() {
        val ctx = AdegaTestFixture.context()
        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "initial-key",
            cart = listOf(heinekenLine()),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua A, 10",
        )

        // 1ª revisão exibida (endereço Rua A, 10) gera orderKey nova diferente da inicial
        val firstReview = machine.handle(inPayment, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, firstReview.next.step)
        assertEquals(6990L, firstReview.next.reviewedTotalCents)
        val firstKey = firstReview.next.orderKey
        assertNotEquals("initial-key", firstKey)

        // Cliente altera o endereço (4 -> Centro -> Rua B, 200, casa 2 -> Pix)
        val chooseNb = machine.handle(firstReview.next, OrderInput("4"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.NEIGHBORHOOD, chooseNb.next.step)
        val askAddr = machine.handle(chooseNb.next, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.ADDRESS_TEXT, askAddr.next.step)
        val choosePay = machine.handle(askAddr.next, OrderInput("Rua B, 200, casa 2"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, choosePay.next.step)

        // 2ª revisão exibida (endereço diferente) gera outra orderKey
        val secondReview = machine.handle(choosePay.next, OrderInput("1"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, secondReview.next.step)
        assertEquals(6990L, secondReview.next.reviewedTotalCents)
        val secondKey = secondReview.next.orderKey
        assertNotEquals(firstKey, secondKey)
        assertNotEquals("initial-key", secondKey)

        // O "1" seguinte manda exatamente a chave e o total da última revisão exibida
        val place = machine.handle(secondReview.next, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        assertEquals(secondKey, place.draft.orderKey)
        assertEquals(6990L, place.draft.expectedTotalCents)
        assertEquals("Rua B, 200, casa 2", place.draft.deliveryAddress)

        // Mudança de preço detectada em emitPlaceOrder também gera nova chave
        val raisedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 7190L) else it
            },
        )
        val raisedCtx = AdegaTestFixture.context(catalog = raisedCatalog)
        val priceWarning = machine.handle(secondReview.next, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, priceWarning.next.step)
        assertTrue(priceWarning.reply is OrderReply.PriceChangedConfirm)
        val thirdKey = priceWarning.next.orderKey
        assertNotEquals(secondKey, thirdKey)
        assertEquals(7690L, priceWarning.next.reviewedTotalCents)

        val placeAfterPrice = machine.handle(priceWarning.next, OrderInput("1"), raisedCtx) as OrderDecision.PlaceOrder
        assertEquals(thirdKey, placeAfterPrice.draft.orderKey)
        assertEquals(7690L, placeAfterPrice.draft.expectedTotalCents)

        // Rejeição TotalChanged (taxa mudou) no afterOrder também gera nova chave
        val higherFeeNeighborhoods = AdegaTestFixture.neighborhoods.map {
            if (it.id == AdegaTestFixture.nbCentro.id) it.copy(deliveryFeeCents = 800L) else it
        }
        val higherFeeCtx = raisedCtx.copy(neighborhoods = higherFeeNeighborhoods)
        val afterTotalChanged = machine.afterOrder(
            placeAfterPrice.state,
            placeAfterPrice.draft,
            CreateOrderResult.Rejected(OrderRejection.TotalChanged(7690L, 7990L)),
            higherFeeCtx,
        )
        assertEquals(OrderStep.REVIEW, afterTotalChanged.next.step)
        assertTrue(afterTotalChanged.reply is OrderReply.PriceChangedConfirm)
        val fourthKey = afterTotalChanged.next.orderKey
        assertNotEquals(thirdKey, fourthKey)
        assertEquals(7990L, afterTotalChanged.next.reviewedTotalCents)

        val placeAfterFee = machine.handle(afterTotalChanged.next, OrderInput("1"), higherFeeCtx) as OrderDecision.PlaceOrder
        assertEquals(fourthKey, placeAfterFee.draft.orderKey)
        assertEquals(7990L, placeAfterFee.draft.expectedTotalCents)

        // Rejeição PriceChanged no afterOrder também gera nova chave
        val afterPriceChanged = machine.afterOrder(
            placeAfterFee.state,
            placeAfterFee.draft,
            CreateOrderResult.Rejected(
                OrderRejection.PriceChanged("p-heineken", "v-heineken-fardo", Temperature.COLD, 7190L, 7490L),
            ),
            higherFeeCtx,
        )
        assertEquals(OrderStep.REVIEW, afterPriceChanged.next.step)
        assertTrue(afterPriceChanged.reply is OrderReply.PriceChangedConfirm)
        val fifthKey = afterPriceChanged.next.orderKey
        assertNotEquals(fourthKey, fifthKey)
        assertEquals(8290L, afterPriceChanged.next.reviewedTotalCents)

        val finalCatalog = raisedCatalog.copy(
            variants = raisedCatalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 7490L) else it
            },
        )
        val placeAfterPriceReject = machine.handle(
            afterPriceChanged.next,
            OrderInput("1"),
            higherFeeCtx.copy(catalog = finalCatalog),
        ) as OrderDecision.PlaceOrder
        assertEquals(fifthKey, placeAfterPriceReject.draft.orderKey)
        assertEquals(8290L, placeAfterPriceReject.draft.expectedTotalCents)
    }

    @Test
    fun `reopening review twice after price change keeps highlight both times`() {
        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "key-reopen-1",
            cart = listOf(heinekenLine(priceCents = 6490L), geloLine()),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val raisedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 6990L) else it
            },
        )
        val raisedCtx = AdegaTestFixture.context(catalog = raisedCatalog)
        val formatter = OrderReplyFormatter(withEmojis = true)

        // 1º resumo: detecta alta da Heineken e destaca apenas a linha alterada.
        val firstReview = machine.handle(inPayment, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, firstReview.next.step)
        val firstReply = firstReview.reply as OrderReply.PriceChangedConfirm
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), firstReply.changedItems)
        assertTrue(formatter.format(firstReply).contains("O preço de *Heineken 350 ml (fardo c/ 12) · gelada* foi atualizado."))

        // 1ª volta ao resumo: cliente sai em "4" (alterar endereço) e volta ao resumo.
        val backToNb = machine.handle(firstReview.next, OrderInput("4"), raisedCtx) as OrderDecision.Reply
        val backToAddr = machine.handle(backToNb.next, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        val backToPay = machine.handle(backToAddr.next, OrderInput("Rua Nova, 88, casa"), raisedCtx) as OrderDecision.Reply
        val secondReview = machine.handle(backToPay.next, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, secondReview.next.step)
        val secondReply = secondReview.reply as OrderReply.PriceChangedConfirm
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), secondReply.changedItems)
        assertEquals(9690L, secondReply.review.totalCents)
        assertTrue(formatter.format(secondReply).contains("O preço de *Heineken 350 ml (fardo c/ 12) · gelada* foi atualizado."))

        // 2ª volta ao resumo: cliente sai em "2" (alterar itens), fecha novamente e volta ao resumo.
        val backToCart = machine.handle(secondReview.next, OrderInput("2"), raisedCtx) as OrderDecision.Reply
        val cartToNb = machine.handle(backToCart.next, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        val cartToAddr = machine.handle(cartToNb.next, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        val cartToPay = machine.handle(cartToAddr.next, OrderInput("Rua Nova, 88, casa"), raisedCtx) as OrderDecision.Reply
        val thirdReview = machine.handle(cartToPay.next, OrderInput("2"), raisedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, thirdReview.next.step)
        val thirdReply = thirdReview.reply as OrderReply.PriceChangedConfirm
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), thirdReply.changedItems)
        assertEquals(9690L, thirdReply.review.totalCents)
        assertTrue(formatter.format(thirdReply).contains("O preço de *Heineken 350 ml (fardo c/ 12) · gelada* foi atualizado."))

        // Depois de ver o resumo atualizado, "1" confirma normalmente sem entrar em loop.
        val place = machine.handle(thirdReview.next, OrderInput("1"), raisedCtx) as OrderDecision.PlaceOrder
        assertEquals(9690L, place.draft.expectedTotalCents)
        assertEquals(6990L, place.draft.items[0].expectedUnitPriceCents)
    }

    @Test
    fun `undelivered review reopened twice keeps price changed highlight`() {
        val initialReview = reviewState(orderKey = "key-undeliv-0")
        val raisedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 6990L) else it
            },
        )
        val raisedCtx = AdegaTestFixture.context(catalog = raisedCatalog)

        // Tentativa de confirmar após preço subir gera PriceChangedConfirm.
        val noticed = machine.handle(initialReview, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, noticed.next.step)
        assertTrue(noticed.reply is OrderReply.PriceChangedConfirm)

        // 1ª reabertura porque o aviso não chegou ao cliente.
        val reopen1 = machine.handle(
            noticed.next,
            OrderInput("1"),
            raisedCtx.copy(reviewUndelivered = true),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, reopen1.next.step)
        assertNotEquals(noticed.next.orderKey, reopen1.next.orderKey)
        val reply1 = reopen1.reply as OrderReply.PriceChangedConfirm
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), reply1.changedItems)
        assertEquals(9690L, reply1.review.totalCents)

        // 2ª reabertura porque ainda não chegou ao cliente.
        val reopen2 = machine.handle(
            reopen1.next,
            OrderInput("1"),
            raisedCtx.copy(reviewUndelivered = true),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, reopen2.next.step)
        assertNotEquals(reopen1.next.orderKey, reopen2.next.orderKey)
        val reply2 = reopen2.reply as OrderReply.PriceChangedConfirm
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), reply2.changedItems)
        assertEquals(9690L, reply2.review.totalCents)

        // Quando finalmente foi entregue (reviewUndelivered = false), "1" emite PlaceOrder.
        val place = machine.handle(reopen2.next, OrderInput("1"), raisedCtx) as OrderDecision.PlaceOrder
        assertEquals(reopen2.next.orderKey, place.draft.orderKey)
        assertEquals(9690L, place.draft.expectedTotalCents)
    }

    @Test
    fun `price rise via change step and fee change keep highlight on reopened review`() {
        // (a) Preço sobe acima do troco (R$ 100 -> total R$ 102): passa por CHANGE e chega em REVIEW com destaque.
        val reviewWith100 = reviewState(
            cart = listOf(heinekenLine(priceCents = 6490L), geloLine()),
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 10_000L,
        )
        val raisedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 7500L) else it
            },
        )
        val raisedCtx = AdegaTestFixture.context(catalog = raisedCatalog)
        val backToChange = machine.handle(reviewWith100, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CHANGE, backToChange.next.step)
        assertTrue(backToChange.reply is OrderReply.ChangeTooLow)

        val reviewAfterChange = machine.handle(backToChange.next, OrderInput("200"), raisedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, reviewAfterChange.next.step)
        val changeReply = reviewAfterChange.reply as OrderReply.PriceChangedConfirm
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · gelada"), changeReply.changedItems)
        assertEquals(10_200L, changeReply.review.totalCents)

        // (b) Taxa de entrega muda (TotalChanged) -> reabertura mantém aviso "O valor do pedido foi atualizado".
        val baseCtx = AdegaTestFixture.context()
        val fee800Ctx = baseCtx.copy(
            neighborhoods = AdegaTestFixture.neighborhoods.map {
                if (it.id == AdegaTestFixture.nbCentro.id) it.copy(deliveryFeeCents = 800L) else it
            },
        )
        val feeReview = reviewState(cart = listOf(heinekenLine()), paymentMethod = PaymentMethod.PIX, cashChangeForCents = null)
        val firstPlace = machine.handle(feeReview, OrderInput("1"), fee800Ctx) as OrderDecision.PlaceOrder
        val rejectedFee = machine.afterOrder(
            firstPlace.state,
            firstPlace.draft,
            CreateOrderResult.Rejected(OrderRejection.TotalChanged(6990L, 7290L)),
            fee800Ctx,
        )
        assertTrue(rejectedFee.reply is OrderReply.PriceChangedConfirm)

        val feeReopen1 = machine.handle(
            rejectedFee.next,
            OrderInput("1"),
            fee800Ctx.copy(reviewUndelivered = true),
        ) as OrderDecision.Reply
        val feeReply1 = feeReopen1.reply as OrderReply.PriceChangedConfirm
        assertTrue(feeReply1.changedItems.isEmpty())
        assertTrue(OrderReplyFormatter(true).format(feeReply1).contains("O valor do pedido foi atualizado."))

        val feeReopen2 = machine.handle(
            feeReopen1.next,
            OrderInput("1"),
            fee800Ctx.copy(reviewUndelivered = true),
        ) as OrderDecision.Reply
        assertTrue(feeReopen2.reply is OrderReply.PriceChangedConfirm)
    }

    @Test
    fun `removing price-updated item clears its highlight on next review`() {
        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "key-remove-updated",
            cart = listOf(geloLine(qty = 2), heinekenLine(priceCents = 6490L)),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
        )
        val raisedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 6990L) else it
            },
        )
        val raisedCtx = AdegaTestFixture.context(catalog = raisedCatalog)

        val firstReview = machine.handle(inPayment, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        assertTrue(firstReview.reply is OrderReply.PriceChangedConfirm)

        // Sai para alterar itens, tira o último (Heineken) e fecha só com os 2 gelos (R$ 44,00 >= mínimo R$ 30,00).
        val inCart = machine.handle(firstReview.next, OrderInput("2"), raisedCtx) as OrderDecision.Reply
        val afterRemove = machine.handle(inCart.next, OrderInput("3"), raisedCtx) as OrderDecision.Reply
        assertEquals(1, afterRemove.next.cart.size)
        val toNb = machine.handle(afterRemove.next, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        val toAddr = machine.handle(toNb.next, OrderInput("1"), raisedCtx) as OrderDecision.Reply
        val toPay = machine.handle(toAddr.next, OrderInput("Rua das Flores, 120"), raisedCtx) as OrderDecision.Reply
        val nextReview = machine.handle(toPay.next, OrderInput("1"), raisedCtx) as OrderDecision.Reply

        assertEquals(OrderStep.REVIEW, nextReview.next.step)
        assertTrue("Sem o item que mudou de preço, volta a ser resumo comum", nextReview.reply is OrderReply.Review)
    }

    @Test
    fun `askBottleReturn triggered from openReview and emitPlaceOrder sets menuRebuilt`() {
        val depositCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(hasReturnableDeposit = true, depositPriceCents = 500L) else it
            },
        )
        val depositCtx = AdegaTestFixture.context(catalog = depositCatalog)

        val inPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "bot-rev-1",
            cart = listOf(heinekenLine(priceCents = 6490L)),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            customerBringsDeposit = null,
        )
        val fromPayment = machine.handle(inPayment, OrderInput("1"), depositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, fromPayment.next.step)
        assertTrue("openReview -> askBottleReturn deve marcar menuRebuilt", fromPayment.menuRebuilt)

        val inReview = reviewState(
            cart = listOf(heinekenLine(priceCents = 6490L)),
            paymentMethod = PaymentMethod.PIX,
            cashChangeForCents = null,
        ).copy(customerBringsDeposit = null)
        val fromReview = machine.handle(inReview, OrderInput("1"), depositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, fromReview.next.step)
        assertTrue("emitPlaceOrder -> askBottleReturn deve marcar menuRebuilt", fromReview.menuRebuilt)
    }

    @Test
    fun `deposit turned on in openReview or emitPlaceOrder preserves typed address after bottle answer`() {
        val depositCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(hasReturnableDeposit = true, depositPriceCents = 500L) else it
            },
        )
        val noSavedCtx = AdegaTestFixture.context(catalog = depositCatalog)
        val withOtherSavedCtx = AdegaTestFixture.context(
            catalog = depositCatalog,
            customer = AdegaTestFixture.confirmedCustomer(
                name = "Mariana",
                savedAddress = "Av. Brasil, 450, ap 32",
                savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
            ),
        )

        // (a) openReview sem endereço salvo: mantém endereço digitado e volta ao PAYMENT com casco cobrado ("2").
        val inPaymentNoSaved = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "bot-keep-1",
            cart = listOf(heinekenLine(priceCents = 6490L)),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            address = "Rua das Flores, 120",
            addressLocked = false,
            customerBringsDeposit = null,
        )
        val askedNoSaved = machine.handle(inPaymentNoSaved, OrderInput("1"), noSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, askedNoSaved.next.step)
        assertTrue(askedNoSaved.menuRebuilt)
        assertFalse(askedNoSaved.next.addressLocked)
        assertTrue(askedNoSaved.next.returnToPaymentAfterBottle)
        val afterBottleCharge = machine.handle(askedNoSaved.next, OrderInput("2"), noSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, afterBottleCharge.next.step)
        assertFalse(afterBottleCharge.next.addressLocked)
        assertFalse(afterBottleCharge.next.returnToPaymentAfterBottle)
        assertEquals("Rua das Flores, 120", afterBottleCharge.next.address)
        assertEquals(AdegaTestFixture.nbCentro.id, afterBottleCharge.next.neighborhoodId)
        assertEquals(false, afterBottleCharge.next.customerBringsDeposit)
        assertNull(afterBottleCharge.next.paymentMethod)
        assertNull(afterBottleCharge.next.cashChangeForCents)
        assertEquals(7490L, (afterBottleCharge.reply as OrderReply.ChoosePayment).totalCents)

        // (b) openReview com outro endereço salvo: não descarta o digitado para ADDRESS_CHOICE ("1" traz casco).
        val askedWithSaved = machine.handle(inPaymentNoSaved, OrderInput("1"), withOtherSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, askedWithSaved.next.step)
        assertFalse(askedWithSaved.next.addressLocked)
        assertTrue(askedWithSaved.next.returnToPaymentAfterBottle)
        val afterBottleExchange = machine.handle(askedWithSaved.next, OrderInput("1"), withOtherSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, afterBottleExchange.next.step)
        assertFalse(afterBottleExchange.next.addressLocked)
        assertFalse(afterBottleExchange.next.returnToPaymentAfterBottle)
        assertEquals("Rua das Flores, 120", afterBottleExchange.next.address)
        assertEquals(AdegaTestFixture.nbCentro.id, afterBottleExchange.next.neighborhoodId)
        assertEquals(true, afterBottleExchange.next.customerBringsDeposit)
        assertNull(afterBottleExchange.next.paymentMethod)
        assertEquals(6990L, (afterBottleExchange.reply as OrderReply.ChoosePayment).totalCents)

        // (c) emitPlaceOrder ("1" no REVIEW) com outro endereço salvo: preserva endereço digitado e pede pagamento atualizado.
        val inReview = reviewState(
            cart = listOf(heinekenLine(priceCents = 6490L)),
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 10_000L,
            orderKey = "bot-keep-rev",
        ).copy(customerBringsDeposit = null, address = "Rua das Flores, 120", addressLocked = false)
        assertFalse(inReview.addressLocked)
        val askedFromReview = machine.handle(inReview, OrderInput("1"), withOtherSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, askedFromReview.next.step)
        assertTrue(askedFromReview.menuRebuilt)
        assertFalse(askedFromReview.next.addressLocked)
        assertTrue(askedFromReview.next.returnToPaymentAfterBottle)
        val afterReviewBottle = machine.handle(askedFromReview.next, OrderInput("2"), withOtherSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, afterReviewBottle.next.step)
        assertFalse(afterReviewBottle.next.addressLocked)
        assertFalse(afterReviewBottle.next.returnToPaymentAfterBottle)
        assertEquals("Rua das Flores, 120", afterReviewBottle.next.address)
        assertEquals(AdegaTestFixture.nbCentro.id, afterReviewBottle.next.neighborhoodId)
        assertEquals(false, afterReviewBottle.next.customerBringsDeposit)
        assertNull(afterReviewBottle.next.paymentMethod)
        assertNull(afterReviewBottle.next.cashChangeForCents)
        assertEquals(7490L, (afterReviewBottle.reply as OrderReply.ChoosePayment).totalCents)

        // (d) openReview após localização + complemento: preserva pino e complemento ao responder casco.
        val inPaymentWithPin = inPaymentNoSaved.copy(
            orderKey = "bot-keep-pin",
            address = "$LOCATION_PLACEHOLDER — Casa 48",
            hasLocationPin = true,
        )
        val askedPin = machine.handle(inPaymentWithPin, OrderInput("1"), noSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, askedPin.next.step)
        assertFalse(askedPin.next.addressLocked)
        assertTrue(askedPin.next.returnToPaymentAfterBottle)
        val afterPinBottle = machine.handle(askedPin.next, OrderInput("2"), noSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, afterPinBottle.next.step)
        assertFalse(afterPinBottle.next.addressLocked)
        assertFalse(afterPinBottle.next.returnToPaymentAfterBottle)
        assertTrue(afterPinBottle.next.hasLocationPin)
        assertEquals("$LOCATION_PLACEHOLDER — Casa 48", afterPinBottle.next.address)
        assertEquals(AdegaTestFixture.nbCentro.id, afterPinBottle.next.neighborhoodId)
        assertEquals(7490L, (afterPinBottle.reply as OrderReply.ChoosePayment).totalCents)

        // (e) emitPlaceOrder quando o bairro foi pausado junto com o casco: proceedAfterBottle ainda manda para NEIGHBORHOOD.
        val pausedDepositCtx = AdegaTestFixture.context(
            catalog = depositCatalog,
            neighborhoods = AdegaTestFixture.neighborhoods.map {
                if (it.id == AdegaTestFixture.nbCentro.id) it.copy(active = false) else it
            },
        )
        val askedPaused = machine.handle(inReview, OrderInput("1"), pausedDepositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, askedPaused.next.step)
        assertFalse(askedPaused.next.addressLocked)
        assertTrue(askedPaused.next.returnToPaymentAfterBottle)
        val afterPausedBottle = machine.handle(askedPaused.next, OrderInput("1"), pausedDepositCtx) as OrderDecision.Reply
        assertEquals(OrderStep.NEIGHBORHOOD, afterPausedBottle.next.step)
        assertFalse(afterPausedBottle.next.addressLocked)
        assertFalse(afterPausedBottle.next.returnToPaymentAfterBottle)
    }

    @Test
    fun `startRepeatLastOrder preserves location pin instead of jumping to REPEAT_ADDRESS`() {
        val lastOrder = OrderWithItems(
            order = AdegaTestFixture.sampleOrder(status = OrderStatus.DELIVERED),
            items = listOf(
                OrderItem(
                    id = "oi-1",
                    orderId = "ord-14",
                    productId = "p-heineken",
                    variantId = "v-heineken-fardo",
                    temperature = Temperature.COLD,
                    quantity = 1,
                    unitPriceCents = 6490L,
                    lineTotalCents = 6490L,
                    productNameSnapshot = "Heineken",
                    variantLabelSnapshot = "350 ml (fardo c/ 12)",
                    isAlcoholicSnapshot = true,
                    hasReturnableDepositSnapshot = false,
                    customerBringsDeposit = null,
                    depositUnitCentsSnapshot = 0L,
                    depositLineTotalCents = 0L,
                ),
            ),
        )
        val ctx = AdegaTestFixture.context(
            customer = AdegaTestFixture.confirmedCustomer(
                savedAddress = "Av. Brasil, 450",
                savedNeighborhoodId = AdegaTestFixture.nbCentro.id,
            ),
            lastOrder = lastOrder,
        )
        val stateWithPin = OrderConversationState(
            step = OrderStep.MAIN_MENU,
            orderKey = "rep-pin-1",
            hasLocationPin = true,
        )
        val repeat = machine.handle(stateWithPin, OrderInput("2"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, repeat.next.step)
        assertTrue("pino deve ser preservado ao repetir pedido", repeat.next.hasLocationPin)
    }

    @Test
    fun `changeTooLowDecision sets menuRebuilt from openReview, emitPlaceOrder and InsufficientCash`() {
        val raisedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 10_000L) else it
            },
        )
        val raisedCtx = AdegaTestFixture.context(catalog = raisedCatalog)
        val cart = listOf(heinekenLine(qty = 1, priceCents = 6490L))

        val fromOpenReview = OrderCheckout.openReview(
            OrderConversationState(
                step = OrderStep.CHANGE,
                orderKey = "k-low-rev",
                cart = cart,
                neighborhoodId = AdegaTestFixture.nbCentro.id,
                address = "Rua das Flores, 120",
                paymentMethod = PaymentMethod.CASH,
                cashChangeForCents = 10_000L,
            ),
            raisedCtx,
        )
        assertTrue(fromOpenReview.reply is OrderReply.ChangeTooLow)
        assertEquals(OrderStep.CHANGE, fromOpenReview.next.step)
        assertTrue("openReview -> changeTooLowDecision deve marcar menuRebuilt", fromOpenReview.menuRebuilt)

        val fromEmit = machine.handle(
            reviewState(cart = cart, cashChangeForCents = 10_000L, orderKey = "k-low-emit"),
            OrderInput("1"),
            raisedCtx,
        ) as OrderDecision.Reply
        assertTrue(fromEmit.reply is OrderReply.ChangeTooLow)
        assertEquals(OrderStep.CHANGE, fromEmit.next.step)
        assertTrue("emitPlaceOrder -> changeTooLowDecision deve marcar menuRebuilt", fromEmit.menuRebuilt)

        val baseState = reviewState(cart = cart, cashChangeForCents = 10_000L, orderKey = "k-low-rej")
        val draft = OrderDraft(
            orderKey = "k-low-rej",
            clientId = AdegaTestFixture.confirmedCustomer().clientId,
            conversationId = null,
            items = emptyList(),
            customerBringsDeposit = null,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            deliveryAddress = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 10_000L,
            expectedTotalCents = 6990L,
        )
        val fromReject = machine.afterOrder(
            baseState,
            draft,
            CreateOrderResult.Rejected(OrderRejection.InsufficientCash(totalCents = 10_500L, cashChangeForCents = 10_000L)),
            AdegaTestFixture.context(),
        )
        assertTrue(fromReject.reply is OrderReply.ChangeTooLow)
        assertEquals(OrderStep.CHANGE, fromReject.next.step)
        assertTrue("InsufficientCash -> changeTooLowDecision deve marcar menuRebuilt", fromReject.menuRebuilt)
    }

    @Test
    fun `startRepeatLastOrder caps partial stock before minOrder, bottle return and repeat address`() {
        val customer = AdegaTestFixture.confirmedCustomer(
            savedAddress = "Av. Brasil, 450",
            savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
        )
        val litraoOrder = OrderWithItems(
            order = AdegaTestFixture.sampleOrder(id = "ord-lit", orderNumber = 9, status = OrderStatus.DELIVERED),
            items = listOf(
                OrderItem(
                    id = "oi-lit",
                    orderId = "ord-lit",
                    productId = "p-skol-litrao",
                    variantId = "v-skol-1l",
                    productNameSnapshot = "Skol Litrão",
                    variantLabelSnapshot = "1 L",
                    temperature = Temperature.COLD,
                    quantity = 6,
                    unitPriceCents = 1090L,
                    lineTotalCents = 6540L,
                    isAlcoholicSnapshot = true,
                    hasReturnableDepositSnapshot = true,
                    customerBringsDeposit = false,
                    depositUnitCentsSnapshot = 500L,
                    depositLineTotalCents = 3000L,
                ),
            ),
        )
        val partialLitraoCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-skol-1l") it.copy(stockCount = 2) else it
            },
        )
        val partialLitrao = machine.handle(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k-rep-lit"),
            OrderInput("2"),
            AdegaTestFixture.context(catalog = partialLitraoCatalog, customer = customer, lastOrder = litraoOrder),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, partialLitrao.next.step)
        assertTrue(partialLitrao.menuRebuilt)
        assertEquals(2, partialLitrao.next.cart.single().quantity)
        val partialReply = partialLitrao.reply as OrderReply.CartSummary
        assertEquals(CartVariant.NORMAL, partialReply.variant)
        assertEquals("Ajustamos as quantidades ao estoque de agora", partialReply.feedback)
        assertEquals(820L, partialReply.minOrderMissingCents)

        // Duas temperaturas da mesma embalagem com saldo 3: 2x gelada + 2x natural vira 2x gelada + 1x natural.
        val twoTempsOrder = OrderWithItems(
            order = AdegaTestFixture.sampleOrder(id = "ord-temps", orderNumber = 10, status = OrderStatus.DELIVERED),
            items = listOf(
                OrderItem(
                    id = "oi-cold",
                    orderId = "ord-temps",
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
                OrderItem(
                    id = "oi-nat",
                    orderId = "ord-temps",
                    productId = "p-heineken",
                    variantId = "v-heineken-fardo",
                    productNameSnapshot = "Heineken",
                    variantLabelSnapshot = "350 ml (fardo c/ 12)",
                    temperature = Temperature.NATURAL,
                    quantity = 2,
                    unitPriceCents = 5990L,
                    lineTotalCents = 11_980L,
                    isAlcoholicSnapshot = true,
                    hasReturnableDepositSnapshot = false,
                    customerBringsDeposit = null,
                    depositUnitCentsSnapshot = 0L,
                    depositLineTotalCents = 0L,
                ),
            ),
        )
        val stock3Catalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(stockCount = 3) else it
            },
        )
        val splitResult = machine.handle(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k-rep-split"),
            OrderInput("2"),
            AdegaTestFixture.context(catalog = stock3Catalog, customer = customer, lastOrder = twoTempsOrder),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, splitResult.next.step)
        assertTrue(splitResult.menuRebuilt)
        assertEquals(listOf(2, 1), splitResult.next.cart.map { it.quantity })
        assertEquals(listOf(Temperature.COLD, Temperature.NATURAL), splitResult.next.cart.map { it.temperature })

        // Quando a 1ª linha consome todo o saldo (stockCount = 2), a 2ª temperatura sai em removedItems.
        val stock2Catalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(stockCount = 2) else it
            },
        )
        val droppedSecondTemp = machine.handle(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k-rep-drop"),
            OrderInput("2"),
            AdegaTestFixture.context(catalog = stock2Catalog, customer = customer, lastOrder = twoTempsOrder),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, droppedSecondTemp.next.step)
        assertTrue(droppedSecondTemp.menuRebuilt)
        assertEquals(listOf(Temperature.COLD), droppedSecondTemp.next.cart.map { it.temperature })
        assertEquals(listOf(2), droppedSecondTemp.next.cart.map { it.quantity })
        val dropReply = droppedSecondTemp.reply as OrderReply.CartSummary
        assertEquals(CartVariant.REPEAT_PARTIAL, dropReply.variant)
        assertEquals(listOf("Heineken 350 ml (fardo c/ 12) · natural"), dropReply.removedItems)
        assertEquals("Ajustamos as quantidades ao estoque de agora", dropReply.feedback)

        // 3x gelada + 1x pausado com stockCount = 2: mostra tanto o removido quanto o aviso de ajuste de estoque.
        val mixedRemovedAndReducedOrder = OrderWithItems(
            order = AdegaTestFixture.sampleOrder(id = "ord-mix", orderNumber = 11, status = OrderStatus.DELIVERED),
            items = listOf(
                OrderItem(
                    id = "oi-hnk-3",
                    orderId = "ord-mix",
                    productId = "p-heineken",
                    variantId = "v-heineken-fardo",
                    productNameSnapshot = "Heineken",
                    variantLabelSnapshot = "350 ml (fardo c/ 12)",
                    temperature = Temperature.COLD,
                    quantity = 3,
                    unitPriceCents = 6490L,
                    lineTotalCents = 19_470L,
                    isAlcoholicSnapshot = true,
                    hasReturnableDepositSnapshot = false,
                    customerBringsDeposit = null,
                    depositUnitCentsSnapshot = 0L,
                    depositLineTotalCents = 0L,
                ),
                OrderItem(
                    id = "oi-brahma-paused",
                    orderId = "ord-mix",
                    productId = "p-brahma",
                    variantId = "v-brahma-fardo",
                    productNameSnapshot = "Brahma",
                    variantLabelSnapshot = "350 ml (fardo c/ 12)",
                    temperature = Temperature.COLD,
                    quantity = 1,
                    unitPriceCents = 4490L,
                    lineTotalCents = 4490L,
                    isAlcoholicSnapshot = true,
                    hasReturnableDepositSnapshot = false,
                    customerBringsDeposit = null,
                    depositUnitCentsSnapshot = 0L,
                    depositLineTotalCents = 0L,
                ),
            ),
        )
        val stock2NoBrahmaCatalog = stock2Catalog.copy(
            products = stock2Catalog.products.map {
                if (it.id == "p-brahma") it.copy(inStock = false) else it
            },
        )
        val mixedResult = machine.handle(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k-rep-mix"),
            OrderInput("2"),
            AdegaTestFixture.context(catalog = stock2NoBrahmaCatalog, customer = customer, lastOrder = mixedRemovedAndReducedOrder),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, mixedResult.next.step)
        assertTrue(mixedResult.menuRebuilt)
        assertEquals(listOf(2), mixedResult.next.cart.map { it.quantity })
        val mixedReply = mixedResult.reply as OrderReply.CartSummary
        assertEquals(CartVariant.REPEAT_PARTIAL, mixedReply.variant)
        assertEquals(listOf("Brahma 350 ml (fardo c/ 12) · gelada"), mixedReply.removedItems)
        assertEquals("Ajustamos as quantidades ao estoque de agora", mixedReply.feedback)

        // Linhas duplicadas da mesma (productId, variantId, temperature) quando o saldo acaba nao vao para removedItems.
        val duplicatedSameLineOrder = OrderWithItems(
            order = AdegaTestFixture.sampleOrder(id = "ord-dup", orderNumber = 12, status = OrderStatus.DELIVERED),
            items = listOf(
                OrderItem(
                    id = "oi-dup-1",
                    orderId = "ord-dup",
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
                OrderItem(
                    id = "oi-dup-2",
                    orderId = "ord-dup",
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
        val dupResult = machine.handle(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k-rep-dup"),
            OrderInput("2"),
            AdegaTestFixture.context(catalog = stock2Catalog, customer = customer, lastOrder = duplicatedSameLineOrder),
        ) as OrderDecision.Reply
        assertEquals(OrderStep.CART, dupResult.next.step)
        assertTrue(dupResult.menuRebuilt)
        assertEquals(listOf(2), dupResult.next.cart.map { it.quantity })
        val dupReply = dupResult.reply as OrderReply.CartSummary
        assertEquals(CartVariant.NORMAL, dupReply.variant)
        assertTrue(dupReply.removedItems.isEmpty())
        assertEquals("Ajustamos as quantidades ao estoque de agora", dupReply.feedback)
    }

    @Test
    fun `change exactly equal to total returns to CHANGE across review and rejection paths`() {
        // Heineken 9500 + taxa Centro 500 = 10000 exatamente igual ao troco informado.
        val exactCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(coldPriceCents = 9_500L) else it
            },
        )
        val exactCtx = AdegaTestFixture.context(catalog = exactCatalog)
        val expectedReply = OrderReply.ChangeTooLow(
            typedCents = 10_000L,
            totalCents = 10_000L,
            suggestedCents = 20_000L,
        )
        fun assertBackToChange(decision: OrderDecision.Reply, label: String) {
            assertEquals("$label deve voltar para CHANGE", OrderStep.CHANGE, decision.next.step)
            assertNull("$label deve limpar cashChangeForCents", decision.next.cashChangeForCents)
            assertFalse("$label nao pode confirmar", decision.isConfirmation)
            assertTrue("$label deve marcar menuRebuilt", decision.menuRebuilt)
            assertEquals(label, expectedReply, decision.reply)
        }

        val singleCart = listOf(heinekenLine(qty = 1, priceCents = 6_490L))
        assertBackToChange(
            OrderCheckout.openReview(
                OrderConversationState(
                    step = OrderStep.CHANGE,
                    orderKey = "k-eq-rev",
                    cart = singleCart,
                    neighborhoodId = AdegaTestFixture.nbCentro.id,
                    address = "Rua das Flores, 120",
                    paymentMethod = PaymentMethod.CASH,
                    cashChangeForCents = 10_000L,
                ),
                exactCtx,
            ),
            "openReview",
        )

        val emitState = reviewState(
            cart = singleCart,
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 10_000L,
            orderKey = "k-eq-emit",
        )
        assertBackToChange(
            machine.handle(emitState, OrderInput("1"), exactCtx) as OrderDecision.Reply,
            "emitPlaceOrder",
        )

        val baseDraft = OrderDraft(
            orderKey = "k-eq-rej",
            clientId = AdegaTestFixture.confirmedCustomer().clientId,
            conversationId = null,
            items = emptyList(),
            customerBringsDeposit = null,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            deliveryAddress = "Rua das Flores, 120, portão azul",
            paymentMethod = PaymentMethod.CASH,
            cashChangeForCents = 10_000L,
            expectedTotalCents = 6_990L,
        )
        assertBackToChange(
            machine.afterOrder(
                reviewState(cart = singleCart, cashChangeForCents = 10_000L, orderKey = "k-eq-price"),
                baseDraft.copy(orderKey = "k-eq-price"),
                CreateOrderResult.Rejected(
                    OrderRejection.PriceChanged("p-heineken", "v-heineken-fardo", Temperature.COLD, 6_490L, 9_500L),
                ),
                exactCtx,
            ),
            "handlePriceChanged",
        )
        assertBackToChange(
            machine.afterOrder(
                reviewState(cart = singleCart, cashChangeForCents = 10_000L, orderKey = "k-eq-total"),
                baseDraft.copy(orderKey = "k-eq-total"),
                CreateOrderResult.Rejected(
                    OrderRejection.TotalChanged(expectedTotalCents = 6_990L, currentTotalCents = 10_000L),
                ),
                exactCtx,
            ),
            "handleTotalChanged",
        )
        assertBackToChange(
            machine.afterOrder(
                reviewState(
                    cart = listOf(heinekenLine(qty = 2, priceCents = 9_500L)),
                    cashChangeForCents = 10_000L,
                    reviewedTotalCents = 19_500L,
                    orderKey = "k-eq-stock",
                ),
                baseDraft.copy(orderKey = "k-eq-stock", expectedTotalCents = 19_500L),
                CreateOrderResult.Rejected(
                    OrderRejection.StockShortage("p-heineken", "v-heineken-fardo", requested = 2, available = 1),
                ),
                exactCtx,
            ),
            "handleStockShortage",
        )
    }

    @Test
    fun `typed new address with bottle deposit goes back to typed address instead of old saved address`() {
        val withSavedCtx = AdegaTestFixture.context(
            customer = AdegaTestFixture.confirmedCustomer(
                name = "Mariana",
                savedAddress = "Av. Brasil, 450, ap 32",
                savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
            ),
        )
        val typedAddressState = OrderConversationState(
            step = OrderStep.ADDRESS_TEXT,
            orderKey = "m1-typed",
            // 3 litrões (R$ 32,70) passam do pedido mínimo do cenário (R$ 30,00); com 1 só o resumo cairia no carrinho.
            cart = listOf(litraoLine(qty = 3)),
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            addressLocked = false,
            customerBringsDeposit = null,
        )
        val askedBottle = machine.handle(typedAddressState, OrderInput("Rua das Flores, 120"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, askedBottle.next.step)
        assertFalse(askedBottle.next.addressLocked)
        assertTrue(askedBottle.next.returnToPaymentAfterBottle)

        // "voltar" na pergunta do casco limpa returnToPaymentAfterBottle.
        val backToCart = machine.handle(askedBottle.next, OrderInput("voltar"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.CART, backToCart.next.step)
        assertFalse(backToCart.next.returnToPaymentAfterBottle)

        // Respondendo o casco, vai ao PAYMENT sem travar addressLocked no endereço salvo.
        val toPayment = machine.handle(askedBottle.next, OrderInput("1"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, toPayment.next.step)
        assertEquals("Rua das Flores, 120", toPayment.next.address)
        assertEquals(AdegaTestFixture.nbCentro.id, toPayment.next.neighborhoodId)
        assertFalse(toPayment.next.addressLocked)
        assertFalse(toPayment.next.returnToPaymentAfterBottle)

        val backFromPayment = machine.handle(toPayment.next, OrderInput("voltar"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.ADDRESS_TEXT, backFromPayment.next.step)
        assertEquals(AdegaTestFixture.nbCentro.id, backFromPayment.next.neighborhoodId)

        // REVIEW -> 3 (Alterar pagamento) -> voltar também volta ao endereço digitado, preservando menuRebuilt.
        val toReview = machine.handle(toPayment.next, OrderInput("1"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, toReview.next.step)
        val alterPayment = machine.handle(toReview.next, OrderInput("3"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, alterPayment.next.step)
        assertTrue(alterPayment.menuRebuilt)
        assertFalse(alterPayment.next.addressLocked)
        val backAfterAlterPayment = machine.handle(alterPayment.next, OrderInput("voltar"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.ADDRESS_TEXT, backAfterAlterPayment.next.step)
        assertEquals(AdegaTestFixture.nbCentro.id, backAfterAlterPayment.next.neighborhoodId)

        // Mesmo caminho para pino de localização + complemento.
        val pinComplementState = typedAddressState.copy(
            step = OrderStep.ADDRESS_LOCATION_COMPLEMENT,
            orderKey = "m1-pin",
            hasLocationPin = true,
            address = LOCATION_PLACEHOLDER,
        )
        val askedBottlePin = machine.handle(pinComplementState, OrderInput("Casa 48"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, askedBottlePin.next.step)
        assertFalse(askedBottlePin.next.addressLocked)
        assertTrue(askedBottlePin.next.returnToPaymentAfterBottle)
        val toPaymentPin = machine.handle(askedBottlePin.next, OrderInput("2"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, toPaymentPin.next.step)
        val backPin = machine.handle(toPaymentPin.next, OrderInput("voltar"), withSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.ADDRESS_LOCATION_COMPLEMENT, backPin.next.step)
        assertTrue(backPin.next.hasLocationPin)

        // Controle: endereço salvo com casco ligado no openReview continua voltando para ADDRESS_CHOICE.
        val depositCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == "v-heineken-fardo") it.copy(hasReturnableDeposit = true, depositPriceCents = 500L) else it
            },
        )
        val depositSavedCtx = withSavedCtx.copy(catalog = depositCatalog)
        val savedInPayment = OrderConversationState(
            step = OrderStep.PAYMENT,
            orderKey = "m1-saved",
            cart = listOf(heinekenLine(priceCents = 6490L)),
            menu = listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"),
            neighborhoodId = AdegaTestFixture.nbVilaNova.id,
            address = "Av. Brasil, 450, ap 32",
            addressLocked = true,
            customerBringsDeposit = null,
        )
        val savedAskedBottle = machine.handle(savedInPayment, OrderInput("1"), depositSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.RETURNABLE_BOTTLE, savedAskedBottle.next.step)
        assertTrue(savedAskedBottle.next.addressLocked)
        assertTrue(savedAskedBottle.next.returnToPaymentAfterBottle)
        val savedBackToPay = machine.handle(savedAskedBottle.next, OrderInput("1"), depositSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.PAYMENT, savedBackToPay.next.step)
        assertTrue(savedBackToPay.next.addressLocked)
        assertFalse(savedBackToPay.next.returnToPaymentAfterBottle)
        val savedBackToChoice = machine.handle(savedBackToPay.next, OrderInput("voltar"), depositSavedCtx) as OrderDecision.Reply
        assertEquals(OrderStep.ADDRESS_CHOICE, savedBackToChoice.next.step)
    }

    @Test
    fun `alcohol cutoff and age not confirmed rejections refresh cart lines before filtering`() {
        val staleGelo = geloLine().copy(isAlcoholic = false, unitPriceCents = 1000L)
        val staleHeineken = heinekenLine(priceCents = 6490L).copy(isAlcoholic = true)
        val staleCart = listOf(staleGelo, staleHeineken)
        // No catálogo atual: gelo virou alcoólico e Heineken deixou de ser alcoólica e mudou de preço.
        val flippedCatalog = AdegaTestFixture.catalog.copy(
            products = AdegaTestFixture.catalog.products.map { product ->
                when (product.id) {
                    "p-gelo-filtrado" -> product.copy(isAlcoholic = true, name = "Gelo Alcoólico")
                    "p-heineken" -> product.copy(isAlcoholic = false)
                    else -> product
                }
            },
            variants = AdegaTestFixture.catalog.variants.map { variant ->
                if (variant.id == "v-heineken-fardo") variant.copy(coldPriceCents = 7100L) else variant
            },
        )
        val ctx = AdegaTestFixture.context(catalog = flippedCatalog)
        val state = reviewState(cart = staleCart, orderKey = "b1-cutoff").copy(returnToPaymentAfterBottle = true)
        val draft = OrderDraft(
            orderKey = "b1-cutoff",
            clientId = ctx.customer.clientId,
            conversationId = null,
            items = emptyList(),
            customerBringsDeposit = null,
            neighborhoodId = AdegaTestFixture.nbCentro.id,
            deliveryAddress = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.PIX,
            cashChangeForCents = null,
            expectedTotalCents = 7990L,
        )

        val cutoff = machine.afterOrder(
            state,
            draft,
            CreateOrderResult.Rejected(OrderRejection.AlcoholCutoff),
            ctx,
        )
        val cutoffReply = cutoff.reply as OrderReply.AlcoholCutoffMidOrder
        assertEquals(listOf("Gelo Alcoólico 5 kg"), cutoffReply.removed)
        assertEquals(1, cutoff.next.cart.size)
        assertEquals("p-heineken", cutoff.next.cart.single().productId)
        assertEquals(7100L, cutoff.next.cart.single().unitPriceCents)
        assertFalse(cutoff.next.cart.single().isAlcoholic)
        assertFalse(cutoff.next.returnToPaymentAfterBottle)

        val unconfirmedCtx = ctx.copy(
            customer = AdegaTestFixture.newCustomer(clientId = "c-unconfirmed")
                .copy(name = "Rafael", nameConfirmed = true, age18ConfirmedAt = null, lgpdNoticeShownAt = AdegaTestFixture.NOW),
        )
        val age = machine.afterOrder(
            state.copy(orderKey = "b1-age"),
            draft.copy(orderKey = "b1-age"),
            CreateOrderResult.Rejected(OrderRejection.AgeNotConfirmed),
            unconfirmedCtx,
        )
        assertEquals(OrderStep.ASK_AGE_18, age.next.step)
        assertEquals(1, age.next.cart.size)
        assertEquals("p-heineken", age.next.cart.single().productId)
        assertEquals(7100L, age.next.cart.single().unitPriceCents)
        assertFalse(age.next.cart.single().isAlcoholic)
        assertFalse(age.next.returnToPaymentAfterBottle)
    }
}
