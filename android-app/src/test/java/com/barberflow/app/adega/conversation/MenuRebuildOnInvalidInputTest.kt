package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CatalogSnapshot
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.messaging.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Porte da caça H do Barber Flow (7cdb2ae) para a adega: resposta inválida num menu numerado refaz a lista com o
 * cardápio/bairros/pagamentos de AGORA, e o próximo número que o cliente digita bate com a lista que ele acabou de ver
 * (os `menu` do estado e a lista impressa nunca divergem). Item novo não mexe na numeração. Só dados fictícios.
 */
class MenuRebuildOnInvalidInputTest {
    private var keyCounter = 0
    private val machine = OrderStateMachine { "rb-${++keyCounter}" }

    private fun start() = OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "rb-0")

    private fun step(state: OrderConversationState, text: String, ctx: OrderTurnContext) =
        machine.handle(state, OrderInput(text), ctx) as OrderDecision.Reply

    private fun options(d: OrderDecision.Reply): String = OrderReplyFormatter(true).options(requireNotNull(d.reply))

    private fun withoutColdHeineken(catalog: CatalogSnapshot = AdegaTestFixture.catalog) = catalog.copy(
        variants = catalog.variants.map { if (it.id == "v-heineken-fardo") it.copy(coldInStock = false) else it },
    )

    private fun inProducts(ctx: OrderTurnContext = AdegaTestFixture.context()): OrderDecision.Reply {
        val cats = step(start(), "1", ctx)
        return step(cats.next, "1", ctx)
    }

    private val coldHeinekenLine = "Heineken 350 ml (fardo c/ 12) · gelada"
    private val naturalHeinekenLine = "Heineken 350 ml (fardo c/ 12) · natural"

    // ---------- Produtos ----------

    @Test
    fun `product list - a deactivated item disappears from the repeated list and the next number matches what was just shown`() {
        val products = inProducts()
        assertEquals(OrderStep.PRODUCT, products.next.step)
        assertEquals("offer:p-heineken|v-heineken-fardo|COLD", products.next.menu[0])

        val now = AdegaTestFixture.context(catalog = withoutColdHeineken())
        val retry = step(products.next, "abc", now)
        val shown = options(retry)
        assertFalse(shown, shown.contains(coldHeinekenLine))
        assertTrue(shown, shown.contains("1️⃣ $naturalHeinekenLine"))
        assertTrue(shown, shown.contains("2️⃣ Brahma"))
        assertEquals("offer:p-heineken|v-heineken-fardo|NATURAL", retry.next.menu[0])
        assertEquals("offer:p-brahma|v-brahma-fardo|COLD", retry.next.menu[1])
        assertTrue(retry.unrecognizedInput)
        assertEquals(1, retry.next.invalidCount)

        // O cliente leu "2️⃣ Brahma" na lista nova: o 2 tem de ser Brahma, não o item que estava na posição 2 da lista velha.
        val picked = step(retry.next, "2", now)
        assertEquals(OrderStep.CART, picked.next.step)
        assertEquals(listOf("p-brahma"), picked.next.cart.map { it.productId })
    }

    @Test
    fun `product list - an out-of-stock or deactivated product never shows up again`() {
        val products = inProducts()
        val noBrahma = AdegaTestFixture.catalog.copy(
            products = AdegaTestFixture.catalog.products.map { if (it.id == "p-brahma") it.copy(active = false) else it },
        )
        val retry = step(products.next, "xyz", AdegaTestFixture.context(catalog = noBrahma))
        assertFalse(options(retry), options(retry).contains("Brahma"))
        assertFalse(retry.next.menu.any { it.contains("p-brahma") })
    }

    @Test
    fun `product list - a new item added later does not renumber the list the client has`() {
        val products = inProducts()
        val withNew = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map { if (it.id == "v-skol-1l") it.copy(naturalPriceCents = 990L) else it },
        )
        val now = AdegaTestFixture.context(catalog = withNew)
        val retry = step(products.next, "abc", now)
        assertEquals("a numeração que o cliente tem na tela não muda", products.next.menu, retry.next.menu)
        val picked = step(retry.next, "3", now)
        assertEquals(listOf("p-brahma"), picked.next.cart.map { it.productId })
    }

    @Test
    fun `product list - a price change alone keeps the numbers and shows the new price`() {
        val products = inProducts()
        val repriced = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map { if (it.id == "v-brahma-fardo") it.copy(coldPriceCents = 5000L) else it },
        )
        val retry = step(products.next, "abc", AdegaTestFixture.context(catalog = repriced))
        assertEquals(products.next.menu, retry.next.menu)
        assertTrue(options(retry), options(retry).contains("R$ 50,00"))
    }

    @Test
    fun `product list - every item of the category gone falls back to the categories without a dead menu`() {
        val products = inProducts()
        val noBeer = AdegaTestFixture.catalog.copy(
            products = AdegaTestFixture.catalog.products.map { if (it.categoryId == "cat-cervejas") it.copy(active = false) else it },
        )
        val retry = step(products.next, "abc", AdegaTestFixture.context(catalog = noBeer))
        assertEquals(OrderStep.CATEGORY, retry.next.step)
        assertTrue(retry.next.menu.none { it.startsWith("offer:") })
        assertFalse(retry.next.menu.contains("cat:cat-cervejas"))
        val shown = options(retry)
        assertFalse(shown, shown.contains("Cervejas"))
        assertTrue(shown, shown.contains("1️⃣ Destilados e Combos"))
        val picked = step(retry.next, "1", AdegaTestFixture.context(catalog = noBeer))
        assertEquals(OrderStep.PRODUCT, picked.next.step)
        assertEquals("cat-destilados", picked.next.categoryId)
    }

    @Test
    fun `product list - a list that nobody can see anymore says there is nothing to order and stops offering numbers`() {
        val products = inProducts()
        val nothing = AdegaTestFixture.catalog.copy(products = AdegaTestFixture.catalog.products.map { it.copy(active = false) })
        val retry = step(products.next, "abc", AdegaTestFixture.context(catalog = nothing))
        assertEquals(OrderStep.START, retry.next.step)
        assertTrue(retry.next.menu.isEmpty())
        assertEquals(OrderReply.NoItemsAvailable, retry.reply)
    }

    // ---------- Categorias e carrinho ----------

    @Test
    fun `category list - a category that lost every item disappears and the numbers follow the new list`() {
        val cats = step(start(), "1", AdegaTestFixture.context())
        assertEquals(OrderStep.CATEGORY, cats.next.step)
        assertEquals("cat:cat-cervejas", cats.next.menu[0])

        val noBeer = AdegaTestFixture.catalog.copy(
            products = AdegaTestFixture.catalog.products.map { if (it.categoryId == "cat-cervejas") it.copy(inStock = false) else it },
        )
        val now = AdegaTestFixture.context(catalog = noBeer)
        val retry = step(cats.next, "abc", now)
        assertFalse(options(retry), options(retry).contains("Cervejas"))
        assertEquals("cat:cat-destilados", retry.next.menu[0])
        val picked = step(retry.next, "1", now)
        assertEquals("cat-destilados", picked.next.categoryId)
    }

    @Test
    fun `cart categories - a category that is gone leaves the cart list and the numbers from 4 follow the new list`() {
        val products = inProducts()
        val cart = step(products.next, "1", AdegaTestFixture.context())
        assertEquals(OrderStep.CART, cart.next.step)
        assertEquals(listOf("p-heineken"), cart.next.cart.map { it.productId })
        assertEquals("cat:cat-cervejas", cart.next.menu[0])

        val noDestilados = AdegaTestFixture.catalog.copy(
            products = AdegaTestFixture.catalog.products.map { if (it.categoryId == "cat-destilados") it.copy(active = false) else it },
        )
        val now = AdegaTestFixture.context(catalog = noDestilados)
        val retry = step(cart.next, "xyz", now)
        assertFalse(options(retry), options(retry).contains("Destilados"))
        assertEquals(listOf("cat:cat-cervejas", "cat:cat-refris", "cat:cat-gelo", "cat:cat-petiscos"), retry.next.menu)
        val picked = step(retry.next, "5", now)
        assertEquals(OrderStep.PRODUCT, picked.next.step)
        assertEquals("cat-refris", picked.next.categoryId)
    }

    // ---------- Bairros ----------

    private fun inNeighborhoods(ctx: OrderTurnContext = AdegaTestFixture.context()): OrderDecision.Reply {
        val products = inProducts(ctx)
        val cart = step(products.next, "1", ctx)
        return step(cart.next, "1", ctx)
    }

    @Test
    fun `neighborhood list - a deactivated neighborhood leaves the repeated list and the next number matches what was just shown`() {
        val list = inNeighborhoods()
        assertEquals(OrderStep.NEIGHBORHOOD, list.next.step)
        assertEquals(listOf("nb:nb-centro", "nb:nb-vila-nova", "nb:nb-jardim-america", "nb:nb-sao-jose"), list.next.menu)

        val without = AdegaTestFixture.neighborhoods.map { if (it.id == "nb-centro") it.copy(active = false) else it }
        val now = AdegaTestFixture.context(neighborhoods = without)
        val retry = step(list.next, "abc", now)
        val shown = options(retry)
        assertFalse(shown, shown.contains("Centro"))
        assertTrue(shown, shown.contains("1️⃣ Vila Nova"))
        assertEquals(listOf("nb:nb-vila-nova", "nb:nb-jardim-america", "nb:nb-sao-jose"), retry.next.menu)

        val picked = step(retry.next, "1", now)
        assertEquals(OrderStep.ADDRESS_TEXT, picked.next.step)
        assertEquals("nb-vila-nova", picked.next.neighborhoodId)
    }

    @Test
    fun `neighborhood list - a fee change alone keeps the numbers and shows the new fee`() {
        val list = inNeighborhoods()
        val repriced = AdegaTestFixture.neighborhoods.map { if (it.id == "nb-vila-nova") it.copy(deliveryFeeCents = 1234L) else it }
        val retry = step(list.next, "abc", AdegaTestFixture.context(neighborhoods = repriced))
        assertEquals(list.next.menu, retry.next.menu)
        assertTrue(options(retry), options(retry).contains("R$ 12,34"))
    }

    @Test
    fun `neighborhood list - a neighborhood created later does not renumber the list the client has`() {
        val list = inNeighborhoods()
        val more = AdegaTestFixture.neighborhoods + Neighborhood("nb-novo", "Bairro Novo", 900L, sortOrder = 0)
        val retry = step(list.next, "abc", AdegaTestFixture.context(neighborhoods = more))
        assertEquals(list.next.menu, retry.next.menu)
    }

    // ---------- Pagamento ----------

    @Test
    fun `payment list - a method the store stopped accepting leaves the repeated list and the next number matches what was just shown`() {
        val ctx = AdegaTestFixture.context()
        val list = inNeighborhoods(ctx)
        val address = step(list.next, "1", ctx)
        val payment = step(address.next, "Rua das Flores, 120", ctx)
        assertEquals(OrderStep.PAYMENT, payment.next.step)
        assertEquals(listOf("pay:PIX", "pay:CARD", "pay:CASH", "pay:CASH_CHANGE"), payment.next.menu)

        val noPix = AdegaTestFixture.settings.copy(acceptPix = false)
        val now = AdegaTestFixture.context(settings = noPix)
        val retry = step(payment.next, "abc", now)
        val shown = options(retry)
        assertFalse(shown, shown.contains("Pix"))
        assertTrue(shown, shown.contains("1️⃣ *Cartão"))
        assertEquals(listOf("pay:CARD", "pay:CASH", "pay:CASH_CHANGE"), retry.next.menu)

        val picked = step(retry.next, "1", now)
        assertEquals(PaymentMethod.CARD, picked.next.paymentMethod)
    }

    // ---------- Mídia e localização no menu desatualizado ----------

    @Test
    fun `audio on a stale product list repeats the list with the same numbers it keeps in the state`() {
        val products = inProducts()
        val now = AdegaTestFixture.context(catalog = withoutColdHeineken())
        val media = machine.handle(products.next, OrderInput("", MediaKind.AUDIO), now) as OrderDecision.Reply
        val shown = (media.reply as OrderReply.MediaNotSupported).currentOptions
        assertFalse(shown, shown.contains(coldHeinekenLine))
        assertEquals("offer:p-heineken|v-heineken-fardo|NATURAL", media.next.menu[0])
        assertNotEquals(products.next.menu, media.next.menu)
    }
}
