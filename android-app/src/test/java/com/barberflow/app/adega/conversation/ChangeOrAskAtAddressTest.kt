package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CITY_NEIGHBORHOOD_ID
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.Temperature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Na hora do endereço: "na verdade são dois" muda a quantidade e "quanto fica a entrega?" recebe o valor (01/01/2027). */
class ChangeOrAskAtAddressTest {
    private var keys = 0
    private val machine = OrderStateMachine { "erro-${++keys}" }
    private val fx = AdegaTestFixture
    private val ctx = fx.context(customer = fx.confirmedCustomer())
    private val addressSteps = listOf(OrderStep.ADDRESS_TEXT, OrderStep.ADDRESS_LOCATION_COMPLEMENT)

    private fun line(product: String, variant: String, quantity: Int = 1, temperature: Temperature = Temperature.COLD) =
        toCartLine(fx.catalog.offer(product, variant, temperature)!!, quantity = quantity)

    private val heineken = line("p-heineken", "v-heineken-fardo")
    private val heinekenNatural = line("p-heineken", "v-heineken-fardo", temperature = Temperature.NATURAL)
    private val longNeck = line("p-heineken-ln", "v-heineken-ln", 6)
    private val brahma = line("p-brahma", "v-brahma-fardo", 3)
    private val litrao = line("p-skol-litrao", "v-skol-1l")

    private fun send(state: OrderConversationState, text: String, context: OrderTurnContext = ctx) =
        machine.handle(state, OrderInput(text), context) as OrderDecision.Reply

    private fun shown(decision: OrderDecision.Reply) = OrderReplyFormatter(true, fx.catalog).format(decision.reply!!)

    private fun at(step: OrderStep, vararg cart: CartLine, neighborhoodId: String = "nb-centro") =
        OrderConversationState(step = step, orderKey = "k", cart = cart.toList(), neighborhoodId = neighborhoodId)

    private fun OrderDecision.Reply.quantities() = next.cart.map { it.quantity }

    @Test
    fun `with one item the correction changes the quantity and the address is asked again`() {
        for (step in addressSteps) {
            for ((text, quantity) in listOf(
                "na verdade são dois" to 2, "na verdade quero 3" to 3, "são duas" to 2, "não, são dois" to 2, "opa, são dois" to 2, "na vdd são dois" to 2,
                "quero 2 heineken" to 2, "são 2 heineken geladas" to 2, "aliás, são 4" to 4, "errei, são dois fardos" to 2, "são só dois, por favor" to 2,
                "na verdade eu quero dois" to 2, "são 2 fardos de heineken" to 2,
            )) {
                val said = send(at(step, heineken), text)
                assertEquals("$step, $text", listOf(quantity), said.quantities())
                assertEquals(text, step, said.next.step)
                assertNull("$text não é a rua", said.next.address)
                val answer = shown(said)
                assertTrue("$text: $answer", "${quantity}x Heineken 350 ml" in answer && "ponto de referência" in answer)
            }
        }
        // A rua de verdade segue valendo depois, com a quantidade nova.
        val after = send(send(at(OrderStep.ADDRESS_TEXT, heineken), "na verdade são dois").next, "Rua das Flores, 120")
        assertEquals("Rua das Flores, 120", after.next.address)
        assertEquals(OrderStep.PAYMENT, after.next.step)
        assertEquals(listOf(2), after.quantities())
    }

    @Test
    fun `with more than one item the robot asks which one and the number answers`() {
        for (step in addressSteps) {
            val asked = send(at(step, heineken, brahma), "na verdade são dois")
            assertEquals("nada muda antes da resposta", listOf(1, 3), asked.quantities())
            val question = shown(asked)
            assertTrue(question, "De qual item" in question && "Heineken" in question && "Brahma" in question)
            assertTrue("a pergunta precisa sair antes de o número valer", asked.menuRebuilt)

            val changed = send(asked.next, "2")
            assertEquals(listOf(1, 2), changed.quantities())
            assertEquals(step, changed.next.step)
            assertTrue(shown(changed), "2x Brahma" in shown(changed) && "ponto de referência" in shown(changed))

            // O nome também responde.
            assertEquals(listOf(2, 3), send(asked.next, "a heineken").quantities())
            // O número já foi usado: daqui em diante ele não mexe mais no pedido.
            assertEquals(listOf(1, 2), send(changed.next, "1").quantities())
        }
    }

    @Test
    fun `naming the item changes only that one`() {
        val cart = at(OrderStep.ADDRESS_TEXT, heineken, brahma)
        for (text in listOf("são 2 brahma", "2 brahma", "quero 2 brahmas", "na verdade são duas brahmas", "aliás, são 2 brahma")) {
            assertEquals(text, listOf(1, 2), send(cart, text).quantities())
        }
        // Dois que servem: pergunta só entre eles.
        val asked = send(at(OrderStep.ADDRESS_TEXT, brahma, heineken, heinekenNatural), "são 2 heineken")
        assertEquals(listOf(3, 1, 1), asked.quantities())
        assertFalse(shown(asked), "Brahma" in shown(asked))
        assertEquals(listOf(3, 1, 2), send(asked.next, "2").quantities())
    }

    @Test
    fun `while the question waits nothing vague becomes the street and the street still does`() {
        for (step in addressSteps) {
            val asked = send(at(step, heineken, longNeck), "na verdade são dois").next
            for (text in listOf("heineken", "as duas", "todos")) {
                val said = send(asked, text)
                assertEquals(text, listOf(1, 6), said.quantities())
                assertEquals(text, step, said.next.step)
                assertNull(text, said.next.address)
                assertTrue(shown(said), "De qual item" in shown(said))
            }
            for (text in listOf("nenhum", "não")) {
                val left = send(asked, text)
                assertEquals(text, step, left.next.step)
                assertFalse(shown(left), "De qual item" in shown(left))
                assertEquals("o número não escolhe mais item", listOf(1, 6), send(left.next, "1").quantities())
            }
            val street = send(asked, "Rua das Flores, 120")
            assertTrue(street.next.address.orEmpty().endsWith("Rua das Flores, 120"))
            assertEquals(listOf(1, 6), street.quantities())
        }
    }

    @Test
    fun `what is not clear never touches the cart`() {
        for (text in listOf(
            "coloca mais uma brahma", "me vê mais duas", "na verdade é uma caixa", "são 2 skol", "quero 2 heineken zero", "não são dois", "são dois?",
            "quero 2 heineken e 1 brahma", "troca a heineken por brahma", "tira uma", "são 2 garrafas", "quanto fica a entrega de 2?", "cancelar", "são 0",
        )) {
            for (step in addressSteps) {
                val said = send(at(step, heineken), text)
                assertEquals("$step, $text", listOf(1), said.quantities())
            }
        }
        for (text in listOf("São 2 Irmãos 30", "Rua Dois Irmãos, 30", "Sete de Setembro 45", "na verdade é 45", "errei, é 12", "Manda pro Bar Brahma, 450", "Dois Irmãos, 12")) {
            val said = send(at(OrderStep.ADDRESS_TEXT, heineken, brahma), text)
            assertEquals(text, said.next.address)
            assertEquals(listOf(1, 3), said.quantities())
        }
        for (text in listOf("45", "2", "12 B", "é 45")) {
            assertTrue(send(at(OrderStep.ADDRESS_LOCATION_COMPLEMENT, heineken), text).let { it.next.cart == listOf(heineken) })
        }
    }

    @Test
    fun `the store limits still hold`() {
        val capped = fx.context(customer = fx.confirmedCustomer(), settings = fx.settings.copy(maxUnitsPerItem = 5))
        val over = send(at(OrderStep.ADDRESS_TEXT, heineken), "na verdade são 6", capped)
        assertEquals(listOf(1), over.quantities())
        assertTrue(shown(over), "até *5*" in shown(over))

        val few = fx.catalog.copy(variants = fx.catalog.variants.map { if (it.id == "v-heineken-fardo") it.copy(stockCount = 4) else it })
        val short = fx.context(customer = fx.confirmedCustomer(), catalog = few)
        // A natural do carrinho gasta o mesmo estoque.
        val said = send(at(OrderStep.ADDRESS_TEXT, heineken, heinekenNatural.copy(quantity = 2)), "são 3 heineken gelada", short)
        assertEquals(listOf(1, 2), said.quantities())
        assertTrue(shown(said), "até *2*" in shown(said))
        assertEquals(listOf(2, 2), send(at(OrderStep.ADDRESS_TEXT, heineken, heinekenNatural.copy(quantity = 2)), "são 2 heineken gelada", short).quantities())

        // Depois do horário do álcool a cerveja não aumenta.
        val late = fx.context(customer = fx.confirmedCustomer(), storeStatus = fx.cutoffStatus)
        assertEquals(listOf(1), send(at(OrderStep.ADDRESS_TEXT, heineken), "são dois", late).quantities())
    }

    @Test
    fun `changing a returnable bottle asks about the empties again`() {
        val answered = at(OrderStep.ADDRESS_TEXT, litrao).copy(customerBringsDeposit = true)
        val changed = send(answered, "na verdade são 4").next
        assertEquals(listOf(4), changed.cart.map { it.quantity })
        assertEquals(OrderStep.RETURNABLE_BOTTLE, send(changed, "Rua das Flores, 120").next.step)
        // Sem casco no item mudado, a resposta do cliente continua valendo.
        val other = send(at(OrderStep.ADDRESS_TEXT, heineken, litrao).copy(customerBringsDeposit = true), "são 2 heineken").next
        assertEquals(true, other.customerBringsDeposit)
    }

    @Test
    fun `asking the delivery price gets the registered value and the address again`() {
        for (step in addressSteps) {
            for (text in listOf(
                "quanto fica a entrega?", "Quanto fica a entrega", "quanto fica com a entrega?", "e o frete?", "qual o valor da entrega?", "qual a taxa de entrega",
                "quanto é o frete", "vocês cobram entrega?", "tem taxa de entrega?", "quanto vocês cobram pra entregar?",
            )) {
                val said = send(at(step, heineken), text)
                assertEquals("$step, $text", step, said.next.step)
                assertNull(text, said.next.address)
                val answer = shown(said).replace('\u00A0', ' ')
                assertTrue("$text: $answer", "R$ 5,00" in answer && "Centro" in answer && "ponto de referência" in answer)
            }
        }
    }

    @Test
    fun `free delivery, the city fee and no registered value`() {
        val city = Neighborhood(CITY_NEIGHBORHOOD_ID, "Outro bairro", 900L)
        val places = fx.context(customer = fx.confirmedCustomer()).copy(neighborhoods = listOf(fx.nbCentro.copy(deliveryFeeCents = 0L), city))
        assertTrue("não tem taxa" in shown(send(at(OrderStep.ADDRESS_TEXT, heineken), "quanto fica a entrega?", places)))
        val fromCity = shown(send(at(OrderStep.ADDRESS_TEXT, heineken, neighborhoodId = CITY_NEIGHBORHOOD_ID), "quanto fica a entrega?", places)).replace('\u00A0', ' ')
        assertTrue(fromCity, "R$ 9,00" in fromCity && "Outro bairro" !in fromCity)
        val gone = send(at(OrderStep.ADDRESS_TEXT, heineken, neighborhoodId = "nb-que-saiu"), "quanto fica a entrega?")
        assertTrue(shown(gone), "a loja confirma" in shown(gone).lowercase())
    }

    @Test
    fun `other delivery questions do not get the price`() {
        for (text in listOf("quanto tempo demora a entrega?", "qual o prazo de entrega?", "qual a taxa do cartão?", "quanto fica a entrega no Jardim América?", "que horas chega a entrega?")) {
            val said = send(at(OrderStep.ADDRESS_TEXT, heineken), text)
            assertFalse(text, "R$" in shown(said))
        }
    }

    @Test
    fun `another robot repeating the question or the correction does not go on forever`() {
        for (text in listOf("quanto fica a entrega?", "na verdade são dois", "são 99")) {
            for (cart in listOf(listOf(heineken), listOf(heineken, brahma))) {
                var state = at(OrderStep.ADDRESS_TEXT, *cart.toTypedArray())
                repeat(5) { if (state.step != OrderStep.HANDOFF) state = send(state, text).next }
                assertEquals(text, OrderStep.HANDOFF, state.step)
            }
        }
    }
}
