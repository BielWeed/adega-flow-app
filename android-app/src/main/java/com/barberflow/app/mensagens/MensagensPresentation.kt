package com.barberflow.app.mensagens

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.barberflow.app.conversation.ConversationStyles
import java.util.Locale

data class EstiloOption(
    val id: String,
    val title: String,
    val example: String,
)

data class StylePresetSelection(
    val stylePresetId: String,
    val styleEmojis: Boolean,
    val styleFormal: Boolean,
    val styleConcise: Boolean,
)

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

/** Converte um preset escolhido na combinação exata de flags gravada pelo app (`PERSONALIZADO` cai em `PADRAO`). */
fun presetSelectionFor(presetId: String): StylePresetSelection = when (presetId.trim().uppercase(Locale.ROOT)) {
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
