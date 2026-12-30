package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.AttentionReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Porte da caça G do Barber Flow (b192b50) para a adega: "Atendente!" (com pontuação, negrito ou emoji) chama a loja em
 * vez de virar nome, comando do próprio robô nunca é gravado como nome, e nome com acento decomposto ou hífen/apóstrofo
 * nas bordas sai limpo. Só nomes fictícios.
 */
class NameAndHumanCommandTest {
    private var keyCounter = 0
    private val machine = OrderStateMachine { "nm-${++keyCounter}" }

    private val newCtx = AdegaTestFixture.context(customer = AdegaTestFixture.newCustomer(), isNewCustomer = true)

    private fun askingName() = OrderConversationState(step = OrderStep.ASK_NAME, orderKey = "nm-0", firstContact = true)

    /** Quem responde o nome já recebeu a pergunta inteira, com o aviso de privacidade. */
    private val askedCtx = newCtx.copy(customer = newCtx.customer.copy(lgpdNoticeShownAt = AdegaTestFixture.NOW))

    private fun answer(text: String): OrderDecision.Reply = machine.handle(askingName(), OrderInput(text), askedCtx) as OrderDecision.Reply

    private fun assertCallsTheStore(text: String) {
        val d = answer(text)
        assertEquals("'$text' chama a loja", OrderStep.HANDOFF, d.next.step)
        assertTrue("'$text' avisa a loja", d.effects.contains(OrderEffect.MarkAttention(AttentionReason.HUMAN)))
        assertTrue("'$text' não vira nome", d.effects.none { it is OrderEffect.ConfirmName })
    }

    private fun assertNotAName(text: String) {
        val d = answer(text)
        assertTrue("'$text' não vira nome: ${d.effects}", d.effects.none { it is OrderEffect.ConfirmName })
        assertEquals("'$text' segue pedindo o nome", OrderStep.ASK_NAME, d.next.step)
    }

    @Test
    fun `atendente and loja with punctuation, bold, emoji or the long phrases call the store in the name question`() {
        listOf(
            "Atendente!", "LOJA!!", "Atendente?", "atendente.", "  Atendente  ", "*atendente*", "_loja_", "atendente 🙏",
            "¡Atendente!", "Falar com o atendente", "falar com a atendente?", "Falar com um atendente!", "falar com a loja.",
            "Falar com atendente",
        ).forEach(::assertCallsTheStore)
    }

    @Test
    fun `human command helper is the same for every step`() {
        listOf("atendente!", "loja!", "*loja*", "falar com o atendente", "falar com a atendente", "falar com um atendente").forEach {
            assertTrue(it, isHumanCommand(normalizeCommand(it)))
        }
        listOf("atendentes", "lojas", "loja virtual", "o atendente é ótimo", "atendente 2").forEach {
            assertFalse(it, isHumanCommand(normalizeCommand(it)))
        }
    }

    @Test
    fun `the robot's own commands and menu words are never saved as the name`() {
        listOf(
            "Reiniciar", "Voltar", "Menu", "Fazer pedido", "Ver produtos", "Repetir último pedido", "Meu pedido", "Acompanhar pedido",
            "Ver mais", "Anteriores", "Confirmar pedido", "Falar com o dono", "Falar", "Status",
        ).forEach(::assertNotAName)
    }

    @Test
    fun `a holiday wish is never saved as the name`() {
        listOf(
            "Feliz ano novo!", "feliz ano novo 🎉", "FELIZ ANO NOVO", "Um feliz ano novo", "Feliz ano", "Bom ano novo", "Próspero ano novo",
            "Ótimo ano novo", "Feliz Natal", "Um bom Natal", "Boas festas!", "Boas entradas", "Feliz virada", "Boa virada",
            "Bom feriado", "Bom domingo", "Bom fim de semana", "Bom final de semana", "Feliz Páscoa", "Feliz dia das mães",
            "Feliz aniversário", "Carlos feliz ano novo", "Tenha um feliz natal", "Ótimas festas", "Feliz novo ano", "Boa entrada de ano",
            "Boa passagem de ano", "Um abençoado Natal", "Natal feliz", "Boas férias", "Bom descanso",
        ).forEach(::assertNotAName)
    }

    @Test
    fun `what the customer wants is never saved as the name`() {
        listOf(
            "Tem cerveja gelada", "Tem gelo aí", "Tem Skol", "Skol", "Heineken gelada", "Uma Skol", "Duas Brahma", "Dois fardos de Skol",
            "Fardo de Brahma", "Caixa de Heineken", "Gelo", "Gelo e carvão", "Carvão", "Vinho tinto", "Whisky", "Vodka", "Gin", "Energético",
            "Refrigerante", "Coca", "Coca-Cola", "Água", "Latinha", "Litrão", "Breja gelada", "Red Bull", "Jack Daniels", "Promoção",
            "Me vê uma Skol", "Me manda o cardápio", "Manda uma gelada", "Vou querer cerveja", "Só uma cerveja", "Eu quero cerveja",
            "Quanto custa", "Quanto tá a Skol", "Qual o valor", "Preço da Skol", "Onde fica", "Que horas fecha", "Aceita cartão",
            "Cartão", "Dinheiro", "Troco pra cem", "Taxa de entrega", "Entregam aí", "Vocês entregam", "Delivery", "Avenida Brasil",
            "Sou cliente", "Sou eu", "Já sou cliente", "Pode ser", "Dá pra entregar", "Hoje", "Agora", "Amanhã", "Pra hoje",
            "Alô", "Fala aí", "Salve", "Tudo certo", "Beleza", "Blz", "Oiii", "Kkkk", "Tá aberto", "Alguém aí", "Amigo tem gelo",
            "Faz entrega", "Estão abertos", "Até que horas", "Ainda entrega", "Fica onde", "Manda cardápio", "Localização", "Valores",
            "Tabela de preços", "Combo de whisky", "Copão", "Vende cigarro", "Posso retirar", "Passa débito", "Chave pix", "Red Label",
            "Corote", "Cerva gelada", "Kit churrasco", "Me ajuda", "Só olhando", "Atendimento humano", "Eae", "Deixa quieto",
            "Tenho interesse", "Cervejinha", "Cervejinhas", "Stella Artois", "Carlos tem gelo", "Carlos tem cerveja",
            "Sera que tem", "Será que tem", "Opa", "Opaa", "Quer",
        ).forEach(::assertNotAName)
    }

    @Test
    fun `real names that look like shop words are still confirmed`() {
        listOf(
            "Stella", "Carlos", "Carlos Silva", "Joao Garrafa", "Petra", "Jack", "Jack Souza", "Ruã", "Ruã Silva", "Alberto", "Temer", "Temístocles", "Gina", "Gino", "Geloni", "Vinhas",
            "Ana Vinhos", "João Garrafa", "Maria Beleza", "Agostinho", "Pilar", "Umberto", "Umbelina", "Dorival", "Quênia", "Quésia", "Eunice",
            "Euclides", "Jairo", "Jandira", "Tales", "Tainá", "Taxiane", "Salvador", "Salvina", "Falabella", "Mano", "Moça", "Só Pedro",
            "De Paula", "Da Silva", "Do Carmo", "Onofre", "Comodoro", "Paraíso", "Valdir", "Valério", "Pretinho", "Caixeta", "Cocada", "Kaká",
            "Ana Corona", "Hojer", "Podestá", "Jack Daniel", "Kit", "Fabiana", "Fábio", "Vendelino", "Passos", "Ficagna", "Esperança",
            "Atena", "Atílio", "Deixmar", "Comba", "Fazio", "Serafim", "Querida",
        ).forEach {
            assertEquals(it, listOf(OrderEffect.ConfirmName(it)), answer(it).effects)
        }
    }

    @Test
    fun `names that share a word with a wish are still confirmed`() {
        listOf("Feliz", "Ana Feliz", "Natal", "Natal Souza", "João Bom", "Boaventura", "Domingos", "Pascoal", "Ana Festas", "João Natal", "Feliz Natalino",
            "Ana Feliz Anacleto").forEach {
            assertEquals(it, listOf(OrderEffect.ConfirmName(it)), answer(it).effects)
        }
    }

    @Test
    fun `a real name is still confirmed`() {
        val d = answer("Lucas")
        assertEquals(listOf(OrderEffect.ConfirmName("Lucas")), d.effects)
    }

    @Test
    fun `name with decomposed accent is saved composed and edge hyphens or apostrophes are dropped`() {
        assertEquals("José", parseOrderClientName("José"))
        assertEquals("José", parseOrderClientName("José"))
        assertEquals("Lucas", parseOrderClientName("-Lucas-"))
        assertEquals("Lucas", parseOrderClientName("'Lucas'"))
        assertEquals("Ana Maria", parseOrderClientName("Ana- Maria"))
        assertEquals("D'ávila", parseOrderClientName("D'ávila"))
        assertNull(parseOrderClientName("---"))
        assertNull(parseOrderClientName("'-'"))
        val d = answer("José")
        assertEquals(listOf(OrderEffect.ConfirmName("José")), d.effects)
    }
}
