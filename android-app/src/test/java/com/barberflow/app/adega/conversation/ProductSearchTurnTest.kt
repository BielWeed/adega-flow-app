package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.Temperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** O cliente escreve o nome do produto em vez do número (0.4.56). */
class ProductSearchTurnTest {
    private var keys = 0
    private val machine = OrderStateMachine { "busca-${++keys}" }
    private val fx = AdegaTestFixture
    private val formatter = OrderReplyFormatter(withEmojis = false)

    private val menu = OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k")
    private val categories = reply(menu, "1").next
    private val cart = listOf(toCartLine(fx.catalog.offer("p-gelo-coco", "v-gelo-coco-1kg", Temperature.NONE)!!, quantity = 2))
    private val inCart = openCart(menu, cart, fx.context(), feedback = "").next

    private fun reply(state: OrderConversationState, text: String, ctx: OrderTurnContext = fx.context()) =
        machine.handle(state, OrderInput(text), ctx) as OrderDecision.Reply

    private fun text(decision: OrderDecision.Reply) = formatter.format(decision.reply!!)

    private fun assertSays(decision: OrderDecision.Reply, vararg parts: String) {
        val said = text(decision)
        for (part in parts) assertTrue("faltou \"$part\" em:\n$said", part in said)
    }

    private fun withProducts(change: (Product) -> Product) =
        fx.context(catalog = fx.catalog.copy(products = fx.catalog.products.map(change)))

    @Test
    fun `main menu invites to write and the numbers keep their meaning`() {
        val said = text(reply(OrderConversationState(step = OrderStep.START, orderKey = "k"), "oi"))
        assertTrue(said, "O que você deseja?" in said && "*Ver produtos*" in said && "escreva o produto que você quer" in said)
        assertEquals(OrderStep.CATEGORY, categories.step)
        assertEquals(OrderStep.HANDOFF, reply(menu, "4").next.step)
    }

    @Test
    fun `a product with choices asks which one and nothing enters the cart before the number`() {
        val found = reply(menu, "carvao")
        assertSays(found, "Achei: *Carvão*. É esse?", "Ver outros produtos")
        assertEquals(OrderStep.PRODUCT, found.next.step)
        assertTrue(found.next.cart.isEmpty())
        val quantity = reply(found.next, "1")
        assertEquals(OrderStep.QUANTITY, quantity.next.step)
        assertEquals("p-carvao", quantity.next.selectedProductId)
        assertEquals("p-carvao", reply(quantity.next, "2").next.cart.single().productId)

        val typo = reply(menu, "brhama")
        assertSays(typo, "Você quis dizer *Brahma*?")
    }

    /** O "zero" da Antarctica Sub Zero é a marca, e ela tem álcool. */
    @Test
    fun `sub zero is found by its name and never answers who asked for a zero beer`() {
        for (stored in listOf("Antarctica Sub Zero", "Antarctica Sub-Zero", "Antarctica Subzero")) {
            fun shop(vararg others: String) = fx.context(
                catalog = CatalogSnapshot(
                    fx.catalog.categories,
                    (listOf(stored) + others).mapIndexed { i, name -> Product("b$i", fx.catalog.products.first { it.id == "p-brahma" }.categoryId, name, isAlcoholic = true, sortOrder = i) },
                    (0..others.size).map { ProductVariant("bv$it", "b$it", "Lata 350 ml", 500L, null) },
                ),
            )
            val alone = shop("Skol")
            for (asked in listOf("sub zero", "subzero", "sub-zero", "sub.zero", "sub 0", "uma sub", "sub zeru", "sub zerro", "sup zero", "antarctica sub zero", "tem sub zero gelada?")) {
                val said = text(reply(menu, asked, alone))
                assertTrue("$stored: $asked -> $said", stored in said)
                assertFalse("$stored: $asked -> $said", "Não achei" in said || "Skol" in said)
            }
            for (asked in listOf("cerveja zero", "zero", "cerveja zero álcool")) {
                val said = text(reply(menu, asked, alone))
                assertFalse("$stored: $asked -> $said", "Achei:" in said || "quis dizer" in said)
            }
            val withZero = shop("Skol", "Heineken Zero")
            for (asked in listOf("cerveja zero", "zero", "heineken zero")) {
                val said = text(reply(menu, asked, withZero))
                assertTrue("$stored: $asked -> $said", "Heineken Zero" in said)
                assertFalse("$stored: $asked -> $said", stored in said)
            }
        }
    }

    /** Pedido de zero nunca recebe "Achei" de cerveja com álcool, seja qual for a combinação da loja. */
    @Test
    fun `a zero beer request is never answered with a found alcoholic beer`() {
        val beers = fx.catalog.products.first { it.id == "p-brahma" }.categoryId
        fun shop(names: List<String>) = fx.context(
            catalog = CatalogSnapshot(
                fx.catalog.categories,
                names.mapIndexed { i, name -> Product("b$i", beers, name, isAlcoholic = true, sortOrder = i) },
                names.indices.flatMap { listOf(ProductVariant("bv$it", "b$it", "Lata", 500L, null), ProductVariant("bw$it", "b$it", "Fardo", 5_000L, null)) },
            ),
        )
        val sub = "Antarctica Sub Zero lata 350 ml"
        val beats = "Skol Beats Zero Açúcar 269 ml"
        val real = "Heineken 0,0% long neck 330 ml"
        val common = listOf("Skol lata 350 ml", "Brahma", "Budweiser", "Stella Artois", "Amstel", "Corona")
        val asks = listOf("cerveja zero", "me vê uma cerveja zero", "cerveja zero gelada", "quais cervejas zero vocês têm", "cerveja zero álcool", "cerveja sem álcool", "zero", "breja zero")
        for (others in listOf(emptyList(), common)) for (stored in listOf(listOf(sub), listOf(sub, beats), listOf(beats))) for (asked in asks) {
            val said = text(reply(menu, asked, shop(others + stored)))
            assertFalse("$stored $others: $asked -> $said", "Achei:" in said || "Temos mais de um" in said)
        }
        for (others in listOf(emptyList(), common)) for (stored in listOf(listOf(beats, real), listOf(sub, beats, real))) for (asked in asks - "breja zero") {
            val said = text(reply(menu, asked, shop(others + stored)))
            assertTrue("$stored $others: $asked -> $said", real in said)
            assertFalse("$stored $others: $asked -> $said", "Achei: *$beats*" in said || "Achei: *$sub*" in said)
        }
        // "0% açúcar" não é "0,0%": continua sem prova de que não tem álcool.
        for (sugar in listOf("Skol Beats 0% Açúcar 269 ml", "Skol Beats 0,0% de açúcar 269 ml", "Brahma 0% Glúten", "Michelob 0% carb", "Beats Açúcar 0%", "Cerveja Zero Açúcar 269 ml")) for (asked in asks) {
            val said = text(reply(menu, asked, shop(common + sugar)))
            assertFalse("$sugar: $asked -> $said", "Achei:" in said)
        }
        // A Beats continua achada por quem a pede.
        for (asked in listOf("skol beats zero açúcar", "skol beats zero", "beats zero", "skol beats", "beats", "beats zero açúcar")) {
            val said = text(reply(menu, asked, shop(common + listOf(sub, beats, real))))
            assertTrue("$asked -> $said", "Achei: *$beats*" in said)
        }
        // "0,0%" escrito só na embalagem, e frase no limite de tamanho.
        val packed = fx.context(
            catalog = CatalogSnapshot(
                fx.catalog.categories,
                listOf(Product("h", beers, "Heineken", isAlcoholic = true, sortOrder = 0)),
                listOf(ProductVariant("h1", "h", "Long neck", 500L, null), ProductVariant("h2", "h", "0,0% long neck", 600L, null)),
            ),
        )
        for (asked in listOf("0,0%", "heineken 0,0%", "heineken zero")) assertTrue(asked, "Achei: *Heineken*" in text(reply(menu, asked, packed)))
        assertTrue(real in text(reply(menu, "oi, vocês têm heineken 0,0% long neck pra entregar hoje aqui", shop(common + listOf(beats, real)))))
        for (asked in listOf("heineken 0,0%", "heineken 0.0", "heineken zero", "heineken 0")) assertTrue(asked, "Achei: *$real*" in text(reply(menu, asked, shop(common + listOf(sub, beats, real)))))
    }

    @Test
    fun `temperature and packaging of the found product come in the same answer`() {
        val bigger = CatalogSnapshot(
            fx.catalog.categories,
            fx.catalog.products,
            fx.catalog.variants + ProductVariant("v-brahma-lata", "p-brahma", "Lata 350 ml", 399L, 449L),
        )
        val ctx = fx.context(catalog = bigger)
        val found = reply(menu, "quero uma brahma bem gelada", ctx)
        assertEquals(OrderStep.PRODUCT, reply(menu, "brahma").next.step)
        assertEquals(OrderStep.VARIANT, found.next.step)
        assertSays(found, "*Brahma*", "Lata 350 ml")
        // Mandar o mesmo nome de novo não é escolha: a pergunta volta. Mandar outro nome troca o produto.
        assertEquals(found.next.menu, reply(found.next, "brahma", ctx).next.menu)
        assertEquals("p-carvao", (reply(found.next, "carvão", ctx).next.menu.first()).removePrefix("prod:"))
        assertEquals(OrderStep.VARIANT, reply(found.next, "xpto", ctx).next.step)
    }

    @Test
    fun `a type opens the whole list and a right name with several products asks which`() {
        val beers = reply(menu, "serveja")
        assertEquals(listOf("prod:p-heineken", "prod:p-brahma", "prod:p-skol-litrao", "prod:p-heineken-ln", "back"), beers.next.menu)
        assertSays(beers, "*Cervejas*")
        val heineken = reply(categories, "heineken")
        assertEquals(listOf("prod:p-heineken", "prod:p-heineken-ln", "back"), heineken.next.menu)
        assertSays(heineken, "Temos mais de um. Qual você quer?")
        // Voltar da quantidade cai na mesma busca.
        val quantity = reply(heineken.next, "2")
        assertEquals(OrderStep.QUANTITY, quantity.next.step)
        assertEquals(heineken.next.menu, reply(quantity.next, "voltar").next.menu)
        assertEquals(OrderStep.CATEGORY, reply(heineken.next, "3").next.step)
    }

    @Test
    fun `doubt asks and unknown shows the catalog without counting as a wrong answer`() {
        assertSays(reply(menu, "gelo barato"), "É uma dessas opções?")
        val unknown = reply(menu, "chopp de vinho")
        assertSays(unknown, "Não achei esse produto", "Escolha uma categoria")
        assertFalse("não repete o que o cliente escreveu", "vinho" in text(unknown))
        assertEquals(0, unknown.next.invalidCount)
        // Quem já está numa lista continua nela, com os mesmos números.
        val list = reply(menu, "heineken").next
        val still = reply(list, "xpto")
        assertSays(still, "Não achei esse produto", "Heineken Long Neck")
        assertEquals(list.menu, still.next.menu)
        assertFalse(still.menuRebuilt)
        // Número fora da lista continua sendo "não entendi"; saudação tem resposta própria (SmallTalkTest).
        assertEquals(0, reply(menu, "bom dia").next.invalidCount)
        assertEquals(1, reply(menu, "7").next.invalidCount)
        assertEquals(1, reply(menu, "77").next.invalidCount)
        // Número que alguma lista usa nunca é procurado, mesmo com produto que o traz no nome.
        val twelve = withProducts { if (it.id == "p-carvao") it.copy(name = "Carvão 12") else it }
        for (number in listOf("10", "11", "12")) assertEquals(1, reply(menu, number, twelve).next.invalidCount)
        assertEquals(OrderStep.CATEGORY, reply(menu, "quero ver os produtos").next.step)
    }

    @Test
    fun `names keep working where only packaging or temperature is missing`() {
        // Uma embalagem, gelada e natural.
        val bigger = fx.catalog.copy(variants = fx.catalog.variants + ProductVariant("v-brahma-lata", "p-brahma", "Lata 350 ml", 399L, 449L))
        val ctx = fx.context(catalog = bigger)
        val temperature = openTemperatures(menu, ctx, "p-heineken", "v-heineken-fardo").next
        val variants = openVariants(menu, ctx, productId = "p-brahma", page = 0).next
        assertEquals(OrderStep.TEMPERATURE, temperature.step)
        assertEquals(OrderStep.VARIANT, variants.step)
        for (screen in listOf(temperature, variants)) {
            val ownName = if (screen === temperature) "unidade" else "brahma"
            assertEquals("p-carvao", reply(screen, "carvão", ctx).next.menu.first().removePrefix("prod:"))
            var state = screen
            for (word in listOf("itaipava", "amstel", "antartica")) {
                val unknown = reply(state, word, ctx)
                assertSays(unknown, "Não achei esse produto")
                state = unknown.next
                assertEquals(screen.step, state.step)
                assertEquals(screen.menu, state.menu)
                assertEquals(0, state.invalidCount)
            }
            for (word in listOf("sim", "caixa", ownName)) {
                val same = reply(screen, word, ctx)
                assertEquals(word, screen.step, same.next.step)
                assertEquals(word, screen.menu, same.next.menu)
                assertEquals(word, 0, same.next.invalidCount)
            }
        }
    }

    @Test
    fun `cold or natural can be written with the word of the option`() {
        val screen = openTemperatures(menu, fx.context(), "p-heineken", "v-heineken-fardo").next
        for ((word, wanted) in listOf("gelada" to Temperature.COLD, "Gelada!" to Temperature.COLD, "natural" to Temperature.NATURAL, "quero gelada" to Temperature.COLD)) {
            val chosen = reply(screen, word).next
            assertEquals(word, OrderStep.QUANTITY, chosen.step)
            assertEquals(word, wanted, chosen.selectedTemperature)
        }
        for (word in listOf("gelada ou natural", "não quero gelada", "12")) {
            assertEquals(word, OrderStep.TEMPERATURE, reply(screen, word).next.step)
        }
        assertEquals(0, reply(screen, "gelada ou natural").next.invalidCount)
    }

    @Test
    fun `an amount without a name is never a search`() {
        val soda = Product(id = "p-coca", categoryId = "cat-refris", name = "Coca-Cola", isAlcoholic = false, temperatureApplies = false)
        val ctx = fx.context(
            catalog = fx.catalog.copy(
                products = fx.catalog.products + soda,
                variants = fx.catalog.variants + ProductVariant("v-coca-2l", "p-coca", "2 L", 1200L, null),
            ),
        )
        val amounts = listOf("quero 2", "2 geladas", "quero 2 geladas", "2 bem geladas", "duas geladas", "quero 2 latas", "1 fardo")
        val temperature = openTemperatures(menu, ctx, "p-heineken", "v-heineken-fardo").next
        for (text in amounts) {
            val onScreen = reply(temperature, text, ctx).next
            // "Geladas" escolhe a gelada, e a quantidade ainda é perguntada.
            assertEquals(text, if ("geladas" in text) OrderStep.QUANTITY else OrderStep.TEMPERATURE, onScreen.step)
            assertTrue(text, onScreen.cart.isEmpty())
            assertEquals(text, "p-heineken", onScreen.selectedProductId)
            assertEquals(text, 0, onScreen.invalidCount)
            val onMenu = reply(menu, text, ctx).next
            assertEquals(text, OrderStep.MAIN_MENU, onMenu.step)
            assertEquals(text, 1, onMenu.invalidCount)
        }
        // Tamanho e nome continuam achando.
        for (text in listOf("2 l", "coca 2 l", "2 coca", "quero 2 cocas")) {
            assertTrue(text, "prod:p-coca" in reply(menu, text, ctx).next.menu)
        }
    }

    @Test
    fun `text without words is still an error on the packaging and temperature screens`() {
        var state = openTemperatures(menu, fx.context(), "p-heineken", "v-heineken-fardo").next
        for (text in listOf("???", "...")) state = reply(state, text).next
        assertEquals(OrderStep.TEMPERATURE, state.step)
        assertEquals(2, state.invalidCount)
        assertEquals(OrderStep.HANDOFF, reply(state, "???").next.step)
    }

    /** "Açúcar" está numa embalagem de outro produto, e nem por isso é tamanho. */
    @Test
    fun `two things to avoid never offer a product that has one of them`() {
        val malt = Product(id = "p-malz", categoryId = "cat-cervejas", name = "Malzbier", description = "Sem álcool, contém açúcar", isAlcoholic = false, temperatureApplies = false)
        val soda = Product(id = "p-guarana", categoryId = "cat-refris", name = "Guaraná", isAlcoholic = false, temperatureApplies = false)
        val maltOnly = fx.catalog.copy(
            products = fx.catalog.products + malt,
            variants = fx.catalog.variants + ProductVariant("v-malz", "p-malz", "Lata 350 ml", 500L, null),
        )
        val both = maltOnly.copy(
            products = maltOnly.products + soda,
            variants = maltOnly.variants + ProductVariant("v-guarana", "p-guarana", "Sem açúcar 350 ml", 500L, null),
        )
        for (catalog in listOf(maltOnly, both)) {
            val ctx = fx.context(catalog = catalog)
            for (kind in listOf("", "cerveja ")) {
                for (separator in listOf("/", " ", " + ", " e ", ", ", " mais ")) {
                    val text = "${kind}sem álcool${separator}açúcar"
                    val shown = reply(menu, text, ctx)
                    assertTrue(text, "prod:p-malz" !in shown.next.menu)
                    assertTrue(text, shown.next.selectedProductId == null)
                }
            }
            assertTrue("só sem álcool ela serve", text(reply(menu, "cerveja sem álcool", ctx)).contains("Malzbier"))
        }
    }

    @Test
    fun `packaging text and greetings do not hide the product`() {
        val water = Product(id = "p-agua", categoryId = "cat-refris", name = "Água mineral", isAlcoholic = false, temperatureApplies = false)
        val catalog = fx.catalog.copy(
            products = fx.catalog.products + water,
            variants = fx.catalog.variants + ProductVariant("v-sem", "p-agua", "Sem gás 500 ml", 300L, null) +
                ProductVariant("v-com", "p-agua", "Com gás 500 ml", 350L, null),
        )
        val ctx = fx.context(catalog = catalog)
        val still = reply(menu, "água sem gás", ctx)
        assertEquals("p-agua", still.next.selectedProductId)
        assertSays(still, "Sem gás 500 ml", "Com gás 500 ml")
        // Outro produto com "gás" no nome não apaga o "sem gás" da embalagem.
        val rival = catalog.copy(
            products = catalog.products + water.copy(id = "p-perrier", name = "Água com gás Perrier"),
            variants = catalog.variants + ProductVariant("v-perrier", "p-perrier", "750 ml", 900L, null),
        )
        assertEquals("p-agua", reply(menu, "água sem gás", fx.context(catalog = rival)).next.selectedProductId)
        for (option in listOf("sem gás 500 ml", "sem gás")) {
            assertEquals(option, "p-agua", reply(menu, option, ctx).next.selectedProductId)
        }
        // "Com gás" é só embalagem: a água tônica continua na lista.
        assertEquals(setOf("prod:p-agua", "prod:p-tonica", "back"), reply(menu, "água com gás", ctx).next.menu.toSet())
        assertSays(reply(menu, "boa noite, tem cerveja?", fx.context(storeStatus = fx.cutoffStatus)), "não vende bebida alcoólica neste horário")
        val noCoal = withProducts { if (it.id == "p-carvao") it.copy(inStock = false) else it }
        assertSays(reply(menu, "boa noite, tem carvão?", noCoal), "Estamos sem *Carvão* agora.")
    }

    @Test
    fun `out of stock says so and shows the same category`() {
        val ctx = withProducts { if (it.id == "p-carvao") it.copy(inStock = false) else it }
        val out = reply(menu, "carvão", ctx)
        assertSays(out, "Estamos sem *Carvão* agora.", "Gelo filtrado", "Gelo de coco")
        assertFalse("prod:p-carvao" in out.next.menu)
        val noBeer = withProducts { if (it.categoryId == "cat-cervejas") it.copy(inStock = false) else it }
        assertSays(reply(menu, "cerveja", noBeer), "Estamos sem *Cervejas* agora.", "Escolha uma categoria")
        // Arquivado não existe para o cliente.
        val archived = withProducts { if (it.id == "p-amendoim") it.copy(active = false) else it }
        assertSays(reply(menu, "amendoim", archived), "Não achei esse produto")
        // Acabou depois de a lista sair: a lista é refeita, sem o produto.
        val list = reply(menu, "heineken")
        val gone = withProducts { if (it.id == "p-heineken") it.copy(inStock = false) else it }
        val rebuilt = reply(list.next, "1", gone)
        assertTrue(rebuilt.menuRebuilt)
        assertEquals(listOf("prod:p-heineken-ln", "back"), rebuilt.next.menu)
    }

    @Test
    fun `alcohol stays hidden from minors and out of hours`() {
        val minor = reply(menu.copy(minorThisSession = true), "brahma")
        assertSays(minor, "maiores de 18 anos")
        assertFalse(text(minor), "Brahma" in text(minor))
        assertTrue(minor.next.menu.none { it.startsWith("prod:") })
        val late = reply(menu, "cerveja", fx.context(storeStatus = fx.cutoffStatus))
        assertSays(late, "não vende bebida alcoólica neste horário")
        assertFalse("prod:p-carvao" !in reply(menu.copy(minorThisSession = true), "carvao").next.menu)
        // Lista aberta antes do corte não vende depois dele.
        val list = reply(menu, "heineken")
        assertTrue(reply(list.next, "1", fx.context(storeStatus = fx.cutoffStatus)).next.step != OrderStep.QUANTITY)
    }

    @Test
    fun `searching never changes the cart and the way back is the cart`() {
        for (query in listOf("carvão", "cerveja", "heineken", "xpto", "produtos")) {
            assertEquals(query, cart, reply(inCart, query).next.cart)
        }
        assertEquals(OrderStep.CART, reply(inCart, "xpto").next.step)
        assertSays(reply(inCart, "xpto"), "Não achei esse produto")
        val list = reply(inCart, "heineken")
        assertEquals(OrderStep.CART, reply(list.next, "voltar").next.step)
        // Do menu principal é pedido novo: o rascunho velho não volta.
        assertTrue(reply(menu.copy(cart = cart), "carvão").next.cart.isEmpty())
    }

    @Test
    fun `number typed for the previous screen does not choose in the search list`() {
        assertTrue(reply(categories, "heineken").menuRebuilt)
        assertTrue(reply(menu, "carvão").menuRebuilt)
        assertTrue(reply(menu, "xpto").menuRebuilt)
    }

    @Test
    fun `another robot writing names forever is stopped`() {
        for (words in listOf(listOf("xpto"), listOf("cerveja"), listOf("cerveja", "gelo"), listOf("carvão", "xpto", "heineken"))) {
            var state = menu
            var turns = 0
            while (state.step != OrderStep.HANDOFF && turns < 40) state = reply(state, words[turns++ % words.size]).next
            assertTrue("$words parou em $turns", turns <= 9)
        }
        // Escolher um número zera a conta.
        val chosen = reply(reply(menu, "heineken").next, "2")
        assertEquals(0, chosen.next.softErrorCount)
    }

    @Test
    fun `price and choices of the repeated list come from the search`() {
        val list = reply(menu, "heineken")
        val again = reply(list.next, "???")
        assertEquals(1, again.next.invalidCount)
        assertSays(again, "Heineken Long Neck", "Ver outros produtos")
        assertNull(again.next.cart.firstOrNull())
    }
}
