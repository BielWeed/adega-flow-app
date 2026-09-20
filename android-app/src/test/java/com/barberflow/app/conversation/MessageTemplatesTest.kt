package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test

class MessageTemplatesTest {
    @Test fun `legacy literals are not parsed as new template syntax`() {
        assertEquals("Olá {amigo} {{client}}!", MessageTemplates.render("greeting", null, mapOf("client" to "Maria"), "Olá {amigo} {{client}}!"))
    }
    @Test fun `context tags render once and never interpret customer values as templates`() {
        assertEquals("Oi {{date}}!", MessageTemplates.render("greeting", "Oi {{client}}!", mapOf("client" to "{{date}}", "date" to "amanhã")))
    }
    @Test fun `invalid unavailable and unknown tags are refused`() {
        assertFalse(MessageTemplates.validate("greeting", "Oi {{date}}"))
        assertFalse(MessageTemplates.validate("review", "{{secret}}"))
        assertFalse(MessageTemplates.validate("review", "{{client}"))
        assertFalse(MessageTemplates.validate("review", " "))
        assertFalse(MessageTemplates.validate("review", "a".repeat(1001)))
    }
    @Test fun `missing context safely falls back and never exposes tag syntax`() {
        val reply = MessageTemplates.render("confirmed", "Até {{date}}!", emptyMap())
        assertEquals(MessageTemplates.defaultBody("confirmed"), reply)
        assertFalse(reply.contains("{{"))
    }
    @Test fun `tag bearing factory body with a missing value never leaks braces`() {
        val reply = MessageTemplates.render("rescheduled_details", null, emptyMap())
        assertFalse(reply.contains("{{"))
        assertFalse(reply.contains("{{time}}"))
    }
    @Test fun `saved edit wins over style and factory for promoted copy`() {
        val rendered = MessageTemplates.render("confirmed_details", "Fechado {{time}}!",
            mapOf("time" to "10:00"), styleBody = null)
        assertEquals("Fechado 10:00!", rendered)
    }
    @Test fun `all defaults validate and legacy greeting is preserved`() {
        assertEquals(34, MessageTemplates.definitions.size)
        MessageTemplates.definitions.forEach { assertTrue(it.key, MessageTemplates.validate(it.key, it.body)) }
        assertEquals("Oi da casa", MessageTemplates.render("greeting", null, emptyMap(), "Oi da casa"))
    }
}
