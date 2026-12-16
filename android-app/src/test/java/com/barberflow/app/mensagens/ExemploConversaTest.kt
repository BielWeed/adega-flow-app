package com.barberflow.app.mensagens

import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.MessageTemplates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ExemploConversaTest {

    @Test
    fun `default style produces 14 alternating bubbles from Oi to Horario confirmado`() {
        val baloes = exemploConversa(ConversationStyles.PADRAO, emptyMap())

        assertEquals(14, baloes.size)
        baloes.forEachIndexed { index, balao ->
            val expectedAuthor = if (index % 2 == 0) AutorBalao.CLIENTE else AutorBalao.ROBO
            assertEquals("Balão $index deveria ser $expectedAuthor", expectedAuthor, balao.autor)
            assertEquals(expectedAuthor == AutorBalao.ROBO, balao.doRobo)
            assertEquals(expectedAuthor == AutorBalao.CLIENTE, balao.doCliente)
            assertTrue("Texto do balão $index não pode ficar vazio", balao.texto.isNotBlank())
            assertTrue("Hora do balão $index não pode ficar vazia", balao.hora.isNotBlank())
            assertFalse("Não pode vazar placeholder no balão $index: ${balao.texto}", balao.texto.contains("{{"))
            assertFalse("Não pode vazar chave de placeholder no balão $index: ${balao.texto}", balao.texto.contains("}}"))
        }

        assertEquals("Oi", baloes[0].texto)
        assertTrue("Balão 2 deve perguntar o nome do cliente novo", baloes[1].texto.contains("nome"))
        assertEquals("Carlos", baloes[2].texto)
        assertTrue("Balão 4 deve saudar Carlos e mostrar menu principal", baloes[3].texto.contains("Carlos"))
        assertTrue("Balão 4 deve trazer menu numerado", baloes[3].texto.contains("1️⃣ *Agendar horário*"))
        assertEquals("1", baloes[4].texto)
        assertTrue("Balão 6 deve listar serviços com Corte", baloes[5].texto.contains("1️⃣ Corte"))
        assertEquals("1", baloes[6].texto)
        assertTrue("Balão 8 deve oferecer Amanhã na escolha do dia", baloes[7].texto.contains("1️⃣ Amanhã"))
        assertEquals("1", baloes[8].texto)
        assertTrue("Balão 10 deve agrupar horários por Manhã", baloes[9].texto.contains("*🌅 Manhã*"))
        assertTrue("Balão 10 deve agrupar horários por Tarde", baloes[9].texto.contains("*☀️ Tarde*"))
        assertEquals("3", baloes[10].texto)
        assertTrue("Balão 12 deve resumir serviço e profissional", baloes[11].texto.contains("*Serviço:* Corte"))
        assertTrue("Balão 12 deve trazer o profissional João", baloes[11].texto.contains("*Profissional:* João"))
        assertTrue("Balão 12 deve trazer a hora escolhida (opção 3)", baloes[11].texto.contains("*Hora:* 10:30"))
        assertEquals("Confirmar", baloes[12].texto)

        val ultimo = baloes.last().texto
        assertTrue("Último balão deve conter Horário confirmado: $ultimo", ultimo.contains("Horário confirmado"))
        assertTrue("Último balão deve conter o bloco visual de confirmação: $ultimo", ultimo.contains("✅ *Horário confirmado*"))
        assertTrue("Último balão deve conter o dia: $ultimo", ultimo.contains("17/09/2026"))
        assertTrue("Último balão deve conter a hora: $ultimo", ultimo.contains("10:30"))
        assertTrue("Último balão deve conter o serviço: $ultimo", ultimo.contains("Corte"))
        assertTrue("Último balão deve conter o profissional: $ultimo", ultimo.contains("João"))
    }

    @Test
    fun `conversation changes when style changes across all presets and personalized flags`() {
        val byStyle = ConversationStyles.presetIds.associateWith { style ->
            exemploConversa(style, emptyMap())
        }

        byStyle.forEach { (style, baloes) ->
            assertEquals("Estilo $style deve ter 14 balões", 14, baloes.size)
            assertEquals("Estilo $style deve começar com Oi", "Oi", baloes.first().texto)
            assertEquals(AutorBalao.ROBO, baloes.last().autor)
        }

        val botTranscripts = byStyle.values.map { list -> list.filter { it.doRobo }.map { it.texto } }
        assertEquals("Cada estilo deve gerar uma conversa diferente", ConversationStyles.presetIds.size, botTranscripts.toSet().size)

        val formal = byStyle.getValue(ConversationStyles.FORMAL)
        assertTrue(formal[1].texto.contains("Seja bem-vindo à nossa barbearia."))
        assertTrue(formal.last().texto.contains("Horário confirmado."))

        val descontraido = byStyle.getValue(ConversationStyles.DESCONTRAIDO)
        assertTrue(descontraido[1].texto.contains("E aí, tudo joia?"))
        assertTrue(descontraido.last().texto.contains("Fechou! Horário reservado, te esperamos!"))

        val enxuto = byStyle.getValue(ConversationStyles.ENXUTO)
        assertTrue(enxuto[7].texto.contains("Qual dia?"))
        assertTrue(enxuto.last().texto.contains("Confirmado!"))

        val customNoEmoji = exemploConversa(
            estilo = ConversationStyles.PERSONALIZADO,
            textos = emptyMap(),
            emojis = false,
            formal = false,
            concise = false,
        )
        assertFalse("Personalizado sem emojis não deve ter tesoura na saudação", customNoEmoji[1].texto.contains("✂️"))
        assertFalse("Personalizado sem emojis não deve ter check verde na confirmação", customNoEmoji.last().texto.contains("✅"))
        assertTrue("Personalizado sem emojis ainda confirma o horário", customNoEmoji.last().texto.contains("Horário confirmado"))
    }

    @Test
    fun `owner edited templates and legacy greeting override style while factory default keeps style`() {
        val edited = mapOf(
            "greeting" to "Fala {{client}}, bem-vindo à Barbearia Central!",
            "service_question" to "Qual serviço você quer hoje?",
            "confirmed_details" to "{{service}} marcado com {{professional}} no dia {{date}} às {{time}}.",
        )
        val baloes = exemploConversa(ConversationStyles.FORMAL, edited)
        assertTrue(baloes[1].texto.contains("Fala Carlos, bem-vindo à Barbearia Central!"))
        assertFalse(baloes[1].texto.contains("Seja bem-vindo à nossa barbearia."))
        assertTrue(baloes[5].texto.contains("Qual serviço você quer hoje?"))
        assertTrue(baloes.last().texto.contains("Corte marcado com João no dia 17/09/2026 às 10:30."))
        baloes.forEach { assertFalse(it.texto.contains("{{")) }

        // Linha salva igual ao texto de fábrica não bloqueia o estilo escolhido.
        val factorySaved = mapOf("greeting" to MessageTemplates.defaultBody("greeting"))
        val formalWithFactory = exemploConversa(ConversationStyles.FORMAL, factorySaved)
        assertTrue(formalWithFactory[1].texto.contains("Seja bem-vindo à nossa barbearia."))

        // Texto legado de boas-vindas aparece quando não há edição na tabela nova.
        val withLegacy = exemploConversa(
            estilo = ConversationStyles.FORMAL,
            textos = emptyMap(),
            legacyGreeting = "Olá da versão anterior!",
        )
        assertTrue(withLegacy[1].texto.contains("Olá da versão anterior!"))

        // Edição salva vence o texto legado.
        val editedBeatsLegacy = exemploConversa(
            estilo = ConversationStyles.FORMAL,
            textos = mapOf("greeting" to "Texto novo do dono!"),
            legacyGreeting = "Olá da versão anterior!",
        )
        assertTrue(editedBeatsLegacy[1].texto.contains("Texto novo do dono!"))
        assertFalse(editedBeatsLegacy[1].texto.contains("Olá da versão anterior!"))
    }

    @Test
    fun `menusOnly mode adapts menu footers review options and confirmation reply`() {
        val menusOnly = exemploConversa(ConversationStyles.PADRAO, emptyMap(), menusOnly = true)
        assertEquals(14, menusOnly.size)
        assertTrue(menusOnly[5].texto.contains("0️⃣ Menu principal"))
        assertTrue(menusOnly[7].texto.contains("0️⃣ Menu principal"))
        assertTrue(menusOnly[9].texto.contains("0️⃣ Menu principal"))
        assertTrue(menusOnly[11].texto.contains("1️⃣ *Confirmar*"))
        assertEquals("1", menusOnly[12].texto)

        val hybrid = exemploConversa(ConversationStyles.PADRAO, emptyMap(), menusOnly = false)
        assertTrue(hybrid[11].texto.contains("Digite *confirmar* para concluir"))
        assertEquals("Confirmar", hybrid[12].texto)
    }

    @Test
    fun `reference date controls Amanha and formatted booking date`() {
        val baloes = exemploConversa(
            estilo = ConversationStyles.PADRAO,
            textos = emptyMap(),
            hoje = LocalDate.of(2026, 12, 16),
        )
        assertTrue(baloes[7].texto.contains("1️⃣ Amanhã 17/12"))
        assertTrue(baloes[11].texto.contains("*Dia:* 17/12/2026"))
        assertTrue(baloes.last().texto.contains("📅 *Dia:* 17/12/2026"))
    }
}
