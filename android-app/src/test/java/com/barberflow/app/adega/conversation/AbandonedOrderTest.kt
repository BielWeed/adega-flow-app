package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.messaging.InboundTurn
import com.barberflow.app.messaging.InboundTurnResult
import com.barberflow.app.messaging.MediaKind
import com.barberflow.app.messaging.seedAdegaCatalog
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/**
 * O pedido que o cliente largou no meio não pode ser confirmado sem querer: nem pelo "1 Fazer pedido" que o "meu pedido"
 * mostra, nem por um áudio ou figurinha mandado horas depois. Só nomes inventados.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AbandonedOrderTest {
    private var keySeq = 0
    private val machine = OrderStateMachine { "aband-${++keySeq}" }
    private val formatter = OrderReplyFormatter(withEmojis = true)

    private lateinit var db: AppDatabase
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private var clockMs = LocalDate.of(2026, 12, 17).atTime(19, 0).atZone(zone).toInstant().toEpochMilli()
    private var seq = 0
    private val chat = "wa:" + "a".repeat(64)
    private val client = "c-abandono"

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        seedAdegaCatalog(db)
        db.dao().saveClient(
            ClientEntity(
                id = client,
                name = "Carlos Mendes",
                phone = "",
                source = "whatsapp",
                nameConfirmed = true,
                age18ConfirmedAt = clockMs - 86_400_000L,
                lgpdNoticeShownAt = clockMs - 86_400_000L,
                createdAt = clockMs - 86_400_000L,
            ),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun say(body: String, kind: MediaKind = MediaKind.TEXT): InboundTurnResult {
        clockMs += 1_000L
        val coordinator = OrderConversationCoordinator(db, roomOrderTurnRunner(db, newOrderKey = { "k-${++keySeq}" })) { false }
        val result = coordinator.process(
            InboundTurn("ev-${++seq}", chat, client, body, kind, clockMs, null),
            preservePendingPrompt = true,
        )
        if (result.reply != null) {
            val id = requireNotNull(result.outboxId)
            assertEquals(1, db.dao().claimOutbox(id, clockMs + 1_000_000L))
            db.dao().finishOutbox(id, "SENT")
        }
        return result
    }

    private suspend fun upToReview() {
        for (body in listOf("Oi", "1", "1", "1", "1", "1", "1", "1", "Rua B, 45", "1")) say(body)
        assertEquals("o roteiro precisa parar no resumo", "REVIEW", db.dao().conversation(chat)?.step)
    }

    private suspend fun orders() = OrderStore(db).openOrdersForClient(client)

    // Duas unidades (R$ 44,00): acima do pedido mínimo (R$ 30,00) para que REVIEW reapresente o resumo.
    private fun cart() = listOf(toCartLine(AdegaTestFixture.catalog.offer("p-gelo-filtrado", "v-gelo-5kg", Temperature.NONE)!!, quantity = 2))

    private fun draftAt(step: OrderStep, pin: Boolean = false) = OrderConversationState(
        step = step,
        orderKey = "aband-0",
        cart = cart(),
        neighborhoodId = AdegaTestFixture.nbCentro.id,
        address = "Rua das Flores, 120",
        hasLocationPin = pin,
        paymentMethod = PaymentMethod.CARD,
        reviewedTotalCents = cart().sumOf { it.lineTotalCents } + AdegaTestFixture.nbCentro.deliveryFeeCents,
    )

    private fun reply(state: OrderConversationState, input: OrderInput, ctx: OrderTurnContext) =
        machine.handle(state, input, ctx) as OrderDecision.Reply

    // ---------- "meu pedido" sem pedido feito ----------

    @Test
    fun `status at the summary shows the summary again, never the main menu whose 1 would place the order`() {
        val status = reply(draftAt(OrderStep.REVIEW), OrderInput("meu pedido"), AdegaTestFixture.context())
        val text = formatter.format(status.reply!!) + "\n" + formatter.options(status.reply!!)
        assertFalse(text, text.contains("Fazer pedido"))
        assertTrue(text, text.contains("Confira seu pedido"))
        assertEquals(OrderStep.REVIEW, status.next.step)
        assertEquals(cart(), status.next.cart)
        assertTrue("um 1 digitado antes de o resumo sair não vale", status.menuRebuilt)
    }

    @Test
    fun `status at the age question and at the erase question repeats the question instead of the main menu`() {
        val noAge = AdegaTestFixture.context(customer = AdegaTestFixture.confirmedCustomer().copy(age18ConfirmedAt = null))
        val age = reply(OrderConversationState(step = OrderStep.ASK_AGE_18, orderKey = "aband-0"), OrderInput("status"), noAge)
        assertEquals(OrderStep.ASK_AGE_18, age.next.step)
        assertTrue("${age.reply}", age.reply is OrderReply.AskAge18)

        val erase = reply(
            OrderConversationState(step = OrderStep.LGPD_CONFIRM, orderKey = "aband-0"),
            OrderInput("status"),
            AdegaTestFixture.context(),
        )
        assertEquals(OrderStep.LGPD_CONFIRM, erase.next.step)
        assertEquals(OrderReply.LgpdConfirm, erase.reply)
        assertTrue(erase.effects.isEmpty())
    }

    @Test
    fun `status while choosing products repeats the cart without invalidating an already delivered cart`() {
        val ctx = AdegaTestFixture.context()
        val deliveredCart = openCart(draftAt(OrderStep.CART), cart(), ctx, feedback = "").next
        val status = reply(deliveredCart, OrderInput("status"), ctx)
        assertTrue("${status.reply}", status.reply is OrderReply.CartSummary)
        assertFalse("tela já entregue e inalterada não invalida o carrinho se o status falhar", status.menuRebuilt)
        assertEquals(OrderStep.CART, status.next.step)
        assertEquals(cart(), status.next.cart)
        assertEquals(deliveredCart.menu, status.next.menu)

        // Controle: com o menu do estado divergente/vazio, reapresentar o carrinho precisa marcar menuRebuilt.
        val staleCartStatus = reply(draftAt(OrderStep.CART), OrderInput("status"), ctx)
        assertTrue("${staleCartStatus.reply}", staleCartStatus.reply is OrderReply.CartSummary)
        assertTrue("menu divergente deve marcar menuRebuilt", staleCartStatus.menuRebuilt)
    }

    @Test
    fun `status without open orders never shows main menu options outside MAIN_MENU`() {
        val ctx = AdegaTestFixture.context()
        val nonMainSteps = listOf(
            OrderStep.CATEGORY,
            OrderStep.PRODUCT,
            OrderStep.VARIANT,
            OrderStep.TEMPERATURE,
            OrderStep.CART,
            OrderStep.QUANTITY,
            OrderStep.RETURNABLE_BOTTLE,
            OrderStep.REPEAT_ADDRESS,
            OrderStep.ADDRESS_CHOICE,
            OrderStep.NEIGHBORHOOD,
            OrderStep.ADDRESS_TEXT,
            OrderStep.ADDRESS_LOCATION_COMPLEMENT,
            OrderStep.PAYMENT,
            OrderStep.CHANGE,
            OrderStep.REVIEW,
            OrderStep.LGPD_CONFIRM,
        )
        for (step in nonMainSteps) {
            val state = when (step) {
                OrderStep.CATEGORY -> draftAt(step).copy(menu = listOf("cat:cat-cervejas"))
                OrderStep.PRODUCT -> draftAt(step).copy(categoryId = "cat-cervejas", menu = listOf("prod:p-heineken", "back"))
                OrderStep.VARIANT -> draftAt(step).copy(categoryId = "cat-cervejas", selectedProductId = "p-heineken", menu = listOf("var:v-heineken-fardo", "back"))
                OrderStep.TEMPERATURE -> draftAt(step).copy(
                    categoryId = "cat-cervejas",
                    selectedProductId = "p-heineken",
                    selectedVariantId = "v-heineken-fardo",
                    menu = listOf("temp:COLD", "temp:NATURAL", "back"),
                )
                OrderStep.NEIGHBORHOOD -> draftAt(step).copy(menu = listOf("nb:nb-centro"))
                OrderStep.PAYMENT -> draftAt(step).copy(menu = listOf("pay:PIX", "pay:CARD"))
                else -> draftAt(step)
            }
            val status = reply(state, OrderInput("status"), ctx)
            assertNotEquals("passo $step não deve exibir OrderStatusNone", OrderReply.OrderStatusNone, status.reply)
            val lostStatus = reply(state, OrderInput("status"), ctx.copy(screenUndelivered = true))
            assertTrue("passo $step com tela perdida deve marcar menuRebuilt", lostStatus.menuRebuilt)
        }
        val mainStatus = reply(OrderConversationState(step = OrderStep.MAIN_MENU, orderKey = "aband-main"), OrderInput("status"), ctx)
        assertEquals(OrderReply.OrderStatusNone, mainStatus.reply)
        val completeStatus = reply(OrderConversationState(step = OrderStep.COMPLETE, orderKey = "aband-done"), OrderInput("status"), ctx)
        assertEquals(OrderReply.OrderStatusNone, completeStatus.reply)

        val unregCtx = AdegaTestFixture.context(customer = AdegaTestFixture.newCustomer())
        val startStatus = reply(OrderConversationState(step = OrderStep.START, orderKey = "aband-start"), OrderInput("status"), unregCtx)
        assertEquals(OrderStep.ASK_NAME, startStatus.next.step)
        assertTrue("${startStatus.reply}", startStatus.reply is OrderReply.AskName)
        assertTrue(startStatus.menuRebuilt)
    }

    // ---------- áudio, figurinha, foto, localização ou "status" depois do tempo esgotado ----------

    @Test
    fun `media or status after the time ran out drops the draft at every step, and the next 1 does not place it`() {
        val expired = AdegaTestFixture.context(timedOut = true)
        val now = AdegaTestFixture.context()
        val inputs = listOf(MediaKind.AUDIO, MediaKind.STICKER, MediaKind.IMAGE, MediaKind.LOCATION).map { OrderInput("", it) } +
            OrderInput("status")
        for (step in OrderStep.entries.filter { it.holdsDraft() }) {
            for (input in inputs) {
                val where = "$step / ${input.text.ifEmpty { input.mediaKind.name }}"
                val answer = reply(draftAt(step), input, expired)
                assertTrue(where, answer.next.cart.isEmpty())
                assertNull(where, answer.next.address)
                assertNotEquals(where, "aband-0", answer.next.orderKey)
                assertEquals(where, OrderStep.MAIN_MENU, answer.next.step)
                val one = machine.handle(answer.next, OrderInput("1"), now)
                assertTrue("$where: o 1 abre o cardápio, nunca faz pedido", one is OrderDecision.Reply)
                assertTrue(where, (one as OrderDecision.Reply).effects.none { it is OrderEffect.EraseCustomer })
            }
        }
    }

    @Test
    fun `media inside the time keeps the draft`() {
        for (step in listOf(OrderStep.CART, OrderStep.ADDRESS_TEXT, OrderStep.REVIEW)) {
            val answer = reply(draftAt(step), OrderInput("", MediaKind.STICKER), AdegaTestFixture.context())
            assertEquals("$step", cart(), answer.next.cart)
            assertEquals("$step", step, answer.next.step)
        }
    }

    @Test
    fun `an audio hours later does not bring yesterday's summary back for a 1 to confirm`() = runBlocking<Unit> {
        upToReview()
        clockMs += 3 * 3_600_000L
        say("", MediaKind.AUDIO)
        say("1")
        assertTrue("nenhum pedido pode nascer sem o resumo na tela", orders().isEmpty())
        assertEquals("CATEGORY", db.dao().conversation(chat)?.step)
    }

    @Test
    fun `the summary shown again by meu pedido still confirms with 1, once`() = runBlocking<Unit> {
        upToReview()
        val again = say("meu pedido")
        assertTrue(again.reply.orEmpty(), again.reply.orEmpty().contains("Confira seu pedido"))
        assertTrue(orders().isEmpty())
        say("1")
        assertEquals(1, orders().size)
    }

    // ---------- trocar o endereço no resumo ----------

    @Test
    fun `changing the address at the summary drops the location sent for the old one`() {
        val ctx = AdegaTestFixture.context()
        val change = reply(draftAt(OrderStep.REVIEW, pin = true), OrderInput("4"), ctx)
        assertEquals(OrderStep.NEIGHBORHOOD, change.next.step)
        assertFalse("a localização era do endereço antigo", change.next.hasLocationPin)
        assertNull(change.next.address)
        assertEquals(cart(), change.next.cart)
        val typed = reply(change.next, OrderInput("1"), ctx)
        assertEquals("pede o endereço novo", OrderStep.ADDRESS_TEXT, typed.next.step)
    }

    @Test
    fun `changing the address at the summary drops the old location for who has a saved address too`() {
        val ctx = AdegaTestFixture.context(
            customer = AdegaTestFixture.confirmedCustomer(
                savedAddress = "Av. Brasil, 450",
                savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
            ),
        )
        // Duas unidades: acima do pedido mínimo, senão o carrinho não fecha.
        val twoBags = listOf(toCartLine(AdegaTestFixture.catalog.offer("p-gelo-filtrado", "v-gelo-5kg", Temperature.NONE)!!, 2))
        val change = reply(draftAt(OrderStep.REVIEW, pin = true).copy(cart = twoBags), OrderInput("4"), ctx)
        assertEquals(OrderStep.ADDRESS_CHOICE, change.next.step)
        assertFalse("a localização era do endereço antigo", change.next.hasLocationPin)

        // "voltar" e fechar de novo: a localização abandonada não pode voltar sozinha.
        val back = reply(change.next, OrderInput("voltar"), ctx)
        assertEquals(OrderStep.CART, back.next.step)
        val closing = reply(back.next, OrderInput("1"), ctx)
        assertEquals("pergunta o endereço de novo", OrderStep.ADDRESS_CHOICE, closing.next.step)
        assertFalse(closing.next.hasLocationPin)
        assertNull(closing.next.address)
    }

    // ---------- alterar pagamento no resumo ----------

    @Test
    fun `changing payment at the summary keeps neighborhood, address, location pin and addressLocked flag`() {
        val ctx = AdegaTestFixture.context()
        val change = reply(draftAt(OrderStep.REVIEW, pin = true), OrderInput("3"), ctx)
        assertEquals(OrderStep.PAYMENT, change.next.step)
        assertEquals(AdegaTestFixture.nbCentro.id, change.next.neighborhoodId)
        assertEquals("Rua das Flores, 120", change.next.address)
        assertTrue("mantém o pino de localização", change.next.hasLocationPin)
        assertFalse("não sobrecarrega addressLocked quando veio false", change.next.addressLocked)
        assertTrue("reabre a lista numerada de pagamento", change.menuRebuilt)
        assertNull(change.next.paymentMethod)
        assertNull(change.next.cashChangeForCents)
        assertNull(change.next.reviewedTotalCents)
        assertEquals(cart(), change.next.cart)

        val reviewed = reply(change.next, OrderInput("1"), ctx)
        assertEquals(OrderStep.REVIEW, reviewed.next.step)
        assertEquals(PaymentMethod.PIX, reviewed.next.paymentMethod)
        assertEquals(AdegaTestFixture.nbCentro.id, reviewed.next.neighborhoodId)
        assertEquals("Rua das Flores, 120", reviewed.next.address)
        assertTrue(reviewed.next.hasLocationPin)
        assertFalse(reviewed.next.addressLocked)

        val changeLocked = reply(draftAt(OrderStep.REVIEW, pin = true).copy(addressLocked = true), OrderInput("3"), ctx)
        assertTrue("preserva addressLocked = true quando já estava travado", changeLocked.next.addressLocked)
    }

    @Test
    fun `changing payment at the summary reopens neighborhoods when neighborhood was paused`() {
        val paused = AdegaTestFixture.neighborhoods.map {
            if (it.id == AdegaTestFixture.nbCentro.id) it.copy(active = false) else it
        }
        val ctx = AdegaTestFixture.context(neighborhoods = paused)
        val change = reply(draftAt(OrderStep.REVIEW, pin = true), OrderInput("3"), ctx)
        assertEquals(OrderStep.NEIGHBORHOOD, change.next.step)
        assertTrue(change.menuRebuilt)
        assertTrue(change.next.hasLocationPin)
        val nbReply = change.reply as OrderReply.ChooseNeighborhood
        assertTrue(nbReply.afterLocation)
    }

    @Test
    fun `changing payment at the summary shows pix only for new client when newNumberPixFirst is enabled`() {
        val ctx = AdegaTestFixture.context(
            settings = AdegaTestFixture.settings.copy(newNumberPixFirst = true),
            isNewCustomer = true,
        )
        val change = reply(draftAt(OrderStep.REVIEW, pin = true), OrderInput("3"), ctx)
        assertEquals(OrderStep.PAYMENT, change.next.step)
        assertTrue(change.menuRebuilt)
        assertFalse(change.next.addressLocked)
        assertEquals(AdegaTestFixture.nbCentro.id, change.next.neighborhoodId)
        assertEquals("Rua das Flores, 120", change.next.address)
        assertTrue(change.next.hasLocationPin)
        assertEquals(listOf("pay:PIX"), change.next.menu)
        val payReply = change.reply as OrderReply.ChoosePayment
        assertTrue(payReply.pixOnlyNewClient)
        assertEquals(listOf(PaymentMethod.PIX), payReply.methods)
    }

    @Test
    fun `going back after changing payment at the summary returns to the expected address step`() {
        val noSavedCtx = AdegaTestFixture.context()
        val payNoPin = reply(draftAt(OrderStep.REVIEW, pin = false), OrderInput("3"), noSavedCtx)
        assertEquals(OrderStep.PAYMENT, payNoPin.next.step)
        val backToText = reply(payNoPin.next, OrderInput("voltar"), noSavedCtx)
        assertEquals(OrderStep.ADDRESS_TEXT, backToText.next.step)
        assertEquals(AdegaTestFixture.nbCentro.id, backToText.next.neighborhoodId)

        val payWithPin = reply(draftAt(OrderStep.REVIEW, pin = true), OrderInput("3"), noSavedCtx)
        assertEquals(OrderStep.PAYMENT, payWithPin.next.step)
        val backToComp = reply(payWithPin.next, OrderInput("voltar"), noSavedCtx)
        assertEquals(OrderStep.ADDRESS_LOCATION_COMPLEMENT, backToComp.next.step)
        assertTrue(backToComp.next.hasLocationPin)

        val savedCtx = AdegaTestFixture.context(
            customer = AdegaTestFixture.confirmedCustomer(
                savedAddress = "Av. Brasil, 450",
                savedNeighborhoodId = AdegaTestFixture.nbVilaNova.id,
            ),
        )
        // Cliente com endereço salvo que digitou outro endereço/pino (addressLocked = false) volta para o complemento.
        val paySavedOther = reply(draftAt(OrderStep.REVIEW, pin = true), OrderInput("3"), savedCtx)
        assertEquals(OrderStep.PAYMENT, paySavedOther.next.step)
        assertFalse(paySavedOther.next.addressLocked)
        val backSavedOther = reply(paySavedOther.next, OrderInput("voltar"), savedCtx)
        assertEquals(OrderStep.ADDRESS_LOCATION_COMPLEMENT, backSavedOther.next.step)
        assertTrue(backSavedOther.next.hasLocationPin)

        // Cliente que escolheu o endereço salvo (addressLocked = true) volta para ADDRESS_CHOICE.
        val paySavedLocked = reply(draftAt(OrderStep.REVIEW, pin = false).copy(addressLocked = true), OrderInput("3"), savedCtx)
        assertEquals(OrderStep.PAYMENT, paySavedLocked.next.step)
        assertTrue(paySavedLocked.next.addressLocked)
        val backToChoice = reply(paySavedLocked.next, OrderInput("voltar"), savedCtx)
        assertEquals(OrderStep.ADDRESS_CHOICE, backToChoice.next.step)
    }

    @Test
    fun `status at address location complement reopens neighborhoods when neighborhood was paused`() {
        val paused = AdegaTestFixture.neighborhoods.map {
            if (it.id == AdegaTestFixture.nbCentro.id) it.copy(active = false) else it
        }
        val ctx = AdegaTestFixture.context(neighborhoods = paused)
        val status = reply(draftAt(OrderStep.ADDRESS_LOCATION_COMPLEMENT, pin = true), OrderInput("status"), ctx)
        assertEquals(OrderStep.NEIGHBORHOOD, status.next.step)
        assertTrue(status.menuRebuilt)
        val nbReply = status.reply as OrderReply.ChooseNeighborhood
        assertTrue(nbReply.afterLocation)
    }
}
