package com.barberflow.app.conversation

/**
 * Single source for the fixed numbered-menu copy shared by the coordinator and the preview composer.
 * Review/cancel wording lives in MessageTemplates.definitions (owner-editable); navigation
 * footers stay here because they are engine contract, not words.
 */
object MenuCopy {
    const val MAIN_LINES = "1️⃣ *Agendar horário*\n2️⃣ *Consultar ou alterar agendamento*\n3️⃣ *Falar com atendente*"
    const val MAIN_FOOTER = "Responda com o *número* da opção."
    const val TIME_PAGE_SIZE = 12
    const val MORE_TIMES_LABEL = "Ver mais horários"
    const val MORNING_HEADER = "*🌅 Manhã*"
    const val AFTERNOON_HEADER = "*☀️ Tarde*"
    const val EVENING_HEADER = "*🌙 Noite*"
    fun menusFooter(menusOnly: Boolean) = if (menusOnly) "\n0️⃣ Menu principal" else ""
    fun numberPrefix(index: Int): String = when (index) {
        0 -> "0️⃣"
        1 -> "1️⃣"
        2 -> "2️⃣"
        3 -> "3️⃣"
        4 -> "4️⃣"
        5 -> "5️⃣"
        6 -> "6️⃣"
        7 -> "7️⃣"
        8 -> "8️⃣"
        9 -> "9️⃣"
        10 -> "🔟"
        else -> "*$index.*"
    }
}

/** Joins the screen bands (question, options, instruction) with a newline, skipping blank bands. */
internal fun joinBands(vararg bands: String): String = bands.filter { it.isNotBlank() }.joinToString("\n")

/** Joins visual WhatsApp message blocks with a blank line between them, skipping blank blocks. */
internal fun joinBlocks(vararg blocks: String): String = blocks.filter { it.isNotBlank() }.joinToString("\n\n")
