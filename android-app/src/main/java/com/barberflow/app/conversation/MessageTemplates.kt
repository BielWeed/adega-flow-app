package com.barberflow.app.conversation

data class MessageTemplateDefinition(val key: String, val label: String, val body: String, val tags: Set<String>)
data class MessageDraft(val body: String, val baseline: String) {
    fun refresh(saved: String): MessageDraft = if (body != baseline) this else MessageDraft(saved, saved)
}

object MessageTemplates {
    val tagLabels = linkedMapOf("client" to "Nome do cliente", "service" to "Serviço", "professional" to "Profissional", "date" to "Data", "time" to "Horário")
    private val client = setOf("client")
    private val service = client + "service"
    private val professional = service + "professional"
    private val all = tagLabels.keys.toSet()
    val definitions = listOf(
        MessageTemplateDefinition("greeting", "Boas-vindas", "Olá! Que bom ter você por aqui. ✂️", client),
        MessageTemplateDefinition("invalid", "Resposta não reconhecida", "Não consegui entender sua escolha. Vamos tentar de novo?", client),
        MessageTemplateDefinition("choose_service", "Escolha do serviço", "Perfeito! Vamos agendar um horário.", client),
        MessageTemplateDefinition("choose_professional", "Escolha do profissional", "Boa escolha! Agora o profissional.", service),
        MessageTemplateDefinition("choose_date", "Escolha da data", "Qual dia fica melhor para você?", professional),
        MessageTemplateDefinition("choose_time", "Escolha do horário", "Agora vamos escolher o horário.", professional + "date"),
        MessageTemplateDefinition("review", "Revisão antes de confirmar", "Confira os detalhes antes de confirmar:", all),
        MessageTemplateDefinition("confirmed", "Agendamento confirmado", "Tudo certo! Seu horário está reservado. Até lá! ✂️", all),
        MessageTemplateDefinition("cancelled", "Cancelamento concluído", "Seu agendamento foi cancelado. Quando quiser, podemos marcar outro horário.", all),
        MessageTemplateDefinition("rescheduled", "Reagendamento concluído", "Pronto! Seu agendamento foi atualizado.", all),
        MessageTemplateDefinition("appointments", "Consulta de agendamentos", "Vamos conferir seus próximos horários:", client),
        MessageTemplateDefinition("expired", "Conversa expirada", "Faz um tempinho desde nossa última mensagem. Vamos começar novamente?", client),
        MessageTemplateDefinition("unavailable", "Horário indisponível", "Esse horário não está mais disponível. Vamos escolher outro?", client),
        MessageTemplateDefinition("complete", "Ação já concluída", "Essa ação já foi concluída. Posso ajudar com mais alguma coisa?", client)
    )
    private val token = Regex("\\{\\{([a-z]+)\\}\\}")
    fun defaultBody(key: String): String = definitions.first { it.key == key }.body
    fun validate(key: String, body: String): Boolean {
        val definition = definitions.firstOrNull { it.key == key } ?: return false
        if (body.isBlank() || body.length > 1000 || body.any { (it.code < 32 && it != '\n' && it != '\t') || it in '\uE000'..'\uF8FF' }) return false
        if (token.findAll(body).any { it.groupValues[1] !in definition.tags }) return false
        return token.replace(body, "").none { it == '{' || it == '}' }
    }
    /** Single replacement pass: customer values can never inject another placeholder. */
    fun render(key: String, overrideBody: String?, values: Map<String, String>, fallback: String? = null, styleBody: String? = null): String {
        val default = defaultBody(key)
        // Existing preferences predate templates: braces in them are literal text.
        if (overrideBody == null && fallback != null) return fallback
        val candidate = overrideBody ?: styleBody ?: default
        if (!validate(key, candidate) || token.findAll(candidate).any { values[it.groupValues[1]].isNullOrBlank() }) return default
        return token.replace(candidate) { values.getValue(it.groupValues[1]).take(240) }
    }
}

object MessageEditorCodec {
    private val symbols = MessageTemplates.tagLabels.keys.withIndex().associate { (i, tag) -> tag to (0xE000 + i).toChar().toString() }
    fun symbol(tag: String): String = symbols.getValue(tag)
    fun tagFor(character: Char): String? = symbols.entries.firstOrNull { it.value[0] == character }?.key
    fun toEditor(body: String): String = symbols.entries.fold(body) { text, (tag, symbol) -> text.replace("{{$tag}}", symbol) }
    fun toBody(text: String): String = text.map { character -> tagFor(character)?.let { "{{$it}}" } ?: character.toString() }.joinToString("")
    private fun label(character: Char): String = tagFor(character)?.let { "[${MessageTemplates.tagLabels.getValue(it)}]" } ?: character.toString()
    fun display(text: String): String = text.map(::label).joinToString("")
    fun toVisual(text: String, offset: Int): Int = text.take(offset.coerceIn(0, text.length)).sumOf { label(it).length }
    fun toOriginal(text: String, offset: Int): Int {
        var visual = 0
        for ((index, character) in text.withIndex()) {
            val length = label(character).length
            if (offset < visual + length) return if (offset - visual <= length / 2) index else index + 1
            visual += length
        }
        return text.length
    }
}
