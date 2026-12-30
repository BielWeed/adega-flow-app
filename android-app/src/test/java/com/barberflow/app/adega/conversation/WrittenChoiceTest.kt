package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.Temperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** O cliente escreve a opção ("fardo gelada") na pergunta de embalagem e temperatura (0.4.59). */
class WrittenChoiceTest {
    private var keys = 0
    private val machine = OrderStateMachine { "escrita-${++keys}" }
    private val formatter = OrderReplyFormatter(withEmojis = false)
    private val menu = OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k")

    private val categories = listOf(Category("c1", "Cervejas", sortOrder = 1), Category("c2", "Refrigerantes e Águas", sortOrder = 2))
    private val products = listOf(
        Product("spaten", "c1", "Spaten", isAlcoholic = true, temperatureApplies = true, sortOrder = 1),
        Product("skol", "c1", "Skol", isAlcoholic = true, temperatureApplies = true, sortOrder = 2),
        Product("coca", "c2", "Coca-Cola", temperatureApplies = true, sortOrder = 1),
        Product("agua", "c2", "Água mineral", temperatureApplies = false, sortOrder = 2),
        Product("gelo", "c2", "Gelo", temperatureApplies = false, sortOrder = 3),
    )
    private val spatenUnit = ProductVariant("s1", "spaten", "Unidade", 500L, 600L, sortOrder = 1)
    private val spatenPack = ProductVariant("s2", "spaten", "Fardo com 12", 5400L, 6000L, sortOrder = 2)
    private val variants = listOf(
        spatenUnit,
        spatenPack,
        ProductVariant("k1", "skol", "Lata 350 ml", 400L, 450L, sortOrder = 1),
        ProductVariant("k2", "skol", "Latão 473 ml", 500L, 550L, sortOrder = 2),
        ProductVariant("k3", "skol", "Fardo c/ 12 latas", 4500L, 5000L, sortOrder = 3),
        ProductVariant("c1", "coca", "Lata 350 ml", 500L, 550L, sortOrder = 1),
        ProductVariant("c2", "coca", "2 L", 1100L, 1200L, sortOrder = 2),
        ProductVariant("a1", "agua", "Sem gás 500 ml", 300L, null, sortOrder = 1),
        ProductVariant("a2", "agua", "Com gás 500 ml", 350L, null, sortOrder = 2),
        ProductVariant("g1", "gelo", "5 kg", 1000L, null),
    )

    private fun ctx(variants: List<ProductVariant> = this.variants) =
        AdegaTestFixture.context(catalog = CatalogSnapshot(categories, products, variants))

    private fun ask(productId: String, ctx: OrderTurnContext = ctx()) = openVariants(menu, ctx, productId, page = 0).next

    private fun reply(state: OrderConversationState, text: String, ctx: OrderTurnContext = ctx()) =
        machine.handle(state, OrderInput(text), ctx) as OrderDecision.Reply

    private fun said(decision: OrderDecision.Reply) = formatter.format(decision.reply!!)

    private fun assertChosen(product: String, text: String, variant: String, temperature: Temperature) {
        val answer = reply(ask(product), text)
        assertEquals("$text\n${said(answer)}", OrderStep.QUANTITY, answer.next.step)
        assertEquals(text, listOf(product, variant, temperature.name), answer.next.run { listOf(selectedProductId, selectedVariantId, selectedTemperature?.name) })
        assertTrue(text, answer.next.cart.isEmpty())
    }

    private fun assertRepeats(state: OrderConversationState, text: String) {
        val answer = reply(state, text)
        assertEquals("$text\n${said(answer)}", state.menu, answer.next.menu)
        assertEquals(text, listOf(state.step, state.selectedProductId), answer.next.run { listOf(step, selectedProductId) })
        assertTrue(text, answer.next.cart.isEmpty())
    }

    @Test
    fun `one option left goes to the quantity and says which one was understood`() {
        for (text in listOf("fardo gelada", "Fardo gelado", "fardos gelados", "12 gelada", "fardo com 12 gelada", "quero o fardo gelado", "spaten fardo gelada", "fardo gelda", "gelada, fardo")) {
            assertChosen("spaten", text, "s2", Temperature.COLD)
        }
        for (text in listOf("unidade natural", "uma unidade natural", "un natural")) assertChosen("spaten", text, "s1", Temperature.NATURAL)
        for (text in listOf("lata gelada", "latinha gelada", "350 gelada", "350ml gelado", "lata 350 ml gelada")) assertChosen("skol", text, "k1", Temperature.COLD)
        assertChosen("skol", "latão natural", "k2", Temperature.NATURAL)
        for (text in listOf("2 litros gelada", "2l gelada", "2 L gelada")) assertChosen("coca", text, "c2", Temperature.COLD)
        assertChosen("agua", "sem gás", "a1", Temperature.NONE)
        assertChosen("agua", "água com gás", "a2", Temperature.NONE)

        val answer = said(reply(ask("spaten"), "fardo gelada"))
        assertTrue(answer, "Spaten · Fardo com 12 · Gelada" in answer && "60,00" in answer)
    }

    @Test
    fun `more than one left shows only those and the numbers follow the new list`() {
        val packs = reply(ask("spaten"), "fardo")
        val text = said(packs)
        assertTrue(text, "Fardo com 12" in text && "Unidade" !in text)
        assertEquals(3, packs.next.menu.size)
        assertTrue("número digitado antes de ver a lista nova não escolhe", packs.menuRebuilt)
        assertEquals("s2", reply(packs.next, "2").next.selectedVariantId)
        assertEquals(Temperature.COLD, reply(packs.next, "gelada").next.selectedTemperature)
        // A lista curta não prende: "unidade" ainda é opção da Spaten.
        assertEquals(Temperature.COLD, reply(packs.next, "unidade gelada").next.selectedTemperature)

        val cold = reply(ask("spaten"), "gelada").next
        assertEquals(listOf("s1", "s2"), cold.menu.dropLast(1).map { it.split("|")[1] })
        // Doze unidades ou o fardo com 12? Pergunta.
        assertEquals(cold.menu, reply(ask("spaten"), "12 geladas").next.menu)
    }

    @Test
    fun `nothing that matches repeats the list and never changes the product`() {
        for (text in listOf("lata gelada", "caixa", "fardo com 24", "600 gelada", "não quero gelada", "gelada ou natural", "gelada e natural", "unidade e fardo", "opção 2 gelada", "fardo sem")) {
            assertRepeats(ask("spaten"), text)
        }
        for (text in listOf("3 litros", "com gás", "sem gás", "frado gelado", "unidade")) assertRepeats(ask("coca"), text)
        // "2 geladas" já virou Coca de 2 L uma vez.
        for (text in listOf("2 geladas", "quero 2 geladas", "2 gelada", "duas geladas")) {
            val answer = reply(ask("coca"), text)
            assertEquals(text, listOf("coca" to null, 3), listOf(answer.next.selectedProductId to answer.next.selectedVariantId, answer.next.menu.size))
        }
    }

    @Test
    fun `the number alone is still the number of the list`() {
        val list = ask("spaten")
        assertEquals("s2", reply(list, "3").next.selectedVariantId)
        for (text in listOf("12", "9")) assertRepeats(list, text)
    }

    @Test
    fun `a clear quantity with the package goes along and any doubt asks`() {
        val added = reply(ask("spaten"), "2 fardos gelados")
        assertEquals(OrderStep.CART, added.next.step)
        assertEquals(listOf("s2", Temperature.COLD, 2), added.next.cart.single().run { listOf(variantId, temperature, quantity) })
        assertTrue(said(added), "Anotado: 2x" in said(added))
        assertEquals(3, reply(ask("spaten"), "três unidades geladas").next.cart.single().quantity)

        // "12 latas": doze latas ou o fardo de 12? Mostra os dois.
        val twelve = reply(ask("skol"), "12 latas geladas").next
        assertEquals(listOf("k1", "k3"), twelve.menu.dropLast(1).map { it.split("|")[1] })
        assertTrue(twelve.cart.isEmpty())

        // "2 latas" onde só há fardo de latas não são 2 fardos, e dois números deixam dúvida.
        val onlyPacks = ctx(variants.filter { it.id != "k1" })
        for (text in listOf("2 latas geladas", "2 3 fardos gelados")) assertTrue(text, reply(ask("skol", onlyPacks), text, onlyPacks).next.cart.isEmpty())

        // Sem embalagem, com o número num rótulo, copiado da linha da lista, ou acima do estoque: pergunta.
        assertChosen("skol", "12 latões gelados", "k2", Temperature.COLD)
        val coldUnitLine = ask("spaten").menu.indexOfFirst { it == "offer:spaten|s2|COLD" } + 1
        assertChosen("spaten", "$coldUnitLine fardo gelada", "s2", Temperature.COLD)
        val few = ctx(variants.map { if (it.id == "s2") it.copy(stockCount = 1) else it })
        val asked = reply(ask("spaten", few), "2 fardos gelados", few)
        assertEquals(OrderStep.QUANTITY, asked.next.step)
        assertTrue(asked.next.cart.isEmpty())
    }

    @Test
    fun `only what is for sale now can be written`() {
        val noColdPack = ctx(variants.map { if (it.id == "s2") it.copy(coldInStock = false) else it })
        val answer = reply(ask("spaten", noColdPack), "fardo gelada", noColdPack)
        assertEquals(OrderStep.VARIANT, answer.next.step)
        assertEquals(ask("spaten", noColdPack).menu, answer.next.menu)
    }

    @Test
    fun `another product written here is still a search`() {
        for (text in listOf("skol", "skol gelada", "quero skol lata")) assertEquals(text, "skol", reply(ask("spaten"), text).next.selectedProductId)
        assertEquals("agua", reply(ask("coca"), "água com gás").next.selectedProductId)
        assertEquals("gelo", reply(ask("spaten"), "gelo").next.menu.first().removePrefix("prod:"))
    }

    /** Cardápio inventado, um produto por linha: "Nome|Embalagem;Embalagem". */
    private fun menuOf(vararg lines: String): OrderTurnContext {
        val names = lines.map { it.substringBefore('|') }
        return AdegaTestFixture.context(
            catalog = CatalogSnapshot(
                categories,
                names.mapIndexed { i, name -> Product("p$i", "c1", name, temperatureApplies = true, sortOrder = i) },
                lines.flatMapIndexed { i, line ->
                    line.substringAfter('|').split(';').mapIndexed { j, label -> ProductVariant("p$i-$j", "p$i", label, 500L, 600L, sortOrder = j) }
                },
            ),
        )
    }

    @Test
    fun `the name of another product never becomes the one on the screen`() {
        val names = listOf(
            "Água sem gás", "Água com gás", "Brahma", "Brahma Duplo Malte", "Coca-Cola", "Coca-Cola Zero", "Heineken", "Heineken 0.0",
            "Heineken Long Neck", "Skol", "Skol Latão", "Skol Beats", "Guaraná", "Guaraná Zero", "Red Bull", "Red Bull Tropical", "Coca-Cola 2 L",
        )
        val ctx = menuOf(*names.map { "$it|Garrafa 500 ml;Lata 350 ml;Fardo com 12" }.toTypedArray())
        for ((i, onScreen) in names.withIndex()) for ((j, other) in names.withIndex()) {
            if (i == j) continue
            for (text in listOf(other, "$other gelada", "quero $other", "2 fardos de $other gelados", "2 latas de $other geladas", "fardo $other")) {
                val next = reply(ask("p$i", ctx), text, ctx).next
                assertTrue("[$onScreen] $text -> ${next.cart}", next.cart.isEmpty())
                assertFalse("[$onScreen] $text", next.step == OrderStep.QUANTITY && next.selectedProductId == "p$i")
            }
        }
        for ((i, name) in names.withIndex()) {
            val next = reply(ask("p$i", ctx), "$name fardo gelado", ctx).next
            assertTrue(name, next.selectedProductId == "p$i" || "prod:p$i" in next.menu)
        }
        // "Latão" não é opção da Skol daqui, mas é o nome de outro produto.
        val cans = menuOf("Skol|Unidade;Fardo", "Skol Latão 473 ml|Unidade")
        assertTrue(said(reply(ask("p0", cans), "skol latão", cans)), "Skol Latão 473 ml" in said(reply(ask("p0", cans), "skol latão", cans)))
    }

    @Test
    fun `a version the store does not have never becomes the one on the screen`() {
        val absent = listOf(
            "Coca-Cola" to listOf("coca zero", "coca diet", "coca light", "coca cola zero"),
            "Heineken" to listOf("heineken zero", "heineken sem alcool", "heineken 0.0"),
            "Água sem gás" to listOf("água com gás", "agua tonica"),
            "Água com gás" to listOf("água sem gás"),
            "Vinho Tinto Suave" to listOf("vinho branco", "vinho tinto seco"),
        )
        for ((name, others) in absent) {
            val ctx = menuOf("Skol|Unidade", "$name|Garrafa 500 ml;Fardo com 6")
            for (other in others) for (text in listOf("fardo de $other gelado", "$other fardo gelado", "5 fardos de $other gelados")) {
                val next = reply(ask("p1", ctx), text, ctx).next
                assertTrue("[$name] $text", next.step != OrderStep.QUANTITY && next.cart.isEmpty())
            }
        }
        for ((name, text) in listOf("Coca-Cola" to "fardo de coca gelado", "Heineken" to "fardo heinekem gelado")) {
            val ctx = menuOf("Skol|Unidade", "$name|Garrafa 500 ml;Fardo com 6")
            assertEquals(text, OrderStep.QUANTITY, reply(ask("p1", ctx), text, ctx).next.step)
        }
    }

    @Test
    fun `a number that belongs to a name is never dropped`() {
        val beer = menuOf("Heineken|Long neck;Fardo com 12", "Heineken 0.0|Long neck;Fardo com 12")
        val onlyBeer = menuOf("Heineken|Long neck;Fardo com 12", "Skol|Unidade")
        val whisky = menuOf("Ballantines 12 anos|Garrafa 1 L;Garrafa 750 ml", "Skol|Unidade")
        for (zero in listOf("0.0", "0,0")) for (text in listOf("heineken $zero geladas", "2 heineken $zero geladas", "heineken $zero gelada")) {
            assertFalse(text, reply(ask("p0", beer), text, beer).next.let { it.step == OrderStep.QUANTITY && it.selectedProductId == "p0" })
            assertEquals(text, OrderStep.VARIANT, reply(ask("p0", onlyBeer), text, onlyBeer).next.step)
        }
        assertEquals("p1", reply(ask("p0", beer), "heineken 0,0 geladas", beer).next.selectedProductId)
        for (text in listOf("ballantines 8 anos natural", "ballantines 8 anos 750ml natural", "ballantines 8 anos naturais")) {
            assertEquals(text, OrderStep.VARIANT, reply(ask("p0", whisky), text, whisky).next.step)
        }
        assertEquals(OrderStep.QUANTITY, reply(ask("p0", whisky), "ballantines 12 anos 750ml natural", whisky).next.step)
        assertEquals(5, reply(ask("p0", onlyBeer), "heineken 5 fardos gelados", onlyBeer).next.cart.single().quantity)
    }

    @Test
    fun `a number of a name before the package is not a quantity`() {
        val aged = menuOf("Ballantines|Garrafa 1 L;Garrafa 750 ml", "Ballantines 12 anos|Garrafa 1 L")
        val packs = menuOf("Ballantines|Garrafa 1 L;Fardo com 12", "Ballantines 12 anos|Garrafa 1 L")
        for (ctx in listOf(aged, packs)) for (text in listOf("ballantines 12 garrafa natural", "ballantines 12 garrafa 1 litro natural")) {
            val next = reply(ask("p0", ctx), text, ctx).next
            assertTrue(text, next.cart.isEmpty() && !(next.step == OrderStep.QUANTITY && next.selectedProductId == "p0"))
        }
        val cachaca = menuOf("Skol|Garrafa 600 ml;Lata", "Cachaça 51|Garrafa 965 ml;Dose")
        assertTrue(reply(ask("p1", cachaca), "cachaça 61 garrafa natural", cachaca).next.step != OrderStep.QUANTITY)
        assertTrue(reply(ask("p0", cachaca), "51 garrafa gelada", cachaca).next.let { it.step != OrderStep.QUANTITY && it.cart.isEmpty() })
        assertEquals(OrderStep.QUANTITY, reply(ask("p1", cachaca), "garrafa de 51 gelada", cachaca).next.step)
        for (text in listOf("skol 5 latas geladas", "5 latas geladas")) {
            assertEquals(text, 5, reply(ask("p0", cachaca), text, cachaca).next.cart.single().quantity)
        }
    }

    @Test
    fun `a number that is both in a label and in a name follows the name written`() {
        val labels = "Garrafa 750 ml;Caixa com 12"
        val both = menuOf("Ballantines|$labels", "Ballantines 12 anos|$labels", "Skol|Lata 350 ml;Fardo com 12", "Coca-Cola 2 L|Garrafa")
        for (text in listOf("2 caixas de ballantines 12 naturais", "caixa de ballantines 12 natural", "caixa de balantines 12 natural")) {
            val next = reply(ask("p0", both), text, both).next
            assertTrue(text, next.cart.isEmpty() && next.selectedProductId != "p0")
        }
        val eight = menuOf("Ballantines 8 anos|$labels", "Skol|Lata")
        for (text in listOf("caixa de ballantines 12 anos natural", "ballantines 12 anos caixa natural")) {
            val next = reply(ask("p0", eight), text, eight).next
            assertTrue(text, next.cart.isEmpty() && next.step != OrderStep.QUANTITY)
        }
        assertEquals(2, reply(ask("p1", both), "2 garrafas de ballantines 12 anos naturais", both).next.cart.single().quantity)
        assertEquals(2, reply(ask("p2", both), "skol 2 latas geladas", both).next.cart.single().quantity)
        assertEquals(5, reply(ask("p2", both), "skol 5 fd gelados", both).next.cart.single().quantity)
    }

    @Test
    fun `labels with two package words are understood`() {
        for ((label, text) in listOf("Garrafa long neck 330 ml" to "long neck gelada", "Lata latão 473 ml" to "latão gelado", "Garrafa litrão 1 L" to "litrão gelado")) {
            val ctx = menuOf("Skol|$label;Barril 5 L")
            assertEquals(label, OrderStep.QUANTITY, reply(ask("p0", ctx), text, ctx).next.step)
        }
    }

    @Test
    fun `a can is not the pack of cans`() {
        val packs = menuOf("Skol|Garrafa 600 ml;Fardo c/ 12 latas")
        assertEquals(OrderStep.VARIANT, reply(ask("p0", packs), "lata gelada", packs).next.step)
    }

    @Test
    fun `half a case or two packs in the label still ask how many`() {
        for ((label, text) in listOf(
            "Meia caixa" to "5 caixas geladas", "Meio fardo" to "5 fardos gelados", "2 fardos com 12" to "5 fardos gelados",
            "Kit 2 fardos" to "5 fardos gelados", "Fardo duplo" to "5 fardos gelados",
        )) {
            val ctx = menuOf("Skol|Lata;$label")
            assertTrue(label, reply(ask("p0", ctx), text, ctx).next.cart.isEmpty())
        }
        for ((label, text) in listOf(
            "Fardo com 12" to "5 fardos gelados", "Fardo c/ 12 latas" to "5 fardos gelados", "Caixa com 24" to "5 caixas geladas",
            "Long neck cx 24" to "5 caixas geladas", "Fardo com 12" to "3 fardos gelados",
        )) {
            val ctx = menuOf("Skol|Lata;$label")
            assertEquals(label, text.first().digitToInt(), reply(ask("p0", ctx), text, ctx).next.cart.single().quantity)
        }
    }

    @Test
    fun `cans are never counted as packs of cans`() {
        for (label in listOf("Fd 12 latas", "Pct 12 latas", "Engradado 12 latas", "Lata 350 ml (fardo c/ 12)", "12 latas", "Kit latas")) {
            val ctx = menuOf("Skol|Garrafa 600 ml;$label")
            assertTrue(label, reply(ask("p0", ctx), "5 latas geladas", ctx).next.cart.isEmpty())
        }
        val units = menuOf("Skol|Lata;12 unidades")
        assertTrue(reply(ask("p0", units), "5 unidades geladas", units).next.cart.isEmpty())
        val packs = menuOf("Skol|Lata 350 ml;Lata 350 ml (fardo c/ 12)")
        assertEquals("p0-1", reply(ask("p0", packs), "5 fardos gelados", packs).next.cart.single().variantId)
    }

    @Test
    fun `a question or a repeated message never adds`() {
        for (text in listOf("tem 5 fardos gelados", "5 fardos gelados?")) assertTrue(text, reply(ask("spaten"), text).next.cart.isEmpty())
        val screen = reply(ask("spaten"), "fardo").next
        assertTrue("número da lista anterior", reply(screen, "3 fardo gelada").next.cart.isEmpty())
        for (texts in listOf(listOf("2 fardos de spaten gelados"), listOf("spaten", "2 fardos gelados"))) {
            var state = menu
            var turns = 0
            while (state.step != OrderStep.HANDOFF && turns < 40) state = reply(state, texts[turns++ % texts.size]).next
            assertEquals("$texts", OrderStep.HANDOFF, state.step)
            assertTrue("$texts parou em $turns", turns <= 12)
            assertTrue("$texts ${state.cart}", state.cart.sumOf { it.quantity } <= 2)
        }
    }

    @Test
    fun `temperature screen understands the option in a sentence`() {
        val screen = openTemperatures(menu, ctx(), "spaten", "s2").next
        for (text in listOf("quero gelada", "bem gelada", "fardo gelado", "geladas")) {
            assertEquals(text, Temperature.COLD, reply(screen, text).next.selectedTemperature)
        }
        assertRepeats(screen, "unidade gelada")
    }

    /** Toda opção de rótulos comuns, escrita de vários jeitos: nunca outro produto, outra temperatura ou outra embalagem. */
    @Test
    fun `every way of writing an option reaches that option or asks`() {
        val labels = listOf("Lata 350 ml", "Latão 473 ml", "Lata 269 ml", "Long Neck 330 ml", "Garrafa 600 ml", "Litrão 1 L", "2 L", "Unidade", "Fardo com 12", "Fardo c/ 12 latas", "Caixa com 24", "Pack 6 un", "Fardo 18 latas 350 ml")
        val verbs = listOf("", "quero ", "quero uma ", "me vê ", "pode ser ", "spaten ")
        var checked = 0
        var reached = 0
        for (a in labels) for (b in labels) {
            if (a == b) continue
            val ctx = ctx(listOf(spatenUnit.copy(id = "x", label = a), spatenPack.copy(id = "y", label = b)) + variants.filter { it.productId != "spaten" })
            val screen = ask("spaten", ctx)
            val short = a.split(" ").first().takeIf { it.first().isLetter() && it != b.split(" ").first() }
            for ((word, wanted) in listOf("gelada" to Temperature.COLD, "gelado" to Temperature.COLD, "natural" to Temperature.NATURAL)) {
                for (label in listOfNotNull(a, a.uppercase(), short)) for (verb in verbs) for (text in listOf("$verb$label $word", "$verb$label, $word")) {
                    val next = reply(screen, text, ctx).next
                    val where = "[$a | $b] $text -> ${next.step} ${next.selectedVariantId} ${next.selectedTemperature}"
                    checked++
                    assertEquals(where, "spaten", next.selectedProductId)
                    assertTrue(where, next.cart.isEmpty())
                    if (next.step == OrderStep.QUANTITY) {
                        reached++
                        assertEquals(where, "x" to wanted, next.selectedVariantId to next.selectedTemperature)
                    } else {
                        assertTrue(where, next.menu.any { it == "offer:spaten|x|${wanted.name}" })
                    }
                }
            }
        }
        assertTrue("$reached de $checked", reached > checked * 9 / 10)
    }

    @Test
    fun `another robot writing words also stops`() {
        var state = ask("spaten")
        var turns = 0
        while (state.step == OrderStep.VARIANT && turns++ < 30) state = reply(state, if (turns % 2 == 0) "fardo" else "unidade").next
        assertEquals(OrderStep.HANDOFF, state.step)
        assertFalse("parou tarde demais: $turns", turns > 10)
    }
}
