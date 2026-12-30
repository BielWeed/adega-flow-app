package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductSuggestions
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

    private fun reply(state: OrderConversationState, text: String) = machine.handle(state, OrderInput(text), ctx) as OrderDecision.Reply
    private fun walk(vararg texts: String) = texts.fold(OrderConversationState(orderKey = "k")) { state, text -> reply(state, text).next }

    private val start = OrderConversationState(orderKey = "k")
    private val menu = walk("oi")
    private val cart = walk("oi", "brahma", "1", "2")
    private val screens = listOf("menu" to menu, "categorias" to walk("oi", "1"), "produtos" to walk("oi", "1", "1"), "carrinho" to cart)

    @Test
    fun theScreensAreTheOnesTheTestNames() =
        assertEquals(listOf(OrderStep.MAIN_MENU, OrderStep.CATEGORY, OrderStep.PRODUCT, OrderStep.CART), screens.map { it.second.step })

    /**
     * Propriedade: nome da loja + sabor ou versão que ela não tem = "não achei" primeiro. Com palavra que ninguém conhece ("vodka absolut"), mostra
     * o parecido sem negar nem afirmar.
     */
    @Test
    fun aNameTheStoreDoesNotHaveIsSaidBeforeAnythingAlike() {
        val alike = mapOf(
            "suco de" to "Suco de laranja", "fanta" to "Fanta Laranja", "guaraná" to "Guaraná Antarctica", "vinho" to "Vinho tinto suave",
            "vodka" to "Vodka Smirnoff", "gin" to "Gin Tanqueray", "whisky" to "Whisky Red Label", "cachaça" to "Cachaça 51", "monster" to "Monster Mango",
            "batata" to "Batata Ruffles queijo", "coca cola" to "Coca-Cola", "brahma" to "Brahma", "budweiser" to "Budweiser", "gelo de" to "Gelo de coco",
        )
        val versions = listOf("maracujá", "uva", "melancia", "duplo malte", "cherry", "rosé")
        val missing = versions + listOf("absolut", "beefeater", "velho barreiro", "jack daniels", "pringles", "kuat")
        val asks = listOf("%s", "tem %s?", "boa noite, me vê %s", "vou querer %s", "quero 2 %s")
        for ((name, state) in screens) for ((known, product) in alike) for (other in missing) for (ask in asks) {
            val text = ask.format("$known $other")
            val shown = formatter.format(requireNotNull(reply(state, text).reply))
            val label = "$name: $text -> $shown"
            assertEquals(label, other in versions, shown.startsWith("😕 Não achei"))
            if (other !in versions) assertTrue(label, shown.startsWith("🤔 O mais próximo que temos é") || shown.startsWith("🤔 Não entendi bem. É uma dessas opções?"))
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
        for ((name, state) in screens) for (text in listOf("me vê uma tubaína da brahma", "tubaína da corona")) {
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
        "amei o gelo de coco", "o vinho tinto suave é maravilhoso", "essa heineken é top demais", "muito boa a corona", "gostei da vodka smirnoff",
        "melhor heineken da cidade", "obrigado, adorei a brahma", "que cerveja boa essa corona", "essa skol beats senses é viciante", "esse guaraná antarctica é o melhor",
    )
    private val reports = listOf("a skol chegou rapidinho", "a heineken veio quente", "não gostei da brahma", "a corona estava boa mas veio quente", "o carvão acendeu super rápido", "o motoboy entregou o red bull", "o guaraná antarctica deu dor de barriga", "a cachaça 51 vazou na sacola")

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

    /** Na dúvida é pedido. Cada produto, em cada jeito de pedir, em cada tela: nunca "não achei", nunca elogio, e o produto aparece. */
    @Test
    fun anOrderIsNeverSwallowedNorDenied() {
        val known = listOf(
            "skol" to "Skol", "brahma" to "Brahma", "stella" to "Stella Artois", "smirnoff" to "Vodka Smirnoff", "red label" to "Whisky Red Label",
            "cachaça 51" to "Cachaça 51", "coca" to "Coca-Cola", "red bull" to "Red Bull", "carvão" to "Carvão", "ruffles" to "Batata Ruffles queijo",
        )
        val ways = listOf(
            "%s parceiro", "%s irmão", "me vê uma %s patrão", "%s rapidão", "%s please", "%s voces entregam", "muito boa noite, %s", "muito bom dia, %s", "top demais, %s",
            "que bom, %s então", "que bom que tá aberto, %s", "gostei, me dá %s", "adorei, me passa %s", "adoro %s, me envia", "ótimo, %s", "perfeita, %s", "%s no ponto",
            "faltou %s", "o pessoal chegou aqui, %s", "a galera chegou, %s", "aqui é o joão que foi aí ontem, %s", "me deu vontade de tomar %s", "então ficou %s",
            "o churrasco começou, %s", "minha esposa preferiu %s", "minha mãe aprovou, %s", "o gelo derreteu, me arruma %s", "gostei da outra vez, manda %s",
            "%s véi", "%s bb", "%s dnv", "%s fazendo o favor", "prefiro %s", "aceito %s", "a %s voltou", "meu %s acabou",
            // Sem vírgula, como se escreve no WhatsApp.
            "muito boa noite %s", "que bom %s então", "que bom vocês abriram %s", "que maravilha %s gelada", "que delícia uma %s agora", "gostei do atendimento %s por favor",
            "adorei a loja %s gelada", "amei o atendimento %s lata", "recebi amigos aqui em casa %s", "recebi hoje %s", "recebi o salário hoje %s", "a corona chegou agora %s",
            "a corona tava boa agora %s", "adorei a corona e agora %s", "a galera chegou %s", "me deu vontade de tomar %s", "o churrasco começou %s",
        )
        for ((name, state) in screens) for ((said, product) in known) for (way in ways) {
            val text = way.format(said)
            val shown = formatter.format(requireNotNull(reply(state, text).reply))
            assertFalse("$name: $text -> $shown", "Não achei" in shown || "Que bom que gostou" in shown || "não entendi.*" in shown)
            assertTrue("$name: $text -> $shown", product in shown)
        }
        for ((said, product) in known) for (hello in listOf("opa véio, %s", "fala véio, %s", "e aí véio, %s", "oi veio, %s", "top demais, %s")) {
            assertTrue(hello.format(said), product in formatter.format(reply(start, hello.format(said)).reply!!))
        }
        for (hello in listOf("opa véio, brahma", "fala véio, corona", "oi véio, carvão")) assertTrue(hello, machine.requestsAProduct(hello, ctx))
    }

    @Test
    fun severalProductsInOneOrderAreNotMissing() {
        val pairs = listOf("Brahma" to "brahma", "Vodka Smirnoff" to "smirnoff", "Red Bull" to "red bull", "Carvão" to "carvão", "Stella Artois" to "stella")
        for ((name, state) in screens) for ((one, a) in pairs) for ((two, b) in pairs) if (one != two) {
            for (way in listOf("2 %s 1 %s", "%s + %s", "%s mais %s", "%s com %s", "%s e %s", "%s %s", "uma %s duas %s")) {
                val text = way.format(a, b)
                val shown = formatter.format(requireNotNull(reply(state, text).reply))
                assertFalse("$name: $text -> $shown", "Não achei" in shown)
                assertTrue("$name: $text -> $shown", one in shown && two in shown)
            }
        }
    }

    @Test
    fun aFlavorSoldAsAnOptionIsNotMissing() {
        val options = mapOf(
            "Fanta" to listOf("Laranja lata", "Uva lata"), "Suco Del Valle" to listOf("Uva 1 L", "Pêssego 1 L"), "Vinho Pérgola" to listOf("Tinto Suave 1 L", "Branco Seco 1 L"),
            "Água mineral" to listOf("Sem gás 500 ml", "Com gás 500 ml"), "Batata Ruffles" to listOf("Queijo", "Cebola"), "Cigarro Marlboro" to listOf("Vermelho", "Gold"),
            "Coca-Cola" to listOf("Lata", "Zero lata"),
        )
        val products = options.keys.mapIndexed { i, name -> Product("p$i", if (i == 2) "de" else "re", name, isAlcoholic = i == 2, sortOrder = i) }
        val variants = options.values.flatMapIndexed { i, labels -> labels.mapIndexed { n, label -> ProductVariant("v$i-$n", "p$i", label, 500L, null, sortOrder = n) } }
        val flavors = fixture.context(catalog = catalog.copy(products = products, variants = variants), customer = fixture.confirmedCustomer())
        val shows = OrderReplyFormatter(true, flavors.catalog)
        fun shown(text: String) = shows.format((machine.handle(menu, OrderInput(text), flavors) as OrderDecision.Reply).reply!!)
        for (text in listOf(
            "suco de uva geladinho", "água sem gás irmão", "água com gás", "fanta laranja irmão", "fanta uva parceiro", "vinho tinto suave parceiro", "batata ruffles queijo grande", "vinho tinto suave gostoso", "vinho muito bom",
            "maço de marlboro vermelho", "coca zero",
        )) assertFalse("$text -> ${shown(text)}", "Não achei" in shown(text))
        for (text in listOf("fanta maracujá", "suco de melancia", "vinho rosé")) assertTrue("$text -> ${shown(text)}", shown(text).startsWith("😕 Não achei exatamente"))
    }

    @Test
    fun askedInOtherWordsForWhatIsNotSold() {
        for (text in listOf("brahma 0.0", "corona 0,0", "malzbier brahma", "duplo malte brahma", "cerveja artesanal")) {
            for ((name, state) in screens) assertTrue("$name: $text", formatter.format(reply(state, text).reply!!).startsWith("😕 Não achei exatamente"))
        }
        for (text in listOf("cerveja amstel", "cerveja itaipava")) for ((name, state) in screens) {
            assertTrue("$name: $text", formatter.format(reply(state, text).reply!!).startsWith("🤔 Não entendi bem. É uma dessas opções?"))
        }
        for (text in listOf("absolut vodka", "beefeater gin")) assertTrue(text, "O mais próximo que temos" in formatter.format(reply(menu, text).reply!!))
        // Na tela da embalagem, outro sabor ou versão também é outro pedido; o mesmo nome repete a pergunta.
        val brahma = reply(menu, "brahma").next
        assertEquals(OrderStep.VARIANT, brahma.step)
        assertTrue(formatter.format(reply(brahma, "brahma zero").reply!!).startsWith("😕 Não achei exatamente"))
        assertFalse("Não achei" in formatter.format(reply(brahma, "brahma também").reply!!))
        val juice = reply(menu, "suco de uva").next
        assertTrue(formatter.format(reply(juice, "suco de maracujá").reply!!).startsWith("😕 Não achei exatamente"))
    }

    @Test
    fun didYouMeanIsOnlyForASlip() {
        for (text in listOf("quanto custa a brahma", "vou querer brahma", "coca também", "meu drink precisa de vodka smirnoff", "coca 350ml pra hoje", "red label uisque barato", "queria um suco de laranja pro café")) {
            val shown = formatter.format(reply(menu, text).reply!!)
            assertTrue("$text -> $shown", shown.startsWith("✅ Achei: "))
        }
    }

    /** Nunca se afirma que o produto comum serve para quem pediu sem álcool ou sem açúcar. */
    @Test
    fun askingWithoutAlcoholNeverFindsTheCommonOne() {
        for ((name, state) in screens) for (product in listOf("skol", "brahma", "heineken", "corona", "coca")) {
            for (way in listOf("%s 0 álcool", "%s 0% álcool", "%s 0%", "%s zero álcool", "%s que não tenha álcool", "%s sem álcool", "%s s/ álcool", "%s 0 açúcar", "%s que não tenha açúcar")) {
                val text = way.replace("%s", product)
                val shown = formatter.format(requireNotNull(reply(state, text).reply))
                // A loja tem a Heineken Zero: mostra a Zero ou não nega.
                if (product == "heineken" && ("Heineken Zero" in shown || shown.startsWith("🤔 Não entendi bem. É uma dessas opções?\n"))) continue
                assertTrue("$name: $text -> $shown", shown.startsWith("😕 Não achei"))
            }
        }
    }

    @Test
    fun aKindOfProductWithTalkAroundIsNotMissing() {
        for ((name, state) in screens) for (kind in listOf("gelo", "carvão", "água", "cerveja", "vodka", "vinho", "gin")) {
            for (way in listOf("%s véi", "%s bb", "%s dnv", "%s trincandooo", "%s a de sempre", "meu %s acabou", "meu %s acabou todo", "%s por favor", "tem %s aí", "muito boa noite %s")) {
                val shown = formatter.format(requireNotNull(reply(state, way.format(kind)).reply))
                assertFalse("$name: ${way.format(kind)} -> $shown", "Não achei" in shown || "Que bom que gostou" in shown || "não entendi.*" in shown)
            }
        }
        assertTrue("O mais próximo que temos é *Carvão*" in formatter.format(reply(menu, "carvão vegetal").reply!!))
    }

    /** Loja em que só alguns nomes trazem o tipo: "Cerveja Amstel" ao lado de "Skol". */
    private val mixed = fixture.context(
        catalog = catalogOf(
            "Skol" to "ce", "Brahma" to "ce", "Cerveja Amstel" to "ce", "Itaipava sem álcool" to "ce", "Vodka Smirnoff" to "de", "Whisky Red Label" to "de",
            "Coca-Cola" to "re", "Guaraná Antarctica" to "re", "Energético Red Bull" to "re", "Gelo de coco" to "ge", "Carvão" to "ge", "Açúcar União" to "pe",
        ),
        customer = fixture.confirmedCustomer(),
    )
    private val mixedFormatter = OrderReplyFormatter(true, mixed.catalog)
    private fun mixedReply(state: OrderConversationState, text: String) =
        mixedFormatter.format(requireNotNull((machine.handle(state, OrderInput(text), mixed) as OrderDecision.Reply).reply))

    @Test
    fun aKindShowsEveryProductOfItEvenWhenOnlyOneSaysTheKindInItsName() {
        for (way in listOf(
            "quero %s pro churrasco", "quanto ta a %s", "me vê uma %s patrão", "umas %s pra hoje", "%s mais barata", "muito boa noite %s", "%s troco pra 50", "%s pago no pix",
            "%s rapidinho", "%s não demora", "%s chegando aqui em 20 min", "adoro %s",
        )) {
            val shown = mixedReply(menu, way.format("cerveja"))
            for (beer in listOf("Skol", "Brahma", "Cerveja Amstel")) assertTrue("$way -> $shown", beer in shown)
            assertFalse("$way -> $shown", "Não achei" in shown || "quis dizer" in shown)
        }
        for (text in listOf("cerveja sem álcool parceiro", "cerveja sem álcool pra minha mulher", "cerveja itaipava sem álcool pra hoje", "tem açúcar irmão", "smirnoff e açúcar")) {
            assertFalse("$text -> ${mixedReply(menu, text)}", "Não achei" in mixedReply(menu, text))
        }
        assertFalse("Não achei" in mixedReply(menu, "energético red bull pra hoje"))
    }

    /** O tipo certo junto da marca certa, escrito em volta de um nome que não traz o tipo: a categoria da loja não desmente. */
    @Test
    fun theRightKindWithTheRightBrandIsNeverDenied() {
        val shop = fixture.context(
            catalog = catalogOf(
                "Red Bull" to "re", "Monster" to "re", "Gatorade" to "re", "Matte Leão" to "re", "Crystal" to "re", "Coca-Cola" to "re", "Chandon" to "de", "Red Label" to "de",
                "Smirnoff" to "de", "Tanqueray" to "de", "Velho Barreiro" to "de", "Batata Ruffles" to "pe", "Marlboro" to "pe", "Skol" to "ce", "Cerveja Amstel" to "ce",
                "Energético Baly" to "re", "Água de coco" to "re",
            ),
            customer = fixture.confirmedCustomer(),
        )
        val shows = OrderReplyFormatter(true, shop.catalog)
        val right = mapOf(
            "energético red bull" to "Red Bull", "energético monster" to "Monster", "isotônico gatorade" to "Gatorade", "chá matte leão" to "Matte Leão", "água crystal" to "Crystal",
            "refri coca" to "Coca-Cola", "refrigerante coca cola" to "Coca-Cola", "champanhe chandon" to "Chandon", "espumante chandon" to "Chandon", "whisky red label" to "Red Label",
            "vodka smirnoff" to "Smirnoff", "gin tanqueray" to "Tanqueray", "cachaça velho barreiro" to "Velho Barreiro", "pinga velho barreiro" to "Velho Barreiro",
            "salgadinho ruffles" to "Batata Ruffles", "cigarro marlboro" to "Marlboro", "cerveja skol" to "Skol", "breja skol" to "Skol", "energético baly" to "Energético Baly",
        )
        for ((name, state) in screens) for ((said, product) in right) for (way in listOf("%s", "quanto ta o %s", "me vê um %s aí", "2 %s", "%s parceiro", "%s pra hoje")) {
            val text = way.format(said)
            val shown = shows.format(requireNotNull((machine.handle(state, OrderInput(text), shop) as OrderDecision.Reply).reply))
            assertFalse("$name: $text -> $shown", "Não achei" in shown)
            assertTrue("$name: $text -> $shown", product in shown)
        }
    }

    /** O cadastro escreve "Sem Açúcar", "0,0%" ou "sem álcool"; o cliente escreve "zero". */
    @Test
    fun zeroIsTheSameHoweverTheStoreWroteIt() {
        val asks = listOf("%s", "tem %s", "2 %s", "%s gelada", "me vê uma %s aí", "%s pra hoje")
        fun shown(names: List<String>, text: String): List<String> {
            val shop = fixture.context(catalog = catalogOf(*names.map { it to if ("Coca" in it) "re" else "ce" }.toTypedArray()), customer = fixture.confirmedCustomer())
            return screens.map { (_, state) -> OrderReplyFormatter(true, shop.catalog).format(requireNotNull((machine.handle(state, OrderInput(text), shop) as OrderDecision.Reply).reply)) }
        }
        val beers = listOf("Heineken", "Brahma", "Itaipava")
        val sold = mapOf("coca" to listOf("Coca-Cola 2 L", "Coca-Cola Sem Açúcar 2 L"), "heineken" to beers + "Heineken 0,0% lata 350 ml", "brahma" to beers + "Brahma 0,0% lata 350 ml", "itaipava" to beers + "Itaipava sem álcool")
        val notSold = mapOf("coca" to listOf("Coca-Cola 2 L"), "heineken" to beers + "Itaipava 0,0%", "brahma" to beers, "itaipava" to beers + "Itaipava 5,0% lata")
        for ((brand, names) in sold) for (zero in listOf("$brand zero", "$brand 0.0", "$brand 0%")) for (ask in asks) for (screen in shown(names, ask.format(zero))) {
            assertFalse("${ask.format(zero)} $names -> $screen", "Não achei" in screen)
        }
        for ((brand, names) in notSold) for (ask in asks) for (screen in shown(names, ask.format("$brand zero"))) {
            assertTrue("${ask.format("$brand zero")} $names -> $screen", "Não achei" in screen)
        }
    }

    /** Loja com muitas cervejas: a zero vem depois das que cabem na lista e mesmo assim é ela a resposta. */
    @Test
    fun theZeroIsFoundAmongManyBeers() {
        val common = listOf("Skol lata 350 ml", "Brahma lata 350 ml", "Budweiser", "Stella Artois", "Heineken long neck 330 ml", "Amstel", "Corona", "Antarctica Sub Zero lata 350 ml", "Skol Beats Zero Açúcar").map { it to "ce" }
        val sodas = listOf("Coca-Cola lata 350 ml", "Coca-Cola 600 ml", "Coca-Cola 1 L", "Coca-Cola 1,5 L", "Coca-Cola 2 L", "Guaraná Antarctica 2 L", "Fanta Laranja 2 L", "Fanta Uva 2 L", "Sprite 2 L", "Água sem gás 500 ml").map { it to "re" }
        fun check(products: List<Pair<String, String>>, texts: List<String>, wanted: String?) {
            val shop = fixture.context(catalog = catalogOf(*products.toTypedArray()), customer = fixture.confirmedCustomer())
            for ((name, state) in screens) for (text in texts) {
                val said = OrderReplyFormatter(true, shop.catalog).format(requireNotNull((machine.handle(state, OrderInput(text), shop) as OrderDecision.Reply).reply))
                assertEquals("$name $wanted: $text -> $said", wanted == null, "Não achei" in said)
                if (wanted != null) assertTrue("$name $wanted: $text -> $said", wanted in said)
                assertFalse("$name $wanted: $text -> $said", Regex("(Achei:|quis dizer|temos é) \\*(Antarctica Sub|Skol Beats)").containsMatchIn(said))
            }
        }
        val beer = listOf("cerveja zero", "tem cerveja zero", "me vê uma cerveja zero", "cerveja zero gelada", "cerveja zero álcool", "cerveja 0,0", "cerveja 0 álcool", "CERVEJA ZERO ÁLCOOL", "estou dirigindo quero cerveja zero álcool", "cerveja zero pra hoje")
        for (zero in listOf("Heineken 0,0% lata 350 ml", "Itaipava sem álcool", "Budweiser Zero")) check(common + (zero to "ce") + sodas, beer, zero)
        check(common + sodas, beer, null)
        val soda = listOf("refrigerante zero", "tem refri zero", "refrigerante zero açúcar", "coca zero", "coca zero açúcar", "coca zero pra hoje", "quanto custa coca zero")
        for (zero in listOf("Coca-Cola Sem Açúcar 2 L", "Coca-Cola Zero", "Coca-Cola Zero Açúcar lata 350 ml")) check(common + sodas + (zero to "re"), soda, zero)
        check(common.dropLast(1) + sodas, soda, null)
    }

    /** A Sub Zero tem álcool: quem pede zero não pode recebê-la como resposta, com ou sem uma cerveja sem álcool à venda. */
    @Test
    fun subZeroIsNotAlcoholFree() {
        val beers = listOf("Antarctica Sub Zero lata 350 ml", "Skol lata 350 ml", "Antarctica lata 350 ml")
        for (names in listOf(beers, beers + "Skol Beats Zero Açúcar", beers + "Heineken 0,0% lata 350 ml")) {
            val shop = fixture.context(catalog = catalogOf(*names.map { it to "ce" }.toTypedArray()), customer = fixture.confirmedCustomer())
            fun shown(state: OrderConversationState, text: String) =
                OrderReplyFormatter(true, shop.catalog).format(requireNotNull((machine.handle(state, OrderInput(text), shop) as OrderDecision.Reply).reply))
            for ((name, state) in screens) {
                for (text in listOf("cerveja zero álcool", "sou gestante quero cerveja zero álcool", "cerveja com zero álcool", "antarctica zero álcool", "antarctica 0.0", "antarctica zero", "cerveja zero", "antarctica 0 álcool")) {
                    // Com um "Zero Açúcar" à venda, só "zero" é ambíguo; "zero álcool" não.
                    if ("Skol Beats Zero Açúcar" in names && "álcool" !in text) continue
                    val said = shown(state, text)
                    val offered = Regex("(Achei:|quis dizer|mais próximo que temos é) \\*([^*]+)\\*").find(said)?.groupValues?.get(2)
                    assertTrue("$name $names: $text -> $said", offered == null || offered.startsWith("Heineken 0,0%"))
                    if ("antarctica" in text) assertTrue("$name: $text -> $said", "Não achei" in said)
                }
                for (text in listOf("antarctica sub zero", "sub zero", "tem subzero?", "2 sub-zero")) assertTrue("$name: $text -> ${shown(state, text)}", "Achei: *Antarctica Sub Zero" in shown(state, text))
            }
        }
    }

    @Test
    fun theSizeInTheNameIsNotPartOfIt() {
        val shop = fixture.context(catalog = catalogOf("Carvão 3 kg" to "ge", "Gelo de coco 200 g" to "ge", "Coca-Cola 1,5 L" to "re", "Skol lata 350 ml" to "ce", "Cachaça 51 965 ml" to "de", "Licor 43 700 ml" to "de"), customer = fixture.confirmedCustomer())
        fun shown(state: OrderConversationState, text: String) =
            OrderReplyFormatter(true, shop.catalog).format(requireNotNull((machine.handle(state, OrderInput(text), shop) as OrderDecision.Reply).reply))
        for ((name, state) in screens) {
            for (text in listOf("carvão rapaz", "carvão a pronta entrega", "carvão urgentíssimo", "3 carvão rapaz", "coca rapaz", "skol rapaz", "2 skol rapaz")) {
                assertFalse("$name: $text -> ${shown(state, text)}", "Não achei" in shown(state, text))
            }
            for (text in listOf("coca 2 l zero", "coca zero 2 l", "skol 350 ml zero", "cachaça velho barreiro", "cachaça 29", "licor 41")) {
                assertFalse("$name: $text -> ${shown(state, text)}", "Achei:" in shown(state, text))
            }
        }
    }

    /** Todo nome que o cadastro oferece pronto ao lojista tem de ser achado do jeito que o cliente escreve, também com o tipo na frente. */
    @Test
    fun noProductTheAppSuggestsIsDenied() {
        val kinds = mapOf(
            "CERVEJA_LATA" to "cerveja", "CERVEJA_LONG_NECK" to "cerveja", "CERVEJA_GARRAFA" to "cerveja", "CHOPP" to "chopp", "VODKA" to "vodka", "CACHACA" to "cachaça", "WHISKY" to "whisky",
            "GIN" to "gin", "RUM" to "rum", "TEQUILA" to "tequila", "CONHAQUE" to "conhaque", "LICOR" to "licor", "VINHO" to "vinho", "ESPUMANTE" to "espumante", "ENERGETICO" to "energético",
            "REFRIGERANTE" to "refrigerante", "ISOTONICO" to "isotônico",
        )
        val size = Regex("(?i)\\s*\\b(lata|latão|long neck|garrafa|litrão|retornável|pet|fardo|\\d+([.,]\\d+)?\\s?(ml|l|kg|g|un|unidades))\\b\\.?")
        val all = ProductSuggestions.ALL.map { it.name to it.kind.name }
        val denied = mutableListOf<String>()
        for ((name, kind) in all) {
            val shop = fixture.context(catalog = catalogOf(name to "re", "Skol" to "ce", "Crystal" to "re"), customer = fixture.confirmedCustomer())
            val short = size.replace(name, "").trim()
            val asks = listOfNotNull(name, short, kinds[kind]?.takeIf { it !in name.lowercase() }?.let { "$it $short" })
            for (text in asks.filter { it.isNotBlank() }) {
                val shown = OrderReplyFormatter(true, shop.catalog).format(requireNotNull((machine.handle(menu, OrderInput(text), shop) as OrderDecision.Reply).reply))
                if ("Não achei" in shown) denied += "$name | $text -> ${shown.take(110)}"
            }
        }
        assertTrue("negados ${denied.size} de ${all.size}:\n" + denied.joinToString("\n"), denied.isEmpty())
    }

    @Test
    fun foundIsOnlySaidWhenNothingContradictsIt() {
        val shop = fixture.context(catalog = catalogOf("Antarctica Sub Zero lata 350 ml" to "ce", "Skol" to "ce", "Brahma" to "ce", "Coca-Cola 2 L" to "re", "Smirnoff" to "de", "Batata Ruffles" to "pe"), customer = fixture.confirmedCustomer())
        fun shown(state: OrderConversationState, text: String) = OrderReplyFormatter(true, shop.catalog).format(requireNotNull((machine.handle(state, OrderInput(text), shop) as OrderDecision.Reply).reply))
        for ((name, state) in screens) {
            for (text in listOf("guaraná antarctica", "boa noite quero pedir guaraná antarctica", "refrigerante guaraná antarctica", "beleza água", "500 ml de água", "brahma 0", "skol 0")) {
                assertFalse("$name: $text -> ${shown(state, text)}", "Achei:" in shown(state, text))
            }
            for (text in listOf("skol", "cerveja skol", "breja brahma", "vodka smirnoff", "salgadinho ruffles", "refri coca", "2 coca", "me vê uma brahma aí", "sub zero")) {
                assertFalse("$name: $text -> ${shown(state, text)}", "Não achei" in shown(state, text))
            }
            for (text in listOf("skol", "cerveja skol", "vodka smirnoff", "refri coca", "2 coca", "sub zero")) assertTrue("$name: $text -> ${shown(state, text)}", "Achei:" in shown(state, text))
        }
    }

    private fun shownIn(vararg products: Pair<String, String>): (OrderConversationState, String) -> String {
        val shop = fixture.context(catalog = catalogOf(*products), customer = fixture.confirmedCustomer())
        return { state, text -> OrderReplyFormatter(true, shop.catalog).format(requireNotNull((machine.handle(state, OrderInput(text), shop) as OrderDecision.Reply).reply)) }
    }

    private val waysOfNoAlcohol = listOf("cerveja sem álcool", "cerveja s/ alcool", "cerveja não alcoólica", "cerveja nao alcoolica", "cerveja livre de álcool", "cerveja que não tenha álcool", "cerveja 0,5% de álcool")

    /** Propriedade: pedido sem álcool, dito de qualquer jeito, nunca recebe cerveja comum; acha a sem álcool quando há. */
    @Test
    fun everyWayOfAskingWithoutAlcoholMeansTheSame() {
        val common = listOf("Skol", "Brahma", "Budweiser", "Stella Artois", "Amstel", "Corona").map { it to "ce" }
        val none = shownIn(*common.toTypedArray())
        val written = shownIn(*(common + ("Itaipava sem álcool" to "ce")).toTypedArray())
        val percent = shownIn(*(common + ("Heineken 0,0% long neck" to "ce")).toTypedArray())
        val zero = shownIn(*(common + ("Heineken Zero" to "ce")).toTypedArray())
        for ((name, state) in screens) for (text in waysOfNoAlcohol) {
            assertTrue("$name: $text -> ${none(state, text)}", none(state, text).startsWith("😕 Não achei"))
            assertTrue("$name: $text -> ${written(state, text)}", "Achei: *Itaipava sem álcool*" in written(state, text))
            assertTrue("$name: $text -> ${percent(state, text)}", "Achei: *Heineken 0,0% long neck*" in percent(state, text))
            // "Zero" no nome não prova que é sem álcool: não garante nem nega.
            assertFalse("$name: $text -> ${zero(state, text)}", "Achei:" in zero(state, text) || "Não achei" in zero(state, text))
            // Na lista de cervejas, o "não achei" vem por cima da tela em que o cliente já está.
            for (shop in listOf(none, written, percent, zero)) if (shop != none || name != "produtos") for ((beer, _) in common) assertFalse("$name: $text -> $beer", "🍺 $beer — a partir" in shop(state, text))
        }
        for ((name, state) in screens) for (text in listOf("skol 0,5% de álcool", "0 skol", "skol cero")) assertTrue("$name: $text -> ${zero(state, text)}", zero(state, text).startsWith("😕 Não achei"))
    }

    @Test
    fun aBrandTheStoreLacksIsNeverAnsweredWithFound() {
        val shown = shownIn("Skol" to "ce", "Original" to "ce", "Heineken" to "ce", "Água tônica" to "re", "Coca-Cola" to "re")
        val mineral = shownIn("Skol" to "ce", "Água mineral" to "re", "Gelo de coco" to "ge")
        for ((name, state) in screens) for (text in listOf("água de coco", "água de coco parceiro", "água tônica")) assertFalse("$name: $text -> ${mineral(state, text)}", "Achei:" in mineral(state, text))
        for ((name, state) in screens) {
            for (text in listOf("tanqueray original", "smirnoff original", "amstel ou skol", "3 pepsi 2 skol", "eisenbahn heineken", "água", "500 ml de água", "heineken puro malte")) {
                val reply = shown(state, text)
                assertFalse("$name: $text -> $reply", "Achei:" in reply || "Não achei" in reply)
            }
            for (text in listOf("skol", "quero 3 skol", "cadê a skol", "original", "água tônica")) assertTrue("$name: $text -> ${shown(state, text)}", "Achei:" in shown(state, text))
        }
    }

    /** O cliente falou de algo que a loja tem, mesmo que a busca não ache a frase inteira. */
    @Test
    fun whatTheStoreMaySellIsNotDenied() {
        val shown = shownIn("Skol" to "ce", "Heineken" to "ce", "Heineken Zero" to "ce", "Antarctica Sub Zero lata 350 ml" to "ce", "Smirnoff" to "de", "Coca-Cola" to "re", "Carvão" to "ge")
        for ((name, state) in screens) {
            for (text in listOf("skol e coca sem açúcar", "coca sem açúcar e carvão", "heineken sem ser a zero", "sub zero é sem álcool?", "vodka", "sub zeru", "sub zerro", "uma sub", "sem skol não rola", "puro malte")) {
                assertFalse("$name: $text -> ${shown(state, text)}", "Não achei" in shown(state, text))
            }
            for (text in listOf("sub zeru", "sub zerro", "sub sero", "uma sub")) assertTrue("$name: $text -> ${shown(state, text)}", "Antarctica Sub Zero" in shown(state, text))
            // Sem pista de que a loja tem, continua dizendo que não achou.
            for (text in listOf("whisky", "vodka absolut sem glúten", "skol sem glúten", "coca sem açúcar", "gin")) assertTrue("$name: $text -> ${shown(state, text)}", shown(state, text).startsWith("😕 Não achei"))
        }
    }

    /** A Coca Zero não garante "sem açúcar" pelo nome, mas negar seria pior. Bebida com álcool "zero açúcar" não conta. */
    @Test
    fun withoutSugarIsNotDeniedWhenThereIsAZero() {
        val zero = shownIn("Coca-Cola 2 L" to "re", "Coca-Cola Zero 2 L" to "re", "Skol" to "ce")
        val beats = shownIn("Coca-Cola 2 L" to "re", "Skol Beats Zero Açúcar" to "ce", "Heineken Zero" to "ce")
        for ((name, state) in screens) for (text in listOf("coca sem açúcar", "coca-cola s/ açúcar", "refrigerante sem açúcar")) {
            assertFalse("$name: $text -> ${zero(state, text)}", "Achei:" in zero(state, text) || "Não achei" in zero(state, text))
            assertTrue("$name: $text -> ${beats(state, text)}", beats(state, text).startsWith("😕 Não achei"))
        }
    }

    /** A trava olha o cardápio inteiro, não só os cinco parecidos, e não confunde "coco" com "coca" nem "com gás" com "sem gás". */
    @Test
    fun someProductServesLooksAtTheWholeMenu() {
        val beers = listOf("Skol", "Brahma", "Budweiser", "Stella Artois", "Amstel", "Corona").map { it to "ce" }
        val shop = fixture.context(catalog = catalogOf(*(beers + listOf("Heineken 0,0% lata" to "ce", "Água sem gás 500 ml" to "re", "Coca-Cola 2 L" to "re", "Red Bull" to "re")).toTypedArray()), customer = fixture.confirmedCustomer())
        for (text in listOf("cerveja zero pra gestante", "cerveja 0,0", "cerveja zero álcool", "água s/ gás", "coca 2 litros", "heineken zero")) assertTrue(text, someProductServes(text, shop))
        for (text in listOf("água de coco", "água com gás", "coca zero", "skol zero", "coca zero açúcar", "suco de uva", "cerveja zero açúcar", "opa")) assertFalse(text, someProductServes(text, shop))
    }

    @Test
    fun theOnlyThingAlikeBeingTheFlavorIsNotFound() {
        val shop = fixture.context(catalog = catalogOf("Fanta Uva 2 L" to "re", "Fanta Laranja 2 L" to "re", "Red Bull Melancia" to "re", "Skol" to "ce"), customer = fixture.confirmedCustomer())
        for ((name, state) in screens) for (text in listOf("suco de uva", "suco de laranja", "vinho de uva", "gin melancia", "tem suco de uva?")) {
            val shown = OrderReplyFormatter(true, shop.catalog).format(requireNotNull((machine.handle(state, OrderInput(text), shop) as OrderDecision.Reply).reply))
            assertFalse("$name: $text -> $shown", "Achei:" in shown || "quis dizer" in shown)
        }
    }

    @Test
    fun theOtherBrandIsNeverFound() {
        for (text in listOf("pepsi cola", "white label", "blue label", "green label", "johnnie walker blue label", "cerveja antarctica", "soda antarctica", "cerveja da antarctica", "tônica antarctica", "tubaína antarctica")) {
            for ((name, state) in screens) for (shown in listOf(formatter.format(reply(state, text).reply!!), mixedReply(state, text))) {
                assertFalse("$name: $text -> $shown", "Achei:" in shown || "quis dizer" in shown)
            }
        }
    }

    @Test
    fun closingAfterAPraiseIsNotAPraise() {
        for (text in listOf("muito bom, só isso", "gostei, finalizar")) assertFalse(text, "Que bom que gostou" in formatter.format(reply(cart, text).reply!!))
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
