package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.Temperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Cancelar", uma correção ou uma pergunta na hora da rua, do nome ou depois do pedido pronto (caças de 31/12). */
class CancelOrCorrectAtTheWrongTimeTest {
    private var keys = 0
    private val machine = OrderStateMachine { "erro-${++keys}" }
    private val fx = AdegaTestFixture
    private val cart = listOf(toCartLine(fx.catalog.offer("p-heineken", "v-heineken-fardo", Temperature.COLD)!!, quantity = 1))
    private val ctx = fx.context(customer = fx.confirmedCustomer())
    private val placed = fx.context(
        customer = fx.confirmedCustomer(),
        openOrders = listOf(fx.sampleOrder(orderNumber = 14, status = OrderStatus.ACCEPTED)),
    )

    private fun send(state: OrderConversationState, text: String, context: OrderTurnContext = ctx) =
        machine.handle(state, OrderInput(text), context) as OrderDecision.Reply

    private fun shown(decision: OrderDecision.Reply) = OrderReplyFormatter(true, fx.catalog).format(decision.reply!!)

    private fun at(step: OrderStep) = OrderConversationState(step = step, orderKey = "k", cart = cart, neighborhoodId = "nb-centro")

    private val givingUp = listOf(
        "cancelar", "Cancela", "quero cancelar", "cancela o pedido", "pode cancelar por favor", "desisto", "não quero mais", "não quero mais nada não",
        "deixa pra lá", "esquece", "não", "preciso cancelar", "gostaria de cancelar", "não quero mais, pode cancelar", "cancela, não quero mais",
        "favor cancelar", "cancela por gentileza", "como faço pra cancelar", "n quero mais", "cancelar pedido 14",
    )
    private val corrections = listOf(
        "na verdade são dois", "na verdade quero 3", "são duas", "aliás, são 2 brahma", "quero 2 heineken", "coloca mais uma brahma",
        "na verdade é uma caixa", "me vê mais duas", "não, são dois", "opa, são dois", "na vdd são dois",
        "na verdade eu quero dois", "troca a heineken por brahma",
    )
    private val questions = listOf("quanto fica com a entrega?", "quanto fica a entrega", "vocês aceitam pix?", "demora muito?", "tem gelo?", "e o frete?", "fica quanto?", "aceita pix")

    private val addresses = listOf(
        "Rua do Cancelo, 45", "Rua do Cancelo", "Travessa da Cancela 12", "Perto da cancela, casa 3", "Cancela do seu Zé, depois da ponte",
        "Não posso descer, deixa na portaria do bloco B", "Rua Dois Irmãos, 30", "São João, 45", "São 2 Irmãos 30", "Quero que entregue na Rua A, 10",
        "na verdade é Rua B, 30", "na verdade é 45", "Pode ser na Rua A, 10?", "Manda pro Bar Brahma, 450", "Chácara Brahma, 45", "Centro comercial, loja 4",
        "Avenida Brasil, 2", "Quadra 3, lote 8", "Rua das Flores 120, não tem campainha", "Jardim Original 77", "Pode deixar com o porteiro?", "Pode ser na Rua das Flores?",
        "não tem campainha", "melhor deixar com o vizinho", "45 fundos", "errei, é 12", "Sete de Setembro 45", "Posso receber no Bar do Zé, 45?",
        "Quero receber no Bar Brahma, 45", "Vou esperar no Bar Brahma", "me encontra no depósito de gelo", "esqueci, é 45", "faltou, é 45",
        "Demora um pouco pra atender, sou idosa", "Demora pra descer, espera na portaria", "aceita encomenda na recepção",
    )

    @Test
    fun `giving up, a correction or a question is never saved as the street`() {
        for (step in listOf(OrderStep.ADDRESS_TEXT, OrderStep.ADDRESS_LOCATION_COMPLEMENT)) {
            val wrong = (givingUp + corrections + questions).filter { text ->
                val said = send(at(step), text)
                // A correção clara muda a quantidade (ChangeOrAskAtAddressTest); o resto do carrinho, nunca.
                said.next.step != step || said.next.address != null || said.next.cart.map { it.copy(quantity = 1) } != cart
            }
            assertEquals("$step aceitou como endereço", emptyList<String>(), wrong)
        }
    }

    @Test
    fun `who gives up at the address sees that nothing was ordered and how to leave`() {
        for (text in givingUp) {
            val said = send(at(OrderStep.ADDRESS_TEXT), text)
            val answer = shown(said)
            assertTrue("$text: $answer", "Ainda não fiz este pedido" in answer && "responda *0*" in answer && "rua, número" in answer)
            assertEquals("continua contando na trava dos três", 1, said.next.invalidCount)
        }
        // O 0 que a frase ensina funciona, e a rua de verdade segue valendo depois.
        val after = send(at(OrderStep.ADDRESS_TEXT), "cancelar").next
        assertEquals(OrderStep.MAIN_MENU, send(after, "0").next.step)
        assertEquals("Rua do Cancelo, 45", send(after, "Rua do Cancelo, 45").next.address)
        // Insistir três vezes passa para a loja.
        assertEquals(OrderStep.HANDOFF, send(send(after, "cancelar").next, "cancelar").next.step)
    }

    @Test
    fun `a real address with similar words is still accepted`() {
        val refused = addresses.filter { send(at(OrderStep.ADDRESS_TEXT), it).next.address != it }
        assertEquals(emptyList<String>(), refused)
        for (text in listOf("45", "12 B", "é 45", "45, portão azul", "casa 2, perto da cancela")) {
            val address = send(at(OrderStep.ADDRESS_LOCATION_COMPLEMENT), text).next.address
            assertTrue("$text: $address", address.orEmpty().endsWith(text))
        }
    }

    @Test
    fun `quero cancelar after the order says it still stands and how to reach a person`() {
        for (step in listOf(OrderStep.COMPLETE, OrderStep.MAIN_MENU, OrderStep.START, OrderStep.CATEGORY, OrderStep.PRODUCT)) {
            for (text in listOf("quero cancelar", "cancela a heineken", "Cancelar", "desisti", "não quero mais o pedido")) {
                val state = OrderConversationState(step = step, orderKey = "k")
                val said = send(state, text, placed)
                val answer = shown(said)
                assertTrue("$step, $text: $answer", "#14" in answer && "continua valendo" in answer && "*atendente*" in answer)
                assertTrue("nada entra no carrinho", said.next.cart.isEmpty())
                assertEquals("o caminho ensinado chama a loja", OrderStep.HANDOFF, send(said.next, "atendente", placed).next.step)
            }
        }
        // No menu o número também vale, e a frase diz os dois.
        val menu = send(OrderConversationState(step = OrderStep.COMPLETE, orderKey = "k"), "quero cancelar", placed)
        assertTrue(shown(menu), "responda *4* ou escreva *atendente*" in shown(menu))
        assertEquals(OrderStep.HANDOFF, send(menu.next, "4", placed).next.step)
    }

    @Test
    fun `quero cancelar with the store closed also says the order still stands`() {
        val closed = placed.copy(storeStatus = fx.closedStatus)
        val answer = shown(send(OrderConversationState(step = OrderStep.COMPLETE, orderKey = "k"), "quero cancelar", closed))
        assertTrue(answer, "continua valendo" in answer && "*atendente*" in answer)
    }

    @Test
    fun `another robot repeating cancel does not go on forever`() {
        var state = OrderConversationState(step = OrderStep.COMPLETE, orderKey = "k")
        repeat(6) { if (state.step != OrderStep.HANDOFF) state = send(state, "pedido cancelado", placed).next }
        assertEquals(OrderStep.HANDOFF, state.step)

        // Alternando duas frases, o erro de uma não pode ser apagado pela outra.
        state = OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "k")
        val texts = listOf("Olá! Agradecemos o seu contato, o nosso horário de atendimento é das oito às dezoito horas.", "Para cancelar o atendimento digite SAIR")
        repeat(8) { if (state.step != OrderStep.HANDOFF) state = send(state, texts[it % 2], placed).next }
        assertEquals(OrderStep.HANDOFF, state.step)
    }

    @Test
    fun `without an order in progress, or building another one, cancel is not about a placed order`() {
        val free = send(OrderConversationState(step = OrderStep.COMPLETE, orderKey = "k"), "quero cancelar")
        assertFalse(shown(free), "continua valendo" in shown(free))
        val building = send(at(OrderStep.ADDRESS_TEXT), "cancelar", placed)
        assertTrue(shown(building), "Ainda não fiz este pedido" in shown(building) && "escreva *atendente*" in shown(building))
    }

    @Test
    fun `a correction at the name question is never saved as the name`() {
        val wrong = listOf(
            "na verdade são dois", "Na verdade quero três", "são dois", "são duas caixas", "aliás são três", "errei são dois", "mais uma",
            "coloca mais uma", "na vdd são dois", "eram dois", "mais duas brahma", "melhor duas", "cancela", "cancela o pedido", "desisto",
        ).filter { parseOrderClientName(it) != null }
        assertEquals(emptyList<String>(), wrong)
        val asked = send(OrderConversationState(step = OrderStep.ASK_NAME, orderKey = "k"), "na verdade são dois", fx.context(customer = fx.newCustomer()))
        assertEquals(OrderStep.ASK_NAME, asked.next.step)
        assertTrue(asked.effects.none { it is OrderEffect.ConfirmName })
    }

    @Test
    fun `names that look like those words are still names`() {
        for (name in listOf("Alia", "Maisa", "Mel", "Melhorança", "São Pedro", "Sara Dois Santos", "Candela", "Desidério", "Nalva")) {
            assertEquals(name, parseOrderClientName(name))
        }
        assertNull(parseOrderClientName("cancelar"))
    }
}
