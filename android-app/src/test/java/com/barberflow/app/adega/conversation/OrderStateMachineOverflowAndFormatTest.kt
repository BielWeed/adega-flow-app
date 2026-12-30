package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.messaging.MAX_OUTBOUND_BODY_LENGTH
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderStateMachineOverflowAndFormatTest {

    private val machine = OrderStateMachine(newOrderKey = { "key-next" })
    private val withEmojis = OrderReplyFormatter(withEmojis = true)
    private val plain = OrderReplyFormatter(withEmojis = false)

    // --- Item 1: overflow de quantidade e Int em handleQuantity ---

    @Test
    fun `adding Int MAX_VALUE or overflowing digits never crashes or wraps negative`() {
        val ctx = AdegaTestFixture.context()
        val offer = AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!
        val existingLine = toCartLine(offer, quantity = 10)
        val state = OrderConversationState(
            step = OrderStep.QUANTITY,
            orderKey = "key-overflow",
            cart = listOf(existingLine),
            selectedProductId = offer.product.id,
            selectedVariantId = offer.variant.id,
            selectedTemperature = offer.temperature,
        )

        for (raw in listOf("2147483647", "2147483640", "9999999999", "*9999999999*", "9️⃣".repeat(10))) {
            val decision = machine.handle(state, OrderInput(raw), ctx) as OrderDecision.Reply
            assertEquals("entrada '$raw' deve devolver QuantityTooHigh", OrderReply.QuantityTooHigh(50), decision.reply)
            assertEquals(OrderStep.QUANTITY, decision.next.step)
            assertEquals(10, decision.next.cart.single().quantity)
        }
    }

    @Test
    fun `editing last line with overflowing digits returns QuantityTooHigh and keeps cart intact`() {
        val ctx = AdegaTestFixture.context()
        val offer = AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!
        val state = OrderConversationState(
            step = OrderStep.QUANTITY,
            orderKey = "key-edit-overflow",
            cart = listOf(toCartLine(offer, quantity = 2)),
        )

        val decision = machine.handle(state, OrderInput("9999999999"), ctx) as OrderDecision.Reply
        assertEquals(OrderReply.QuantityTooHigh(50), decision.reply)
        assertEquals(OrderStep.QUANTITY, decision.next.step)
        assertEquals(2, decision.next.cart.single().quantity)
    }

    @Test
    fun `overflowing digits respect exhausted stock, zero-only stays invalid, and helper preserves parseQuantity contract`() {
        assertNull(parseQuantity("9999999999"))
        assertTrue(isQuantityOverflow("9999999999"))
        assertTrue(isQuantityOverflow("*9999999999*"))
        assertTrue(isQuantityOverflow("9️⃣".repeat(10)))
        assertFalse(isQuantityOverflow("000000000000"))
        assertFalse(isQuantityOverflow("2147483647"))
        assertFalse(isQuantityOverflow("9999999999 unidades"))
        assertFalse(isQuantityOverflow("-9999999999"))

        val baseCtx = AdegaTestFixture.context()
        val offer = AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!
        val baseState = OrderConversationState(
            step = OrderStep.QUANTITY,
            orderKey = "key-zero",
            cart = listOf(toCartLine(offer, quantity = 2)),
            selectedProductId = offer.product.id,
            selectedVariantId = offer.variant.id,
            selectedTemperature = offer.temperature,
        )
        val allZeros = machine.handle(baseState, OrderInput("000000000000"), baseCtx) as OrderDecision.Reply
        assertEquals(OrderReply.QuantityInvalid, allZeros.reply)

        val limitedCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == offer.variant.id) it.copy(stockCount = 2) else it
            },
        )
        val noStockCtx = AdegaTestFixture.context(catalog = limitedCatalog)
        val noStockDecision = machine.handle(baseState, OrderInput("9999999999"), noStockCtx) as OrderDecision.Reply
        assertFalse(
            "sem estoque restante não deve sugerir limite de 50 unidades",
            noStockDecision.reply is OrderReply.QuantityTooHigh,
        )

        val partialCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == offer.variant.id) it.copy(stockCount = 7) else it
            },
        )
        val partialCtx = AdegaTestFixture.context(catalog = partialCatalog)
        val partialAdd = machine.handle(baseState, OrderInput("9999999999"), partialCtx) as OrderDecision.Reply
        assertEquals(OrderReply.QuantityAboveStock(5), partialAdd.reply)

        val editState = baseState.copy(
            selectedProductId = null,
            selectedVariantId = null,
            selectedTemperature = null,
        )
        val partialEdit = machine.handle(editState, OrderInput("9999999999"), partialCtx) as OrderDecision.Reply
        assertEquals(OrderReply.QuantityAboveStock(7), partialEdit.reply)

        val ampleCatalog = AdegaTestFixture.catalog.copy(
            variants = AdegaTestFixture.catalog.variants.map {
                if (it.id == offer.variant.id) it.copy(stockCount = 100) else it
            },
        )
        val ampleCtx = AdegaTestFixture.context(catalog = ampleCatalog)
        val ampleAdd = machine.handle(baseState, OrderInput("9999999999"), ampleCtx) as OrderDecision.Reply
        assertEquals(OrderReply.QuantityTooHigh(50), ampleAdd.reply)
    }

    @Test
    fun `boundary quantities around maxAllowed and lowered store limit work safely`() {
        val offer = AdegaTestFixture.catalog.offer("p-skol-litrao", "v-skol-1l", Temperature.COLD)!!
        val state = OrderConversationState(
            step = OrderStep.QUANTITY,
            orderKey = "key-boundary",
            cart = listOf(toCartLine(offer, quantity = 10)),
            selectedProductId = offer.product.id,
            selectedVariantId = offer.variant.id,
            selectedTemperature = offer.temperature,
        )
        val ctx = AdegaTestFixture.context()

        val exact = machine.handle(state, OrderInput("40"), ctx) as OrderDecision.Reply
        assertEquals(50, exact.next.cart.single().quantity)

        val over = machine.handle(state, OrderInput("41"), ctx) as OrderDecision.Reply
        assertEquals(OrderReply.QuantityTooHigh(50), over.reply)

        val loweredCtx = AdegaTestFixture.context(
            settings = AdegaTestFixture.settings.copy(maxUnitsPerItem = 5),
        )
        val alreadyAbove = machine.handle(state, OrderInput("1"), loweredCtx) as OrderDecision.Reply
        assertEquals(OrderReply.QuantityTooHigh(5), alreadyAbove.reply)

        var current = state
        repeat(3) {
            val step = machine.handle(current, OrderInput("9999999999"), ctx) as OrderDecision.Reply
            assertEquals(OrderReply.QuantityTooHigh(50), step.reply)
            current = step.next
        }
        val fourth = machine.handle(current, OrderInput("9999999999"), ctx) as OrderDecision.Reply
        assertEquals(OrderStep.HANDOFF, fourth.next.step)
        assertEquals(listOf(OrderEffect.MarkAttention(AttentionReason.LOOP)), fourth.effects)
    }

    // --- Item 2: orçamento < 4000 chars em PriceChangedConfirm e AskBottleReturn ---

    @Test
    fun `PriceChangedConfirm with 30 long changed items and full cart stays below 4000 chars and keeps review options`() {
        val cart = (1..OrderConversationState.MAX_CART_LINES).map { i ->
            CartLine(
                productId = "p-$i",
                variantId = "v-$i",
                temperature = Temperature.COLD,
                quantity = 2,
                unitPriceCents = 1_500L,
                productName = "Cerveja Especial Longo Nome $i " + "X".repeat(80),
                variantLabel = "Lata 350 ml fardo c/ 12",
                isAlcoholic = true,
            )
        }
        val review = OrderReply.Review(
            cart = cart,
            neighborhood = "Jardim América",
            deliveryFeeCents = 700L,
            addressDisplay = "A".repeat(240),
            paymentMethod = PaymentMethod.PIX,
            eta = "30 a 45 min",
        )
        val changed = (1..30).map { i -> "Item Atualizado $i " + "Y".repeat(120) }
        val reply = OrderReply.PriceChangedConfirm(changedItems = changed, review = review)

        for (formatter in listOf(withEmojis, plain)) {
            val text = formatter.format(reply)
            assertTrue("tamanho ${text.length} deve ficar abaixo de $MAX_OUTBOUND_BODY_LENGTH", text.length < MAX_OUTBOUND_BODY_LENGTH)
            assertTrue(text.contains(" e mais "))
            assertTrue(text.contains("*Subtotal:*"))
            assertTrue(text.contains("*Total:*"))
            val words = withoutPictures(text)
            assertTrue(words.contains("1️⃣ *Confirmar pedido*"))
            assertTrue(words.contains("2️⃣ *Alterar itens*"))
            assertTrue(words.contains("3️⃣ *Alterar pagamento*"))
            assertTrue(words.contains("4️⃣ *Alterar endereço*"))
            assertTrue(words.contains("0️⃣ Menu principal"))
        }
    }

    @Test
    fun `PriceChangedConfirm preserves normal lists, falls back on markers-only items, and never splits surrogates`() {
        val line = toCartLine(AdegaTestFixture.catalog.offer("p-heineken", "v-heineken-fardo", Temperature.COLD)!!)
        val review = OrderReply.Review(
            cart = listOf(line),
            neighborhood = "Centro",
            deliveryFeeCents = 500L,
            addressDisplay = "Rua das Flores, 120",
            paymentMethod = PaymentMethod.CASH,
            eta = "30 a 45 min",
        )

        val pair = withEmojis.format(OrderReply.PriceChangedConfirm(listOf("Heineken", "Brahma"), review))
        assertTrue(pair.startsWith("⚠️ O preço de *Heineken e Brahma* foi atualizado."))

        val markersOnly = withEmojis.format(OrderReply.PriceChangedConfirm(listOf("***", "___"), review))
        assertTrue(markersOnly.startsWith("⚠️ O valor do pedido foi atualizado."))

        val emojiLong = "A".repeat(78) + "🍺" + "B".repeat(40)
        val emojiFormatted = withEmojis.format(OrderReply.PriceChangedConfirm(listOf(emojiLong), review))
        assertNoUnpairedSurrogates(emojiFormatted)
        assertTrue(emojiFormatted.length < MAX_OUTBOUND_BODY_LENGTH)
    }

    @Test
    fun `AskBottleReturn summarizes long item lists below 4000 chars and handles empty list cleanly`() {
        val longItems = (1..30).map { i -> "Garrafa Retornável $i " + "Z".repeat(140) }
        val reply = OrderReply.AskBottleReturn(quantity = 30, items = longItems, totalCents = 15_000L)

        for (formatter in listOf(withEmojis, plain)) {
            val text = formatter.format(reply)
            assertTrue("tamanho ${text.length} deve ficar abaixo de $MAX_OUTBOUND_BODY_LENGTH", text.length < MAX_OUTBOUND_BODY_LENGTH)
            assertTrue(text.contains(" e mais "))
            val words = withoutPictures(text)
            assertTrue(words.contains("1️⃣ *Sim, tenho 30 cascos para trocar*"))
            assertTrue(words.contains("2️⃣ *Não tenho casco*"))
            assertTrue(words.contains("0️⃣ Menu principal"))
        }

        val emptyFormatted = plain.format(OrderReply.AskBottleReturn(quantity = 1, items = emptyList(), totalCents = 500L))
        assertFalse(emptyFormatted.contains("()"))
        assertTrue(emptyFormatted.contains("1 garrafa retornável"))
    }

    // --- Item 4: invisíveis e espaços Unicode em OrderInputParsing ---

    @Test
    fun `invisible format and unicode space characters are cleaned in commands and number parsers`() {
        val invisibles = listOf(
            '\u00A0', '\u200B', '\u200C', '\u200D', '\u061C',
            '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
            '\u2066', '\u2067', '\u2068', '\u2069',
            '\u200E', '\u200F', '\uFEFF',
        )
        for (ch in invisibles) {
            val code = ch.code.toString(16)
            assertEquals("normalize U+$code", "apagar", normalizeCommand("${ch}Apagar$ch"))
            assertTrue("isApagar U+$code", isApagarCommand(normalizeCommand("${ch}*APAGAR*$ch")))
            assertTrue("isStatus U+$code", isStatusCommand(normalizeCommand("${ch}status$ch")))
            assertTrue("isBack U+$code", isBackCommand(normalizeCommand("${ch}voltar$ch")))
            assertTrue("isMenu U+$code", isMenuCommand(normalizeCommand("${ch}menu$ch"), "${ch}menu$ch"))
            assertEquals("parseMenuNumber U+$code", 1, parseMenuNumber("${ch}1$ch"))
            assertEquals("parseMenuNumber bold U+$code", 2, parseMenuNumber("${ch}*2*$ch"))
            assertEquals("parsePlainMenuNumber U+$code", 3, parsePlainMenuNumber("${ch}3$ch"))
            assertEquals("parseQuantity U+$code", 4, parseQuantity("${ch}*4*$ch"))
            assertEquals("parseCashChange U+$code", CashAnswer.Amount(5_000L), parseCashChange("${ch}50$ch"))
        }
    }

    @Test
    fun `internal unicode spaces and invisibles work without breaking ZWJ emoji commands or names`() {
        assertEquals("apagar dados", normalizeCommand("apagar\u00A0dados"))
        assertEquals("falar com a loja", normalizeCommand("falar\u2003com\u00A0a\u3000loja"))
        assertEquals("apagar", normalizeCommand("apag\u200Bar"))
        assertEquals("status", normalizeCommand("sta\u200Ctus"))
        assertEquals("voltar", normalizeCommand("vol\u200Dtar"))

        assertEquals(1, parseMenuNumber("opção\u00A0\u200B1"))
        assertEquals(1, parseMenuNumber("opção\u200B 1"))
        assertNull(parseMenuNumber("opção\u00A0"))
        assertNull(parseMenuNumber("opção\n1"))

        assertEquals(CashAnswer.NoChange, parseCashChange("sem\u202Ftroco"))
        assertEquals(CashAnswer.Amount(10_000L), parseCashChange("troco\u00A0para\u00A0100"))

        assertTrue(isHumanCommand(normalizeCommand("atendente 👨‍🍳")))
        assertEquals("João Silva", parseOrderClientName("João Silva"))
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
