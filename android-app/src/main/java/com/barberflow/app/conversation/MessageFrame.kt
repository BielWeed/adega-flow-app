package com.barberflow.app.conversation

/**
 * Visual frames for bot messages. The reply is wrapped in a WhatsApp monospace block (```), the
 * renderer word-wraps every line to a fixed frame width (24 columns) and pads it so the box closes
 * on all four sides: rules with corners, left/right rails per line, title embedded in the top rule
 * ("┌─ Barber Flow ───┐") and content lines of only dashes rendered as internal separators
 * ("├───┤"). Emoji and other double-width chars are stripped inside the frame — their width is not
 * reliable and would break the rails. The frame applies to every reply regardless of text style.
 */
enum class MessageFrame(
    val label: String,
    val top: String?,       // "cornerL fill"
    val bottom: String?,    // "cornerL fill"
    val left: String,       // per-line left rail (with trailing space)
    val right: String,      // per-line right rail
    val separator: String?, // "cornerL fill"
    val ends: String?       // right corners: top, bottom, separator
) {
    NENHUMA("Nenhuma", null, null, "", "", null, null),
    CLASSICA("Clássica", "┌─", "└─", "│ ", "│", "├─", "┐┘┤"),
    ARREDONDADA("Arredondada", "╭─", "╰─", "│ ", "│", "├─", "╮╯┤"),
    DUPLA("Dupla", "╔═", "╚═", "║ ", "║", "╠═", "╗╝╣"),
    TRACEJADA("Tracejada", "┌╌", "└╌", "┆ ", "┆", "├╌", "┐┘┤"),
    PONTILHADA("Pontilhada", "┌┄", "└┄", "┊ ", "┊", "├┄", "┐┘┤"),
    MINIMA("Mínima", null, null, "│ ", "│", "├─", "┤┤┤"),
    ESTRELAS("Estrelas", "★─", "★─", "☆ ", "☆", null, "★★"),
    SETAS("Setas", "»─", "«─", "› ", "‹", null, "»«"),
    PESOS("Pesos", "▬─", "▬─", "▪ ", "▪", null, "▬▬"),
    SOMBRITA("Sombrita", "▛▀", "▝▄", "▌ ", "▐", null, "▀▟");

    companion object {
        fun forName(value: String): MessageFrame? = values().firstOrNull { it.name == value }
    }
}

/** Total columns of the framed block, both rails included. Fits WhatsApp mono wrap with margin. */
internal const val FRAME_WIDTH = 24

/** Dash line the renderer converts to an internal separator rule ("├───┤") inside the frame. */
internal const val FRAME_SEPARATOR = "───"

/**
 * Joins the screen bands (question, options, instruction). Without a frame the bands are plain
 * newline-joined (byte-identical to the validated copy); with a frame active, the last band —
 * the instruction footer — is preceded by a separator line, per the approved screen anatomy.
 */
internal fun joinBands(framed: Boolean, vararg bands: String): String {
    val parts = bands.filter { it.isNotBlank() }
    if (!framed || parts.size < 2) return parts.joinToString("\n")
    return parts.dropLast(1).joinToString("\n") + "\n" + FRAME_SEPARATOR + "\n" + parts.last()
}

/** Estimated columns a char occupies in a monospace font: emoji render as 2, joiners as 0. */
internal fun charW(c: Char): Int = when {
    c == '\uFE0F' || c == '\uFE0E' || c == '\u200D' || c == '\u200B' -> 0
    Character.isHighSurrogate(c) -> 2
    Character.isLowSurrogate(c) -> 0
    c.code in 0x2600..0x27BF || c.code in 0x2B00..0x2BFF || c.code >= 0x1F000 -> 2
    else -> 1
}

internal fun displayWidth(s: String): Int {
    var w = 0
    for (c in s) w += charW(c)
    return w
}

/** Remove emojis e seletores (largura não confiável dentro da moldura). */
internal fun stripWide(s: String): String = s.filter { charW(it) == 1 }

/** Pads [s] with trailing spaces until its display width reaches [width]. */
internal fun padTo(s: String, width: Int): String {
    val w = displayWidth(s)
    return if (w >= width) s else s + " ".repeat(width - w)
}

/** Word-wraps [text] by display width; prefers breaking at spaces, hard-breaks long words. */
internal fun wrapColumns(text: String, maxWidth: Int): List<String> {
    val out = mutableListOf<String>()
    for (raw in text.lines()) {
        var rest = raw
        var guard = 0
        while (displayWidth(rest) > maxWidth && guard++ < 50) {
            var w = 0
            var cut = rest.length
            var lastSpace = -1
            var i = 0
            while (i < rest.length) {
                val cw = charW(rest[i])
                if (w + cw > maxWidth) { cut = i; break }
                if (rest[i] == ' ') lastSpace = i + 1
                w += cw
                i++
            }
            val pieceCut = if (lastSpace > 0) lastSpace else cut
            if (pieceCut == 0) { rest = rest.substring(1); continue }
            out += rest.substring(0, pieceCut).trimEnd()
            rest = rest.substring(pieceCut).trimStart()
        }
        out += rest
    }
    return out
}

/** Builds a rule at exactly [width] display columns: cornerL + fill + cornerR. */
internal fun ruleString(base: String, ends: String?, endIdx: Int, width: Int): String {
    val cornerL = base[0].toString()
    val fill = base.getOrElse(1) { '─' }.toString()
    val cornerR = ends?.getOrNull(endIdx)?.toString()
    val fillCount = (width - displayWidth(cornerL) - displayWidth(cornerR ?: "")).coerceAtLeast(0)
    return cornerL + fill.repeat(fillCount) + (cornerR ?: "")
}

object MessageFrameRenderer {
    /**
     * Wraps the reply in the closed frame inside a monospace block. NENHUMA degrades to plain
     * text. Lines consisting only of dashes (2+) become internal separators ("├───┤").
     */
    fun render(text: String, frame: MessageFrame, title: String): String {
        if (frame == MessageFrame.NENHUMA) return text
        val clean = stripWide(text)
        val titulo = stripWide(title).trim()
        val inner = FRAME_WIDTH - displayWidth(frame.left) - displayWidth(frame.right)

        fun sepRule(endIdx: Int, base: String?): String = ruleString(base ?: "├─", frame.ends, endIdx, FRAME_WIDTH)

        val content = mutableListOf<String>()
        if (titulo.isNotBlank()) {
            val meio = "─ $titulo "
            val cornerL = frame.top?.get(0)?.toString() ?: "┌"
            val fill = frame.top?.getOrNull(1)?.toString() ?: "─"
            val cornerR = frame.ends?.getOrNull(0)?.toString() ?: ""
            content += cornerL + meio + fill.repeat((FRAME_WIDTH - displayWidth(cornerL) - displayWidth(meio) - displayWidth(cornerR)).coerceAtLeast(0)) + cornerR
        }
        for (line in wrapColumns(clean, inner)) {
            if (line.length >= 2 && line.all { it == '-' || it == '─' }) {
                content += sepRule(2, frame.separator ?: "├─")
            } else if (line.isBlank()) {
                content += frame.left.trimEnd() + " ".repeat(inner) + frame.right
            } else {
                content += frame.left + padTo(line, inner) + frame.right
            }
        }
        val lines = mutableListOf<String>()
        frame.top?.let {
            lines += if (titulo.isNotBlank()) content.removeAt(0)
            else ruleString(it, frame.ends, 0, FRAME_WIDTH)
        }
        lines += content
        frame.bottom?.let { lines += ruleString(frame.bottom, frame.ends, 1, FRAME_WIDTH) }
        return "```\n${lines.joinToString("\n")}\n```"
    }

    /** Tolerant entry point for a persisted style id: unknown values degrade to no frame. */
    fun render(text: String, frameStyle: String, title: String): String {
        val frame = MessageFrame.forName(frameStyle) ?: MessageFrame.NENHUMA
        return render(text, frame, title)
    }
}
