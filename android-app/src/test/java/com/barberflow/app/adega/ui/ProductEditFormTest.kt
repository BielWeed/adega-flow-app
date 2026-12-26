package com.barberflow.app.adega.ui

import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Testes unitários dos atalhos de embalagem, cópia de nome, entrada de estoque e selos no Cardápio. */
class ProductEditFormTest {

    @Test
    fun `packaging presets map short labels to full packaging names`() {
        assertEquals(
            listOf(
                "Unidade" to "Unidade",
                "Lata" to "Lata",
                "Long neck" to "Long neck",
                "Garrafa" to "Garrafa",
                "Fardo 6" to "Fardo com 6",
                "Fardo 12" to "Fardo com 12",
                "Fardo 15" to "Fardo com 15",
                "Caixa 24" to "Caixa com 24",
            ),
            PACKAGING_PRESETS.map { it.chipLabel to it.fillValue },
        )
    }

    @Test
    fun `copiedProductName appends copia suffix and respects 80 char limit`() {
        assertEquals("Heineken 350 ml (cópia)", copiedProductName("Heineken 350 ml"))
        assertEquals("Heineken 350 ml (cópia)", copiedProductName("  Heineken 350 ml  "))

        val longName = "A".repeat(80)
        val copied = copiedProductName(longName)
        assertTrue("nome copiado deve caber em 80 caracteres; veio ${copied.length}", copied.length <= 80)
        assertTrue(copied.endsWith(" (cópia)"))
    }

    @Test
    fun `parseStockCountInput accepts zero to max and refuses invalid values`() {
        assertEquals(0, parseStockCountInput("0"))
        assertEquals(3, parseStockCountInput("3"))
        assertEquals(12, parseStockCountInput(" 12 "))
        assertEquals(ProductVariant.MAX_STOCK_COUNT, parseStockCountInput(ProductVariant.MAX_STOCK_COUNT.toString()))

        assertNull(parseStockCountInput(""))
        assertNull(parseStockCountInput("   "))
        assertNull(parseStockCountInput("-1"))
        assertNull(parseStockCountInput("+3"))
        assertNull(parseStockCountInput("1.5"))
        assertNull(parseStockCountInput("abc"))
        assertNull(parseStockCountInput((ProductVariant.MAX_STOCK_COUNT + 1).toString()))
    }

    @Test
    fun `productStockBadges shows Restam N, Resta 1, Esgotado, and Em falta wins`() {
        val product = Product("p1", "cat-beer", "Heineken 350 ml", isAlcoholic = true, inStock = true)
        val untracked = ProductVariant("v-none", "p1", "Lata", naturalPriceCents = 650L, coldPriceCents = 690L)
        assertTrue(productStockBadges(product, listOf(untracked)).isEmpty())

        val low = untracked.copy(id = "v-low", stockCount = 3)
        assertEquals(
            listOf(CardapioStockBadge("Restam 3", StockBadgeTone.LOW)),
            productStockBadges(product, listOf(low)),
        )

        val one = untracked.copy(id = "v-one", stockCount = 1)
        assertEquals(
            listOf(CardapioStockBadge("Resta 1", StockBadgeTone.LOW)),
            productStockBadges(product, listOf(one)),
        )

        val zero = untracked.copy(id = "v-zero", stockCount = 0)
        assertEquals(
            listOf(CardapioStockBadge("Esgotado", StockBadgeTone.SOLD_OUT)),
            productStockBadges(product, listOf(zero)),
        )

        // Produto em falta vence na exibição e oculta selos de contagem.
        assertTrue(productStockBadges(product.copy(inStock = false), listOf(low)).isEmpty())
        assertTrue(productStockBadges(product.copy(inStock = false), listOf(zero)).isEmpty())

        // Embalagem marcada manualmente em falta vence a contagem.
        val manualOutOfStock = low.copy(naturalInStock = false, coldInStock = false)
        assertEquals(
            listOf(CardapioStockBadge("Em falta", StockBadgeTone.SOLD_OUT)),
            productStockBadges(product, listOf(manualOutOfStock)),
        )

        // Múltiplas embalagens ativas identificam qual embalagem tem contagem; inativa é ignorada.
        val multiLata = untracked.copy(id = "v-m1", label = "Lata", sortOrder = 0, stockCount = 3)
        val multiFardo = untracked.copy(id = "v-m2", label = "Fardo com 12", sortOrder = 1, stockCount = 0)
        val multiCaixa = untracked.copy(id = "v-m3", label = "Caixa com 24", sortOrder = 2, stockCount = null)
        val inactive = untracked.copy(id = "v-old", label = "Antiga", sortOrder = 3, active = false, stockCount = 0)
        assertEquals(
            listOf(
                CardapioStockBadge("Lata · Restam 3", StockBadgeTone.LOW),
                CardapioStockBadge("Fardo com 12 · Esgotado", StockBadgeTone.SOLD_OUT),
            ),
            productStockBadges(product, listOf(multiCaixa, inactive, multiFardo, multiLata)),
        )
    }

    @Test
    fun `productStockBadges shows what the owner marked em falta even without a stock count`() {
        val beer = Product("p1", "cat-beer", "Heineken", isAlcoholic = true, inStock = true)
        val lata = ProductVariant("v-lata", "p1", "Lata", naturalPriceCents = 650L, coldPriceCents = 690L)
        fun red(text: String) = CardapioStockBadge(text, StockBadgeTone.SOLD_OUT)
        fun badges(vararg variants: ProductVariant, product: Product = beer) = productStockBadges(product, variants.toList())

        assertEquals(listOf(red("Gelada em falta")), badges(lata.copy(coldInStock = false)))
        assertEquals(listOf(red("Natural em falta")), badges(lata.copy(naturalInStock = false)))
        assertEquals(listOf(red("Em falta")), badges(lata.copy(naturalInStock = false, coldInStock = false)))

        // Só vende gelada: sem a gelada não sobra nada. Temperatura sem preço nunca é falta.
        assertEquals(listOf(red("Em falta")), badges(lata.copy(naturalPriceCents = null, coldInStock = false)))
        assertTrue(badges(lata.copy(coldPriceCents = null, coldInStock = false)).isEmpty())
        assertTrue(badges(lata.copy(naturalPriceCents = null, naturalInStock = false)).isEmpty())

        // Com contagem: o que falta e quantas restam. Esgotada, a embalagem inteira já não vende: um selo só.
        val coldOff = lata.copy(coldInStock = false)
        assertEquals(
            listOf(red("Gelada em falta"), CardapioStockBadge("Restam 3", StockBadgeTone.LOW)),
            badges(coldOff.copy(stockCount = 3)),
        )
        assertEquals(listOf(red("Esgotado")), badges(coldOff.copy(stockCount = 0)))

        // Mais de uma embalagem: diz qual. A desativada não conta.
        val fardo = lata.copy(id = "v-fardo", label = "Fardo com 12", sortOrder = 1, naturalInStock = false, coldInStock = false)
        val old = fardo.copy(id = "v-old", label = "Antiga", sortOrder = 2, active = false)
        assertEquals(listOf(red("Lata · Gelada em falta"), red("Fardo com 12 · Em falta")), badges(old, fardo, coldOff))

        // Produto sem gelada/natural (salgadinho): só "Em falta". Produto inteiro em falta já diz isso na linha: nenhum selo.
        val snack = beer.copy(temperatureApplies = false)
        assertEquals(listOf(red("Em falta")), badges(lata.copy(coldPriceCents = null, naturalInStock = false), product = snack))
        assertTrue(badges(lata.copy(coldInStock = false), product = snack).isEmpty())
        assertTrue(badges(coldOff, product = beer.copy(inStock = false)).isEmpty())
    }

    @Test
    fun `draft remembers the stock count the sheet read when it opened`() {
        val tracked = ProductVariant("v1", "p1", "Lata", naturalPriceCents = 650L, coldPriceCents = 690L, stockCount = 4).toDraft()
        assertTrue(tracked.trackStock)
        assertEquals("4", tracked.stockCountText)
        assertEquals(4, tracked.stockCountSeen)

        val untracked = ProductVariant("v2", "p1", "Fardo com 12", naturalPriceCents = 6490L, coldPriceCents = null).toDraft()
        assertTrue(!untracked.trackStock)
        assertNull(untracked.stockCountSeen)
    }

    @Test
    fun `productSaveErrorSummary returns only name error when only name is missing`() {
        assertEquals(
            "Informe o nome do produto.",
            productSaveErrorSummary(nameError = "Informe o nome do produto."),
        )
    }

    @Test
    fun `productSaveErrorSummary returns only category error when only category is missing`() {
        assertEquals(
            "Escolha uma categoria.",
            productSaveErrorSummary(categoryError = "Escolha uma categoria."),
        )
    }

    @Test
    fun `productSaveErrorSummary joins name and category errors in screen order`() {
        assertEquals(
            "Informe o nome do produto.\nEscolha uma categoria.",
            productSaveErrorSummary(
                nameError = "Informe o nome do produto.",
                categoryError = "Escolha uma categoria.",
            ),
        )
    }

    @Test
    fun `productSaveErrorSummary joins name and packaging errors in screen order`() {
        assertEquals(
            "Informe o nome do produto.\n$VARIANT_ERRORS_NOTICE",
            productSaveErrorSummary(
                nameError = "Informe o nome do produto.",
                hasVariantErrors = true,
            ),
        )
        assertEquals(
            "Informe o nome do produto.\nAdicione pelo menos uma embalagem com preço.",
            productSaveErrorSummary(
                nameError = "Informe o nome do produto.",
                variantsError = "Adicione pelo menos uma embalagem com preço.",
            ),
        )
    }

    @Test
    fun `productSaveErrorSummary returns null when there are no errors`() {
        assertNull(productSaveErrorSummary())
        assertNull(
            productSaveErrorSummary(
                nameError = "   ",
                categoryError = "",
                variantsError = "",
                hasVariantErrors = false,
            ),
        )
    }

    @Test
    fun `productSaveErrorSummary returns variantsError alone and deduplicates identical lines`() {
        assertEquals(
            "Adicione pelo menos uma embalagem com preço.",
            productSaveErrorSummary(variantsError = "Adicione pelo menos uma embalagem com preço."),
        )
        assertEquals(
            "Informe o nome do produto.\nEscolha uma categoria.\nAdicione pelo menos uma embalagem com preço.\n$VARIANT_ERRORS_NOTICE",
            productSaveErrorSummary(
                nameError = "Informe o nome do produto.",
                categoryError = "Escolha uma categoria.",
                variantsError = "Adicione pelo menos uma embalagem com preço.",
                hasVariantErrors = true,
            ),
        )
        assertEquals(
            VARIANT_ERRORS_NOTICE,
            productSaveErrorSummary(
                variantsError = VARIANT_ERRORS_NOTICE,
                hasVariantErrors = true,
            ),
        )
    }
}
