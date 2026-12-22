package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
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

    private suspend fun newChat(nameConfirmed: Boolean = true): Chat {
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
                age18ConfirmedAt = if (nameConfirmed) registeredAt else null,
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

    // ---------- a resposta lateral mostra o que o cliente precisa ----------

    @Test
    fun `greeting plus audio - the next number chooses from the menu the audio reply showed`() = runBlocking<Unit> {
        val chat = newChat()
        val side = together(chat, "Oi", "", MediaKind.AUDIO)
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("Fazer pedido"))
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
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("qual é o seu *nome*?"))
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
        assertTrue(side.reply.orEmpty(), side.reply.orEmpty().contains("Fazer pedido"))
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
        assertTrue(menu.reply.orEmpty(), menu.reply.orEmpty().contains("Como podemos ajudar?"))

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
    fun `category list plus status - it printed the main menu, so the list is shown again`() = runBlocking<Unit> {
        val chat = newChat()
        say(chat, "Oi")
        together(chat, "1", "status")
        val result = turn(chat, "1")
        assertNull(state(chat).categoryId)
        assertTrue(result.reply.orEmpty(), result.reply.orEmpty().contains("Escolha uma categoria"))
    }
}
