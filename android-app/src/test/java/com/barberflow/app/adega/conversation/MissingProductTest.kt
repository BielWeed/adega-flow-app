package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pedir o que a loja não tem: primeiro "não achei", depois o parecido. Erro de escrita pergunta; elogio não é pedido. */
class MissingProductTest {
    private val fixture = AdegaTestFixture
    private val catalog = catalogOf(
        "Skol" to "ce", "Skol Beats Senses" to "ce", "Brahma" to "ce", "Heineken" to "ce", "Heineken Zero" to "ce", "Stella Artois" to "ce",
        "Budweiser" to "ce", "Corona" to "ce", "Vodka Smirnoff" to "de", "Whisky Red Label" to "de", "Gin Tanqueray" to "de", "Cachaça 51" to "de",
        "Vinho tinto suave" to "de", "Coca-Cola" to "re", "Guaraná Antarctica" to "re", "Fanta Laranja" to "re", "Suco de laranja" to "re",
        "Red Bull" to "re", "Monster Mango" to "re", "Água sem gás" to "re", "Batata Ruffles queijo" to "pe", "Gelo de coco" to "ge", "Carvão" to "ge",
    )
    private val ctx = fixture.context(catalog = catalog, customer = fixture.confirmedCustomer())
    private val formatter = OrderReplyFormatter(true, catalog)
    private val machine = OrderStateMachine { "k" }

    private fun catalogOf(vararg products: Pair<String, String>) = CatalogSnapshot(
        categories = listOf("ce" to "Cervejas", "de" to "Destilados", "re" to "Refrigerantes e Águas", "pe" to "Petiscos", "ge" to "Gelo e Carvão")
            .mapIndexed { i, (id, name) -> Category(id, name, i) },
        products = products.mapIndexed { i, (name, category) -> Product("p$i", category, name, isAlcoholic = category in setOf("ce", "de"), sortOrder = i) },
        variants = products.indices.flatMap { i ->
            listOf(ProductVariant("v$i", "p$i", "Lata 350 ml", 500L, null, sortOrder = 0), ProductVariant("w$i", "p$i", "Fardo com 12", 5_400L, null, sortOrder = 1))
        },
    )

    private companion object {
        val WHOLE = setOf("Coca-Cola", "Brahma", "Budweiser")
    }

    private fun reply(state: OrderConversationState, text: String) = machine.handle(state, OrderInput(text), ctx) as OrderDecision.Reply
    private fun walk(vararg texts: String) = texts.fold(OrderConversationState(orderKey = "k")) { state, text -> reply(state, text).next }

    private val start = OrderConversationState(orderKey = "k")
    private val menu = walk("oi")
    private val cart = walk("oi", "brahma", "1", "2")
    private val screens = listOf("menu" to menu, "categorias" to walk("oi", "1"), "produtos" to walk("oi", "1", "1"), "carrinho" to cart)

    @Test
    fun theScreensAreTheOnesTheTestNames() =
        assertEquals(listOf(OrderStep.MAIN_MENU, OrderStep.CATEGORY, OrderStep.PRODUCT, OrderStep.CART), screens.map { it.second.step })

    /** Propriedade: nome da loja + palavra que ela não tem = "não achei" primeiro, e o primeiro oferecido divide o nome com o pedido. */
    @Test
    fun aNameTheStoreDoesNotHaveIsSaidBeforeAnythingAlike() {
        val alike = mapOf(
            "suco de" to "Suco de laranja", "fanta" to "Fanta Laranja", "guaraná" to "Guaraná Antarctica", "vinho" to "Vinho tinto suave",
            "vodka" to "Vodka Smirnoff", "gin" to "Gin Tanqueray", "whisky" to "Whisky Red Label", "cachaça" to "Cachaça 51", "monster" to "Monster Mango",
            "batata" to "Batata Ruffles queijo", "coca cola" to "Coca-Cola", "brahma" to "Brahma", "budweiser" to "Budweiser", "gelo de" to "Gelo de coco",
        )
        val missing = listOf("maracujá", "uva", "melancia", "absolut", "beefeater", "velho barreiro", "jack daniels", "pringles", "duplo malte", "cherry", "rosé", "kuat")
        val asks = listOf("%s", "tem %s?", "boa noite, me vê %s", "vou querer %s", "quero 2 %s")
        for ((name, state) in screens) for ((known, product) in alike) for (other in missing) for (ask in asks) {
            val text = ask.format("$known $other")
            val shown = formatter.format(requireNotNull(reply(state, text).reply))
            val label = "$name: $text -> $shown"
            // Nome inteiro e uma palavra que ninguém conhece ("brahma pringles"): diz só que é o mais próximo.
            assertTrue(label, shown.startsWith("😕 Não achei") || (product in WHOLE && shown.startsWith("🤔 O mais próximo que temos é")))
            assertFalse(label, "quis dizer" in shown || "Achei:" in shown)
            assertTrue(label, product in shown)
            assertFalse(label, known == "gelo de" && "Carvão — " in shown)
        }
    }

    @Test
    fun onlyWhatSharesTheMostWordsIsOffered() {
        fun shown(text: String) = formatter.format(reply(menu, text).reply!!)
        assertFalse(shown("red bull melancia"), "Whisky" in shown("red bull melancia"))
        assertFalse(shown("água de coco"), "Coca-Cola" in shown("água de coco"))
        for (text in listOf("água de coco", "água com gás", "coca zero", "brahma zero")) assertTrue(shown(text), shown(text).startsWith("😕 Não achei"))
    }

    @Test
    fun anotherProductOfTheSameBrandIsNotTheOneFound() {
        for ((name, state) in screens) for (text in listOf("me vê uma malzbier da brahma", "malzbier da corona")) {
            val shown = formatter.format(reply(state, text).reply!!)
            assertTrue("$name: $text -> $shown", shown.startsWith("🤔 O mais próximo que temos é"))
        }
    }

    @Test
    fun aSlipStillAsksAndChatterNeverSaysTheStoreLacksIt() {
        val asked = listOf(
            "budwaiser", "guarana antartica", "suco de laranga", "smirnof", "tanquerai", "rufles queijo", "brama", "quero uma coca cila", "tem bramha geladinha",
            "separa uma skol bets senses", "quanto custa a brahma", "vou querer brahma", "me vê duas brahma", "brahma pra hoje", "vocês vendem corona",
            "queria uma skol pro jogo de hoje", "a stella artois tá gelada já pra entrega?", "meu amigo curte corona, separa duas aí", "skol e brahma",
            "vou acender a churrasqueira, traz carvão", "só uma água sem gás porque acabei de correr", "suco de laranja pro café da manhã",
        )
        for ((name, state) in screens) for (text in asked) {
            val shown = formatter.format(requireNotNull(reply(state, text).reply))
            assertFalse("$name: $text -> $shown", "Não achei" in shown)
        }
        assertTrue("🤔 Você quis dizer *Budweiser*?" in formatter.format(reply(menu, "budwaiser").reply!!))
        assertTrue("✅ Achei: *Corona*. É esse?" in formatter.format(reply(menu, "tem corona?").reply!!))
    }

    private val praises = listOf(
        "a heineken estava ótima", "adorei a skol", "essa brahma é boa demais", "que delícia de suco de laranja", "a coca veio bem gelada, parabéns",
        "amei o gelo de coco", "o vinho tinto suave é maravilhoso", "heineken top demais", "muito boa a corona", "gostei da vodka smirnoff",
        "melhor heineken da cidade", "obrigado, adorei a brahma", "que cerveja boa essa corona", "essa skol beats senses é viciante", "esse guaraná antarctica é o melhor",
    )
    private val reports = listOf("a skol chegou rapidinho", "a heineken veio quente", "não gostei da brahma", "a corona estava boa mas veio quente", "o carvão acendeu super rápido", "o motoboy entregou o red bull", "o guaraná antarctica deu dor de barriga", "faltou uma stella artois", "veio budweiser no lugar da corona", "a cachaça 51 vazou na sacola")

    @Test
    fun praiseIsAnsweredAndNothingIsOffered() {
        for ((name, state) in screens) for (text in praises) {
            val decision = reply(state, text)
            val shown = formatter.format(requireNotNull(decision.reply))
            assertTrue("$name: $text -> $shown", shown.startsWith("😊 Que bom que gostou!"))
            assertEquals("$name: $text", state.step to state.cart, decision.next.step to decision.next.cart)
        }
        for (text in praises + reports) {
            assertEquals(text, OrderStep.MAIN_MENU, reply(start, text).next.step)
            assertFalse(text, machine.requestsAProduct(text, ctx))
        }
    }

    @Test
    fun aReportIsNeverASearchAndRepeatedTalkReachesTheStore() {
        for ((name, state) in screens) for (text in reports) {
            val decision = reply(state, text)
            assertEquals("$name: $text", state.step to state.cart, decision.next.step to decision.next.cart)
            assertFalse("$name: $text", decision.reply is OrderReply.WithSearchNotice)
        }
        for ((name, start) in screens) for (text in praises + reports + listOf("suco de uva", "vodka absolut")) {
            var state = start
            var answers = 0
            while (state.step != OrderStep.HANDOFF && answers < 40) {
                state = reply(state, text).next
                answers++
            }
            assertTrue("$name: $text", answers <= 10)
        }
    }

    @Test
    fun askingWithAPraiseWordIsStillASearch() {
        for (text in listOf("gostei, quero mais brahma", "chegou heineken?", "chegou corona", "tem a melhor vodka da cidade?", "amo skol, manda uma", "ótimo, uma brahma", "agiliza 12 brahma que o povo já chegou", "gostei, duas brahma", "ótimo, brahma", "meu irmão pediu uma corona", "acabou a brahma?")) {
            assertTrue(text, reply(menu, text).reply is OrderReply.WithSearchNotice)
        }
        // Nome do cadastro ganha: "Delícia" vendida pela loja é produto.
        val named = ctx.copy(catalog = ctx.catalog.copy(products = ctx.catalog.products.map { if (it.name == "Brahma") it.copy(name = "Delícia Gelada") else it }))
        assertTrue((machine.handle(menu, OrderInput("delícia"), named) as OrderDecision.Reply).reply is OrderReply.WithSearchNotice)
    }
}
