package com.barberflow.app.adega.conversation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProductEmojiTest {
    @Test
    fun eachKindOfProductHasItsOwn() {
        val expected = mapOf(
            "🍺" to listOf("Cervejas", "Cerveja lata", "Nossas cervejas", "Chopp", "Bebidas: cervejas", "Brejas da Casa"),
            "🍷" to listOf("Vinhos", "Vinhos e Espumantes", "Vinho tinto suave"),
            "🍾" to listOf("Espumantes", "Champanhe"),
            "🥃" to listOf("Destilados", "Whisky", "Whiskys", "Uísque 12 anos", "Cachaças", "Destilados e Combos", "Licores", "Água ardente"),
            "🍸" to listOf("Gin", "Vodka", "Vodkas"),
            "🥤" to listOf("Refrigerantes", "Refrigerantes e Águas", "Sucos", "Água tônica", "Sem álcool", "Bebidas não alcoólicas"),
            "⚡" to listOf("Energéticos", "Red Bull 250 ml"),
            "💧" to listOf("Água", "Águas", "Água mineral com gás"),
            "🥥" to listOf("Água de coco", "Coco verde"),
            "🧊" to listOf("Gelo", "Gelo e Carvão", "Gelo saborizado"),
            "🔥" to listOf("Carvão", "Carvão 5 kg"),
            "🍟" to listOf("Petiscos", "Salgadinhos", "Porções", "Tira-Gosto"),
            "🥜" to listOf("Amendoim", "Amendoins"),
            "🍹" to listOf("Drinks", "Copão de Whisky", "Caipirinhas"),
            "🍫" to listOf("Chocolates"),
            "🚬" to listOf("Cigarros"),
        )
        for ((emoji, names) in expected) for (name in names) assertEquals(name, emoji, emojiOfName(name))
    }

    @Test
    fun whatTheNameDoesNotSayIsNeverGuessed() {
        for (name in listOf("Heineken", "Litrão Coca-Cola", "Ice Tea", "Outros", "Diversos", "Vinhedo", "Aguardando", "Gelatina", "Cervejaria do Zé", "Combo", "Kits Churrasco", "Copos e Taças", "Combos e Destilados", "", "123")) {
            assertNull(name, emojiOfName(name))
        }
    }

    @Test
    fun theProductTakesTheOneOfItsCategoryAndBundlesStayNeutral() {
        val fixture = AdegaTestFixture
        val emojis = ProductEmojis(fixture.catalog)
        assertEquals("🍺", emojis.ofLabel("Brahma 350 ml"))
        assertEquals("🍺", ProductEmojis(null).ofLabel("Heineken", "Cervejas"))
        assertEquals("🍷", ProductEmojis(null).ofLabel("Vinho Chileno", "Promoções"))
        assertEquals(NEUTRAL_EMOJI, ProductEmojis(null).ofLabel("Combo Gin + Energético", "Destilados e Combos"))
        assertEquals(NEUTRAL_EMOJI, ProductEmojis(null).ofCategory("Diversos"))
        // A loja já pôs o dela: não ganha outro.
        assertEquals("", ProductEmojis(null).ofCategory("🍻 Geladas"))
    }
}
