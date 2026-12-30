package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cumprimento, "obrigado" e "tá aí?" não são produto, nome, endereço nem confirmação, em passo nenhum. */
class SmallTalkTest {
    private val fixture = AdegaTestFixture

    // Duas embalagens de Brahma, para existir a tela de opção.
    private val twoSizes = fixture.catalog.copy(
        variants = fixture.catalog.variants + ProductVariant("v-brahma-lata", "p-brahma", "Lata 350 ml", 399L, 449L),
    )
    private val ctx = fixture.context(catalog = twoSizes)
    private var keys = 0
    private val machine = OrderStateMachine { "key-${++keys}" }

    private fun reply(state: OrderConversationState, text: String, context: OrderTurnContext = ctx) =
        machine.handle(state, OrderInput(text), context) as OrderDecision.Reply

    private fun walk(context: OrderTurnContext, vararg texts: String): OrderConversationState =
        texts.fold(OrderConversationState(step = OrderStep.START, orderKey = "k")) { state, text -> reply(state, text, context).next }

    private val steps: Map<String, Pair<OrderConversationState, OrderTurnContext>> by lazy {
        val newcomer = fixture.context(customer = fixture.newCustomer(), isNewCustomer = true, catalog = twoSizes)
        val noAge = fixture.context(customer = fixture.confirmedCustomer().copy(age18ConfirmedAt = null), catalog = twoSizes)
        val toPayment = arrayOf("x", "brahma", "1", "10", "1", "1", "Rua das Flores, 120")
        mapOf(
            "nome" to (walk(newcomer, "x") to newcomer),
            "idade" to (walk(noAge, "x") to noAge),
            "menu" to (walk(ctx, "x") to ctx),
            "categoria" to (walk(ctx, "x", "1") to ctx),
            "produto" to (walk(ctx, "x", "1", "1") to ctx),
            "opção" to (walk(ctx, "x", "brahma") to ctx),
            "quantidade" to (walk(ctx, "x", "brahma", "1") to ctx),
            "carrinho" to (walk(ctx, *toPayment.copyOf(4).requireNoNulls()) to ctx),
            "bairro" to (walk(ctx, *toPayment.copyOf(5).requireNoNulls()) to ctx),
            "endereço" to (walk(ctx, *toPayment.copyOf(6).requireNoNulls()) to ctx),
            "pagamento" to (walk(ctx, *toPayment) to ctx),
            "resumo" to (walk(ctx, *toPayment, "1") to ctx),
            "apagar" to (walk(ctx, "x", "apagar") to ctx),
        )
    }

    @Test
    fun theStepsAreTheOnesTheTestNames() {
        assertEquals(
            listOf(
                OrderStep.ASK_NAME, OrderStep.ASK_AGE_18, OrderStep.MAIN_MENU, OrderStep.CATEGORY, OrderStep.PRODUCT, OrderStep.VARIANT,
                OrderStep.QUANTITY, OrderStep.CART, OrderStep.NEIGHBORHOOD, OrderStep.ADDRESS_TEXT, OrderStep.PAYMENT, OrderStep.REVIEW,
                OrderStep.LGPD_CONFIRM,
            ),
            steps.values.map { it.first.step },
        )
    }

    @Test
    fun smallTalkAloneKeepsTheOrderAndShowsTheSameScreen() {
        val expected = (SmallTalkCases.GREETINGS + SmallTalkCases.PRESENCE).map { it to SmallTalkKind.GREETING } +
            SmallTalkCases.THANKS.map { it to null } + SmallTalkCases.GOODBYES.map { it to SmallTalkKind.GOODBYE }
        for ((name, step) in steps) for ((text, kind) in expected) {
            val (state, context) = step
            val decision = reply(state, text, context)
            val label = "$name: $text"
            val answer = decision.reply as? OrderReply.WithSmallTalk
            assertNotNull(label, answer)
            if (kind != null) assertEquals(label, kind, answer!!.kind)
            assertFalse(label, decision.unrecognizedInput)
            assertTrue(label, decision.effects.none { it !is OrderEffect.MarkLgpdNoticeShown })
            assertEquals(label, state.step, decision.next.step)
            assertEquals(label, state.cart, decision.next.cart)
            assertEquals(label, state.address, decision.next.address)
            assertEquals(label, state.invalidCount, decision.next.invalidCount)
        }
    }

    @Test
    fun orderAfterAGreetingIsTheSameAsTheOrderAlone() {
        for (name in listOf("menu", "categoria", "produto", "opção", "carrinho")) for ((text, order) in SmallTalkCases.WITH_ORDER) {
            val (state, context) = steps.getValue(name)
            val greeted = reply(state, text, context)
            val alone = reply(state, order, context)
            assertEquals("$name: $text", alone.reply, greeted.reply)
            assertEquals("$name: $text", alone.next.step, greeted.next.step)
        }
    }

    @Test
    fun firstMessageThatNamesAProductOpensIt() {
        for (text in listOf("opa, tem brahma?", "brahma", "boa noite, brahma")) {
            assertEquals(text, OrderStep.VARIANT, reply(OrderConversationState(orderKey = "k"), text).next.step)
        }
        for (text in listOf("opa", "bom dia, tudo bem?", "1", "vou aí amanhã")) {
            assertTrue(text, reply(OrderConversationState(orderKey = "k"), text).reply is OrderReply.MainMenu)
        }
    }

    @Test
    fun abandonedCartStillSaysItStartedOver() {
        val stopped = steps.getValue("carrinho").first
        val late = fixture.context(timedOut = true, catalog = twoSizes)
        assertEquals(reply(stopped, "1", late).reply, reply(stopped, "opa, tem brahma?", late).reply)
        assertEquals(reply(stopped, "1", late).reply, reply(stopped, "opa", late).reply)
    }

    @Test
    fun repeatedGreetingsStopInsteadOfAnsweringForever() {
        var state = steps.getValue("menu").first
        repeat(4) { state = reply(state, "opa").next }
        assertEquals(OrderStep.MAIN_MENU, state.step)
        assertEquals(OrderStep.HANDOFF, reply(state, "opa").next.step)
    }

    @Test
    fun whatIsNotSmallTalkStaysWhole() {
        for (text in SmallTalkCases.NOT_SMALL_TALK + SmallTalkCases.PEOPLE) assertFalse(text, isSmallTalk(text))
        val (state, context) = steps.getValue("endereço")
        for (text in SmallTalkCases.ADDRESSES) {
            assertFalse(text, isSmallTalk(text))
            assertEquals(text, text, reply(state, text, context).next.address)
        }
        for (text in SmallTalkCases.PEOPLE) assertNotNull(text, parseOrderClientName(text))
        for (text in SmallTalkCases.GREETINGS + SmallTalkCases.THANKS) assertNull(text, parseOrderClientName(text))
    }

    @Test
    fun clearYesStillConfirms() {
        val (state, context) = steps.getValue("resumo")
        for (text in listOf("sim", "ok", "beleza")) {
            assertTrue(text, machine.handle(state, OrderInput(text), context.copy(answersReview = true)) is OrderDecision.PlaceOrder)
        }
    }

    @Test
    fun productNamedLikeAGreetingIsFound() {
        for ((name, text) in SmallTalkCases.PRODUCTS_LIKE_GREETINGS) {
            val product = Product("p", fixture.catCervejas.id, name, isAlcoholic = true, sortOrder = 0)
            val catalog = CatalogSnapshot(
                listOf(fixture.catCervejas),
                listOf(product),
                listOf(ProductVariant("v", product.id, "Lata 350 ml", naturalPriceCents = 500L, coldPriceCents = null)),
            )
            val context = fixture.context(catalog = catalog)
            val menu = OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k")
            val answer = reply(menu, text, context).reply as OrderReply.WithSearchNotice
            assertEquals(text, SearchNotice.Confirm(name, exact = true), answer.notice)
        }
    }
}
