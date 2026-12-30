package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.conversation.sample.SampleCatalog
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderDraftItem
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.StatusChangeResult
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
import org.junit.Assert.assertNotNull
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
 * Resposta lateral (mídia, STATUS) no MESMO lote de uma tela que ainda não saiu: a fila antiga é cancelada e quem sai é a
 * resposta lateral. Se ela traz o que o cliente precisa para responder, é a tela; senão o passo é reapresentado. O mesmo
 * [OrderConversationCoordinator] é o mesmo lote; cada lote novo, um coordenador novo. Só nomes inventados.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SameBatchSideReplyTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private var clockMs = LocalDate.of(2026, 12, 17).atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
    private var seq = 0
    private var keySeq = 0
    private var chatSeq = 0

    private class Chat(val id: String, val clientId: String)

    @Before
    fun setUp() = runBlocking<Unit> {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        seedAdegaCatalog(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun newChat(nameConfirmed: Boolean = true, adult: Boolean = nameConfirmed): Chat {
        chatSeq++
        val chat = Chat("wa:" + chatSeq.toString(16).padStart(64, '0'), "c-$chatSeq")
        val registeredAt = clockMs - 86_400_000L
        db.dao().saveClient(
            ClientEntity(
                id = chat.clientId,
                name = if (nameConfirmed) "Carlos Mendes" else "Contato",
                phone = "",
                source = "whatsapp",
                nameConfirmed = nameConfirmed,
                age18ConfirmedAt = if (adult) registeredAt else null,
                lgpdNoticeShownAt = if (nameConfirmed) registeredAt else null,
                createdAt = registeredAt,
            ),
        )
        return chat
    }

    private fun batch(): OrderConversationCoordinator = OrderConversationCoordinator(
        db,
        roomOrderTurnRunner(db, newOrderKey = { "k-${++keySeq}" }),
    ) { false }

    private suspend fun turn(
        chat: Chat,
        body: String,
        kind: MediaKind = MediaKind.TEXT,
        on: OrderConversationCoordinator = batch(),
    ): InboundTurnResult {
        clockMs += 1_000L
        return on.process(
            InboundTurn("ev-${++seq}", chat.id, chat.clientId, body, kind, clockMs, null),
            preservePendingPrompt = true,
        )
    }

    private suspend fun finish(outboxId: String, state: String) {
        assertEquals(1, db.dao().claimOutbox(outboxId, clockMs + 1_000_000L))
        db.dao().finishOutbox(outboxId, state)
    }

    /** O cliente fala num lote só dele e a resposta SAI. */
    private suspend fun say(chat: Chat, body: String) {
        val result = turn(chat, body)
        if (result.reply != null) finish(requireNotNull(result.outboxId), "SENT")
    }

    private suspend fun sayEach(chat: Chat, vararg bodies: String) {
        for (body in bodies) say(chat, body)
    }

    /** Um lote com duas mensagens; só a resposta da segunda sobra na fila e termina em [state]. */
    private suspend fun together(
        chat: Chat,
        first: String,
        second: String,
        kind: MediaKind = MediaKind.TEXT,
        state: String = "SENT",
    ): InboundTurnResult {
        val one = batch()
        val screen = requireNotNull(turn(chat, first, on = one).outboxId)
        val side = turn(chat, second, kind, on = one)
        assertEquals("a tela do lote é cancelada", "CANCELLED", db.dao().outboxMessage(screen)?.state)
        assertNotNull(side.reply)
        finish(requireNotNull(side.outboxId), state)
        return side
    }

    private suspend fun state(chat: Chat): OrderConversationState = requireNotNull(RoomOrderSessionStore(db).load(chat.id)).state

    private suspend fun name(chat: Chat): String? = db.dao().client(chat.clientId)?.name

    private suspend fun client(chat: Chat) = requireNotNull(db.dao().client(chat.clientId))

    /** Cliente conhecido (um pedido entregue) com [count] pedidos em andamento, gravados direto na loja. */
    private suspend fun withOpenOrders(chat: Chat, count: Int, known: Boolean = true) {
        val store = OrderStore(db)
        for (n in (if (known) 0 else 1)..count) {
            val created = store.createOrder(
                draft = OrderDraft(
                    orderKey = "${chat.clientId}-$n",
                    clientId = chat.clientId,
                    conversationId = chat.id,
                    items = listOf(
                        OrderDraftItem(
                            productId = SampleCatalog.PROD_HEINEKEN_ID,
                            variantId = SampleCatalog.VAR_HEINEKEN_FARDO_ID,
                            temperature = Temperature.COLD,
                            quantity = 1,
                            expectedUnitPriceCents = 6490L,
                        ),
                    ),
                    customerBringsDeposit = null,
                    neighborhoodId = SampleCatalog.NB_CENTRO_ID,
                    deliveryAddress = "Rua B, 45",
                    paymentMethod = PaymentMethod.PIX,
                    expectedTotalCents = 6490L + 500L,
                ),
                now = clockMs,
            )
            val order = (created as CreateOrderResult.Created).order.order
            if (n == 0) {
                for (to in listOf(OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)) {
                    assertTrue(store.moveStatus(order.id, to, clockMs, null) is StatusChangeResult.Moved)
                }
            }
        }
    }

    // ---------- "oi" e logo o pedido, em dois balões ----------

    private suspend fun greetingThenRequest(chat: Chat, greeting: String, request: String, sameBatch: Boolean): InboundTurnResult {
        val one = batch()
        val menu = requireNotNull(turn(chat, greeting, on = one).outboxId)
        val answer = turn(chat, request, on = if (sameBatch) one else batch())
        val label = "$greeting / $request / mesmo lote: $sameBatch"
        assertNotNull("$label: o pedido se perdeu", answer.reply)
        assertEquals("$label: sai no lugar do menu", menu, answer.outboxId)
        assertEquals(label, answer.reply, db.dao().outboxMessage(menu)?.body)
        assertEquals("$label: uma mensagem só", listOf(menu), db.dao().pendingOutboxForConversation(chat.id).map { it.id })
        assertTrue(label, state(chat).step == OrderStep.PRODUCT || state(chat).step == OrderStep.VARIANT)
        assertTrue(answer.reply.orEmpty(), answer.reply.orEmpty().contains("Heineken"))
        return answer
    }

    @Test
    fun `greeting and product in two balloons of the same batch - the product answers`() = runBlocking<Unit> {
        for (request in listOf("tem heineken?", "heineken", "opa, me vê uma heineken")) {
            greetingThenRequest(newChat(), "Oi", request, sameBatch = true)
        }
    }

    @Test
    fun `greeting and product in two batches with the menu still queued - the product answers`() = runBlocking<Unit> {
        for (greeting in listOf("Oi", "opa")) greetingThenRequest(newChat(), greeting, "tem heineken?", sameBatch = false)
    }

    @Test
    fun `request over the queued menu blocked by an open order - the number it suggests works`() = runBlocking<Unit> {
        // Cliente novo com um pedido em andamento: a resposta é outra tela do mesmo passo, que manda responder 3 ou 4.
        for (sameBatch in listOf(true, false)) {
            val chat = newChat()
            withOpenOrders(chat, 1, known = false)
            val one = batch()
            turn(chat, "Oi", on = one)
            val answer = turn(chat, "tem heineken?", on = if (sameBatch) one else batch())
            assertTrue(answer.reply.orEmpty(), answer.reply.orEmpty().contains("em andamento"))
            assertEquals(OrderStep.MAIN_MENU, state(chat).step)
            finish(requireNotNull(answer.outboxId), "SENT")
            val status = turn(chat, "3").reply.orEmpty()
            assertTrue("mesmo lote: $sameBatch: $status", status.contains("#") && !status.contains("Que bom te ver"))
        }
    }

    @Test
    fun `greeting, product and a number at once - the number never chooses from a list not yet seen`() = runBlocking<Unit> {
        for (numbers in listOf(listOf("2"), listOf("2", "1"))) for (sameBatch in listOf(true, false)) {
            val chat = newChat()
            val one = batch()
            val menu = turn(chat, "Oi", on = one).outboxId
            val list = turn(chat, "me vê heineken", on = if (sameBatch) one else batch()).reply
            val asked = state(chat)
            for (number in numbers) assertNull(turn(chat, number, on = if (sameBatch) one else batch()).reply)
            val label = "$numbers / mesmo lote: $sameBatch"
            assertEquals(label, asked.step, state(chat).step)
            assertNull(label, state(chat).selectedVariantId)
            assertTrue(label, state(chat).cart.isEmpty())
            val row = db.dao().outboxMessage(requireNotNull(menu))
            assertEquals(label, "PENDING" to list, row?.state to row?.body)
            // Depois que a lista sai, o número escolhe.
            finish(menu, "SENT")
            say(chat, "2")
            assertTrue(label, state(chat).step != asked.step)
        }
    }

    @Test
    fun `what does not name a product keeps the queued menu, once`() = runBlocking<Unit> {
        for (second in listOf("tudo bem?", "boa noite", "xyzabc", "obrigado", "vou querer sim")) for (sameBatch in listOf(true, false)) {
            val chat = newChat()
            val one = batch()
            val menu = turn(chat, "Oi", on = one).outboxId
            val rest = turn(chat, second, on = if (sameBatch) one else batch())
            assertNull("$second / $sameBatch", rest.reply)
            assertEquals("$second / $sameBatch", menu, rest.outboxId)
            assertEquals("PENDING", db.dao().outboxMessage(requireNotNull(menu))?.state)
            assertEquals(OrderStep.MAIN_MENU, state(chat).step)
        }
    }

    // ---------- a resposta lateral mostra o que o cliente precisa ----------

    @Test
    fun `greeting plus audio - the next number chooses from the menu the audio reply showed`() = runBlocking<Unit> {
        val chat = newChat()
        val side = together(chat, "Oi", "", MediaKind.AUDIO)
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("Ver produtos"))
        say(chat, "1")
        assertEquals(OrderStep.CATEGORY, state(chat).step)
    }

    @Test
    fun `greeting plus sticker - the next number chooses`() = runBlocking<Unit> {
        val chat = newChat()
        together(chat, "Oi", "", MediaKind.STICKER)
        say(chat, "1")
        assertEquals(OrderStep.CATEGORY, state(chat).step)
    }

    @Test
    fun `new client greeting plus audio - the name typed next is saved`() = runBlocking<Unit> {
        val chat = newChat(nameConfirmed = false)
        val side = together(chat, "Oi", "", MediaKind.AUDIO)
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("como posso te chamar?"))
        say(chat, "Bruno Lima")
        assertEquals("Bruno Lima", name(chat))
    }

    @Test
    fun `category choice plus sticker - the product number chooses`() = runBlocking<Unit> {
        val chat = newChat()
        sayEach(chat, "Oi", "1")
        val side = together(chat, "1", "", MediaKind.STICKER)
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("Heineken"))
        say(chat, "1")
        assertEquals("p-heineken", state(chat).selectedProductId)
    }

    @Test
    fun `quantity question plus sticker - the question was printed, so the number is the quantity`() = runBlocking<Unit> {
        val chat = newChat()
        sayEach(chat, "Oi", "1", "1", "1")
        val side = together(chat, "1", "", MediaKind.STICKER)
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("Quantos você quer?"))
        say(chat, "3")
        assertEquals(3, state(chat).cart.single().quantity)
    }

    @Test
    fun `greeting plus status with no order - the menu it printed counts`() = runBlocking<Unit> {
        val chat = newChat()
        val side = together(chat, "Oi", "status")
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("Ver produtos"))
        say(chat, "1")
        assertEquals(OrderStep.CATEGORY, state(chat).step)
    }

    @Test
    fun `typing ahead goes on after the side reply in the same batch`() = runBlocking<Unit> {
        val chat = newChat()
        val one = batch()
        turn(chat, "Oi", on = one)
        turn(chat, "", MediaKind.AUDIO, on = one)
        turn(chat, "", MediaKind.STICKER, on = one)
        assertNotNull(turn(chat, "1", on = one).reply)
        assertEquals(OrderStep.CATEGORY, state(chat).step)
    }

    @Test
    fun `address too short typed ahead - the question it repeats counts`() = runBlocking<Unit> {
        val chat = newChat()
        sayEach(chat, "Oi", "1", "1", "1", "1", "1", "1")
        val side = together(chat, "1", "ab")
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("ponto de referência"))
        say(chat, "Rua B, 45")
        assertEquals("Rua B, 45", state(chat).address)
    }

    @Test
    fun `a screen shown again in this batch and replaced by audio - the audio reply is the screen`() = runBlocking<Unit> {
        val chat = newChat(nameConfirmed = false)
        finish(requireNotNull(turn(chat, "Oi").outboxId), "FAILED")
        together(chat, "Oi", "", MediaKind.AUDIO)
        say(chat, "Bruno Lima")
        assertEquals("Bruno Lima", name(chat))
    }

    // ---------- a resposta lateral também se perde: o número não vale ----------

    @Test
    fun `a lost side reply - nothing is chosen and the step is shown again`() = runBlocking<Unit> {
        val greeting = newChat()
        together(greeting, "Oi", "", MediaKind.AUDIO, state = "FAILED")
        val menu = turn(greeting, "1")
        assertEquals(OrderStep.MAIN_MENU, state(greeting).step)
        assertTrue(menu.reply.orEmpty(), menu.reply.orEmpty().contains("O que você deseja?"))

        val newcomer = newChat(nameConfirmed = false)
        together(newcomer, "Oi", "", MediaKind.AUDIO, state = "FAILED")
        turn(newcomer, "Bruno Lima")
        assertEquals("Contato", name(newcomer))

        val product = newChat()
        sayEach(product, "Oi", "1")
        together(product, "1", "", MediaKind.STICKER, state = "FAILED")
        turn(product, "1")
        assertNull(state(product).selectedProductId)

        val quantity = newChat()
        sayEach(quantity, "Oi", "1", "1", "1")
        together(quantity, "1", "", MediaKind.STICKER, state = "FAILED")
        turn(quantity, "3")
        assertTrue(state(quantity).cart.isEmpty())

        val status = newChat()
        together(status, "Oi", "status", state = "FAILED")
        turn(status, "1")
        assertEquals(OrderStep.MAIN_MENU, state(status).step)

        val address = newChat()
        sayEach(address, "Oi", "1", "1", "1", "1", "1", "1")
        together(address, "1", "ab", state = "FAILED")
        turn(address, "Rua B, 45")
        assertNull(state(address).address)
    }

    // ---------- STATUS com pedido em andamento: só vale o número que o texto manda responder ----------

    @Test
    fun `greeting plus status with an open order - 0 opens the menu and another number only shows it`() = runBlocking<Unit> {
        val zero = newChat()
        withOpenOrders(zero, 1)
        val side = together(zero, "Oi", "status")
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("responda *0*"))
        say(zero, "0")
        assertEquals(OrderStep.MAIN_MENU, state(zero).step)

        val one = newChat()
        withOpenOrders(one, 1)
        together(one, "Oi", "status")
        val result = turn(one, "1")
        assertEquals(OrderStep.MAIN_MENU, state(one).step)
        assertTrue(result.reply.orEmpty(), result.reply.orEmpty().contains("O que você deseja?"))
    }

    @Test
    fun `greeting plus status with hidden orders - the 4 it printed calls the store at once`() = runBlocking<Unit> {
        val chat = newChat()
        withOpenOrders(chat, 6)
        val side = together(chat, "Oi", "status")
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("(responda *4*)"))
        say(chat, "4")
        assertEquals(OrderStep.HANDOFF, state(chat).step)
    }

    @Test
    fun `greeting plus status with hidden orders accepts decorated 4 via suggestedSinceScreen`() = runBlocking<Unit> {
        for (answer in listOf("4.", "4)", "*4*", "opção 4", "4️⃣")) {
            val chat = newChat()
            withOpenOrders(chat, 6)
            val side = together(chat, "Oi", "status")
            assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("(responda *4*)"))
            say(chat, answer)
            assertEquals("'$answer' chama a loja", OrderStep.HANDOFF, state(chat).step)
        }
    }

    @Test
    fun `the 4 of a status reply that was lost does not call the store`() = runBlocking<Unit> {
        val chat = newChat()
        withOpenOrders(chat, 6)
        together(chat, "Oi", "status", state = "FAILED")
        turn(chat, "4")
        assertEquals(OrderStep.MAIN_MENU, state(chat).step)
    }

    // ---------- idade, APAGAR e resumo: nada se confirma sem a pergunta ter saído ----------

    @Test
    fun `age question plus sticker - nothing is confirmed until a question goes out`() = runBlocking<Unit> {
        val typed = newChat(adult = false)
        val one = batch()
        turn(typed, "Oi", on = one)
        turn(typed, "", MediaKind.STICKER, on = one)
        turn(typed, "1", on = one)
        assertNull("o 1 do mesmo lote não confirma", client(typed).age18ConfirmedAt)

        val lost = newChat(adult = false)
        together(lost, "Oi", "", MediaKind.STICKER, state = "FAILED")
        turn(lost, "1")
        assertNull(client(lost).age18ConfirmedAt)

        val sent = newChat(adult = false)
        val side = together(sent, "Oi", "", MediaKind.STICKER)
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("18"))
        say(sent, "1")
        assertNotNull(client(sent).age18ConfirmedAt)
    }

    @Test
    fun `delete data plus sticker - nothing is erased until the question goes out`() = runBlocking<Unit> {
        val typed = newChat()
        say(typed, "Oi")
        val one = batch()
        turn(typed, "APAGAR", on = one)
        turn(typed, "", MediaKind.STICKER, on = one)
        turn(typed, "1", on = one)
        assertEquals("Carlos Mendes", name(typed))

        val lost = newChat()
        say(lost, "Oi")
        together(lost, "APAGAR", "", MediaKind.STICKER, state = "FAILED")
        turn(lost, "1")
        assertEquals("Carlos Mendes", name(lost))
    }

    @Test
    fun `summary plus sticker - no order until the summary goes out`() = runBlocking<Unit> {
        val chat = newChat()
        sayEach(chat, "Oi", "1", "1", "1", "1", "1", "1", "1", "Rua B, 45")
        together(chat, "1", "", MediaKind.STICKER)
        val result = turn(chat, "1")
        assertTrue(OrderStore(db).openOrdersForClient(chat.clientId).isEmpty())
        assertEquals(OrderStep.REVIEW, state(chat).step)
        assertTrue(result.reply.orEmpty(), result.reply.orEmpty().contains("Confira seu pedido"))
    }

    // ---------- a resposta lateral não mostra o bastante: reapresenta ----------

    @Test
    fun `cart plus sticker - the cart is shown again before any number counts`() = runBlocking<Unit> {
        val chat = newChat()
        sayEach(chat, "Oi", "1", "1", "1", "1")
        together(chat, "1", "", MediaKind.STICKER)
        val result = turn(chat, "1")
        assertEquals(OrderStep.CART, state(chat).step)
        assertTrue(result.reply.orEmpty(), result.reply.orEmpty().contains("Seu carrinho"))
    }

    @Test
    fun `category list plus status - status repeats the category list so 1 picks the first category`() = runBlocking<Unit> {
        val chat = newChat()
        say(chat, "Oi")
        val side = together(chat, "1", "status")
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("Escolha uma categoria"))
        val result = turn(chat, "1")
        assertEquals(OrderStep.PRODUCT, state(chat).step)
        assertEquals(SampleCatalog.CAT_CERVEJAS_ID, state(chat).categoryId)
        assertNotNull(result.reply)
    }
}
