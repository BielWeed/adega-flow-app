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
        val main = joinBlocks(rendered("greeting"), rendered("menu_question"), MenuCopy.MAIN_LINES, MenuCopy.MAIN_FOOTER)
        val service = joinBlocks(rendered("choose_service"), rendered("service_question"), "1️⃣ Corte\n2️⃣ Barba",
            "Responda com o *número* ou digite *menu* para voltar.${MenuCopy.menusFooter(menusOnly)}")
        val revisao = "*Serviço:* Corte\n*Profissional:* Rafa\n*Dia:* 17/09/2026\n*Hora:* 10:00"
        val review = joinBlocks(rendered("review"), revisao, rendered(if (menusOnly) "review_cta_menus" else "review_cta_hybrid"))
        val confirmed = joinBlocks(
            rendered("confirmed"),
            rendered("confirmed_details", mapOf("client" to "Alex", "service" to "Corte", "professional" to "Rafa", "date" to "17/09/2026", "time" to "10:00")),
        )
        return listOf(main, service, review, confirmed)
    }
}
