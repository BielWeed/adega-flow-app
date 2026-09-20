package com.barberflow.app.conversation

/**
 * Pure sample conversation used by the preset preview in Settings: same text styles, numbered-menu
 * copy and frame renderer as the bot, with fictional data and no messaging side effect.
 */
object PresetPreview {
    fun bubbles(menusOnly: Boolean, stylePresetId: String, emojis: Boolean, formal: Boolean, concise: Boolean,
        frameStyle: String, frameTitle: String): List<String> {
        fun body(key: String) = ConversationStyles.body(key, stylePresetId, emojis, formal, concise)
        fun framed(text: String) = MessageFrameRenderer.render(text, frameStyle, frameTitle)
        val main = framed("${body("greeting")}\n${MenuCopy.MAIN_OPTIONS}")
        val service = framed("${body("choose_service")}\n1 — Corte\n2 — Barba\nResponda com o número ou digite menu para voltar.${MenuCopy.menusFooter(menusOnly)}")
        val review = framed("${body("review")}\nConfira seu agendamento: Corte, Rafa, 17/09/2026 às 10:00." +
            if (menusOnly) MenuCopy.REVIEW_MENUS_CTA else MenuCopy.REVIEW_HYBRID_CTA)
        val confirmed = framed("${body("confirmed")}\nAgendamento confirmado! Corte com Rafa, 17/09/2026 às 10:00.")
        return listOf(main, service, review, confirmed)
    }
}
