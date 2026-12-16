package com.barberflow.app.conversation

/**
 * Pure sample conversation used by the preset preview in Settings: same text styles, numbered-menu
 * copy as the bot, with fictional data and no messaging side effect.
 * `saved` carries the owner's edited templates so the preview shows what the bot will actually send.
 */
object PresetPreview {
    fun bubbles(menusOnly: Boolean, stylePresetId: String, emojis: Boolean, formal: Boolean, concise: Boolean,
        saved: Map<String, String> = emptyMap()): List<String> {
        fun rendered(key: String, values: Map<String, String> = emptyMap()) =
            MessageTemplates.render(key, MessageTemplates.editedBody(key, saved[key]), values,
                styleBody = ConversationStyles.body(key, stylePresetId, emojis, formal, concise))
        val main = joinBands("${rendered("greeting")}\n${rendered("menu_question")}", MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER)
        val service = joinBands("${rendered("choose_service")}\n${rendered("service_question")}", "1 — Corte\n2 — Barba",
            "Responda com o número ou digite menu para voltar.${MenuCopy.menusFooter(menusOnly)}")
        val revisao = "${rendered("review")}\nConfira seu agendamento: Corte, Rafa, 17/09/2026 às 10:00."
        val review = if (menusOnly) joinBands(revisao, rendered("review_cta_menus"))
            else "$revisao ${rendered("review_cta_hybrid")}"
        val confirmed = "${rendered("confirmed")}\n" +
            rendered("confirmed_details", mapOf("client" to "Alex", "service" to "Corte", "professional" to "Rafa", "date" to "17/09/2026", "time" to "10:00"))
        return listOf(main, service, review, confirmed)
    }
}
