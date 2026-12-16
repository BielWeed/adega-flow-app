package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test

class MessageEditorStateTest {
    @Test fun `database refresh never replaces an unsaved draft`() {
        val dirty = MessageDraft("Oi editado", "Oi salvo")
        assertEquals(dirty, dirty.refresh("Novo valor externo"))
        assertEquals(MessageDraft("Novo", "Novo"), MessageDraft("Oi", "Oi").refresh("Novo"))
    }
    @Test fun `tags encode into one editable unit and round trip without corrupting emoji`() {
        val body = "Olá ✂️ {{client}}, dia {{date}}!"
        val encoded = MessageEditorCodec.toEditor(body)
        assertFalse(encoded.contains("{{"))
        assertEquals(body, MessageEditorCodec.toBody(encoded))
        assertEquals(1, MessageEditorCodec.symbol("client").length)
    }
    @Test fun `backspace deletes entire tag and leaves adjacent text intact`() {
        val text = MessageEditorCodec.toEditor("Oi {{client}}!")
        assertEquals("Oi !", MessageEditorCodec.toBody(text.removeRange(3, 4)))
    }
    @Test fun `display offsets map each label to atomic boundary`() {
        val raw = MessageEditorCodec.toEditor("Oi {{client}}!")
        val visual = MessageEditorCodec.display(raw)
        assertEquals("Oi [Nome do cliente]!", visual)
        for (index in 0..raw.length) assertEquals(index, MessageEditorCodec.toOriginal(raw, MessageEditorCodec.toVisual(raw, index)))
        for (index in 4..18) assertTrue(MessageEditorCodec.toOriginal(raw, index) in 3..4)
    }
    @Test fun `all tag mappings are monotonic across adjacent tags and emoji`() {
        val body = "✂️" + MessageTemplates.tagLabels.keys.joinToString("") { "{{$it}}" } + "!"
        val raw = MessageEditorCodec.toEditor(body)
        val mapped = (0..MessageEditorCodec.display(raw).length).map { MessageEditorCodec.toOriginal(raw, it) }
        assertTrue(mapped.zipWithNext().all { (left, right) -> left <= right })
        for (index in 0..raw.length) assertEquals(index, MessageEditorCodec.toOriginal(raw, MessageEditorCodec.toVisual(raw, index)))
        assertEquals(body, MessageEditorCodec.toBody(raw))
    }
}
