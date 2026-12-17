package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.conversation.sample.InMemoryAdega
import com.barberflow.app.adega.conversation.sample.SampleCatalog
import com.barberflow.app.adega.domain.CustomerProfile
import com.barberflow.app.adega.domain.CustomerRepository
import com.barberflow.app.conversation.ConversationMenuEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.messaging.InboundTurn
import com.barberflow.app.messaging.InboundTurnResult
import com.barberflow.app.messaging.MediaKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OrderConversationCoordinatorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var adega: InMemoryAdega

    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val baseNow: Long = LocalDate.of(2026, 12, 17)
        .atTime(21, 0)
        .atZone(zone)
        .toInstant()
        .toEpochMilli()
    private val chat: String = "wa:" + "a".repeat(64)
    private var seq: Int = 0

    /**
     * Ponte de teste entre [RoomOrderCustomerWrites] (que grava `name`/`nameConfirmed` em `clients`
     * no Room) e [InMemoryAdega] (que fornece os demais repositórios do domínio nesta fase).
     */
    private class RoomBackedAdegaCustomers(
        private val db: AppDatabase,
        private val adega: InMemoryAdega,
    ) : CustomerRepository by adega {
        override suspend fun profile(clientId: String): CustomerProfile? {
            val roomClient = db.dao().client(clientId)
            val mem = adega.profile(clientId)
            if (roomClient == null) return mem
            return (mem ?: CustomerProfile(
                clientId = roomClient.id,
                name = roomClient.name,
                phone = roomClient.phone,
                nameConfirmed = roomClient.nameConfirmed,
                savedAddress = roomClient.savedAddress,
                savedReference = roomClient.savedReference,
                savedNeighborhoodId = roomClient.savedNeighborhoodId,
                age18ConfirmedAt = roomClient.age18ConfirmedAt,
                lgpdNoticeShownAt = roomClient.lgpdNoticeShownAt,
                createdAt = roomClient.createdAt,
                lastOrderAt = roomClient.lastOrderAt,
                anonymizedAt = roomClient.anonymizedAt,
            )).copy(
                name = roomClient.name,
                nameConfirmed = roomClient.nameConfirmed,
                anonymizedAt = roomClient.anonymizedAt ?: mem?.anonymizedAt,
            )
        }
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        adega = SampleCatalog.adegaDoZe().toInMemory(nextOrderNumber = 14, zone = zone)
        seq = 0
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun newRunner(keyPrefix: String = "ord"): OrderTurnRunner {
        var counter = 0
        return OrderTurnRunner(
            catalog = adega,
            store = adega,
            orders = adega,
            customers = RoomBackedAdegaCustomers(db, adega),
            writes = RoomOrderCustomerWrites(db),
            sessions = RoomOrderSessionStore(db),
            storeStatus = DefaultStoreStatusProvider,
            newOrderKey = { "$keyPrefix-${++counter}" },
        )
    }

    private fun coordinator(
        isBlocked: suspend (String) -> Boolean = { false },
        runner: OrderTurnRunner = newRunner(),
    ): OrderConversationCoordinator = OrderConversationCoordinator(db, runner, isBlocked)

    private suspend fun seedClient(
        clientId: String = "c-1",
        name: String = "Lucas",
        phone: String = "",
        nameConfirmed: Boolean = true,
        savedAddress: String? = null,
        savedReference: String? = null,
        savedNeighborhoodId: String? = null,
        age18ConfirmedAt: Long? = if (nameConfirmed) baseNow - 86_400_000L else null,
        anonymizedAt: Long? = null,
    ) {
        db.dao().saveClient(
            ClientEntity(
                id = clientId,
                name = name,
                phone = phone,
                source = "whatsapp",
                nameConfirmed = nameConfirmed,
                savedAddress = savedAddress,
                savedReference = savedReference,
                savedNeighborhoodId = savedNeighborhoodId,
                age18ConfirmedAt = age18ConfirmedAt,
                lgpdNoticeShownAt = if (nameConfirmed) baseNow - 86_400_000L else null,
                createdAt = baseNow - 86_400_000L,
                anonymizedAt = anonymizedAt,
            ),
        )
        adega.addCustomer(
            clientId = clientId,
            name = name,
            phone = phone,
            nameConfirmed = nameConfirmed,
            savedAddress = savedAddress,
            savedReference = savedReference,
            savedNeighborhoodId = savedNeighborhoodId,
            age18ConfirmedAt = age18ConfirmedAt,
            lgpdNoticeShownAt = if (nameConfirmed) baseNow - 86_400_000L else null,
            createdAt = baseNow - 86_400_000L,
            anonymizedAt = anonymizedAt,
        )
    }

    private fun turn(
        body: String,
        eventId: String = "ev-${++seq}",
        conversationId: String = chat,
        clientId: String = "c-1",
        mediaKind: MediaKind = MediaKind.TEXT,
        now: Long = baseNow,
        detectedPhone: String? = null,
    ): InboundTurn = InboundTurn(
        eventId = eventId,
        conversationId = conversationId,
        clientId = clientId,
        body = body,
        mediaKind = mediaKind,
        now = now,
        detectedPhone = detectedPhone,
    )

    private suspend fun markSent(outboxId: String, now: Long = baseNow) {
        assertEquals(1, db.dao().claimOutbox(outboxId, now))
        db.dao().finishOutbox(outboxId, "SENT")
    }

    private suspend fun advanceToAddressText(coord: OrderConversationCoordinator, clientId: String = "c-1") {
        // Oi -> MAIN_MENU; 1 -> CATEGORY; 1 -> PRODUCT (Cervejas); 1 -> CART (Heineken);
        // 1 -> NEIGHBORHOOD (sem endereço salvo); 1 -> ADDRESS_TEXT (Centro).
        for (input in listOf("Oi", "1", "1", "1", "1", "1")) {
            val res = coord.process(turn(input, clientId = clientId), preservePendingPrompt = false)
            assertNotNull(res.reply)
        }
        assertEquals(OrderStep.ADDRESS_TEXT, RoomOrderSessionStore(db).load(chat)?.state?.step)
    }

    @Test
    fun `duplicate event returns duplicate and writes nothing`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()

        val first = coord.process(
            turn("Oi", eventId = "e-dup", detectedPhone = "5511999990001"),
            preservePendingPrompt = false,
        )
        assertFalse(first.duplicate)
        assertEquals("reply:e-dup", first.outboxId)
        assertNotNull(first.reply)

        val outboxSnapshot = db.dao().outboxMessages()
        val sessionSnapshot = db.dao().conversation(chat)
        val menuSnapshot = db.menus().get(chat)

        var blockedCalled = false
        val dupCoord = coordinator(
            isBlocked = {
                blockedCalled = true
                true
            },
        )
        val second = dupCoord.process(
            turn("1", eventId = "e-dup", now = baseNow + 1_000L, detectedPhone = "5511888887777"),
            preservePendingPrompt = true,
        )

        assertEquals(
            InboundTurnResult(duplicate = true, reply = null, outboxId = null, unrecognizedInput = false),
            second,
        )
        assertFalse(blockedCalled)
        assertEquals("5511999990001", adega.detectedPhoneFor(chat))
        assertEquals(outboxSnapshot, db.dao().outboxMessages())
        assertEquals(sessionSnapshot, db.dao().conversation(chat))
        assertEquals(menuSnapshot, db.menus().get(chat))
    }

    @Test
    fun `blocked conversation stays silent`() = runBlocking<Unit> {
        seedClient()
        db.dao().enqueue(OutboxEntity("pre-pending", chat, "menu anterior", "pre-pending"))
        val coord = coordinator(isBlocked = { true })

        val result = coord.process(
            turn("Oi", eventId = "e-blk", detectedPhone = "5511999990002"),
            preservePendingPrompt = false,
        )

        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = null, unrecognizedInput = false),
            result,
        )
        assertEquals("CANCELLED", db.dao().outboxMessage("pre-pending")?.state)
        assertTrue(db.dao().pendingOutboxForConversation(chat).isEmpty())
        assertNull(db.dao().conversation(chat))
        assertNull(adega.detectedPhoneFor(chat))
        assertEquals(-1L, db.dao().insertEvent(InboundEventEntity("e-blk", baseNow)))
    }

    @Test
    fun `reply goes to reply outbox with plain dedup`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()

        val result = coord.process(turn("Oi", eventId = "e-plain"), preservePendingPrompt = false)

        assertFalse(result.duplicate)
        assertEquals("reply:e-plain", result.outboxId)
        assertNotNull(result.reply)
        assertFalse(result.unrecognizedInput)

        val row = requireNotNull(db.dao().outboxMessage("reply:e-plain"))
        assertEquals(chat, row.conversationId)
        assertEquals(result.reply, row.body)
        assertEquals("reply:e-plain", row.deduplicationKey)
        assertEquals("PENDING", row.state)
        assertEquals(0, row.attempts)

        val session = requireNotNull(db.dao().conversation(chat))
        assertEquals("MAIN_MENU", session.step)
        assertFalse(session.paused)
        assertEquals(RoomOrderSessionStore.MENU_KIND_ORDER_STATE, db.menus().get(chat)?.kind)
    }

    @Test
    fun `confirmation uses confirm dedup with order id`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)

        assertNotNull(coord.process(turn("Rua B, 45"), preservePendingPrompt = false).reply)
        val review = coord.process(turn("1"), preservePendingPrompt = false)
        assertNotNull(review.reply)
        assertEquals(OrderStep.REVIEW, RoomOrderSessionStore(db).load(chat)?.state?.step)
        // O pedido só nasce de um resumo que SAIU para o cliente.
        markSent(requireNotNull(review.outboxId))

        val confirmed = coord.process(turn("1", eventId = "e-confirm"), preservePendingPrompt = false)

        assertFalse(confirmed.duplicate)
        assertEquals("reply:e-confirm", confirmed.outboxId)
        assertTrue(confirmed.reply!!.contains("Pedido #14 recebido"))
        assertFalse(confirmed.unrecognizedInput)

        val order = adega.allOrders().single().order
        val row = requireNotNull(db.dao().outboxMessage("reply:e-confirm"))
        assertEquals("confirm:e-confirm|o:${order.id}", row.deduplicationKey)
        assertEquals("PENDING", row.state)
        assertEquals("COMPLETE", db.dao().conversation(chat)?.step)
    }

    @Test
    fun `address burst is joined before payment prompt is sent`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)

        val first = coord.process(turn("Rua B, 45", eventId = "addr-1"), preservePendingPrompt = true)
        assertEquals("reply:addr-1", first.outboxId)
        assertTrue(first.reply!!.contains("*Como você vai pagar?*"))

        val second = coord.process(
            turn("portão azul", eventId = "addr-2", now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )
        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = "reply:addr-1", unrecognizedInput = false),
            second,
        )

        val loaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(OrderStep.PAYMENT, loaded.state.step)
        assertEquals("Rua B, 45, portão azul", loaded.state.address)

        val pending = db.dao().pendingOutboxForConversation(chat)
        assertEquals(1, pending.size)
        assertEquals("reply:addr-1", pending.single().id)
        assertNull(db.dao().outboxMessage("reply:addr-2"))
    }

    @Test
    fun `burst after prompt was sent is an answer`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)

        val first = coord.process(turn("Rua B, 45", eventId = "addr-sent-1"), preservePendingPrompt = true)
        assertEquals("reply:addr-sent-1", first.outboxId)
        markSent("reply:addr-sent-1")

        val second = coord.process(
            turn("portão azul", eventId = "addr-sent-2", now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )
        assertFalse(second.duplicate)
        assertTrue(second.unrecognizedInput)
        assertEquals("reply:addr-sent-2", second.outboxId)
        assertTrue(second.reply!!.contains("Não consegui entender"))

        val loaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(OrderStep.PAYMENT, loaded.state.step)
        assertEquals("Rua B, 45", loaded.state.address)
        assertEquals(1, loaded.state.invalidCount)
    }

    @Test
    fun `burst after invalid payment answer is not address`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)

        val addrTurn = coord.process(turn("Rua B, 45", eventId = "addr-inv-1"), preservePendingPrompt = true)
        assertEquals("reply:addr-inv-1", addrTurn.outboxId)
        assertEquals("reply:addr-inv-1", RoomOrderSessionStore(db).load(chat)?.state?.addressPromptOutboxId)
        markSent("reply:addr-inv-1")

        val invalidPayment = coord.process(
            turn("na entrega", eventId = "pay-inv-1", now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )
        assertFalse(invalidPayment.duplicate)
        assertTrue(invalidPayment.unrecognizedInput)
        assertEquals("reply:pay-inv-1", invalidPayment.outboxId)
        assertTrue(invalidPayment.reply!!.contains("Não consegui entender"))
        assertNull(RoomOrderSessionStore(db).load(chat)?.state?.addressPromptOutboxId)

        val secondBurst = coord.process(
            turn("aceita vale?", eventId = "pay-inv-2", now = baseNow + 1_500L),
            preservePendingPrompt = true,
        )
        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = "reply:pay-inv-1", unrecognizedInput = false),
            secondBurst,
        )

        val loaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(OrderStep.PAYMENT, loaded.state.step)
        assertEquals("Rua B, 45", loaded.state.address)
        assertEquals(1, loaded.state.invalidCount)
        assertEquals(listOf("reply:pay-inv-1"), db.dao().pendingOutboxForConversation(chat).map { it.id })
        assertNull(db.dao().outboxMessage("reply:pay-inv-2"))
    }

    @Test
    fun `change burst is not glued to address`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)

        val addrTurn = coord.process(turn("Rua B, 45", eventId = "addr-chg-1"), preservePendingPrompt = true)
        assertEquals("reply:addr-chg-1", addrTurn.outboxId)
        markSent("reply:addr-chg-1")

        val askChange = coord.process(
            turn("4", eventId = "chg-1", now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )
        assertFalse(askChange.duplicate)
        assertFalse(askChange.unrecognizedInput)
        assertEquals("reply:chg-1", askChange.outboxId)
        assertTrue(askChange.reply!!.contains("Troco para quanto?"))
        assertNull(RoomOrderSessionStore(db).load(chat)?.state?.addressPromptOutboxId)

        val changeBurst = coord.process(
            turn("troco pra cinquenta", eventId = "chg-2", now = baseNow + 1_500L),
            preservePendingPrompt = true,
        )
        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = "reply:chg-1", unrecognizedInput = false),
            changeBurst,
        )

        val loaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(OrderStep.CHANGE, loaded.state.step)
        assertEquals("Rua B, 45", loaded.state.address)
        assertEquals(0, loaded.state.invalidCount)
        assertEquals(listOf("reply:chg-1"), db.dao().pendingOutboxForConversation(chat).map { it.id })
        assertNull(db.dao().outboxMessage("reply:chg-2"))
    }

    @Test
    fun `name burst before first prompt is swallowed`() = runBlocking<Unit> {
        seedClient(clientId = "c-new", name = "Contato", nameConfirmed = false, age18ConfirmedAt = null)
        val coord = coordinator()

        val first = coord.process(
            turn("Oi", eventId = "nb-1", clientId = "c-new"),
            preservePendingPrompt = true,
        )
        assertEquals("reply:nb-1", first.outboxId)
        assertTrue(first.reply!!.contains("qual é o seu *nome*?"))

        val swallowed = coord.process(
            turn("Lucas", eventId = "nb-2", clientId = "c-new", now = baseNow + 500L),
            preservePendingPrompt = true,
        )
        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = "reply:nb-1", unrecognizedInput = false),
            swallowed,
        )
        assertFalse(db.dao().client("c-new")!!.nameConfirmed)
        assertEquals(listOf("reply:nb-1"), db.dao().pendingOutboxForConversation(chat).map { it.id })

        markSent("reply:nb-1")
        val afterSent = coord.process(
            turn("Lucas", eventId = "nb-3", clientId = "c-new", now = baseNow + 2_000L),
            preservePendingPrompt = true,
        )
        assertNotNull(afterSent.reply)
        assertTrue(afterSent.reply!!.contains("18 anos ou mais"))
        val updatedClient = requireNotNull(db.dao().client("c-new"))
        assertTrue(updatedClient.nameConfirmed)
        assertEquals("Lucas", updatedClient.name)
        assertFalse(RoomOrderCustomerWrites(db).confirmName("missing-client", "Ana"))
    }

    @Test
    fun `handoff farewell stays deliverable`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()

        val handoff = coord.process(turn("loja", eventId = "h-1"), preservePendingPrompt = true)
        assertEquals("reply:h-1", handoff.outboxId)
        assertTrue(handoff.reply!!.contains("Já avisei a *Adega do Zé*"))
        assertEquals("HANDOFF", db.dao().conversation(chat)?.step)
        assertEquals("reply:h-1", RoomOrderSessionStore(db).load(chat)?.state?.handoffOutboxId)

        val whilePending = coord.process(
            turn("tem alguém aí?", eventId = "h-2", now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )
        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = "reply:h-1", unrecognizedInput = false),
            whilePending,
        )
        assertEquals("PENDING", db.dao().outboxMessage("reply:h-1")?.state)

        markSent("reply:h-1")
        val afterSent = coord.process(
            turn("alô?", eventId = "h-3", now = baseNow + 2_000L),
            preservePendingPrompt = true,
        )
        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = null, unrecognizedInput = false),
            afterSent,
        )
    }

    @Test
    fun `state survives coordinator restart`() = runBlocking<Unit> {
        seedClient()
        val coord1 = coordinator(runner = newRunner("ord-1"))

        for (input in listOf("Oi", "1", "1", "1")) {
            assertNotNull(coord1.process(turn(input), preservePendingPrompt = false).reply)
        }
        assertEquals(OrderStep.CART, RoomOrderSessionStore(db).load(chat)?.state?.step)

        val coord2 = coordinator(runner = newRunner("ord-2"))
        val askQty = coord2.process(turn("2", now = baseNow + 1_000L), preservePendingPrompt = false)
        assertNotNull(askQty.reply)
        assertTrue(askQty.reply!!.contains("Quantas unidades"))
        assertEquals(OrderStep.QUANTITY, RoomOrderSessionStore(db).load(chat)?.state?.step)

        val updatedCart = coord2.process(turn("3", now = baseNow + 2_000L), preservePendingPrompt = false)
        assertNotNull(updatedCart.reply)
        val loaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(OrderStep.CART, loaded.state.step)
        assertEquals(3, loaded.state.cart.single().quantity)
    }

    @Test
    fun `foreign menu kind starts fresh`() = runBlocking<Unit> {
        seedClient()
        val oldTime = baseNow - 1_000L
        db.dao().saveConversation(
            ConversationSessionEntity(
                conversationId = chat,
                clientId = "c-1",
                step = "SERVICE",
                service = "cut",
                professional = null,
                date = null,
                time = null,
                paused = false,
                updatedAt = oldTime,
                bookingKey = "agenda-key",
            ),
        )
        db.menus().save(ConversationMenuEntity(chat, "SERVICES", """{"items":[]}""", oldTime))

        val loaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(oldTime, loaded.updatedAt)
        assertEquals(OrderStep.START, loaded.state.step)
        assertTrue(loaded.state.cart.isEmpty())
        assertNotEquals("agenda-key", loaded.state.orderKey)

        // JSON quebrado com kind ORDER_STATE também inicia estado limpo preservando updatedAt.
        db.menus().save(ConversationMenuEntity(chat, RoomOrderSessionStore.MENU_KIND_ORDER_STATE, "{", oldTime))
        val broken = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(oldTime, broken.updatedAt)
        assertEquals(OrderStep.START, broken.state.step)

        val res = coordinator().process(turn("Oi"), preservePendingPrompt = false)
        assertTrue(res.reply!!.contains("*Olá, Lucas!*"))
        assertEquals(RoomOrderSessionStore.MENU_KIND_ORDER_STATE, db.menus().get(chat)?.kind)
        assertEquals("MAIN_MENU", db.dao().conversation(chat)?.step)
    }

    @Test
    fun `detected phone is saved`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()

        val result = coord.process(
            turn("Oi", eventId = "ph-1", detectedPhone = "5534999990000"),
            preservePendingPrompt = false,
        )

        assertFalse(result.duplicate)
        assertNotNull(result.reply)
        assertEquals("5534999990000", adega.detectedPhoneFor(chat))
    }

    @Test
    fun `anonymized client is first contact and order goes to store`() = runBlocking<Unit> {
        // PONTO DE ENCAIXE: até o processador da Fase 1 trocar o cliente anonimizado por um novo no início do lote.
        val oldName = "Carlos Antigo"
        val oldPhone = "5511988887777"
        val oldAddress = "Rua Secreta Antiga, 999"
        seedClient(
            clientId = "c-anon",
            name = oldName,
            phone = oldPhone,
            nameConfirmed = true,
            savedAddress = oldAddress,
            savedNeighborhoodId = SampleCatalog.NB_CENTRO_ID,
            age18ConfirmedAt = baseNow - 86_400_000L,
            anonymizedAt = baseNow - 60_000L,
        )
        val coord = coordinator()
        val replies = mutableListOf<String>()

        suspend fun send(body: String, eventId: String = "anon-${++seq}"): InboundTurnResult {
            val res = coord.process(
                turn(body, eventId = eventId, clientId = "c-anon", now = baseNow + seq * 1_000L),
                preservePendingPrompt = false,
            )
            res.reply?.let(replies::add)
            return res
        }

        val first = send("Oi")
        assertTrue("Primeira resposta deve perguntar o nome", first.reply!!.contains("qual é o seu *nome*?"))
        assertEquals(OrderStep.ASK_NAME, RoomOrderSessionStore(db).load(chat)?.state?.step)

        val askAge = send("Maria")
        assertTrue(askAge.reply!!.contains("18 anos ou mais"))

        // 1 (18+) -> CATEGORY; 1 (Cervejas) -> PRODUCT; 1 (Heineken) -> CART;
        // 1 (Fechar) -> NEIGHBORHOOD (sem oferecer endereço antigo); 1 (Centro) -> ADDRESS_TEXT;
        // "Rua Nova, 10" -> PAYMENT; 1 (Pix) -> REVIEW.
        var lastOutbox: String? = null
        for (stepInput in listOf("1", "1", "1", "1", "1", "Rua Nova, 10", "1")) {
            val res = send(stepInput)
            assertNotNull(res.reply)
            lastOutbox = res.outboxId
        }
        assertEquals(OrderStep.REVIEW, RoomOrderSessionStore(db).load(chat)?.state?.step)
        markSent(requireNotNull(lastOutbox))

        val confirmAttempt = send("1", eventId = "anon-confirm")
        assertTrue("Recusa UnknownClient deve encaminhar para a loja", confirmAttempt.reply!!.contains("Já avisei a *Adega do Zé*"))
        assertEquals(OrderStep.HANDOFF, RoomOrderSessionStore(db).load(chat)?.state?.step)
        assertEquals("HANDOFF", db.dao().conversation(chat)?.step)
        assertTrue(adega.allOrders().isEmpty())
        assertEquals("reply:anon-confirm", db.dao().outboxMessage("reply:anon-confirm")?.deduplicationKey)

        val allSentTexts = replies + db.dao().outboxMessages().map { it.body }
        assertTrue(allSentTexts.isNotEmpty())
        for (text in allSentTexts) {
            assertFalse("Não pode vazar nome antigo: $text", text.contains(oldName, ignoreCase = true))
            assertFalse("Não pode vazar telefone antigo: $text", text.contains(oldPhone))
            assertFalse("Não pode vazar endereço antigo: $text", text.contains(oldAddress, ignoreCase = true))
        }
    }

    @Test
    fun `media kinds handled`() {
        val engine = OrderInboundEngine { newRunner() }

        assertFalse(engine.handlesMedia(MediaKind.TEXT))
        assertFalse(engine.handlesMedia(MediaKind.DELETED))
        val handled = listOf(
            MediaKind.AUDIO,
            MediaKind.IMAGE,
            MediaKind.IMAGE_WITH_CAPTION,
            MediaKind.STICKER,
            MediaKind.LOCATION,
            MediaKind.DOCUMENT,
            MediaKind.OTHER,
        )
        assertEquals(7, handled.size)
        for (kind in handled) {
            assertTrue("Esperado handlesMedia($kind) == true", engine.handlesMedia(kind))
        }
        assertEquals(9, MediaKind.entries.size)
        assertEquals(7, MediaKind.entries.count { engine.handlesMedia(it) })
        assertTrue(engine.open(db) { false } is OrderConversationCoordinator)
    }
}
