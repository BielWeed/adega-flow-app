package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.adega.ui.copiedProductName
import com.barberflow.app.contatos.contactDisplayName
import com.barberflow.app.contatos.takeCodePointsSafe
import com.barberflow.app.contatos.truncateLabelPreservingKey
import com.barberflow.app.messaging.MAX_OUTBOUND_BODY_LENGTH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Garante orçamento `< MAX_OUTBOUND_BODY_LENGTH` e sanitização (`cleanMenuPart`, `MAX_MENU_LINE_LENGTH`,
 * `summarizeInline`) em `OUT_OF_STOCK_CONFIRM`, `CartEmptied`, `ChooseProduct.outOfStockItem` e
 * `ChooseVariant.outOfStockItem`, além de cortes seguros UTF-16 (`takeCodePointsSafe` / `copiedProductName`).
 */
class OutOfStockFormatAndSafeTakeTest {

    private val withEmojis = OrderReplyFormatter(withEmojis = true)
    private val plain = OrderReplyFormatter(withEmojis = false)
    private val categories = listOf(
        "Cervejas",
        "Destilados e Combos",
        "Refrigerantes e Águas",
        "Gelo e Carvão",
        "Petiscos",
    )

    private fun longCart(): List<CartLine> = (1..OrderConversationState.MAX_CART_LINES).map { i ->
        CartLine(
            productId = "p-$i",
            variantId = "v-$i",
            temperature = Temperature.COLD,
            quantity = 2,
            unitPriceCents = 1_500L,
            productName = "Cerveja Especial $i " + "X".repeat(90),
            variantLabel = "Lata 350 ml fardo c/ 12",
            isAlcoholic = true,
        )
    }

    @Test
    fun `OUT_OF_STOCK_CONFIRM with 30 long items and full cart stays below 4000 chars and keeps options`() {
        val removed = (1..30).map { i -> "Item Removido\n*$i* " + "Y".repeat(120) }
        val reply = OrderReply.CartSummary(
            feedback = "",
            cart = longCart(),
            minOrderMissingCents = 500L,
            minOrderCents = 5_000L,
            categoriesFrom4 = categories,
            removedItems = removed,
            variant = CartVariant.OUT_OF_STOCK_CONFIRM,
        )

        for (formatter in listOf(withEmojis, plain)) {
            val text = formatter.format(reply)
            assertTrue("tamanho ${text.length} deve ficar abaixo de $MAX_OUTBOUND_BODY_LENGTH", text.length < MAX_OUTBOUND_BODY_LENGTH)
            assertNoUnpairedSurrogates(text)
            val header = text.substringBefore("\n\n")
            assertFalse("quebra de linha não pode vazar no cabeçalho", header.contains('\n'))
            assertTrue(header.contains(" e mais "))
            assertTrue(text.contains("*Seu carrinho atualizado:*"))
            assertTrue(text.contains("*Subtotal:*"))
            assertTrue(withoutPictures(text).contains("1️⃣ *Finalizar pedido*"))
            assertTrue(withoutPictures(text).contains("2️⃣ *Mudar quantidade*"))
            assertTrue(withoutPictures(text).contains("3️⃣ *Tirar último item*"))
            assertTrue(withoutPictures(text).contains("0️⃣ Menu principal"))
            assertEquals(formatter === withEmojis, text.contains("0️⃣ 🏠 Menu principal"))
        }
    }

    @Test
    fun `OUT_OF_STOCK_CONFIRM preserves normal pair, falls back on markers only, and handles emoji edges`() {
        val line = CartLine("p-1", "v-1", Temperature.COLD, 1, 1_000L, "Gelo", "5 kg")
        val pair = withEmojis.format(
            OrderReply.CartSummary("", listOf(line), removedItems = listOf("Heineken", "Brahma"), variant = CartVariant.OUT_OF_STOCK_CONFIRM),
        )
        assertTrue(pair.startsWith("⚠️ *Heineken e Brahma* ficou em falta e saiu do seu carrinho."))

        val singleMarker = withEmojis.format(
            OrderReply.CartSummary("", listOf(line), removedItems = listOf("***"), variant = CartVariant.OUT_OF_STOCK_CONFIRM),
        )
        assertTrue(singleMarker.startsWith("⚠️ Um item ficou em falta e saiu do seu carrinho."))

        val multiMarkers = plain.format(
            OrderReply.CartSummary("", listOf(line), removedItems = listOf("***", "___"), variant = CartVariant.OUT_OF_STOCK_CONFIRM),
        )
        assertTrue(multiMarkers.startsWith("Alguns itens ficaram em falta e saíram do seu carrinho."))

        val emojiItem = "A".repeat(MAX_MENU_LINE_LENGTH - 2) + "🍺" + "B".repeat(30)
        val formatted = withEmojis.format(
            OrderReply.CartSummary("", listOf(line), removedItems = listOf(emojiItem), variant = CartVariant.OUT_OF_STOCK_CONFIRM),
        )
        assertNoUnpairedSurrogates(formatted)
        assertTrue(formatted.length < MAX_OUTBOUND_BODY_LENGTH)
    }

    @Test
    fun `CartEmptied summarizes long comma-separated lists, cleans newlines, and keeps categories below 4000 chars`() {
        val longJoined = (1..30).joinToString(", ") { i -> "Item\n*$i* " + "Z".repeat(120) }
        val reply = OrderReply.CartEmptied(
            removedItem = longJoined,
            categories = (1..10).map { "Categoria Longa $it " + "C".repeat(90) },
            hasMore = true,
            hasPrevious = true,
        )

        for (formatter in listOf(withEmojis, plain)) {
            val text = formatter.format(reply)
            assertTrue("tamanho ${text.length} deve ficar abaixo de $MAX_OUTBOUND_BODY_LENGTH", text.length < MAX_OUTBOUND_BODY_LENGTH)
            assertNoUnpairedSurrogates(text)
            val header = text.substringBefore("\n\n")
            assertFalse("quebra de linha não pode vazar no cabeçalho", header.contains('\n'))
            assertTrue(header.contains(" e mais "))
            assertTrue(text.contains("Escolha uma categoria para continuar:"))
            assertTrue(withoutPictures(text).contains("1️⃣ Categoria Longa 1"))
            assertTrue(withoutPictures(text).contains("0️⃣ Menu principal"))
            assertEquals(formatter === withEmojis, text.contains("0️⃣ 🏠 Menu principal"))
        }

        // Item único longo com emoji exatamente atravessando a borda de MAX_MENU_LINE_LENGTH (78..79).
        val singleLong = "A".repeat(MAX_MENU_LINE_LENGTH - 2) + "🍺" + "B".repeat(40)
        val singleText = plain.format(OrderReply.CartEmptied(singleLong, categories))
        assertNoUnpairedSurrogates(singleText)
        assertTrue(singleText.substringBefore("\n\n").contains("…"))

        // Item normal com vírgula permanece literal.
        val withComma = plain.format(OrderReply.CartEmptied("Kit Vodka, Energético e Gelo", categories))
        assertTrue(withComma.startsWith("*Kit Vodka, Energético e Gelo* foi removido e seu carrinho ficou vazio."))

        // Somente marcadores cai no fallback limpo.
        val markersOnly = plain.format(OrderReply.CartEmptied("*** ___", categories))
        assertTrue(markersOnly.startsWith("O item foi removido e seu carrinho ficou vazio."))
    }

    @Test
    fun `ChooseProduct and ChooseVariant sanitize and cap outOfStockItem below 4000 chars`() {
        val offers = (1..10).map { i -> OfferLine("Oferta $i " + "O".repeat(100), 1_000L * i) }
        val hugeItem = "Produto\n*em falta* " + "A".repeat(MAX_MENU_LINE_LENGTH - 19) + "🍺" + "B".repeat(500)

        val productText = withEmojis.format(OrderReply.ChooseProduct("Cervejas", offers, outOfStockItem = hugeItem))
        assertTrue(productText.length < MAX_OUTBOUND_BODY_LENGTH)
        assertNoUnpairedSurrogates(productText)
        assertFalse(productText.substringBefore("\n\n").contains('\n'))
        assertTrue(withoutPictures(productText).contains("1️⃣ Oferta 1"))
        assertTrue(withoutPictures(productText).contains("0️⃣ Menu principal"))

        val productFallback = plain.format(OrderReply.ChooseProduct("Cervejas", offers, outOfStockItem = "***"))
        assertTrue(productFallback.startsWith("Um item acabou agorinha. Olha o que ainda tem:"))

        val variantText = withEmojis.format(
            OrderReply.ChooseVariant(productName = hugeItem, variants = offers, outOfStockItem = hugeItem),
        )
        assertTrue(variantText.length < MAX_OUTBOUND_BODY_LENGTH)
        assertNoUnpairedSurrogates(variantText)
        assertFalse(variantText.substringBefore("\n\n").contains('\n'))
        assertTrue(withoutPictures(variantText).contains("1️⃣ Oferta 1"))
        assertTrue(withoutPictures(variantText).contains("0️⃣ Menu principal"))

        val variantFallback = plain.format(
            OrderReply.ChooseVariant(productName = "Heineken", variants = offers, outOfStockItem = "~~~"),
        )
        assertTrue(variantFallback.startsWith("Um item acabou agorinha. Olha o que ainda tem de *Heineken*:"))
    }

    @Test
    fun `safe code point truncation avoids splitting UTF-16 surrogates across product and contact limits`() {
        // copiedProductName: maxBase = 80 - 8 = 72; emoji nas posições 71..72 não pode ser partido.
        val copied = copiedProductName("A".repeat(71) + "🍺" + "B".repeat(10))
        assertNoUnpairedSurrogates(copied)
        assertTrue("tamanho ${copied.length} <= 80", copied.length <= 80)
        assertTrue(copied.endsWith(" (cópia)"))
        assertEquals("A".repeat(71) + " (cópia)", copied)

        // Limites de OperationalMessageProcessor (40, 120) e OrderStore.cancelReason (240).
        for (limit in listOf(40, 120, 240)) {
            val edge = "X".repeat(limit - 1) + "😀" + "Z".repeat(20)
            val cut = takeCodePointsSafe(edge, limit)
            assertNoUnpairedSurrogates(cut)
            assertEquals("X".repeat(limit - 1), cut)
        }

        // Rótulo curto preservado em truncateLabelPreservingKey; invisíveis limpos em contactDisplayName.
        assertEquals("\u200Ejoão ", truncateLabelPreservingKey("\u200Ejoão ", 120))
        val longInvisible = "\u200B".repeat(20) + "A".repeat(119) + "😀"
        val cleanedLong = truncateLabelPreservingKey(longInvisible, 120)
        assertNoUnpairedSurrogates(cleanedLong)
        assertEquals("A".repeat(119), cleanedLong)
        assertEquals("", takeCodePointsSafe(contactDisplayName("\u200B\u200C"), 120))
    }

    private fun assertNoUnpairedSurrogates(text: String) {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isHighSurrogate()) {
                assertTrue("high surrogate sem par no índice $i", i + 1 < text.length && text[i + 1].isLowSurrogate())
                i += 2
            } else {
                assertFalse("low surrogate solto no índice $i", ch.isLowSurrogate())
                i += 1
            }
        }
    }
}
