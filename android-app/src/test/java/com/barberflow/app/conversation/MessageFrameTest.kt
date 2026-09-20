package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test

class MessageFrameTest {
    @Test fun `nenhuma renders text unchanged`() {
        val text = "Olá!\n1 — Agendar horário"
        assertEquals(text, MessageFrameRenderer.render(text, MessageFrame.NENHUMA, ""))
        assertEquals(text, MessageFrameRenderer.render(text, MessageFrame.NENHUMA, "Barber do Gabriel"))
    }
    @Test fun `framed replies are wrapped in whatsapp monospace backticks`() {
        val rendered = MessageFrameRenderer.render("oi", MessageFrame.CLASSICA, "")
        assertTrue(rendered.startsWith("```\n"))
        assertTrue(rendered.endsWith("\n```"))
    }
    @Test fun `box closes on all four sides at frame width`() {
        val text = "linha um\nlinha dois"
        MessageFrame.values().filter { it != MessageFrame.NENHUMA }.forEach { frame ->
            val rendered = MessageFrameRenderer.render(text, frame, "")
            val inner = rendered.removePrefix("```\n").removeSuffix("\n```")
            val lines = inner.lines()
            lines.forEach { line ->
                assertEquals("linha nao fecha: $line", FRAME_WIDTH, displayWidth(line))
            }
            if (frame.top != null) {
                assertEquals(frame.top!![0], lines.first().first())
                assertEquals(frame.ends!![0], lines.first().last())
            }
            if (frame.bottom != null) {
                assertEquals(frame.bottom!![0], lines.last().first())
                assertEquals(frame.ends!![1], lines.last().last())
            }
            val body = lines.filter { it.contains("linha um") || it.contains("linha dois") }
            assertEquals(2, body.size)
            body.forEach {
                assertTrue(it.startsWith(frame.left))
                assertTrue(it.endsWith(frame.right))
            }
        }
    }
    @Test fun `title is embedded in the top rule`() {
        val rendered = MessageFrameRenderer.render("1 — Corte", MessageFrame.CLASSICA, "Barber Flow")
        val inner = rendered.removePrefix("```\n").removeSuffix("\n```")
        val lines = inner.lines()
        assertEquals(FRAME_WIDTH, displayWidth(lines.first()))
        assertTrue(lines.first().startsWith("┌─ Barber Flow"))
        assertTrue(lines.first().endsWith("┐"))
        val body = lines.filter { it.contains("1 — Corte") }
        assertEquals(1, body.size)
        assertTrue(body[0].startsWith("│ ") && body[0].endsWith("│"))
        assertEquals(FRAME_WIDTH, displayWidth(body[0]))
    }
    @Test fun `dash lines become internal separators`() {
        val rendered = MessageFrameRenderer.render("intro\n───\nmenu", MessageFrame.CLASSICA, "")
        val inner = rendered.removePrefix("```\n").removeSuffix("\n```")
        assertTrue(inner.lines().contains("├" + "─".repeat(FRAME_WIDTH - 2) + "┤"))
        assertTrue(inner.contains("│ intro"))
        assertTrue(inner.contains("│ menu"))
    }
    @Test fun `emojis are stripped inside the frame`() {
        val rendered = MessageFrameRenderer.render("Olá! ✂️ Bem-vindo", MessageFrame.CLASSICA, "")
        val inner = rendered.removePrefix("```\n").removeSuffix("\n```")
        assertFalse(inner.contains("✂"))
        assertTrue(inner.contains("Olá!"))
    }
    @Test fun `long lines are word wrapped inside the frame`() {
        val long = "Faz um tempinho desde nossa última mensagem. Vamos começar novamente?"
        val rendered = MessageFrameRenderer.render(long, MessageFrame.CLASSICA, "")
        val inner = rendered.removePrefix("```\n").removeSuffix("\n```")
        val lines = inner.lines()
        lines.forEach { assertEquals(FRAME_WIDTH, displayWidth(it)) }
        assertTrue(lines.size > 4)
    }
    @Test fun `minima keeps only the rails`() {
        val rendered = MessageFrameRenderer.render("1 — Corte", MessageFrame.MINIMA, "")
        val inner = rendered.removePrefix("```\n").removeSuffix("\n```")
        assertEquals(1, inner.lines().size)
        assertTrue(inner.startsWith("│ 1 — Corte") && inner.endsWith("│"))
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
    @Test fun `joinBands without frame is the plain newline join`() {
        assertEquals("a\nb\nc", joinBands(false, "a", "b", "c"))
        assertEquals("a\nb", joinBands(false, "a", "", "b"))
    }
    @Test fun `joinBands with frame puts the separator before the instruction band`() {
        assertEquals("pergunta\nopções\n$FRAME_SEPARATOR\ninstrução", joinBands(true, "pergunta", "opções", "instrução"))
        assertEquals("pergunta\n$FRAME_SEPARATOR\ninstrução", joinBands(true, "pergunta", "", "instrução"))
        assertEquals("só uma faixa", joinBands(true, "só uma faixa"))
    }
    @Test fun `separator band renders as internal rule inside the frame`() {
        val rendered = MessageFrameRenderer.render(joinBands(true, "pergunta", "1 — Corte", "Responda com o número."), MessageFrame.CLASSICA, "")
        val inner = rendered.removePrefix("```\n").removeSuffix("\n```")
        val lines = inner.lines()
        val idx = lines.indexOf("├" + "─".repeat(FRAME_WIDTH - 2) + "┤")
        assertTrue(idx > 0)
        assertTrue(lines[idx - 1].contains("1 — Corte"))
        assertTrue(lines.subList(idx, lines.size).any { it.contains("Responda com o") })
    }
}
