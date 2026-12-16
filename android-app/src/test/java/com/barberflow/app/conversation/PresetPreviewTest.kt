package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test

/** The preset preview must show the owner's edited wording, not only the style's factory text. */
class PresetPreviewTest {
    private fun bubbles(saved: Map<String, String> = emptyMap(), menusOnly: Boolean = false, style: String = "PADRAO") =
        PresetPreview.bubbles(menusOnly, style, emojis = true, formal = false, concise = false, saved = saved)

    @Test fun `empty saved map keeps the factory sample conversation`() {
        val bubbles = bubbles()
        assertTrue(bubbles[0].contains("Como podemos ajudar?"))
        assertTrue(bubbles[0].contains("1️⃣ *Agendar horário*"))
        assertTrue(bubbles[1].contains("Qual serviço você deseja?"))
        assertTrue(bubbles[1].contains("1️⃣ Corte"))
        assertTrue(bubbles[2].contains("*Serviço:* Corte"))
        assertTrue(bubbles[2].contains("*Dia:* 17/09/2026"))
        assertTrue(bubbles[2].contains("Digite *confirmar* para concluir"))
        assertTrue(bubbles[3].contains("✅ *Horário confirmado*"))
        assertTrue(bubbles[3].contains("📅 *Dia:* 17/09/2026"))
        assertTrue(bubbles[3].contains("✂️ *Serviço:* Corte"))
        assertTrue(bubbles[3].contains("💈 *Profissional:* Rafa"))
    }

    @Test fun `owner edits reach the preview bubbles`() {
        val saved = mapOf(
            "menu_question" to "Oi! O que vamos fazer?",
            "confirmed_details" to "{{service}} marcado com {{professional}}!",
            "service_question" to "Qual corte vai querer?")
        val bubbles = bubbles(saved)
        assertTrue(bubbles[0].contains("Oi! O que vamos fazer?"))
        assertTrue(bubbles[1].contains("Qual corte vai querer?"))
        assertTrue(bubbles[3].contains("Corte marcado com Rafa!"))
        assertFalse(bubbles[3].contains("📅 *Dia:*"))
        bubbles.forEach { assertFalse(it.contains("{{")) }
    }

    @Test fun `menus mode shows the menus cta and hybrid shows the typed cta`() {
        val saved = mapOf("review_cta_menus" to "1 — Fechar\n2 — Mudar\n0 — Menu")
        assertTrue(bubbles(saved, menusOnly = true)[2].contains("1 — Fechar"))
        assertFalse(bubbles(saved, menusOnly = false)[2].contains("1 — Fechar"))
        assertTrue(bubbles(saved, menusOnly = false)[2].contains("Digite *confirmar* para concluir"))
    }
}
