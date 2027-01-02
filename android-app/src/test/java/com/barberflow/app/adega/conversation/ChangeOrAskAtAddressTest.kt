package com.barberflow.app.adega.conversation

import com.barberflow.app.adega.domain.CITY_NEIGHBORHOOD_ID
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
                // Com a localização enviada, "são 4" pode ser a casa.
                if (step == OrderStep.ADDRESS_LOCATION_COMPLEMENT && text == "aliás, são 4") continue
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
        for (text in listOf("45", "2", "12 B", "é 45", "45 12", "45 350", "são 45", "são 350")) {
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
        val places = fx.context(customer = fx.confirmedCustomer(), settings = fx.settings.copy(cityDeliveryFeeCents = 900L))
            .copy(neighborhoods = listOf(fx.nbCentro.copy(deliveryFeeCents = 0L)))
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

    @Test
    fun `the house number is never a quantity`() {
        for (text in listOf("só 12", "é só 12", "só 5", "só 12-A", "só 15, obrigado", "12, casa A", "12 A")) {
            val said = send(at(OrderStep.ADDRESS_LOCATION_COMPLEMENT, heineken), text)
            assertEquals(text, listOf(1), said.quantities())
            assertTrue(text, said.next.address.orEmpty().endsWith(text))
        }
        for (text in listOf("são 12", "errei, são 12", "na verdade é doze", "na verdade são 12")) {
            assertEquals(text, listOf(1), send(at(OrderStep.ADDRESS_LOCATION_COMPLEMENT, heineken), text).quantities())
        }
        assertEquals("é só 12", send(at(OrderStep.ADDRESS_TEXT, heineken), "é só 12").next.address)
        val paid = send(at(OrderStep.ADDRESS_LOCATION_COMPLEMENT, heineken), "entregar aqui, tá pago")
        assertTrue(shown(paid), "fica em" !in shown(paid))
    }

    @Test
    fun `a size, a denial or another product is not a new quantity`() {
        val ice = line("p-gelo-filtrado", "v-gelo-5kg", temperature = Temperature.NONE)
        val combo = line("p-combo-gin", "v-combo-gin", temperature = Temperature.NONE)
        val tonic = line("p-tonica", "v-tonica-15l", 3)
        for ((item, text) in listOf(
            ice to "5 kg de gelo", ice to "quero 5 kg", tonic to "quero 1,5 L", combo to "quero 2 L", combo to "quero 2 gelos de coco",
            heineken to "não 2 heineken", heineken to "na verdade não dois", heineken to "não eram dois", longNeck to "quero 2 heineken",
        )) {
            assertEquals(text, listOf(item), send(at(OrderStep.ADDRESS_TEXT, item), text).next.cart)
        }
        assertEquals(listOf(2), send(at(OrderStep.ADDRESS_TEXT, longNeck), "na verdade são 2 heineken").quantities())
    }

    @Test
    fun `a copied line, a courtesy or a typo answers which item and never becomes the street`() {
        for (step in addressSteps) {
            val asked = send(at(step, heineken, brahma), "na verdade são quatro").next
            for (text in listOf(
                "2 Brahma", "2 - Brahma", "2. Brahma 350 ml", "2️⃣ Brahma 350 ml (fardo c/ 12) · gelada (agora 3)", "2, por favor", "2, obrigado", "item 2", "o item 2",
                "opção dois", "só a brahma", "a brahma mesmo", "brahma, obrigado", "muda a brahma", "brahma pfv", "da cerveja brahma", "é a brahma mesmo", "4 brahma", "são 4 brahma",
            )) {
                val said = send(asked, text)
                assertEquals("$step, $text", listOf(1, 4), said.quantities())
                assertEquals(text, step, said.next.step)
            }
            for (text in listOf("brama", "as duas", "os dois itens", "quero 2 brahma", "3 brahma", "opção 3", "a brahma da promoção")) {
                val said = send(asked, text)
                assertEquals("$step, $text", listOf(1, 3), said.quantities())
                assertNull("$step, $text", said.next.address)
                assertTrue("$text: ${shown(said)}", "De qual item" in shown(said))
            }
        }
        // Com a localização enviada, o número fora da lista é a casa.
        val pin = send(at(OrderStep.ADDRESS_LOCATION_COMPLEMENT, heineken, brahma), "na verdade são quatro").next
        for (text in listOf("45", "número 12", "12 A", "45 fundos", "Rua das Flores, 12")) {
            val said = send(pin, text)
            assertTrue("$text: ${said.next.address}", said.next.address.orEmpty().endsWith(text))
            assertEquals(listOf(1, 3), said.quantities())
        }
        // A linha de número 1 não é a que tem "1 L" no rótulo.
        val bottles = send(at(OrderStep.ADDRESS_TEXT, heineken, litrao), "na verdade são quatro").next
        assertEquals(listOf(4, 1), send(bottles, "1, por favor").quantities())
    }

    /** A Brahma (3) é a opção 2, e o robô perguntou de qual item são [amount]. */
    private fun asked(step: OrderStep, amount: String = "quatro") = send(at(step, heineken, brahma), "na verdade são $amount").next

    @Test
    fun `a quantity said again is never taken as the number of the item`() {
        for (step in addressSteps) {
            for ((text, amount) in listOf(
                "quero só 2" to 2, "só 2" to 2, "na verdade 2" to 2, "quero 2" to 2, "só dois" to 2, "na verdade só 2" to 2, "não, só 2" to 2, "os 2" to 4, "as 2" to 4,
                "pode ser 2" to 4, "2 de cada" to 4, "4 de cada" to 4, "dois de cada" to 4, "2 heineken e 2 brahma" to 4, "4 heineken e 2 brahma" to 4,
                "heineken 2" to 4, "brahma, 2" to 4, "brahma só 2" to 4, "os 2 itens" to 4, "não, a 2" to 4, "não, 2" to 4, "é 2" to 4,
                "são 2" to 2, "só 2 mesmo" to 2, "quero 2 só" to 2, "1 e 2" to 4, "1 e a 2" to 4, "4 mesmo" to 4, "são 4 heineken e 3 brahma" to 4, "coloca 2 brahma" to 4,
                "coloca mais 4 brahma" to 4,
            )) {
                val said = send(asked(step), text)
                assertEquals("$step, $text", listOf(1, 3), said.quantities())
                assertEquals("$step, $text", step, said.next.step)
                assertNull("$step, $text", said.next.address)
                assertTrue("$text: ${shown(said)}", "De qual item você quer $amount?" in shown(said))
            }
            // A quantidade nova vale na resposta seguinte.
            assertEquals(listOf(1, 2), send(send(asked(step), "quero só 2").next, "a brahma").quantities())
            // "Só 2 brahma" diz o item e a quantidade: não sobra dúvida.
            for (text in listOf("só 2 brahma", "quero só 2 brahma", "apenas 2 brahmas")) assertEquals(text, listOf(1, 2), send(asked(step), text).quantities())
        }
    }

    @Test
    fun `the option said as an option and the item with the same quantity still answer`() {
        for (step in addressSteps) {
            for (text in listOf(
                "2", "o 2", "a 2", "é o 2", "quero o 2", "só o 2", "na verdade o 2", "o 2 mesmo", "item 2", "quero o item 2", "número 2", "opção 2", "2, por favor",
                "brahma 4", "brahma, 4", "a brahma, 4", "brahma são 4", "4 brahma",
                "a segunda", "o segundo", "a última", "desculpa, a 2", "os 4 são brahma", "acho que a brahma", "a brahma né", "sim, a brahma", "bota na brahma",
            )) {
                val said = send(asked(step), text)
                assertEquals("$step, $text", listOf(1, 4), said.quantities())
                assertEquals("$step, $text", step, said.next.step)
            }
        }
        // O número do tamanho não é quantidade.
        val bottles = send(at(OrderStep.ADDRESS_TEXT, heineken, litrao), "na verdade são quatro").next
        assertEquals(listOf(1, 4), send(bottles, "skol 1 L").quantities())
        assertEquals("skol 1 pode ser uma só", listOf(1, 1), send(bottles, "skol 1").quantities())
    }

    @Test
    fun `a street without a street word is the address even while the question waits`() {
        for (step in addressSteps) {
            for (text in listOf(
                "Brasil 500", "Bar da Brahma, 450", "Sete de Setembro", "Sete de Setembro 45", "Dois Irmãos", "Dois Irmãos, 12", "Copacabana", "Quinze de Novembro 2",
                "Primeiro de Maio", "Santa Luzia 2", "São João 4", "Cervejaria Brahma, 12", "Caixa d'água 45", "Segundo Sargento 20", "Natal 100",
            )) {
                val said = send(asked(step), text)
                assertTrue("$step, $text: ${shown(said)}", said.next.address.orEmpty().endsWith(text))
                assertEquals("$step, $text", listOf(1, 3), said.quantities())
            }
            for (text in listOf("todas", "qualquer uma", "tanto faz", "sim", "brama", "heineiken", "não sei", "as duas cervejas", "a mais barata", "a verdinha", "nem uma nem outra", "errei")) {
                val said = send(asked(step), text)
                assertNull("$step, $text", said.next.address)
                assertEquals("$step, $text", step, said.next.step)
                assertEquals("$step, $text", listOf(1, 3), said.quantities())
            }
        }
        // Com a localização enviada, estes dizem a casa.
        for (text in listOf("45", "é 45", "só 45", "2 A", "45 12")) {
            val said = send(asked(OrderStep.ADDRESS_LOCATION_COMPLEMENT), text)
            assertTrue("$text: ${shown(said)}", said.next.address.orEmpty().endsWith(text))
        }
    }

    @Test
    fun `a normal conversation does not reach the three errors and another robot does`() {
        var state = at(OrderStep.ADDRESS_TEXT, heineken, brahma)
        for (text in listOf("quanto fica a entrega?", "na verdade são dois", "1")) state = send(state, text).next
        assertEquals(listOf(2, 3), state.cart.map { it.quantity })
        assertEquals("Rua das Flores, 120", send(state, "Rua das Flores, 120").next.address)

        for (texts in listOf(listOf("são dois", "são três"), listOf("quanto fica a entrega?", "são dois", "quanto fica a entrega?", "são três"))) {
            state = at(OrderStep.ADDRESS_TEXT, heineken)
            repeat(12) { if (state.step != OrderStep.HANDOFF) state = send(state, texts[it % texts.size]).next }
            assertEquals(texts.toString(), OrderStep.HANDOFF, state.step)
        }
    }
}
