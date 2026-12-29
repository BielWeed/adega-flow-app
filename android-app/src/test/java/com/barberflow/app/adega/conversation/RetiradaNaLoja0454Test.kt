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
        assertTrue(formatter.format(with.reply!!).contains("Outro endereço ou retirar na loja"))
        val without = reply(start, "1", AdegaTestFixture.context(customer = home))
        assertTrue(formatter.format(without.reply!!).contains("*Informar outro endereço*"))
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
