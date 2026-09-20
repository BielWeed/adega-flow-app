package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test

class MessageFrameTest {
    @Test fun `nenhuma renders text unchanged`() {
        val text = "Olá!\n1 — Agendar horário"
        assertEquals(text, MessageFrameRenderer.render(text, MessageFrame.NENHUMA, ""))
        assertEquals(text, MessageFrameRenderer.render(text, MessageFrame.NENHUMA, "Barber do Gabriel"))
    }
    @Test fun `every style prefixes body lines and never draws a right border`() {
        val text = "linha um\nlinha dois"
        MessageFrame.values().filter { it != MessageFrame.NENHUMA }.forEach { frame ->
            val rendered = MessageFrameRenderer.render(text, frame, "")
            val lines = rendered.lines()
            assertTrue(rendered.contains("linha um"))
            assertTrue(rendered.contains("linha dois"))
            if (frame.top != null) assertEquals(frame.top, lines.first())
            if (frame.bottom != null) assertEquals(frame.bottom, lines.last())
            val bodyLines = lines.filter { it.endsWith("linha um") || it.endsWith("linha dois") }
            assertEquals(2, bodyLines.size)
            bodyLines.forEach { assertTrue(it.startsWith(frame.left)) }
            lines.forEach { line -> if (line != "linha um" && line != "linha dois") assertFalse(line.trimEnd().endsWith("linha um│") || line.trimEnd().endsWith("linha dois│")) }
        }
    }
    @Test fun `title becomes the first left line under the top rule with separator`() {
        val rendered = MessageFrameRenderer.render("1 — Corte\n2 — Barba", MessageFrame.CLASSICA, "Barber do Gabriel")
        val lines = rendered.lines()
        assertEquals(MessageFrame.CLASSICA.top, lines.first())
        assertEquals("│ Barber do Gabriel", lines[1])
        assertEquals(MessageFrame.CLASSICA.separator, lines[2])
        assertTrue(rendered.contains("│ 1 — Corte"))
    }
    @Test fun `minima keeps only the left prefix`() {
        val rendered = MessageFrameRenderer.render("1 — Corte", MessageFrame.MINIMA, "")
        assertEquals(listOf("│ 1 — Corte"), rendered.lines())
    }
    @Test fun `gallery registers ten styles besides none`() {
        assertEquals(11, MessageFrame.values().size)
        assertEquals(10, MessageFrame.values().count { it != MessageFrame.NENHUMA })
        assertTrue(MessageFrame.forName("CLASSICA") == MessageFrame.CLASSICA)
        assertNull(MessageFrame.forName("INEXISTENTE"))
    }
    @Test fun `frames never introduce private use characters`() {
        MessageFrame.values().forEach { frame ->
            val rendered = MessageFrameRenderer.render("corpo", frame, "titulo")
            assertFalse(rendered.any { it in '\uE000'..'\uF8FF' })
        }
    }
}
