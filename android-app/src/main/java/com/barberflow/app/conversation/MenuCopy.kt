package com.barberflow.app.conversation

/**
 * Single source for the fixed numbered-menu copy shared by the coordinator, the preview composer
 * and any future surface that must not drift from what the bot actually sends.
 */
object MenuCopy {
    const val MAIN_OPTIONS = "1 — Agendar horário\n2 — Consultar ou alterar agendamento\n3 — Falar com atendente\nResponda com o número da opção."
    const val REVIEW_MENUS_CTA = "\n1 — Confirmar\n2 — Corrigir\n0 — Menu principal"
    const val REVIEW_HYBRID_CTA = " Digite confirmar para concluir ou voltar para corrigir."
    fun menusFooter(menusOnly: Boolean) = if (menusOnly) "\n0 — Menu principal" else ""
}
