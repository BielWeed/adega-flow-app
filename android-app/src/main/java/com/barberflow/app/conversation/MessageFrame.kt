package com.barberflow.app.conversation

/**
 * Visual frames for bot messages. WhatsApp renders a proportional font, so a frame never relies on
 * column alignment: decoration is only top/bottom rules and a left prefix per line — never a right
 * border. The frame is shape, not words: it applies to every reply regardless of text style.
 */
enum class MessageFrame(val label: String, val top: String?, val bottom: String?, val left: String, val separator: String?) {
    NENHUMA("Nenhuma", null, null, "", null),
    CLASSICA("Clássica", rule("┌", "─"), rule("└", "─"), "│ ", rule("├", "─")),
    ARREDONDADA("Arredondada", rule("╭", "─"), rule("╰", "─"), "│ ", rule("├", "─")),
    DUPLA("Dupla", rule("╔", "═"), rule("╚", "═"), "║ ", rule("╠", "═")),
    TRACEJADA("Tracejada", rule("┌", "╌"), rule("└", "╌"), "┆ ", rule("├", "╌")),
    PONTILHADA("Pontilhada", rule("┌", "┄"), rule("└", "┄"), "┊ ", rule("├", "┄")),
    MINIMA("Mínima", null, null, "│ ", rule("├", "─")),
    ESTRELAS("Estrelas", "★" + "─".repeat(16), "★" + "─".repeat(16), "☆ ", null),
    SETAS("Setas", "»".repeat(16), "«".repeat(16), "› ", null),
    PESOS("Pesos", "▬" + "─".repeat(15), "▬" + "─".repeat(15), "▪ ", null),
    SOMBRITA("Sombrita", "▛" + "▀".repeat(15), "▝" + "▄".repeat(15), "▌ ", null);

    companion object {
        fun forName(value: String): MessageFrame? = values().firstOrNull { it.name == value }
    }
}

private fun rule(corner: String, fill: String, width: Int = 16) = corner + fill.repeat(width)

object MessageFrameRenderer {
    /** Wraps the reply in the chosen frame. NENHUMA (or an empty title) degrades to plain text. */
    fun render(text: String, frame: MessageFrame, title: String): String {
        if (frame == MessageFrame.NENHUMA) return text
        val lines = mutableListOf<String>()
        frame.top?.let { lines += it }
        if (title.isNotBlank()) {
            lines += frame.left + title
            (frame.separator ?: frame.top)?.let { lines += it }
        }
        for (line in text.lines()) lines += if (line.isBlank()) frame.left.trimEnd() else frame.left + line
        frame.bottom?.let { lines += it }
        return lines.joinToString("\n")
    }

    /** Tolerant entry point for a persisted style id: unknown values degrade to no frame. */
    fun render(text: String, frameStyle: String, title: String): String {
        val frame = MessageFrame.forName(frameStyle) ?: MessageFrame.NENHUMA
        return render(text, frame, title)
    }
}
