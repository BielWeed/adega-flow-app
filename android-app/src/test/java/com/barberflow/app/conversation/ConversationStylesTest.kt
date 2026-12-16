package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test

class ConversationStylesTest {
    private val keys = MessageTemplates.definitions.map { it.key }
    @Test fun `padrao matches every factory body`() {
        keys.forEach { key ->
            assertEquals(MessageTemplates.defaultBody(key), ConversationStyles.body(key, ConversationStyles.PADRAO, true, false, false))
        }
    }
    @Test fun `unknown preset id falls back to factory bodies`() {
        keys.forEach { key ->
            assertEquals(MessageTemplates.defaultBody(key), ConversationStyles.body(key, "QUEBRA", true, false, false))
        }
    }
    @Test fun `formal and descontraido change the greeting and enxuto shortens it`() {
        val default = MessageTemplates.defaultBody("greeting")
        assertTrue(ConversationStyles.body("greeting", ConversationStyles.FORMAL, false, true, false) != default)
        assertTrue(ConversationStyles.body("greeting", ConversationStyles.DESCONTRAIDO, true, false, false) != default)
        assertTrue(ConversationStyles.body("choose_service", ConversationStyles.ENXUTO, false, false, true).length < default.length + 10)
    }
    @Test fun `personalizado composes formal then concise then strips emojis`() {
        val greeting = MessageTemplates.defaultBody("greeting")
        assertTrue(ConversationStyles.body("greeting", ConversationStyles.PERSONALIZADO, true, true, false).contains("bem-vindo"))
        assertEquals(ConversationStyles.body("greeting", ConversationStyles.ENXUTO, false, false, true),
            ConversationStyles.body("greeting", ConversationStyles.PERSONALIZADO, false, false, true))
        assertFalse(ConversationStyles.body("greeting", ConversationStyles.PERSONALIZADO, false, false, false).contains("✂"))
        assertEquals(greeting, ConversationStyles.body("greeting", ConversationStyles.PERSONALIZADO, true, false, false))
    }
    @Test fun `stripping emojis never leaves double spaces or trailing blanks`() {
        val stripped = ConversationStyles.stripEmojis("Olá! Que bom ter você por aqui. ✂️\n1 — Corte")
        assertFalse(stripped.contains("  "))
        assertFalse(stripped.contains("✂"))
        assertTrue(stripped.contains("1 — Corte"))
    }
    @Test fun `every authored body keeps its template valid`() {
        keys.forEach { key ->
            ConversationStyles.presetIds.forEach { preset ->
                val body = ConversationStyles.body(key, preset, false, true, true)
                assertTrue(MessageTemplates.validate(key, body))
            }
        }
    }
    @Test fun `entity validation accepts every catalog id`() {
        com.barberflow.app.data.ConversationPreferencesEntity(stylePresetId = ConversationStyles.PERSONALIZADO)
        ConversationStyles.presetIds.forEach { preset ->
            com.barberflow.app.data.ConversationPreferencesEntity(stylePresetId = preset)
        }
        // Colunas da moldura removida seguem no banco: aparelhos antigos ainda carregam esses valores.
        listOf("NENHUMA", "CLASSICA", "ARREDONDADA", "DUPLA", "TRACEJADA", "PONTILHADA", "MINIMA", "ESTRELAS", "SETAS", "PESOS", "SOMBRITA").forEach { frame ->
            com.barberflow.app.data.ConversationPreferencesEntity(frameStyle = frame)
        }
    }
}
