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
        for (text in SmallTalkCases.NOT_SMALL_TALK + SmallTalkCases.PEOPLE) assertNull(text, smallTalkOnly(text))
        for (text in SmallTalkCases.PEOPLE) assertFalse(text, isSmallTalk(text))
        val (state, context) = steps.getValue("endereço")
        for (text in SmallTalkCases.ADDRESSES) {
            assertFalse(text, isSmallTalk(text))
            assertEquals(text, text, reply(state, text, context).next.address)
        }
        for (text in SmallTalkCases.PEOPLE) assertNotNull(text, parseOrderClientName(text))
        for (text in SmallTalkCases.GREETINGS + SmallTalkCases.THANKS) assertNull(text, parseOrderClientName(text))
    }

    @Test
    fun phrasesSomeoneElseWroteAreRecognizedToo() {
        for (text in with(SmallTalkCases) { BLIND_GREETINGS + BLIND_THANKS + BLIND_GREETINGS_2 + BLIND_THANKS_2 + BLIND_GREETINGS_3 + BLIND_THANKS_3 }) assertTrue(text, isSmallTalk(text))
        val others = with(SmallTalkCases) { BLIND_OTHERS + BLIND_OTHERS_2 + BLIND_OTHERS_3 }
        for (text in others) assertNull(text, smallTalkOnly(text))
        // Em texto livre (nome, endereço), além delas só o "ok" sozinho é conversa.
        assertEquals(emptyList<String>(), others.filter { isSmallTalk(it) && !isClearYes(it) && !it.startsWith("T") && !it.endsWith("fechar") })
    }

    /** Achado da revisão: um "oi oi oi..." de 4 mil letras segurava o robô por dezenas de segundos. */
    @Test
    fun endlessGreetingDoesNotHoldTheRobot() {
        val names = List(400) { "Produto de nome comprido número $it" }
        val started = System.nanoTime()
        for (text in listOf("x " + "oi ".repeat(1_300), "x " + "oi ".repeat(38), "oi ".repeat(39) + "x", "oi x ".repeat(20))) splitSmallTalk(text, names)
        val millis = (System.nanoTime() - started) / 1_000_000
        assertTrue("levou $millis ms", millis < 1_500)
    }

    @Test
    fun okAndBelezaAreNeverNameNorAddress() {
        val words = listOf("beleza", "ok", "ok, obrigado", "tá bom, obrigado", "certo, obrigado", "sim, obrigado", "👍")
        for (name in listOf("nome", "menu", "carrinho", "endereço")) for (text in words) {
            val (state, context) = steps.getValue(name)
            val decision = reply(state, text, context)
            assertTrue("$name: $text", decision.reply is OrderReply.WithSmallTalk)
            assertEquals("$name: $text", state.step, decision.next.step)
            assertEquals("$name: $text", state.address, decision.next.address)
        }
        for (text in words) assertTrue(text, isSmallTalk(text))
        // No resumo, "ok, obrigado" continua sem confirmar.
        val (review, reviewContext) = steps.getValue("resumo")
        assertEquals(OrderStep.REVIEW, reply(review, "ok, obrigado", reviewContext.copy(answersReview = true)).next.step)
    }

    @Test
    fun optionNamedLikeAGreetingIsStillChosen() {
        val wine = Product("w", fixture.catCervejas.id, "Vinho Serrano", isAlcoholic = true, sortOrder = 0)
        val catalog = CatalogSnapshot(
            listOf(fixture.catCervejas),
            listOf(wine),
            listOf("Tinto Suave 750 ml", "Tinto Seco 750 ml", "Beleza 1 L").mapIndexed { i, label ->
                ProductVariant("w$i", wine.id, label, naturalPriceCents = 2_000L, coldPriceCents = null)
            },
        )
        val context = fixture.context(catalog = catalog)
        val options = walk(context, "x", "vinho serrano")
        assertEquals(OrderStep.VARIANT, options.step)
        for (text in listOf("suave", "o suave", "tinto suave", "quero o suave", "vinho serrano suave", "seco")) {
            assertEquals(text, OrderStep.QUANTITY, reply(options, text, context).next.step)
        }
    }

    @Test
    fun closingWordsOutsideTheCartAreNeverNameNorAddress() {
        for (name in listOf("nome", "endereço")) for (text in listOf("só isso", "fechar pedido", "não, obrigado", "nada", "Nada, obrigado", "não quero nada")) {
            val (state, context) = steps.getValue(name)
            val decision = reply(state, text, context)
            assertTrue("$name: $text", decision.reply is OrderReply.WithSmallTalk)
            assertEquals("$name: $text", state.address, decision.next.address)
        }
        // Com itens no carrinho e outra tela aberta, volta ao carrinho.
        val (cart, context) = steps.getValue("carrinho")
        val category = reply(cart, "4", context)
        assertTrue(category.next.step != OrderStep.CART)
        for (text in listOf("só isso", "fechar pedido", "valeu, só isso")) {
            val back = reply(category.next, text, context)
            assertEquals(text, OrderStep.CART, back.next.step)
            assertEquals(text, cart.cart, back.next.cart)
        }
    }

    /** Outro robô repetindo, ou alternando, as frases que fecham o carrinho: a conversa sempre para e chama a loja. */
    @Test
    fun repeatingClosingWordsAlwaysReachesTheStore() {
        val words = listOf("não", "não, obrigado", "pronto", "só isso", "fechar pedido", "opa", "valeu", "brahma", "cerveja", "xyzabc")
        val belowMinimum = ctx.copy(settings = ctx.settings.copy(minOrderCents = 900_000L))
        val withItems = steps.getValue("carrinho").first
        val starts = listOf("carrinho" to withItems) +
            listOf("categoria", "produto", "opção", "quantidade").map { it to steps.getValue(it).first.copy(cart = withItems.cart) }
        for (context in listOf(belowMinimum, ctx)) for ((name, start) in starts) for (first in words) for (second in words) {
            var state = start
            var answers = 0
            while (state.step != OrderStep.HANDOFF && answers < 40) {
                state = reply(state, if (answers % 2 == 0) first else second, context).next
                answers++
            }
            assertTrue("$name, mínimo ${context.settings.minOrderCents}: $first / $second", answers <= 12)
        }
    }

    /** Só o menu puro cede a vez ao pedido: aviso de conversa recomeçada, pedido em andamento, status e mídia saem sempre. */
    @Test
    fun onlyThePlainMenuGivesItsPlaceInTheQueue() {
        val menu = OrderReply.MainMenu("Ana")
        for (emojis in listOf(true, false)) {
            val formatter = OrderReplyFormatter(emojis, ctx.catalog)
            for (plain in listOf(menu, OrderReply.WithSmallTalk(SmallTalkKind.GREETING, menu), OrderReply.WithSmallTalk(SmallTalkKind.THANKS, menu))) {
                assertTrue("$plain", isPlainMenu(formatter.format(plain)))
            }
            val others = listOf(OrderReply.MainMenu("Ana", expired = true), OrderReply.WithOpenOrderNotice(3, menu), OrderReply.OrderStatusNone, OrderReply.LgpdConfirm)
            for (other in others) assertFalse("$other", isPlainMenu(formatter.format(other)))
        }
    }

    @Test
    fun onlyAProductOfTheMenuGoesAheadOfTheQueuedMenu() {
        for (text in listOf("brahma", "tem brahma?", "opa, tem brahma?", "me vê duas brahma", "vou querer brahma", "vou querer duas brahma")) assertTrue(text, machine.requestsAProduct(text, ctx))
        val others = SmallTalkCases.GREETINGS + SmallTalkCases.THANKS + SmallTalkCases.GOODBYES + SmallTalkCases.PRESENCE +
            listOf("1", "2", "sim", "ok", "não", "nada", "xyzabc", "quanto tempo demora?", "é pra entregar", "",
                "quero 2", "2 geladas", "quero 1", "12 fardos", "fardo", "lata", "quero 200", "a brahma veio quente", "a brahma de ontem não chegou")
        assertEquals(emptyList<String>(), others.filter { machine.requestsAProduct(it, ctx) })
    }

    @Test
    fun closingAndGoingBackAlwaysReachesTheStoreButANumberStartsOver() {
        val cart = steps.getValue("carrinho").first
        for (text in listOf("não", "só isso", "fechar pedido", "valeu, só isso")) {
            var state = cart
            var answers = 0
            while (state.step != OrderStep.HANDOFF && answers < 40) {
                state = reply(state, if (answers % 2 == 0) text else "voltar").next
                answers++
            }
            assertTrue("$text / voltar", answers <= 12)
        }
        // Quem fecha, volta uma vez e escolhe pelo número segue sem peso nenhum.
        val closed = reply(cart, "só isso").next
        assertEquals(OrderStep.NEIGHBORHOOD, closed.step)
        assertEquals(OrderStep.CART, reply(closed, "voltar").next.step)
        assertEquals(0, reply(closed, "1").next.softErrorCount)
    }

    @Test
    fun searchingInVainNeverBlocksTheFirstClosing() {
        val cart = steps.getValue("carrinho").first
        for (weight in 0..8) for (text in listOf("não", "só isso", "fechar pedido")) {
            val closed = reply(cart.copy(softErrorCount = weight), text).next
            assertEquals("$weight / $text", OrderStep.NEIGHBORHOOD, closed.step)
            assertEquals("$weight / $text / obrigado", OrderStep.NEIGHBORHOOD, reply(closed, "obrigado").next.step)
            // De qualquer peso, fechar e voltar sem parar acaba na loja.
            var state = closed
            var answers = 0
            while (state.step != OrderStep.HANDOFF && answers < 40) state = reply(state, if (answers++ % 2 == 0) "voltar" else text).next
            assertTrue("$weight / $text: $answers", answers <= 12)
        }
    }

    @Test
    fun aGreetingNeverOpensAProductThatSharesAWord() {
        val brahma = ctx.catalog.products.first { "Brahma" in it.name }
        val boa = ctx.copy(catalog = ctx.catalog.copy(products = ctx.catalog.products.map { if (it.id == brahma.id) it.copy(name = "Antarctica Boa") else it }))
        for (text in listOf("boa noite", "Boa tarde!", "oi, boa noite")) {
            assertEquals(text, OrderStep.MAIN_MENU, reply(OrderConversationState(orderKey = "k"), text, boa).next.step)
            assertFalse(text, machine.requestsAProduct(text, boa))
        }
        assertTrue(machine.requestsAProduct("tem antarctica boa?", boa))
    }

    @Test
    fun closingWordsBesideTheCartGoBackToIt() {
        val withItems = steps.getValue("carrinho").first
        for (name in listOf("categoria", "produto", "opção", "quantidade")) for (text in listOf("só isso", "fechar pedido", "ok, só isso")) {
            val back = reply(steps.getValue(name).first.copy(cart = withItems.cart), text)
            assertEquals("$name: $text", OrderStep.CART, back.next.step)
            assertEquals("$name: $text", withItems.cart, back.next.cart)
        }
    }

    @Test
    fun aProductNamedLikeAClosingWordIsStillTheProduct() {
        val named = twoSizes.copy(products = twoSizes.products.map { if (it.id == "p-brahma") it.copy(name = "Pronto") else it })
        val context = fixture.context(catalog = named)
        assertEquals("p-brahma", reply(steps.getValue("carrinho").first, "pronto", context).next.selectedProductId)
    }

    @Test
    fun commandAfterAGreetingIsTheSameCommand() {
        for ((name, step) in steps) for ((text, command) in listOf(
            "opa, atendente" to "atendente", "bom dia, falar com a loja" to "falar com a loja", "oi, status" to "status", "opa, cadê meu pedido?" to "cadê meu pedido?",
        )) {
            val (state, context) = step
            assertEquals("$name: $text", reply(state, command, context).reply, reply(state, text, context).reply)
        }
        val (menu, context) = steps.getValue("menu")
        for (text in listOf("obrigado, atendente", "valeu, atendente")) assertTrue(text, reply(menu, text, context).next.step != OrderStep.HANDOFF)
        assertTrue(reply(menu, "oi, loja", context).reply is OrderReply.WithSmallTalk)
    }

    @Test
    fun privacyNoticeIsShownAndNotedUnderAGreeting() {
        val unseen = fixture.confirmedCustomer().copy(age18ConfirmedAt = null, lgpdNoticeShownAt = null)
        val context = fixture.context(customer = unseen, catalog = twoSizes)
        val decision = reply(OrderConversationState(step = OrderStep.ASK_AGE_18, orderKey = "k"), "opa", context)
        val inner = (decision.reply as OrderReply.WithSmallTalk).inner as OrderReply.AskAge18
        assertTrue(inner.showPrivacyNotice)
        assertTrue(OrderEffect.MarkLgpdNoticeShown in decision.effects)
    }

    @Test
    fun clearYesStillConfirms() {
        val (state, context) = steps.getValue("resumo")
        for (text in listOf("sim", "ok", "beleza")) {
            assertTrue(text, machine.handle(state, OrderInput(text), context.copy(answersReview = true)) is OrderDecision.PlaceOrder)
        }
    }

    @Test
    fun closingWordsLeaveTheCartButNeverConfirmTheOrder() {
        val (cart, context) = steps.getValue("carrinho")
        val one = reply(cart, "1", context)
        val words = listOf(
            "fechar", "Fechar pedido", "finalizar", "finalizar pedido", "finalizar compra", "concluir", "concluir pedido", "pode fechar",
            "quero finalizar o pedido", "só isso", "é só isso", "não, só isso", "só isso, obrigado", "mais nada", "opa, pode fechar!", "✅ Finalizar pedido",
            "não", "não, obrigado", "obrigado, só isso", "valeu, só isso", "ok, só isso", "é só", "pode ser só isso", "fechado", "confirmar",
        )
        for (text in words) {
            val decision = reply(cart, text, context)
            assertEquals(text, one.reply, decision.reply)
            assertEquals(text, one.next.step, decision.next.step)
        }
        for (text in listOf("fechar?", "que horas vocês fecham", "não quero fechar", "só isso?", "fecha", "sim", "não achei")) {
            assertEquals(text, OrderStep.CART, reply(cart, text, context).next.step)
        }
        val (review, reviewContext) = steps.getValue("resumo")
        for (text in words.filterNot(::isClearYes)) assertEquals(text, OrderStep.REVIEW, reply(review, text, reviewContext.copy(answersReview = true)).next.step)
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
