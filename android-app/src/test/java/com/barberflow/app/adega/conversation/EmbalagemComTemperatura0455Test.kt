package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.Category
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.adega.domain.Temperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Embalagem e temperatura numa lista só: o que muda no meio da conversa, o limite do menu e as conversas antigas. */
class EmbalagemComTemperatura0455Test {

    private val machine = OrderStateMachine()
    private val formatter = OrderReplyFormatter(withEmojis = true)
    private val beers = Category("cat-cerv", "Cervejas", sortOrder = 1)
    private val beer = Product("p-hnk", beers.id, "Heineken", isAlcoholic = true, sortOrder = 1)

    private fun pack(id: String, label: String, natural: Long?, cold: Long?, order: Int) = ProductVariant(
        id = id,
        productId = beer.id,
        label = label,
        naturalPriceCents = natural,
        coldPriceCents = cold,
        sortOrder = order,
    )

    private val lata = pack("v-lata", "Lata", natural = 590L, cold = 650L, order = 1)
    private val fardo = pack("v-fardo", "Fardo", natural = 5990L, cold = 6490L, order = 2)

    private fun ctx(vararg variants: ProductVariant) = AdegaTestFixture.context(
        catalog = CatalogSnapshot(categories = listOf(beers), products = listOf(beer), variants = variants.toList()),
        storeStatus = AdegaTestFixture.openStatus,
    )

    private fun send(state: OrderConversationState, text: String, context: OrderTurnContext): OrderDecision.Reply =
        machine.handle(state, OrderInput(text), context) as OrderDecision.Reply

    private fun variantList(context: OrderTurnContext): OrderDecision.Reply {
        val products = OrderConversationState(
            step = OrderStep.PRODUCT,
            orderKey = "k-0455",
            categoryId = beers.id,
            menu = listOf("prod:${beer.id}", "back"),
        )
        return send(products, "1", context)
    }

    @Test
    fun `each number is one variant with one temperature and its own price`() {
        val c = ctx(lata, fardo)
        val list = variantList(c)
        val expected = listOf(
            Triple("v-lata", Temperature.COLD, 650L),
            Triple("v-lata", Temperature.NATURAL, 590L),
            Triple("v-fardo", Temperature.COLD, 6490L),
            Triple("v-fardo", Temperature.NATURAL, 5990L),
        )
        expected.forEachIndexed { index, (variantId, temperature, price) ->
            val quantity = send(list.next, "${index + 1}", c)
            assertEquals(OrderStep.QUANTITY, quantity.next.step)
            assertEquals(variantId, quantity.next.selectedVariantId)
            assertEquals(temperature, quantity.next.selectedTemperature)
            assertEquals(price, (quantity.reply as OrderReply.AskQuantity).unitPriceCents)
            val line = send(quantity.next, "2", c).next.cart.single()
            assertEquals(price, line.unitPriceCents)
            assertEquals(temperature, line.temperature)
        }
    }

    @Test
    fun `the list survives being saved and read back`() {
        val c = ctx(lata, fardo)
        val list = variantList(c)
        val restored = OrderStateCodec.decode(OrderStateCodec.encode(list.next)) { "fallback" }
        assertEquals(list.next, restored)
        assertEquals("v-fardo", send(restored, "3", c).next.selectedVariantId)
    }

    @Test
    fun `cold sold out while choosing warns that only natural is left and holds the next number`() {
        val list = variantList(ctx(lata, fardo))
        val now = ctx(lata, fardo.copy(coldInStock = false))
        val answer = send(list.next, "3", now)
        assertEquals(OrderStep.QUANTITY, answer.next.step)
        assertEquals("v-fardo", answer.next.selectedVariantId)
        assertEquals(Temperature.NATURAL, answer.next.selectedTemperature)
        assertTrue((answer.reply as OrderReply.AskQuantity).onlyNaturalNotice)
        assertTrue("o número digitado antes do aviso não pode virar quantidade", answer.menuRebuilt)
        assertTrue(answer.next.cart.isEmpty())
    }

    @Test
    fun `natural sold out while choosing says so and shows what is left without picking another item`() {
        val list = variantList(ctx(lata, fardo))
        val now = ctx(lata, fardo.copy(naturalInStock = false))
        val answer = send(list.next, "4", now)
        assertEquals(OrderStep.VARIANT, answer.next.step)
        assertNull(answer.next.selectedVariantId)
        assertTrue(answer.menuRebuilt)
        val text = formatter.format(answer.reply!!)
        assertTrue(text, text.contains("acabou agorinha"))
        assertTrue(text, text.contains("3️⃣ ❄️ Fardo · gelada — R$ 64,90"))
        assertFalse(text, text.contains("Fardo · natural —"))
    }

    @Test
    fun `invalid answer repeats the same numbers and a vanished option rebuilds the list`() {
        val c = ctx(lata, fardo)
        val list = variantList(c)
        val same = send(list.next, "abc", c)
        assertEquals(list.next.menu, same.next.menu)
        assertFalse(same.menuRebuilt)
        assertTrue(formatter.format(same.reply!!).contains("3️⃣ ❄️ Fardo · gelada — R$ 64,90"))

        val rebuilt = send(list.next, "abc", ctx(lata, fardo.copy(naturalInStock = false)))
        assertTrue(rebuilt.menuRebuilt)
        assertFalse(rebuilt.next.menu.contains("offer:p-hnk|v-fardo|NATURAL"))
    }

    @Test
    fun `up to 10 combinations use one list and more than that asks separately again`() {
        val five = (1..5).map { pack("v-$it", "Emb $it", natural = 100L * it, cold = 110L * it, order = it) }
        val fits = variantList(ctx(*five.toTypedArray()))
        assertEquals(11, fits.next.menu.size)
        assertTrue(fits.next.menu.dropLast(1).all { it.startsWith("offer:") })

        val six = five + pack("v-6", "Emb 6", natural = 600L, cold = 660L, order = 6)
        val c = ctx(*six.toTypedArray())
        val separate = variantList(c)
        assertTrue(separate.next.menu.dropLast(1).all { it.startsWith("var:") })
        val temperature = send(separate.next, "6", c)
        assertEquals(OrderStep.TEMPERATURE, temperature.next.step)
        val quantity = send(temperature.next, "1", c)
        assertEquals(OrderStep.QUANTITY, quantity.next.step)
        assertEquals("voltar repete a pergunta separada", OrderStep.TEMPERATURE, send(quantity.next, "voltar", c).next.step)
    }

    @Test
    fun `a conversation open on the old questions when the app updates finishes the order`() {
        val c = ctx(lata, fardo)
        val oldVariant = OrderConversationState(
            step = OrderStep.VARIANT,
            orderKey = "k-old",
            categoryId = beers.id,
            selectedProductId = beer.id,
            menu = listOf("var:v-lata", "var:v-fardo", "back"),
        )
        val repeated = formatter.format(send(oldVariant, "abc", c).reply!!)
        assertTrue(repeated, repeated.contains("2️⃣ 🛍️ Fardo — a partir de R$ 59,90"))
        val temperature = send(oldVariant, "2", c)
        assertEquals(OrderStep.TEMPERATURE, temperature.next.step)
        assertEquals("v-fardo", temperature.next.selectedVariantId)
        val quantity = send(temperature.next, "2", c)
        assertEquals(Temperature.NATURAL, quantity.next.selectedTemperature)
        assertEquals(5990L, send(quantity.next, "1", c).next.cart.single().unitPriceCents)
    }

    @Test
    fun `one temperature per package still tells the customer which one it is`() {
        val list = variantList(ctx(lata.copy(naturalInStock = false), fardo.copy(naturalPriceCents = null)))
        val text = formatter.format(list.reply!!)
        assertTrue(text, text.contains("1️⃣ ❄️ Lata · gelada — R$ 6,50"))
        assertTrue(text, text.contains("2️⃣ ❄️ Fardo · gelada — R$ 64,90"))
    }

    @Test
    fun `going back from the old temperature question holds a number typed for the old list`() {
        val c = ctx(lata, fardo)
        val old = openTemperatures(variantList(c).next, c, productId = beer.id, variantId = fardo.id)
        assertTrue(send(old.next, "voltar", c).menuRebuilt)
    }

    @Test
    fun `packages never sold cold keep the plain question`() {
        val list = variantList(ctx(lata.copy(coldPriceCents = null), fardo.copy(coldPriceCents = null)))
        assertEquals(listOf("var:v-lata", "var:v-fardo", "back"), list.next.menu)
        val text = formatter.format(list.reply!!)
        assertTrue(text, text.startsWith("🛍️ *Heineken* — qual embalagem?"))
        assertFalse(text, text.contains("gelada"))
    }

    @Test
    fun `a very long package name never hides the temperature or the price`() {
        // 60 letras é o máximo que o cadastro aceita.
        val long = lata.copy(label = "Embalagem promocional ".repeat(3).take(60).trim())
        val text = formatter.format(variantList(ctx(long, fardo)).reply!!)
        val lines = text.lines().filter { it.startsWith("1️⃣") || it.startsWith("2️⃣") }
        assertTrue(lines[0], lines[0].endsWith("· gelada — R$ 6,50"))
        assertTrue(lines[1], lines[1].endsWith("· natural — R$ 5,90"))
        assertTrue(lines.all { it.length <= MAX_MENU_LINE_LENGTH })
    }

    private val snacks = Category("cat-pet", "Petiscos", sortOrder = 2)
    private val peanut = Product("p-amd", snacks.id, "Amendoim", isAlcoholic = false, temperatureApplies = false, sortOrder = 1)
    private val chips = Product("p-bat", snacks.id, "Batata", isAlcoholic = false, temperatureApplies = false, sortOrder = 2)
    private fun unit(product: Product) =
        ProductVariant("v-${product.id}", product.id, "100 g", naturalPriceCents = 800L, coldPriceCents = null, sortOrder = 1)

    private fun snacksCtx(vararg products: Product) = AdegaTestFixture.context(
        catalog = CatalogSnapshot(
            categories = listOf(beers, snacks),
            products = listOf(beer) + products,
            variants = listOf(lata) + products.map(::unit),
        ),
        storeStatus = AdegaTestFixture.openStatus,
    )

    private fun categories() = OrderConversationState(
        step = OrderStep.CATEGORY,
        orderKey = "k-cat",
        menu = listOf("cat:${beers.id}", "cat:${snacks.id}"),
    )

    @Test
    fun `a category with one product goes straight to it, shows the way back and holds a number typed ahead`() {
        val c = snacksCtx(peanut)
        val quantity = send(categories(), "2", c)
        assertEquals(OrderStep.QUANTITY, quantity.next.step)
        assertEquals(peanut.id, quantity.next.selectedProductId)
        assertEquals(snacks.id, quantity.next.categoryId)
        assertTrue("o 1 digitado para a lista pulada não pode virar 1 unidade", quantity.menuRebuilt)
        val text = formatter.format(quantity.reply!!)
        assertTrue(text, text.contains("Amendoim"))
        assertTrue(text, text.contains("R$ 8,00 cada"))
        assertTrue(text, text.contains("Pra trocar o item, mande *voltar*."))

        val back = send(quantity.next, "voltar", c)
        assertEquals("a lista de um item só não ajuda a trocar", OrderStep.CATEGORY, back.next.step)
        assertNull(back.next.selectedProductId)
    }

    @Test
    fun `a category with two products still shows the list, and one with only alcohol stays closed to minors`() {
        assertEquals(OrderStep.PRODUCT, send(categories(), "2", snacksCtx(peanut, chips)).next.step)
        val minor = send(categories().copy(minorThisSession = true), "1", snacksCtx(peanut))
        assertNull(minor.next.selectedProductId)
        assertTrue(minor.next.step != OrderStep.QUANTITY && minor.next.step != OrderStep.TEMPERATURE)
    }

    @Test
    fun `adding from the cart a one-product category keeps the items already chosen`() {
        val c = snacksCtx(peanut)
        val cart = listOf(toCartLine(c.catalog.offer(beer.id, lata.id, Temperature.COLD)!!, quantity = 2))
        val inCart = categories().copy(step = OrderStep.CART, cart = cart)
        val quantity = send(inCart, "5", c)
        assertEquals(OrderStep.QUANTITY, quantity.next.step)
        assertEquals(cart, quantity.next.cart)
        val back = send(quantity.next, "voltar", c)
        assertEquals("trocar o item não perde o carrinho", OrderStep.CART, back.next.step)
        assertEquals(cart, back.next.cart)
        assertEquals(listOf(beer.id, peanut.id), send(quantity.next, "1", c).next.cart.map { it.productId })
    }
}
