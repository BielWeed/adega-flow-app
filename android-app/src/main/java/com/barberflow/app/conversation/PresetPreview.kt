package com.barberflow.app.conversation

/**
 * Pure sample conversation used by the preset preview in Settings: same text styles, numbered-menu
 * copy and frame renderer as the bot, with fictional data and no messaging side effect.
 * `saved` carries the owner's edited templates so the preview shows what the bot will actually send.
 */
object PresetPreview {
    fun bubbles(menusOnly: Boolean, stylePresetId: String, emojis: Boolean, formal: Boolean, concise: Boolean,
        frameStyle: String, frameTitle: String, saved: Map<String, String> = emptyMap()): List<String> {
        fun rendered(key: String, values: Map<String, String> = emptyMap()) =
            MessageTemplates.render(key, MessageTemplates.editedBody(key, saved[key]), values,
                styleBody = ConversationStyles.body(key, stylePresetId, emojis, formal, concise))
        fun framed(text: String) = MessageFrameRenderer.render(text, frameStyle, frameTitle)
        // A prévia espelha a anatomia das telas: com moldura ativa, faixas separadas por ─── (vira ├─┤).
        val ativa = MessageFrame.forName(frameStyle) != MessageFrame.NENHUMA
        val main = framed(joinBands(ativa, "${rendered("greeting")}\n${rendered("menu_question")}", MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER))
        val service = framed(joinBands(ativa, "${rendered("choose_service")}\n${rendered("service_question")}", "1 — Corte\n2 — Barba",
            "Responda com o número ou digite menu para voltar.${MenuCopy.menusFooter(menusOnly)}"))
        val revisao = "${rendered("review")}\nConfira seu agendamento: Corte, Rafa, 17/09/2026 às 10:00."
        val review = if (menusOnly) framed(joinBands(ativa, revisao, rendered("review_cta_menus")))
            else framed("$revisao ${rendered("review_cta_hybrid")}")
        val confirmed = framed("${rendered("confirmed")}\n" +
            rendered("confirmed_details", mapOf("client" to "Alex", "service" to "Corte", "professional" to "Rafa", "date" to "17/09/2026", "time" to "10:00")))
        return listOf(main, service, review, confirmed)
    }
}
