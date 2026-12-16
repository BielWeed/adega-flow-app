package com.barberflow.app.conversation

/**
 * Factory texts of the service-preset text styles. The barber's edited template (a saved row that
 * differs from the factory body) always wins; these variants only replace untouched factory text.
 * Authoring is incremental: a missing entry falls back to the PADRAO factory body.
 * Intro bodies must NOT repeat the fixed question the coordinator always appends after the intro
 * (e.g. choose_service already renders "Qual serviço você deseja?" as instructions).
 */
object ConversationStyles {
    const val PADRAO = "PADRAO"
    const val FORMAL = "FORMAL"
    const val DESCONTRAIDO = "DESCONTRAIDO"
    const val ENXUTO = "ENXUTO"
    const val PERSONALIZADO = "PERSONALIZADO"
    val presetIds = listOf(PADRAO, FORMAL, DESCONTRAIDO, ENXUTO)
    fun label(id: String): String = when (id) {
        PADRAO -> "Padrão"
        FORMAL -> "Formal"
        DESCONTRAIDO -> "Descontraído"
        ENXUTO -> "Enxuto"
        PERSONALIZADO -> "Personalizado"
        else -> "Padrão"
    }

    private val formalBodies = mapOf(
        "greeting" to "*Olá!* Seja bem-vindo à nossa barbearia.",
        "invalid" to "*Não foi possível compreender sua resposta.* Podemos tentar novamente?",
        "choose_service" to "*Temos prazer em atendê-lo.*",
        "choose_professional" to "*Excelente escolha.*",
        "choose_date" to "*Qual data lhe seria mais conveniente?*",
        "choose_time" to "*Qual horário o senhor prefere?*",
        "review" to "*Por favor, confirme os dados abaixo:*",
        "confirmed" to "*Horário confirmado.* Agradecemos a preferência e aguardamos sua visita.",
        "cancelled" to "*Agendamento cancelado.* Será um prazer atendê-lo em outra ocasião.",
        "rescheduled" to "*Agendamento atualizado com sucesso.*",
        "appointments" to "*Seus próximos horários:*",
        "expired" to "*Notamos que faz algum tempo desde sua última mensagem.* Como podemos ajudá-lo?",
        "unavailable" to "*Este horário não está mais disponível.* Deseja escolher outro?",
        "complete" to "*Esta solicitação já foi concluída.* Podemos ajudar em algo mais?",
    )
    private val descontraidoBodies = mapOf(
        "greeting" to "*E aí, tudo joia?* ✂️",
        "invalid" to "*Opa, não entendi!* Manda de novo?",
        "choose_service" to "✂️ *Bora agendar!*",
        "choose_professional" to "*Show!*",
        "choose_date" to "📅 *Qual dia fica melhor pra você?*",
        "choose_time" to "⏰ *Que horas fica bom pra você?*",
        "review" to "📅 *Confere aí se está tudo certo:*",
        "confirmed" to "✅ *Fechou! Horário reservado, te esperamos!*",
        "cancelled" to "*Cancelado!* Quando quiser, é só chamar.",
        "rescheduled" to "✅ *Remarcado!* Anota aí o novo horário.",
        "appointments" to "📅 *Olha seus próximos horários:*",
        "expired" to "*Quanto tempo!* Vamos começar de novo?",
        "unavailable" to "*Ih, esse horário acabou de voar!* Escolhe outro?",
        "complete" to "*Isso aí já foi feito!* Quer agendar outro?",
    )
    private val enxutoBodies = mapOf(
        "greeting" to "*Olá!*",
        "invalid" to "*Não entendi.* Tente novamente.",
        "choose_service" to "*Vamos agendar.*",
        "choose_professional" to "*Boa escolha.*",
        "choose_date" to "*Qual dia?*",
        "choose_time" to "*Qual horário?*",
        "review" to "*Confirme os dados:*",
        "confirmed" to "*Confirmado!* Até lá.",
        "cancelled" to "*Cancelado.*",
        "rescheduled" to "*Remarcado.*",
        "appointments" to "*Seus horários:*",
        "expired" to "*Vamos começar de novo?*",
        "unavailable" to "*Indisponível.* Escolha outro.",
        "complete" to "*Já concluído.* Digite *menu* para recomeçar.",
    )
    private val emoji = Regex("[\\x{1F000}-\\x{1FAFF}\\x{1F1E6}-\\x{1F1FF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{2300}-\\x{23FF}\\x{2139}\\x{20E3}\\x{FE00}-\\x{FE0F}\\x{200D}]")

    /** Factory body for a conversation template under the chosen text style. */
    fun body(key: String, presetId: String, emojis: Boolean, formal: Boolean, concise: Boolean): String {
        val default = MessageTemplates.defaultBody(key)
        return when (presetId) {
            FORMAL -> formalBodies[key] ?: default
            DESCONTRAIDO -> descontraidoBodies[key] ?: default
            ENXUTO -> enxutoBodies[key] ?: default
            PERSONALIZADO -> {
                var text = default
                if (formal) text = formalBodies[key] ?: text
                if (concise) text = enxutoBodies[key] ?: text
                if (!emojis) text = stripEmojis(text)
                text
            }
            else -> default
        }
    }

    fun stripEmojis(text: String): String =
        emoji.replace(text, "")
            .replace(Regex(" {2,}"), " ")
            .replace(Regex(" +(\r?\n)"), "$1")
            .replace(Regex("(\r?\n) +"), "$1")
            .trim()
}
