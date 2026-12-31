package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Temperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Procurar é flexível; decidir é exato. Só o "sim" claro confirma, e só onde há uma coisa para confirmar (0.4.56). */
class ClearYesTest {
    private var keys = 0
    private val machine = OrderStateMachine { "sim-${++keys}" }
    private val fx = AdegaTestFixture
    private val cart = listOf(toCartLine(fx.catalog.offer("p-heineken", "v-heineken-fardo", Temperature.COLD)!!, quantity = 1))
    private val customer = fx.confirmedCustomer(savedAddress = "Rua das Acácias, 450", savedNeighborhoodId = "nb-centro")
    private val ctx = fx.context(customer = customer).copy(answersReview = true)

    private fun send(state: OrderConversationState, text: String, context: OrderTurnContext = ctx) =
        machine.handle(state, OrderInput(text), context)

    private fun reply(state: OrderConversationState, text: String) = send(state, text) as OrderDecision.Reply

    private fun atCart() = OrderConversationState(step = OrderStep.CART, orderKey = "k", cart = cart)

    /** Do carrinho ao resumo, só com números. */
    private fun atReview(): OrderConversationState {
        val address = reply(atCart(), "1").next
        val payment = reply(address, "1").next
        assertEquals(OrderStep.PAYMENT, payment.step)
        return reply(payment, (payment.menu.indexOf("pay:${PaymentMethod.PIX.name}") + 1).toString()).next
            .also { assertEquals(OrderStep.REVIEW, it.step) }
    }

    private val yes = listOf(
        "sim", "Sim!", "SIM", "ok", "Ok.", "*sim*", "confirmar", "confirma", "confirmo", "confirmado", "pode", "pode seguir",
        "pode confirmar", "isso", "certo", "beleza", "fechado", "👍", "👍🏽", "ok 👍", "confima", "comfirma", "sim, por favor",
        "Por favor, confirma", "sim, pode confirmar",
    )
    private val notYes = listOf(
        "", "?", "sim?", "pode ser", "acho que sim", "ok, mas...", "ok mas troca", "sim, só troca a cerveja", "confirma o endereço?",
        "não confirma", "nao", "não", "sin", "simm", "talvez", "ok 2", "sim 1", "👎", "👍👎", "😂", "certo?", "confirmação", "isso não",
        "por favor", "beleza?", "sim não",
    )

    @Test
    fun `only the whole message being a clear yes counts`() {
        for (text in yes) assertTrue("\"$text\" devia confirmar", isClearYes(text))
        for (text in notYes) assertFalse("\"$text\" não pode confirmar", isClearYes(text))
    }

    @Test
    fun `a clear yes closes the reviewed order and anything else repeats the options`() {
        val review = atReview()
        for (text in yes) {
            val decision = send(review, text)
            assertTrue("\"$text\" devia confirmar", decision is OrderDecision.PlaceOrder)
        }
        for (text in notYes + listOf("confirma pedido errado", "heineken", "pixx")) {
            val decision = send(review, text)
            assertTrue("\"$text\" não pode fechar o pedido", decision is OrderDecision.Reply)
            assertEquals(text, OrderStep.REVIEW, (decision as OrderDecision.Reply).next.step)
        }
    }

    @Test
    fun `who gives up at the summary sees that nothing was ordered and how to leave, before the options`() {
        val review = atReview()
        for (text in listOf("cancelar", "Cancela", "não quero mais, pode cancelar", "quero cancelar o pedido", "desisto", "deixa pra lá", "não", "nao quero mais", "esquece")) {
            val again = reply(review, text)
            assertEquals(text, OrderStep.REVIEW, again.next.step)
            assertEquals("continua contando na trava dos três", 1, again.next.invalidCount)
            assertTrue(again.unrecognizedInput)
            val shown = OrderReplyFormatter(ctx.withEmojis, ctx.catalog).format(again.reply!!)
            assertFalse("$text: $shown", "não entendi" in shown || "já fez" in shown)
            assertTrue("$text: $shown", shown.indexOf("Ainda não fiz este pedido") in 0 until shown.indexOf("responda *0*"))
            assertTrue("$text: $shown", shown.indexOf("responda *0*") < shown.indexOf("Confirmar pedido"))
        }
        // Com um pedido já feito, "cancelar" pode ser dele: só a loja cancela, e "atendente" chama a loja.
        val formatter = OrderReplyFormatter(ctx.withEmojis, ctx.catalog)
        assertTrue("escreva *atendente*" in formatter.format(OrderReply.InvalidInput("1", givingUp = true, hasOpenOrder = true)))
        assertEquals(OrderStep.HANDOFF, reply(reply(review, "cancelar").next, "atendente").next.step)
        // O 0 que a frase ensina leva mesmo ao menu, sem pedido nenhum.
        assertEquals(OrderStep.MAIN_MENU, reply(reply(review, "cancelar").next, "0").next.step)
        // Insistir três vezes passa para a loja, como qualquer resposta que o robô não entende.
        assertEquals(OrderStep.HANDOFF, reply(reply(reply(review, "cancelar").next, "cancelar").next, "cancelar").next.step)
    }

    @Test
    fun `what is not giving up keeps the usual answer`() {
        for (text in listOf("heineken", "?", "talvez", "ok mas troca", "sim 1", "candelabro")) {
            assertFalse(text, givesUp(text))
            assertFalse(text, (reply(atReview(), text).reply as OrderReply.InvalidInput).givingUp)
        }
    }

    @Test
    fun `a yes to a summary that did not arrive shows the summary again`() {
        val again = send(atReview(), "sim", ctx.copy(reviewUndelivered = true))
        assertTrue(again is OrderDecision.Reply)
        assertEquals(OrderStep.REVIEW, (again as OrderDecision.Reply).next.step)
    }

    @Test
    fun `a yes that may answer another message shows the summary again and the number still confirms`() {
        val review = atReview()
        val other = ctx.copy(answersReview = false)
        val again = send(review, "ok", other) as OrderDecision.Reply
        assertEquals(OrderStep.REVIEW, again.next.step)
        assertTrue(again.reply is OrderReply.Review)
        assertTrue(send(again.next, "ok") is OrderDecision.PlaceOrder)
        assertTrue(send(review, "1", other) is OrderDecision.PlaceOrder)
        // Outro robô mandando "ok" sem parar não gira para sempre.
        var state = review
        repeat(3) { state = (send(state, "ok", other) as OrderDecision.Reply).next }
        assertEquals(OrderStep.HANDOFF, state.step)
    }

    @Test
    fun `yes accepts the only product found and never picks among several`() {
        val menu = OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k")
        val one = reply(menu, "carvão").next
        assertEquals(OrderStep.QUANTITY, reply(one, "isso").next.step)
        assertEquals(OrderStep.PRODUCT, reply(one, "pode ser").next.step)
        val several = reply(menu, "heineken").next
        assertEquals(several.menu, reply(several, "sim").next.menu)
        // Heineken tem gelada e natural: o "sim" não escolhe por ele, mostra as opções de novo.
        val noLongNeck = ctx.copy(catalog = fx.catalog.copy(products = fx.catalog.products.filter { it.id != "p-heineken-ln" }))
        val choices = (send(menu, "heineken", noLongNeck) as OrderDecision.Reply).next
        val asked = send(choices, "sim", noLongNeck) as OrderDecision.Reply
        assertEquals(choices.step, asked.next.step)
        assertEquals(choices.menu, asked.next.menu)
        // Lista de uma categoria aberta por número não perguntou "é esse?".
        val byNumber = openProducts(menu, ctx, categoryId = "cat-petiscos", page = 0).next
        assertEquals(OrderStep.PRODUCT, reply(byNumber, "sim").next.step)
    }

    @Test
    fun `decision screens never use similarity, product names nor a loose yes`() {
        val address = reply(atCart(), "1").next
        val payment = reply(address, "1").next
        val product = reply(OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k"), "carvão").next
        val decisions = listOf(
            OrderConversationState(step = OrderStep.ASK_AGE_18, orderKey = "k"),
            OrderConversationState(step = OrderStep.LGPD_CONFIRM, orderKey = "k"),
            reply(product, "1").next,
            address,
            payment,
            payment.copy(step = OrderStep.CHANGE, paymentMethod = PaymentMethod.CASH, menu = emptyList()),
            payment.copy(step = OrderStep.RETURNABLE_BOTTLE, menu = emptyList()),
        )
        assertEquals(OrderStep.QUANTITY, decisions[2].step)
        for (state in decisions) {
            for (text in listOf("sim", "ok", "👍", "sin", "confima", "pixx", "pix", "heineken", "cerveja", "carvao")) {
                val context = if (state.step == OrderStep.ASK_AGE_18) ctx.copy(customer = customer.copy(age18ConfirmedAt = null)) else ctx
                val decision = send(state, text, context)
                assertTrue("${state.step}: \"$text\"", decision is OrderDecision.Reply)
                decision as OrderDecision.Reply
                assertEquals("${state.step}: \"$text\" não decide", state.step, decision.next.step)
                assertFalse("${state.step}: \"$text\" não busca produto", decision.reply is OrderReply.WithSearchNotice)
                assertTrue("${state.step}: \"$text\" sem efeito", decision.effects.isEmpty())
            }
        }
    }
}
