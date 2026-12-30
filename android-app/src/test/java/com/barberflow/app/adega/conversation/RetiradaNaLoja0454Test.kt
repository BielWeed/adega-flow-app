package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PICKUP_ADDRESS
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.messaging.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Retirada na loja: o robô não pede rua, não cobra taxa e não promete entrega (0.4.54). */
class RetiradaNaLoja0454Test {
    private var keys = 0
    private val machine = OrderStateMachine { "ret-${++keys}" }
    private val pickup = Neighborhood("nb-ret", "Retirar na loja", 0L, sortOrder = 9, isPickup = true)
    private val withPickup = AdegaTestFixture.neighborhoods + pickup
    private val formatter = OrderReplyFormatter(withEmojis = false)

    private val cart = listOf(
        toCartLine(AdegaTestFixture.catalog.offer("p-heineken", "v-heineken-fardo", Temperature.COLD)!!, quantity = 1),
    )

    private fun reply(state: OrderConversationState, text: String, ctx: OrderTurnContext) =
        machine.handle(state, OrderInput(text), ctx) as OrderDecision.Reply

    private fun atNeighborhoods(ctx: OrderTurnContext, pin: Boolean = false) = reply(
        OrderConversationState(step = OrderStep.CART, orderKey = "k", cart = cart, hasLocationPin = pin),
        "1",
        ctx,
    ).also { assertEquals(OrderStep.NEIGHBORHOOD, it.next.step) }

    private fun pickupNumber(state: OrderConversationState) = (state.menu.indexOf("nb:nb-ret") + 1).toString()

    private fun atPayment(ctx: OrderTurnContext, pin: Boolean = false): OrderConversationState {
        val list = atNeighborhoods(ctx, pin)
        return reply(list.next, pickupNumber(list.next), ctx).next
    }

    @Test
    fun `choosing pickup goes straight to payment without asking the street`() {
        val ctx = AdegaTestFixture.context(neighborhoods = withPickup)
        val list = atNeighborhoods(ctx)
        assertTrue(formatter.format(list.reply!!).contains("sem taxa"))
        val chosen = reply(list.next, pickupNumber(list.next), ctx)
        assertEquals(OrderStep.PAYMENT, chosen.next.step)
        assertEquals(PICKUP_ADDRESS, chosen.next.address)
        assertEquals(pickup.id, chosen.next.neighborhoodId)
        val text = formatter.format(chosen.reply!!)
        assertTrue(text, text.contains("*Total:*"))
        assertFalse(text, text.contains("entrega"))

        val first = AdegaTestFixture.context(
            neighborhoods = withPickup,
            settings = AdegaTestFixture.settings.copy(newNumberPixFirst = true),
            isNewCustomer = true,
        )
        val firstList = atNeighborhoods(first)
        val pixOnly = formatter.format(reply(firstList.next, pickupNumber(firstList.next), first).reply!!)
        assertTrue(pixOnly, pixOnly.contains("primeiro pedido") && pixOnly.contains("antes de liberar a retirada"))
        assertFalse(pixOnly, pixOnly.contains("entrega"))
    }

    @Test
    fun `option turned into paid delivery in the middle asks again instead of delivering to the store`() {
        val on = AdegaTestFixture.context(neighborhoods = withPickup)
        val off = AdegaTestFixture.context(
            neighborhoods = AdegaTestFixture.neighborhoods + pickup.copy(isPickup = false, deliveryFeeCents = 700L),
        )
        val payment = atPayment(on)
        val card = (payment.menu.indexOf("pay:CARD") + 1).toString()
        val review = reply(payment, card, on)
        val cashChange = (payment.menu.indexOf("pay:CASH_CHANGE") + 1).toString()
        val change = reply(payment, cashChange, on)
        for (again in listOf(
            reply(payment, card, off),
            reply(payment, cashChange, off),
            reply(change.next, "500", off),
            reply(change.next, "voltar", off),
            reply(review.next, "1", off),
        )) {
            assertEquals(OrderStep.NEIGHBORHOOD, again.next.step)
            assertNull(again.next.address)
            assertNull(again.next.neighborhoodId)
        }
    }

    @Test
    fun `pickup with returnable bottle and change never mentions delivery after the choice`() {
        val ctx = AdegaTestFixture.context(neighborhoods = withPickup)
        val bottles = listOf(
            toCartLine(AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!, quantity = 6),
        )
        val asked = reply(OrderConversationState(step = OrderStep.CART, orderKey = "k", cart = bottles), "1", ctx)
        val list = reply(asked.next, "1", ctx)
        val payment = reply(list.next, pickupNumber(list.next), ctx).next
        val change = reply(payment, (payment.menu.indexOf("pay:CASH_CHANGE") + 1).toString(), ctx)
        assertEquals(OrderStep.CHANGE, change.next.step)
        val review = reply(change.next, "500", ctx)
        assertEquals(OrderStep.REVIEW, review.next.step)
        val text = formatter.format(review.reply!!)
        assertTrue(text, text.contains("na retirada") && text.contains("(troco de "))
        // A opção 4 oferece voltar para a entrega; fora dela o resumo de retirada não pode falar em entrega.
        val summary = text.replace("Trocar para entrega", "")
        assertFalse(text, summary.contains("entrega") || summary.contains("levar"))
        val place = machine.handle(review.next, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        assertEquals(PICKUP_ADDRESS, place.draft.deliveryAddress)
    }

    @Test
    fun `bottle question asked after choosing pickup says pickup`() {
        val ctx = AdegaTestFixture.context(neighborhoods = withPickup)
        val bottles = listOf(
            toCartLine(AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!, quantity = 6),
        )
        val state = OrderConversationState(
            step = OrderStep.NEIGHBORHOOD, orderKey = "k", cart = bottles, menu = listOf("nb:nb-ret"),
        )
        val asked = reply(state, "1", ctx)
        assertEquals(OrderStep.RETURNABLE_BOTTLE, asked.next.step)
        val text = formatter.format(asked.reply!!)
        assertTrue(text, text.contains("casco para trocar na retirada?"))
    }

    @Test
    fun `location sent after a confirmed pickup is not marked for a courier`() {
        fun effects(address: String, neighborhood: Neighborhood, fee: Long): List<OrderEffect> {
            val order = AdegaTestFixture.sampleOrder(deliveryFeeCents = fee, neighborhood = neighborhood, address = address)
            val ctx = AdegaTestFixture.context(neighborhoods = withPickup, openOrders = listOf(order))
            val state = OrderConversationState(step = OrderStep.COMPLETE, orderKey = order.id)
            return (machine.handle(state, OrderInput("", MediaKind.LOCATION), ctx) as OrderDecision.Reply).effects
        }
        assertTrue(effects(PICKUP_ADDRESS, pickup, 0L).none { it is OrderEffect.MarkOrderLocation })
        assertTrue(effects("Rua A, 10", AdegaTestFixture.nbCentro, 500L).any { it is OrderEffect.MarkOrderLocation })
    }

    @Test
    fun `a location sent before is dropped and one sent after does not turn it into delivery`() {
        val ctx = AdegaTestFixture.context(neighborhoods = withPickup)
        val payment = atPayment(ctx, pin = true)
        assertFalse(payment.hasLocationPin)
        val afterPin = machine.handle(payment, OrderInput("", MediaKind.LOCATION), ctx) as OrderDecision.Reply
        val review = reply(afterPin.next, (afterPin.next.menu.indexOf("pay:CARD") + 1).toString(), ctx)
        assertEquals(OrderStep.REVIEW, review.next.step)
        val place = machine.handle(review.next, OrderInput("1"), ctx) as OrderDecision.PlaceOrder
        assertEquals(PICKUP_ADDRESS, place.draft.deliveryAddress)
        assertFalse(place.draft.hasLocationPin)
    }

    @Test
    fun `review and status never talk about delivery`() {
        val ctx = AdegaTestFixture.context(neighborhoods = withPickup)
        val payment = atPayment(ctx)
        val review = reply(payment, (payment.menu.indexOf("pay:CARD") + 1).toString(), ctx)
        val text = formatter.format(review.reply!!)
        assertTrue(text, text.contains("*Retirada na loja:* sem taxa"))
        assertTrue(text, text.contains("4️⃣ *Trocar para entrega*"))
        // Quando o robô repete as opções (aqui, depois de uma localização), a 4 continua com o mesmo nome.
        val noted = machine.handle(review.next, OrderInput("", MediaKind.LOCATION), ctx) as OrderDecision.Reply
        val repeated = formatter.format(noted.reply!!)
        assertTrue(repeated, withoutPictures(repeated).contains("4️⃣ *Trocar para entrega*"))
        assertFalse(text, text.contains("*Endereço:*") || text.contains("*Previsão") || text.contains("*Entrega ("))
        assertTrue(text, text.contains("conferido na retirada"))

        val order = AdegaTestFixture.sampleOrder(
            status = OrderStatus.OUT_FOR_DELIVERY, deliveryFeeCents = 0L, neighborhood = pickup, address = PICKUP_ADDRESS,
        )
        val status = reply(
            OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k"),
            "status",
            AdegaTestFixture.context(neighborhoods = withPickup, openOrders = listOf(order)),
        )
        val statusText = formatter.format(status.reply!!)
        assertTrue(statusText, statusText.contains("Pronto para retirada") && statusText.contains("Pode vir buscar"))
        assertFalse(statusText, statusText.contains("a caminho"))
    }

    @Test
    fun `back at payment returns to the list and home delivery still asks the street`() {
        val ctx = AdegaTestFixture.context(neighborhoods = withPickup)
        val back = reply(atPayment(ctx), "voltar", ctx)
        assertEquals(OrderStep.NEIGHBORHOOD, back.next.step)
        assertNull(back.next.address)
        val centro = reply(back.next, (back.next.menu.indexOf("nb:nb-centro") + 1).toString(), ctx)
        assertEquals(OrderStep.ADDRESS_TEXT, centro.next.step)
    }

    @Test
    fun `who has a saved address is told that pickup exists`() {
        val home = AdegaTestFixture.confirmedCustomer(
            savedAddress = "Av. Brasil, 450", savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
        )
        val start = OrderConversationState(step = OrderStep.CART, orderKey = "k", cart = cart)
        val with = reply(start, "1", AdegaTestFixture.context(customer = home, neighborhoods = withPickup))
        assertTrue(formatter.format(with.reply!!).contains("3️⃣ *Retirar na loja* (sem taxa)"))
        val without = reply(start, "1", AdegaTestFixture.context(customer = home))
        val withoutText = formatter.format(without.reply!!)
        assertTrue(withoutText.contains("*Informar outro endereço*") && !withoutText.contains("Retirar"))
        val refused = reply(without.next, "3", AdegaTestFixture.context(customer = home))
        assertEquals("sem retirada na loja o 3 não existe", OrderStep.ADDRESS_CHOICE, refused.next.step)
        assertTrue(refused.unrecognizedInput)
    }

    @Test
    fun `who has a saved address goes straight to pickup without the neighborhood list`() {
        val home = AdegaTestFixture.confirmedCustomer(
            savedAddress = "Av. Brasil, 450", savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
        )
        val ctx = AdegaTestFixture.context(customer = home, neighborhoods = withPickup)
        val choice = reply(OrderConversationState(step = OrderStep.CART, orderKey = "k", cart = cart), "1", ctx)
        val payment = reply(choice.next, "3", ctx)
        assertEquals(OrderStep.PAYMENT, payment.next.step)
        assertEquals(PICKUP_ADDRESS, payment.next.address)
        assertEquals(pickup.id, payment.next.neighborhoodId)
        val back = reply(payment.next, "voltar", ctx)
        assertEquals("volta à tela que ele viu, não à lista de bairros", OrderStep.ADDRESS_CHOICE, back.next.step)
        assertNull(back.next.address)
        assertNull(back.next.neighborhoodId)
    }

    @Test
    fun `an old fake address saved in the pickup option is not offered as home`() {
        val old = AdegaTestFixture.confirmedCustomer(savedAddress = "vou retirar", savedNeighborhoodId = pickup.id)
        atNeighborhoods(AdegaTestFixture.context(customer = old, neighborhoods = withPickup))
    }

    @Test
    fun `option turned into pickup while the customer reads a delivery review shows a new review first`() {
        val free = Neighborhood("nb-x", "Perto", 0L)
        val before = AdegaTestFixture.context(neighborhoods = listOf(free))
        val review = reply(
            OrderConversationState(
                step = OrderStep.PAYMENT, orderKey = "k", cart = cart, neighborhoodId = free.id,
                address = "Rua A, 10", menu = listOf("pay:CARD"),
            ),
            "1",
            before,
        )
        val after = AdegaTestFixture.context(neighborhoods = listOf(free.copy(isPickup = true)))
        val again = machine.handle(review.next, OrderInput("1"), after) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, again.next.step)
        assertEquals(PICKUP_ADDRESS, again.next.address)
        assertTrue(machine.handle(again.next, OrderInput("1"), after) is OrderDecision.PlaceOrder)
    }

    @Test
    fun `pickup never has a fee`() {
        assertThrows(IllegalArgumentException::class.java) { Neighborhood("x", "Retirar", 500L, isPickup = true) }
    }
}
