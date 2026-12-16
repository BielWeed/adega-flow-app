package com.barberflow.app.mensagens

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.MessageTemplateDefinition
import com.barberflow.app.conversation.MessageTemplates
import com.barberflow.app.data.ConversationPreferencesEntity

/** Rótulo seguro quando uma chave não tem tradução humana cadastrada — nunca mostra o código bruto. */
const val FALLBACK_TEMPLATE_LABEL = "Mensagem do atendimento"

/** Dados fictícios usados nas prévias das mensagens (mesmo conjunto da prévia do editor). */
val SAMPLE_PREVIEW_VALUES: Map<String, String> = mapOf(
    "client" to "Alex",
    "service" to "Corte",
    "professional" to "Rafa",
    "date" to "17/09/2026",
    "time" to "14:30",
)

data class EstiloOption(
    val id: String,
    val title: String,
    val example: String,
)

data class ModoRespostaOption(
    val menusOnly: Boolean,
    val title: String,
    val example: String,
)

data class StylePresetSelection(
    val stylePresetId: String,
    val styleEmojis: Boolean,
    val styleFormal: Boolean,
    val styleConcise: Boolean,
)

data class PreviewStage(
    val index: Int,
    val label: String,
)

val PREVIEW_STAGES: List<PreviewStage> = listOf(
    PreviewStage(0, "Início"),
    PreviewStage(1, "Serviços"),
    PreviewStage(2, "Revisão"),
    PreviewStage(3, "Confirmado"),
)

private val TEMPLATE_HUMAN_LABELS: Map<String, String> = mapOf(
    "greeting" to "Boas-vindas",
    "invalid" to "Quando não entende",
    "choose_service" to "Escolha do serviço",
    "choose_professional" to "Escolha do profissional",
    "choose_date" to "Escolha do dia",
    "choose_time" to "Escolha do horário",
    "review" to "Conferir antes de confirmar",
    "confirmed" to "Confirmação do horário",
    "cancelled" to "Horário cancelado",
    "rescheduled" to "Horário remarcado",
    "appointments" to "Próximos horários do cliente",
    "expired" to "Quando o cliente demora a responder",
    "unavailable" to "Horário não disponível",
    "complete" to "Pedido já concluído",
    "menu_question" to "Pergunta do menu inicial",
    "service_question" to "Pergunta dos serviços",
    "professional_question" to "Pergunta dos profissionais",
    "date_instruction_menus" to "Como escolher o dia (só números)",
    "date_instruction_hybrid" to "Como escolher o dia (número ou data)",
    "time_instruction_menus" to "Como escolher o horário (só números)",
    "time_instruction_hybrid" to "Como escolher o horário (número ou hora)",
    "confirmed_details" to "Resumo do horário confirmado",
    "cancelled_details" to "Resumo do cancelamento",
    "rescheduled_details" to "Resumo do horário remarcado",
    "review_cta_menus" to "Opções para confirmar (só números)",
    "review_cta_hybrid" to "Como confirmar ou corrigir (texto livre)",
    "cancel_review_cta_menus" to "Opções para cancelar (só números)",
    "cancel_review_cta_hybrid" to "Como confirmar o cancelamento (texto livre)",
    "action_cta_menus" to "Como remarcar ou cancelar (só números)",
    "action_cta_hybrid" to "Como remarcar ou cancelar (texto livre)",
    "occupied_time_warning" to "Aviso de horário recém-ocupado",
    "occupied_time_confirm" to "Aviso se o horário ocupou na confirmação",
    "unavailable_day_warning" to "Aviso de dia indisponível",
    "no_slots_warning" to "Aviso de dia sem horários livres",
)

private val PRIMARY_TEMPLATE_ORDER: List<String> = listOf(
    "greeting",
    "choose_service",
    "choose_professional",
    "choose_date",
    "choose_time",
    "review",
    "confirmed",
    "confirmed_details",
    "rescheduled",
    "rescheduled_details",
    "cancelled",
    "cancelled_details",
    "appointments",
    "invalid",
    "unavailable",
    "expired",
    "complete",
)

private val PRIMARY_TEMPLATE_SET: Set<String> = PRIMARY_TEMPLATE_ORDER.toSet()

private val TAG_TOKEN_REGEX = Regex("\\{\\{([a-z]+)\\}\\}")
private val MULTI_SPACE_REGEX = Regex(" {2,}")

/** Mapeia a chave técnica da mensagem para um nome simples em português. Nunca expõe a chave crua. */
fun humanLabelForTemplateKey(key: String): String =
    TEMPLATE_HUMAN_LABELS[key.trim()] ?: FALLBACK_TEMPLATE_LABEL

fun isPrimaryTemplateKey(key: String): Boolean = key in PRIMARY_TEMPLATE_SET

/**
 * Separa as mensagens em (principais, outras do menu) na ordem natural do atendimento,
 * preservando qualquer definição nova que venha a existir no catálogo.
 */
fun splitTemplateDefinitions(
    definitions: List<MessageTemplateDefinition> = MessageTemplates.definitions,
): Pair<List<MessageTemplateDefinition>, List<MessageTemplateDefinition>> {
    val byKey = definitions.associateBy { it.key }
    val primary = PRIMARY_TEMPLATE_ORDER.mapNotNull { byKey[it] }
    val extra = definitions.filter { it.key !in PRIMARY_TEMPLATE_SET }
    return primary to extra
}

/** Opções prontas do cartão "Jeito de falar" com nome simples e uma linha real de exemplo. */
fun stylePresetOptions(): List<EstiloOption> = listOf(
    EstiloOption(
        id = ConversationStyles.PADRAO,
        title = "Padrão",
        example = parseWhatsAppMarkdown(
            ConversationStyles.body("greeting", ConversationStyles.PADRAO, emojis = true, formal = false, concise = false),
        ).text,
    ),
    EstiloOption(
        id = ConversationStyles.FORMAL,
        title = "Formal",
        example = parseWhatsAppMarkdown(
            ConversationStyles.body("greeting", ConversationStyles.FORMAL, emojis = false, formal = true, concise = false),
        ).text,
    ),
    EstiloOption(
        id = ConversationStyles.DESCONTRAIDO,
        title = "Descontraído",
        example = parseWhatsAppMarkdown(
            ConversationStyles.body("greeting", ConversationStyles.DESCONTRAIDO, emojis = true, formal = false, concise = false),
        ).text,
    ),
    EstiloOption(
        id = ConversationStyles.ENXUTO,
        title = "Curto e direto",
        example = "${
            parseWhatsAppMarkdown(
                ConversationStyles.body("greeting", ConversationStyles.ENXUTO, emojis = false, formal = false, concise = true),
            ).text
        } ${
            parseWhatsAppMarkdown(
                ConversationStyles.body("choose_service", ConversationStyles.ENXUTO, emojis = false, formal = false, concise = true),
            ).text
        }",
    ),
)

/** Opções de como o cliente responde (mesmo campo `menusOnly` gravado em `ConversationPreferencesEntity`). */
fun responseModeOptions(): List<ModoRespostaOption> = listOf(
    ModoRespostaOption(
        menusOnly = false,
        title = "Números ou texto livre",
        example = "O cliente escolhe pelo número ou escreve data, hora e confirmar.",
    ),
    ModoRespostaOption(
        menusOnly = true,
        title = "Somente números",
        example = "O cliente responde só com números (1, 2, 0), sem digitar palavras.",
    ),
)

/** Converte um preset escolhido na combinação exata de flags gravada pelo app. */
fun presetSelectionFor(presetId: String): StylePresetSelection = when (presetId) {
    ConversationStyles.FORMAL -> StylePresetSelection(
        stylePresetId = ConversationStyles.FORMAL,
        styleEmojis = false,
        styleFormal = true,
        styleConcise = false,
    )
    ConversationStyles.ENXUTO -> StylePresetSelection(
        stylePresetId = ConversationStyles.ENXUTO,
        styleEmojis = false,
        styleFormal = false,
        styleConcise = true,
    )
    ConversationStyles.DESCONTRAIDO -> StylePresetSelection(
        stylePresetId = ConversationStyles.DESCONTRAIDO,
        styleEmojis = true,
        styleFormal = false,
        styleConcise = false,
    )
    else -> StylePresetSelection(
        stylePresetId = ConversationStyles.PADRAO,
        styleEmojis = true,
        styleFormal = false,
        styleConcise = false,
    )
}

fun hasLegacyFallback(
    key: String,
    saved: Map<String, String>,
    legacyGreeting: String,
    legacyInvalid: String,
): Boolean {
    if (saved[key] != null) return false
    val defaults = ConversationPreferencesEntity()
    return when (key) {
        "greeting" -> legacyGreeting != defaults.greeting
        "invalid" -> legacyInvalid != defaults.invalidInput
        else -> false
    }
}

fun hasAnyLegacyPreferences(legacyGreeting: String, legacyInvalid: String): Boolean {
    val defaults = ConversationPreferencesEntity()
    return legacyGreeting != defaults.greeting || legacyInvalid != defaults.invalidInput
}

fun isTemplateCustomized(key: String, saved: Map<String, String>): Boolean =
    MessageTemplates.editedBody(key, saved[key]) != null

/**
 * Texto que o robô efetivamente envia para [key]:
 * 1) edição salva pelo dono; 2) texto antigo (se existir para greeting/invalid); 3) texto do estilo escolhido.
 */
fun effectiveTemplateBody(
    key: String,
    saved: Map<String, String>,
    legacyGreeting: String,
    legacyInvalid: String,
    stylePresetId: String = ConversationStyles.PADRAO,
    styleEmojis: Boolean = true,
    styleFormal: Boolean = false,
    styleConcise: Boolean = false,
): String {
    val edited = MessageTemplates.editedBody(key, saved[key])
    if (edited != null) return edited
    if (hasLegacyFallback(key, saved, legacyGreeting, legacyInvalid)) {
        return if (key == "greeting") legacyGreeting else legacyInvalid
    }
    return ConversationStyles.body(key, stylePresetId, styleEmojis, styleFormal, styleConcise)
}

/**
 * Converte formatação do WhatsApp (`*negrito*` e `_itálico_`, incluindo combinações como `*_texto_*`)
 * em [AnnotatedString]. Marcadores soltos, vazios ou no meio de palavras ficam como texto normal.
 */
fun parseWhatsAppMarkdown(text: String): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString("")
    return buildAnnotatedString {
        val lines = text.split('\n')
        lines.forEachIndexed { lineIndex, line ->
            if (lineIndex > 0) append('\n')
            appendFormattedLine(line, bold = false, italic = false)
        }
    }
}

private fun AnnotatedString.Builder.appendFormattedLine(
    line: String,
    bold: Boolean,
    italic: Boolean,
) {
    var i = 0
    while (i < line.length) {
        val ch = line[i]
        if ((ch == '*' && !bold) || (ch == '_' && !italic)) {
            val closeIndex = findClosingDelimiter(line, i, ch)
            if (closeIndex != null) {
                val style = if (ch == '*') {
                    SpanStyle(fontWeight = FontWeight.Bold)
                } else {
                    SpanStyle(fontStyle = FontStyle.Italic)
                }
                val inner = line.substring(i + 1, closeIndex)
                withStyle(style) {
                    appendFormattedLine(
                        line = inner,
                        bold = bold || ch == '*',
                        italic = italic || ch == '_',
                    )
                }
                i = closeIndex + 1
                continue
            }
        }
        append(ch)
        i++
    }
}

private fun findClosingDelimiter(line: String, openIndex: Int, delim: Char): Int? {
    // O marcador de abertura não pode ficar colado no meio de uma palavra nem seguido de espaço ou do mesmo marcador.
    if (openIndex > 0 && line[openIndex - 1].isLetterOrDigit()) return null
    val nextIndex = openIndex + 1
    if (nextIndex >= line.length) return null
    val nextChar = line[nextIndex]
    if (nextChar.isWhitespace() || nextChar == delim) return null

    var candidate = nextIndex + 1
    while (candidate < line.length) {
        if (line[candidate] == delim) {
            val prevChar = line[candidate - 1]
            val afterOk = candidate + 1 == line.length || !line[candidate + 1].isLetterOrDigit()
            // "**" logo após um espaço não fecha: o fechamento precisa vir colado em texto de verdade.
            if (!prevChar.isWhitespace() && prevChar != delim && afterOk) {
                return candidate
            }
        }
        candidate++
    }
    return null
}

/**
 * Produz um trecho limpo de até 2 linhas para exibir nos cartões da lista:
 * troca etiquetas `{{tag}}` pelo nome humano, remove marcadores `*`/`_` e corta com `…` sem partir emojis.
 */
fun twoLineExcerpt(body: String, maxCharsPerLine: Int = 56): String {
    if (body.isBlank()) return ""
    val safeLimit = maxCharsPerLine.coerceAtLeast(8)
    val readableTags = TAG_TOKEN_REGEX.replace(body) { match ->
        val tag = match.groupValues[1]
        MessageTemplates.tagLabels[tag]?.let { "[$it]" } ?: ""
    }
    val plain = parseWhatsAppMarkdown(readableTags).text
    val lines = plain
        .replace("\r\n", "\n")
        .replace('\r', '\n')
        .split('\n')
        .map { MULTI_SPACE_REGEX.replace(it.trim(), " ") }
        .filter { it.isNotEmpty() }
    if (lines.isEmpty()) return ""

    val hasMoreLines = lines.size > 2
    val first = truncateLine(lines[0], safeLimit, forceEllipsis = false)
    if (lines.size == 1) return first
    val second = truncateLine(lines[1], safeLimit, forceEllipsis = hasMoreLines)
    return "$first\n$second"
}

private fun truncateLine(line: String, maxChars: Int, forceEllipsis: Boolean): String {
    if (line.length <= maxChars) {
        if (!forceEllipsis) return line
        return if (line.endsWith("…")) line else "$line…"
    }
    var cut = (maxChars - 1).coerceAtLeast(1)
    while (cut > 1 && isBrokenEmojiBoundary(line, cut)) {
        cut--
    }
    val trimmed = line.substring(0, cut).trimEnd()
    return if (trimmed.endsWith("…")) trimmed else "$trimmed…"
}

private fun isBrokenEmojiBoundary(text: String, cutIndex: Int): Boolean {
    if (cutIndex <= 0 || cutIndex >= text.length) return false
    val before = text[cutIndex - 1]
    val at = text[cutIndex]
    return before.isHighSurrogate() ||
        at == '\uFE0F' ||
        at == '\u20E3' ||
        at == '\u200D' ||
        before == '\u200D'
}
