package com.barberflow.app.conversation

/**
 * Single source for the fixed numbered-menu copy shared by the coordinator and the preview composer.
 * Review/cancel wording lives in MessageTemplates.definitions (owner-editable); navigation
 * footers stay here because they are engine contract, not words.
 */
object MenuCopy {
    const val MAIN_LINES = "1 — Agendar horário\n2 — Consultar ou alterar agendamento\n3 — Falar com atendente"
    const val MAIN_FOOTER = "Responda com o número da opção."
    fun menusFooter(menusOnly: Boolean) = if (menusOnly) "\n0 — Menu principal" else ""
}

/** Joins the screen bands (question, options, instruction) with a newline, skipping blank bands. */
internal fun joinBands(vararg bands: String): String = bands.filter { it.isNotBlank() }.joinToString("\n")
