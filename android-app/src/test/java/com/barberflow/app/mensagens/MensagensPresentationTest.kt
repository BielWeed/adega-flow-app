package com.barberflow.app.mensagens

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.MessageTemplateDefinition
import com.barberflow.app.conversation.MessageTemplates
import com.barberflow.app.data.ConversationPreferencesEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MensagensPresentationTest {

    @Test
    fun `every existing template key has a human label and never exposes raw key`() {
        MessageTemplates.definitions.forEach { def ->
            val label = humanLabelForTemplateKey(def.key)
            assertFalse("Chave ${def.key} caiu no fallback", label == FALLBACK_TEMPLATE_LABEL)
            assertFalse("Rótulo não pode conter underscore: $label", label.contains('_'))
            assertFalse("Rótulo não pode ser a chave crua: $label", label.equals(def.key, ignoreCase = true))
            assertTrue("Rótulo não pode ficar vazio", label.isNotBlank())
        }
        assertEquals("Boas-vindas", humanLabelForTemplateKey("greeting"))
        assertEquals("Quando não entende", humanLabelForTemplateKey("invalid"))
        assertEquals("Confirmação do horário", humanLabelForTemplateKey("confirmed"))
    }

    @Test
    fun `unknown or blank template keys return a decent generic label instead of raw key`() {
        assertEquals(FALLBACK_TEMPLATE_LABEL, humanLabelForTemplateKey("ask_name_v2"))
        assertEquals(FALLBACK_TEMPLATE_LABEL, humanLabelForTemplateKey("unknown_key"))
        assertEquals(FALLBACK_TEMPLATE_LABEL, humanLabelForTemplateKey(""))
        assertEquals(FALLBACK_TEMPLATE_LABEL, humanLabelForTemplateKey("   "))
    }

    @Test
    fun `splitTemplateDefinitions preserves all definitions without loss or duplicates`() {
        val (primary, extra) = splitTemplateDefinitions()
        val combinedKeys = (primary + extra).map { it.key }
        assertEquals(MessageTemplates.definitions.size, combinedKeys.size)
        assertEquals(MessageTemplates.definitions.map { it.key }.toSet(), combinedKeys.toSet())
        assertTrue(primary.isNotEmpty())
        assertTrue(extra.isNotEmpty())
        assertEquals("greeting", primary.first().key)

        val withFuture = MessageTemplates.definitions + MessageTemplateDefinition("future_key", "Futura", "Oi", emptySet())
        val (_, extraWithFuture) = splitTemplateDefinitions(withFuture)
        assertTrue(extraWithFuture.any { it.key == "future_key" })
    }

    @Test
    fun `stylePresetOptions and responseModeOptions expose simple labels and clean examples`() {
        val styles = stylePresetOptions()
        assertEquals(ConversationStyles.presetIds, styles.map { it.id })
        styles.forEach { option ->
            assertTrue(option.title.isNotBlank())
            assertTrue(option.example.isNotBlank())
            assertFalse("Exemplo não deve vazar asterisco cru: ${option.example}", option.example.contains('*'))
        }

        val modes = responseModeOptions()
        assertEquals(listOf(false, true), modes.map { it.menusOnly })
        assertTrue(modes.all { it.title.isNotBlank() && it.example.isNotBlank() })
    }

    @Test
    fun `presetSelectionFor maps each preset to the expected persisted flags`() {
        assertEquals(
            StylePresetSelection(ConversationStyles.PADRAO, styleEmojis = true, styleFormal = false, styleConcise = false),
            presetSelectionFor(ConversationStyles.PADRAO),
        )
        assertEquals(
            StylePresetSelection(ConversationStyles.FORMAL, styleEmojis = false, styleFormal = true, styleConcise = false),
            presetSelectionFor(ConversationStyles.FORMAL),
        )
        assertEquals(
            StylePresetSelection(ConversationStyles.DESCONTRAIDO, styleEmojis = true, styleFormal = false, styleConcise = false),
            presetSelectionFor(ConversationStyles.DESCONTRAIDO),
        )
        assertEquals(
            StylePresetSelection(ConversationStyles.ENXUTO, styleEmojis = false, styleFormal = false, styleConcise = true),
            presetSelectionFor(ConversationStyles.ENXUTO),
        )
        assertEquals(
            StylePresetSelection(ConversationStyles.PADRAO, styleEmojis = true, styleFormal = false, styleConcise = false),
            presetSelectionFor("DESCONHECIDO"),
        )
    }

    @Test
    fun `parseWhatsAppMarkdown renders bold italic and nested formatting`() {
        val bold = parseWhatsAppMarkdown("*Olá!* Que bom ter você por aqui. ✂️")
        assertEquals("Olá! Que bom ter você por aqui. ✂️", bold.text)
        assertEquals(1, bold.spanStyles.size)
        assertEquals(0, bold.spanStyles[0].start)
        assertEquals(4, bold.spanStyles[0].end)
        assertEquals(FontWeight.Bold, bold.spanStyles[0].item.fontWeight)

        val italic = parseWhatsAppMarkdown("Responda _agora_ se puder.")
        assertEquals("Responda agora se puder.", italic.text)
        assertEquals(1, italic.spanStyles.size)
        assertEquals(9, italic.spanStyles[0].start)
        assertEquals(14, italic.spanStyles[0].end)
        assertEquals(FontStyle.Italic, italic.spanStyles[0].item.fontStyle)

        val nested = parseWhatsAppMarkdown("*_Muito importante_*")
        assertEquals("Muito importante", nested.text)
        assertTrue(nested.spanStyles.any { it.start == 0 && it.end == 16 && it.item.fontWeight == FontWeight.Bold })
        assertTrue(nested.spanStyles.any { it.start == 0 && it.end == 16 && it.item.fontStyle == FontStyle.Italic })
    }

    @Test
    fun `parseWhatsAppMarkdown handles punctuation multiline menus and ignores stray markers`() {
        val menu = parseWhatsAppMarkdown("1️⃣ *Agendar horário*\n📅 *Dia:* 17/09/2026\nDigite (*DD/MM*).")
        assertEquals("1️⃣ Agendar horário\n📅 Dia: 17/09/2026\nDigite (DD/MM).", menu.text)
        val boldTexts = menu.spanStyles
            .filter { it.item.fontWeight == FontWeight.Bold }
            .map { menu.text.substring(it.start, it.end) }
        assertEquals(listOf("Agendar horário", "Dia:", "DD/MM"), boldTexts)

        val stray = parseWhatsAppMarkdown("2 * 3 = 6 e *sem fechar e a_b_c e ** e __")
        assertEquals("2 * 3 = 6 e *sem fechar e a_b_c e ** e __", stray.text)
        assertTrue("Marcadores soltos ou no meio de palavras não criam estilo", stray.spanStyles.isEmpty())

        assertEquals("", parseWhatsAppMarkdown("").text)
    }

    @Test
    fun `twoLineExcerpt limits to two lines replaces known tags and strips markdown`() {
        val details = MessageTemplates.defaultBody("confirmed_details")
        val excerpt = twoLineExcerpt(details)
        val lines = excerpt.split('\n')
        assertEquals(2, lines.size)
        assertFalse("Não pode vazar sintaxe de tag: $excerpt", excerpt.contains("{{"))
        assertFalse("Não pode vazar asteriscos: $excerpt", excerpt.contains('*'))
        assertTrue("Deve mostrar rótulo humano de data: $excerpt", lines[0].contains("[Data]"))
        assertTrue("Deve mostrar rótulo humano de hora: $excerpt", lines[1].contains("[Horário]"))
        assertTrue("Mais de 2 linhas deve indicar continuação com reticências: $excerpt", lines[1].endsWith("…"))

        assertEquals("Olá! Que bom ter você por aqui. ✂️", twoLineExcerpt("*Olá!* Que bom ter você por aqui. ✂️"))
        assertEquals("", twoLineExcerpt("   \n  "))
    }

    @Test
    fun `twoLineExcerpt truncates long lines without breaking surrogate emoji pairs`() {
        val emojiHeavy = "📅 ".repeat(20) + "Horário confirmado"
        val excerpt = twoLineExcerpt(emojiHeavy, maxCharsPerLine = 20)
        assertTrue(excerpt.endsWith("…"))
        assertTrue(excerpt.length <= 20)
        for (i in excerpt.indices) {
            if (excerpt[i].isHighSurrogate()) {
                assertTrue("High surrogate órfão no índice $i", i + 1 < excerpt.length && excerpt[i + 1].isLowSurrogate())
            }
        }
    }

    @Test
    fun `effectiveTemplateBody respects edit over legacy over style`() {
        val defaults = ConversationPreferencesEntity()

        // Sem edição e sem legado -> segue o estilo escolhido
        assertEquals(
            ConversationStyles.body("greeting", ConversationStyles.FORMAL, emojis = false, formal = true, concise = false),
            effectiveTemplateBody(
                key = "greeting",
                saved = emptyMap(),
                legacyGreeting = defaults.greeting,
                legacyInvalid = defaults.invalidInput,
                stylePresetId = ConversationStyles.FORMAL,
                styleEmojis = false,
                styleFormal = true,
                styleConcise = false,
            ),
        )

        // Linha salva igual ao padrão de fábrica não conta como customizada e respeita o estilo
        assertFalse(isTemplateCustomized("greeting", mapOf("greeting" to MessageTemplates.defaultBody("greeting"))))
        assertEquals(
            ConversationStyles.body("greeting", ConversationStyles.DESCONTRAIDO, emojis = true, formal = false, concise = false),
            effectiveTemplateBody(
                key = "greeting",
                saved = mapOf("greeting" to MessageTemplates.defaultBody("greeting")),
                legacyGreeting = defaults.greeting,
                legacyInvalid = defaults.invalidInput,
                stylePresetId = ConversationStyles.DESCONTRAIDO,
                styleEmojis = true,
                styleFormal = false,
                styleConcise = false,
            ),
        )

        // Texto legado aparece quando não há linha salva na tabela nova
        assertTrue(hasLegacyFallback("greeting", emptyMap(), "Bem-vindo antigo", defaults.invalidInput))
        assertTrue(hasAnyLegacyPreferences("Bem-vindo antigo", defaults.invalidInput))
        assertEquals(
            "Bem-vindo antigo",
            effectiveTemplateBody(
                key = "greeting",
                saved = emptyMap(),
                legacyGreeting = "Bem-vindo antigo",
                legacyInvalid = defaults.invalidInput,
                stylePresetId = ConversationStyles.FORMAL,
                styleEmojis = false,
                styleFormal = true,
                styleConcise = false,
            ),
        )

        // Edição salva vence legado e estilo
        assertTrue(isTemplateCustomized("greeting", mapOf("greeting" to "Oi personalizado!")))
        assertEquals(
            "Oi personalizado!",
            effectiveTemplateBody(
                key = "greeting",
                saved = mapOf("greeting" to "Oi personalizado!"),
                legacyGreeting = "Bem-vindo antigo",
                legacyInvalid = defaults.invalidInput,
                stylePresetId = ConversationStyles.FORMAL,
                styleEmojis = false,
                styleFormal = true,
                styleConcise = false,
            ),
        )
    }
}
