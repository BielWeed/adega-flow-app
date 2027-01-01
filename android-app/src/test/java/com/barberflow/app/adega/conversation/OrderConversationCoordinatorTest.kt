package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.conversation.sample.InMemoryAdega
import com.barberflow.app.adega.conversation.sample.SampleCatalog
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.data.toEntity
import com.barberflow.app.adega.domain.CreateOrderResult
import com.barberflow.app.adega.domain.CustomerProfile
import com.barberflow.app.adega.domain.CustomerRepository
import com.barberflow.app.adega.domain.OrderDraft
import com.barberflow.app.adega.domain.OrderDraftItem
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.PICKUP_ADDRESS
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.Temperature
import com.barberflow.app.conversation.ConversationMenuEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.MessagingBindingEntity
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
        runBlocking {
            db.store().upsertSettings(adega.settings().toEntity(nextOrderNumber = 14))
        }
        seq = 0
    }

    @After
    fun tearDown() {
        db.close()
    }

    private class CountingOrderSessionStore(
        private val delegate: OrderSessionStore,
    ) : OrderSessionStore {
        var saveCount: Int = 0
            private set

        override suspend fun load(conversationId: String): StoredOrderSession? =
            delegate.load(conversationId)

        override suspend fun save(
            conversationId: String,
            clientId: String,
            state: OrderConversationState,
            now: Long,
        ) {
            saveCount += 1
            delegate.save(conversationId, clientId, state, now)
        }
    }

    private fun newRunner(
        keyPrefix: String = "ord",
        sessions: OrderSessionStore = RoomOrderSessionStore(db),
    ): OrderTurnRunner {
        var counter = 0
        return OrderTurnRunner(
            catalog = adega,
            store = adega,
            orders = adega,
            customers = RoomBackedAdegaCustomers(db, adega),
            writes = RoomOrderCustomerWrites(db),
            sessions = sessions,
            storeStatus = DefaultStoreStatusProvider,
            newOrderKey = { "$keyPrefix-${++counter}" },
        )
    }

    private fun coordinator(
        isBlocked: suspend (String) -> Boolean = { false },
        runner: OrderTurnRunner = newRunner(),
    ): OrderConversationCoordinator = OrderConversationCoordinator(db, runner, isBlocked)

    private fun roomCoordinator(
        isBlocked: suspend (String) -> Boolean = { false },
    ): OrderConversationCoordinator = OrderConversationCoordinator(db, roomOrderTurnRunner(db), isBlocked)

    private fun clearStoreSettings() {
        db.openHelper.writableDatabase.execSQL("DELETE FROM store_settings")
    }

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
        // Oi -> MAIN_MENU; 1 -> CATEGORY; 1 -> PRODUCT (Cervejas); 1 -> TEMPERATURE (Heineken);
        // 1 -> QUANTITY (Gelada); 1 -> CART (1x); 1 -> NEIGHBORHOOD (sem endereço salvo); 1 -> ADDRESS_TEXT (Centro).
        for (input in listOf("Oi", "1", "1", "1", "1", "1", "1", "1")) {
            val res = coord.process(turn(input, clientId = clientId), preservePendingPrompt = false)
            assertNotNull(res.reply)
        }
        assertEquals(OrderStep.ADDRESS_TEXT, RoomOrderSessionStore(db).load(chat)?.state?.step)
    }

    private suspend fun seedDeliveredBottleOrder(
        clientId: String = "c-1",
        savedAddress: String = "Av. Brasil, 450, ap 32",
    ) {
        seedClient(
            clientId = clientId,
            savedAddress = savedAddress,
            savedNeighborhoodId = SampleCatalog.NB_CENTRO_ID,
        )
        val created = adega.createOrder(
            OrderDraft(
                orderKey = "past-bottle-$clientId",
                clientId = clientId,
                conversationId = chat,
                items = listOf(
                    OrderDraftItem(
                        productId = SampleCatalog.PROD_SKOL_LITRAO_ID,
                        variantId = SampleCatalog.VAR_SKOL_1L_ID,
                        temperature = Temperature.COLD,
                        quantity = 3,
                        expectedUnitPriceCents = 1090L,
                    ),
                ),
                customerBringsDeposit = true,
                neighborhoodId = SampleCatalog.NB_CENTRO_ID,
                deliveryAddress = savedAddress,
                paymentMethod = PaymentMethod.PIX,
                expectedTotalCents = 3 * 1090L + 500L,
            ),
            now = baseNow - 86_400_000L,
        ) as CreateOrderResult.Created
        for (status in listOf(OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)) {
            adega.moveStatus(created.order.order.id, status, baseNow - 80_000_000L)
        }
    }

    private suspend fun advanceRepeatBottleToAddressText(coord: OrderConversationCoordinator, clientId: String = "c-1") {
        // Oi -> MAIN_MENU; 2 -> REPEAT_ADDRESS; 2 -> NEIGHBORHOOD (outro endereço); 1 -> ADDRESS_TEXT (Centro).
        for (input in listOf("Oi", "2", "2", "1")) {
            val res = coord.process(turn(input, clientId = clientId), preservePendingPrompt = false)
            assertNotNull(res.reply)
        }
        val state = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
        assertEquals(OrderStep.ADDRESS_TEXT, state.step)
        state.screenOutboxId?.let { markSent(it) }
    }

    @Test
    fun `reaction turn stays silent, keeps the pending prompt alive and leaves the session untouched`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        val first = coord.process(turn("Oi", eventId = "e-hi"), preservePendingPrompt = true)
        assertNotNull(first.reply)
        val pendingId = requireNotNull(first.outboxId)
        val sessionBefore = RoomOrderSessionStore(db).load(chat)
        val outboxBefore = db.dao().outboxMessages()

        val reaction = coord.process(
            turn("Reagiu com 👍 a: \"Oi\"", eventId = "e-react", mediaKind = MediaKind.REACTION, now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )

        assertFalse(reaction.duplicate)
        assertNull("reação não responde", reaction.reply)
        assertEquals("o prompt pendente continua vivo", pendingId, reaction.outboxId)
        assertFalse(reaction.unrecognizedInput)
        assertEquals("nenhuma linha nova nem cancelada na fila", outboxBefore, db.dao().outboxMessages())
        assertEquals("a sessão não muda", sessionBefore, RoomOrderSessionStore(db).load(chat))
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
    fun `thanks right after the address is not part of it`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)
        coord.process(turn("Rua B, 45", eventId = "addr-1"), preservePendingPrompt = true)

        for ((index, text) in listOf("obrigado", "boa noite", "opa", "portão azul").withIndex()) {
            coord.process(turn(text, eventId = "more-$index", now = baseNow + 1_000L * (index + 1)), preservePendingPrompt = true)
        }

        assertEquals("Rua B, 45, portão azul", requireNotNull(RoomOrderSessionStore(db).load(chat)).state.address)
    }

    @Test
    fun `cancel or a correction right after the address is not part of it and is answered`() = runBlocking<Unit> {
        seedClient()
        for ((index, text) in listOf("cancelar", "na verdade são dois", "quanto fica com a entrega?").withIndex()) {
            db.clientesDao().deleteSessionsOfClient("c-1")
            val coord = coordinator()
            advanceToAddressText(coord)
            val asked = coord.process(turn("Rua B, 45", eventId = "addr-$index"), preservePendingPrompt = true)
            assertTrue(asked.reply!!.contains("*Como você vai pagar?*"))

            val said = coordinator().process(turn(text, eventId = "more-$index", now = baseNow + 1_000L), preservePendingPrompt = true)

            val state = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
            assertEquals(text, "Rua B, 45", state.address)
            assertEquals(text, OrderStep.PAYMENT, state.step)
            assertTrue("$text: ${said.reply}", said.reply.orEmpty().contains("Pix"))
            assertEquals(text, text == "cancelar", said.reply.orEmpty().contains("Ainda não fiz este pedido"))

            // O resto do endereço ainda entra, e o 1 da tela nova vale na primeira vez, mesmo com o app reaberto.
            coordinator().process(turn("portão azul", eventId = "rest-$index", now = baseNow + 2_000L), preservePendingPrompt = true)
            markSent(requireNotNull(said.outboxId))
            coordinator().process(turn("1", eventId = "pix-$index", now = baseNow + 3_000L), preservePendingPrompt = true)
            val paid = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
            assertEquals(text, "Rua B, 45, portão azul", paid.address)
            assertEquals(text, OrderStep.REVIEW, paid.step)
        }
    }

    /** "Oi" e logo "quero cancelar", com o pedido já feito: o menu que ainda não saiu não pode engolir o aviso. */
    @Test
    fun `quero cancelar right after oi is answered with the order that still stands`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)
        coord.process(turn("Rua B, 45"), preservePendingPrompt = false)
        markSent(requireNotNull(coord.process(turn("1"), preservePendingPrompt = false).outboxId))
        val confirmed = coord.process(turn("1"), preservePendingPrompt = false)
        assertTrue(confirmed.reply!!.contains("Pedido #14 recebido"))
        markSent(requireNotNull(confirmed.outboxId))

        coord.process(turn("Oi", now = baseNow + 1_000L), preservePendingPrompt = true)
        val said = coord.process(turn("quero cancelar", now = baseNow + 2_000L), preservePendingPrompt = true)

        assertTrue("${said.reply}", said.reply.orEmpty().contains("#14") && said.reply.orEmpty().contains("continua valendo"))
        markSent(requireNotNull(said.outboxId))
        coord.process(turn("4", now = baseNow + 3_000L), preservePendingPrompt = true)
        assertEquals("o 4 ensinado chama a loja", OrderStep.HANDOFF, RoomOrderSessionStore(db).load(chat)?.state?.step)
    }

    /** A dona ligou "É retirada na loja" enquanto o cliente digitava a rua: nada do que ele mandar vira endereço. */
    @Test
    fun `burst after the option became pickup is never joined to the address`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)
        val chosen = requireNotNull(RoomOrderSessionStore(db).load(chat)?.state?.neighborhoodId)
        val old = adega.neighborhoods().single { it.id == chosen }
        adega.saveNeighborhood(old.copy(deliveryFeeCents = 0L, isPickup = true))
        for ((index, part) in listOf("Rua das Flores", "2", "ap 3").withIndex()) {
            coord.process(turn(part, eventId = "pick-$index", now = baseNow + index * 1_000L), preservePendingPrompt = true)
            assertEquals(PICKUP_ADDRESS, RoomOrderSessionStore(db).load(chat)?.state?.address)
        }
    }

    /** "Rua das Flores" e, em seguida, "2": é o número da casa, não a forma de pagamento que ele ainda nem viu. */
    @Test
    fun `house number sent right after a street without number joins the address`() = runBlocking<Unit> {
        seedClient()
        // Mesmo lote (um coordenador só) e lotes separados (um por mensagem): o número não pode sumir em nenhum dos dois.
        for (sameBatch in listOf(true, false)) {
            db.dao().deleteConversation(chat)
            val shared = coordinator()
            advanceToAddressText(shared)
            // A pergunta do endereço já chegou ao cliente.
            RoomOrderSessionStore(db).load(chat)?.state?.screenOutboxId?.let { markSent(it) }
            val parts = listOf("Rua das Flores", "2", "ap 3", "1")
            for ((index, part) in parts.withIndex()) {
                val coord = if (sameBatch) shared else coordinator()
                coord.process(
                    turn(part, eventId = "house-$sameBatch-$index", now = baseNow + index * 1_000L),
                    preservePendingPrompt = true,
                )
                if (index == 2) {
                    val joined = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
                    assertEquals("mesmo lote=$sameBatch", "Rua das Flores, 2, ap 3", joined.address)
                    assertEquals(OrderStep.PAYMENT, joined.step)
                    assertNull(joined.paymentMethod)
                }
            }
            // Com o número já no endereço, o "1" digitado adiantado no mesmo lote continua escolhendo o pagamento.
            if (sameBatch) {
                val paid = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
                assertEquals(OrderStep.REVIEW, paid.step)
                assertEquals("Rua das Flores, 2, ap 3", paid.address)
            }
        }
    }

    @Test
    fun `house number and complement sent before bottle question join the address`() = runBlocking<Unit> {
        seedDeliveredBottleOrder()
        for (sameBatch in listOf(true, false)) {
            db.dao().deleteConversation(chat)
            val shared = coordinator()
            advanceRepeatBottleToAddressText(shared)

            val parts = listOf("Rua das Flores", "2", "portão azul", "1")
            var bottleOutboxId: String? = null
            for ((index, part) in parts.withIndex()) {
                val coord = if (sameBatch) shared else coordinator()
                val res = coord.process(
                    turn(part, eventId = "bottle-house-$sameBatch-$index", now = baseNow + index * 1_000L),
                    preservePendingPrompt = true,
                )
                if (index == 0) {
                    assertTrue(res.reply!!.contains("Troca de casco"))
                    bottleOutboxId = requireNotNull(res.outboxId)
                }
                if (index == 2) {
                    val joined = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
                    assertEquals("mesmo lote=$sameBatch", "Rua das Flores, 2, portão azul", joined.address)
                    assertEquals(OrderStep.RETURNABLE_BOTTLE, joined.step)
                    assertNull(joined.customerBringsDeposit)
                    assertEquals(bottleOutboxId, res.outboxId)
                    assertNull(res.reply)
                }
            }
            if (sameBatch) {
                val afterBottle = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
                assertEquals(OrderStep.PAYMENT, afterBottle.step)
                assertEquals(true, afterBottle.customerBringsDeposit)
                assertEquals("Rua das Flores, 2, portão azul", afterBottle.address)
                assertNull(afterBottle.addressPromptOutboxId)
            } else {
                // Em lotes separados o "1" ainda encontra a pergunta na fila e não escolhe nem entra no endereço.
                val held = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
                assertEquals(OrderStep.RETURNABLE_BOTTLE, held.step)
                assertNull(held.customerBringsDeposit)
                assertEquals("Rua das Flores, 2, portão azul", held.address)
                markSent(requireNotNull(bottleOutboxId))
                val answered = coordinator().process(
                    turn("1", eventId = "bottle-after-sent", now = baseNow + 10_000L),
                    preservePendingPrompt = true,
                )
                assertTrue(answered.reply!!.contains("*Como você vai pagar?*"))
                val afterBottle = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
                assertEquals(OrderStep.PAYMENT, afterBottle.step)
                assertEquals(true, afterBottle.customerBringsDeposit)
                assertEquals("Rua das Flores, 2, portão azul", afterBottle.address)
                assertNull(afterBottle.addressPromptOutboxId)
            }
        }
    }

    @Test
    fun `address with digit plus 2 answers bottle question while complement joins and back passes`() = runBlocking<Unit> {
        seedDeliveredBottleOrder()
        val coord = coordinator()
        advanceRepeatBottleToAddressText(coord)

        val first = coord.process(turn("Rua das Flores, 120", eventId = "bottle-dig-0"), preservePendingPrompt = true)
        assertTrue(first.reply!!.contains("Troca de casco"))

        val comp = coord.process(
            turn("portão azul", eventId = "bottle-dig-1", now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )
        assertNull(comp.reply)
        assertEquals(first.outboxId, comp.outboxId)
        assertEquals("Rua das Flores, 120, portão azul", RoomOrderSessionStore(db).load(chat)?.state?.address)

        // Endereço já tem dígito: "2" responde "não tenho casco" (cobra o casco) e segue ao pagamento.
        val noBottle = coord.process(
            turn("2", eventId = "bottle-dig-2", now = baseNow + 2_000L),
            preservePendingPrompt = true,
        )
        assertTrue(noBottle.reply!!.contains("*Como você vai pagar?*"))
        val paidStep = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
        assertEquals(OrderStep.PAYMENT, paidStep.step)
        assertEquals(false, paidStep.customerBringsDeposit)
        assertEquals("Rua das Flores, 120, portão azul", paidStep.address)
        assertNull(paidStep.addressPromptOutboxId)

        // Mesmo sem dígito no endereço, "voltar" não se junta ao texto e volta ao carrinho.
        db.dao().deleteConversation(chat)
        val backCoord = coordinator()
        advanceRepeatBottleToAddressText(backCoord)
        val asked = backCoord.process(turn("Rua das Flores", eventId = "bottle-back-0"), preservePendingPrompt = true)
        assertTrue(asked.reply!!.contains("Troca de casco"))
        val back = backCoord.process(
            turn("voltar", eventId = "bottle-back-1", now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )
        assertNotNull(back.reply)
        val afterBack = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
        assertEquals(OrderStep.CART, afterBack.step)
        assertEquals("Rua das Flores", afterBack.address)
        assertNull(afterBack.addressPromptOutboxId)
    }

    @Test
    fun `reused saved address never appends burst before bottle question`() = runBlocking<Unit> {
        seedDeliveredBottleOrder(savedAddress = "Rua das Flores")
        for (sameBatch in listOf(true, false)) {
            db.dao().deleteConversation(chat)
            val shared = coordinator()
            for (input in listOf("Oi", "2")) {
                assertNotNull(shared.process(turn(input), preservePendingPrompt = false).reply)
            }
            RoomOrderSessionStore(db).load(chat)?.state?.screenOutboxId?.let { markSent(it) }

            // 1 = "Entregar no mesmo endereço" (salvo, sem dígito): pergunta o casco sem abrir rajada de endereço.
            val askBottle = shared.process(
                turn("1", eventId = "bottle-saved-$sameBatch-0"),
                preservePendingPrompt = true,
            )
            assertTrue(askBottle.reply!!.contains("Troca de casco"))
            val afterReuse = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
            assertEquals(OrderStep.RETURNABLE_BOTTLE, afterReuse.step)
            assertEquals("Rua das Flores", afterReuse.address)
            assertNull(afterReuse.addressPromptOutboxId)

            val compCoord = if (sameBatch) shared else coordinator()
            val comp = compCoord.process(
                turn("portão azul", eventId = "bottle-saved-$sameBatch-1", now = baseNow + 1_000L),
                preservePendingPrompt = true,
            )
            assertNull(comp.reply)
            assertEquals(askBottle.outboxId, comp.outboxId)
            assertEquals("mesmo lote=$sameBatch", "Rua das Flores", RoomOrderSessionStore(db).load(chat)?.state?.address)

            val answerCoord = if (sameBatch) shared else coordinator()
            val two = answerCoord.process(
                turn("2", eventId = "bottle-saved-$sameBatch-2", now = baseNow + 2_000L),
                preservePendingPrompt = true,
            )
            val afterTwo = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
            assertEquals("mesmo lote=$sameBatch", "Rua das Flores", afterTwo.address)
            if (sameBatch) {
                assertTrue(two.reply!!.contains("*Como você vai pagar?*"))
                assertEquals(OrderStep.PAYMENT, afterTwo.step)
                assertEquals(false, afterTwo.customerBringsDeposit)
            } else {
                assertNull(two.reply)
                assertEquals(OrderStep.RETURNABLE_BOTTLE, afterTwo.step)
                assertNull(afterTwo.customerBringsDeposit)
            }
        }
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
        assertTrue(second.reply!!.contains("essa eu não entendi"))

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
        assertTrue(invalidPayment.reply!!.contains("essa eu não entendi"))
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
        assertTrue(first.reply!!.contains("como posso te chamar?"))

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

    // ---------- Pergunta do nome: só vale a que saiu para ESTE cadastro (porte da caça G do Barber Flow, b192b50) ----------

    @Test
    fun `replies of an old registration never count as the name question that reached the client`() = runBlocking<Unit> {
        seedClient(clientId = "c-new", name = "Contato", nameConfirmed = false, age18ConfirmedAt = null)
        // Respostas antigas desta conversa que SAÍRAM (de um cadastro anterior, apagado ou trocado): não são a pergunta do nome.
        db.dao().enqueue(OutboxEntity("old-sent-1", chat, "Resposta antiga 1", "reply:old-sent-1"))
        db.dao().enqueue(OutboxEntity("old-sent-2", chat, "Resposta antiga 2", "reply:old-sent-2"))
        markSent("old-sent-1")
        markSent("old-sent-2")
        val coord = coordinator()

        val first = coord.process(turn("Oi", eventId = "oq-1", clientId = "c-new"), preservePendingPrompt = true)
        assertEquals("reply:oq-1", first.outboxId)
        assertTrue(first.reply!!.contains("como posso te chamar?"))

        val swallowed = coord.process(
            turn("Heineken gelada", eventId = "oq-2", clientId = "c-new", now = baseNow + 500L),
            preservePendingPrompt = true,
        )
        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = "reply:oq-1", unrecognizedInput = false),
            swallowed,
        )
        assertFalse("a palavra solta não vira o nome", db.dao().client("c-new")!!.nameConfirmed)

        markSent("reply:oq-1")
        val afterSent = coord.process(
            turn("Lucas", eventId = "oq-3", clientId = "c-new", now = baseNow + 2_000L),
            preservePendingPrompt = true,
        )
        assertTrue(afterSent.reply!!.contains("18 anos ou mais"))
        assertEquals("Lucas", db.dao().client("c-new")!!.name)
    }

    @Test
    fun `the name question that reached ANOTHER client of the same conversation does not count for the new one`() = runBlocking<Unit> {
        seedClient(clientId = "c-old", name = "Contato", nameConfirmed = false, age18ConfirmedAt = null)
        seedClient(clientId = "c-swap", name = "Contato 2", nameConfirmed = false, age18ConfirmedAt = null)
        val coord = coordinator()

        val oldAsk = coord.process(turn("Oi", eventId = "sw-1", clientId = "c-old"), preservePendingPrompt = true)
        markSent(requireNotNull(oldAsk.outboxId))

        // O dono troca o cliente da conversa: o novo cadastro pede o nome de novo e a pergunta ainda está na fila.
        val newAsk = coord.process(turn("0", eventId = "sw-2", clientId = "c-swap", now = baseNow + 1_000L), preservePendingPrompt = true)
        assertTrue(newAsk.reply!!.contains("como posso te chamar?"))

        val swallowed = coord.process(
            turn("Heineken gelada", eventId = "sw-3", clientId = "c-swap", now = baseNow + 1_500L),
            preservePendingPrompt = true,
        )
        assertNull(swallowed.reply)
        assertEquals(newAsk.outboxId, swallowed.outboxId)
        assertFalse(db.dao().client("c-swap")!!.nameConfirmed)
    }

    @Test
    fun `status with the store closed during the name question starts a new phase so the old question does not count`() = runBlocking<Unit> {
        clearStoreSettings()
        seedClient(clientId = "c-st", name = "Contato", nameConfirmed = false, age18ConfirmedAt = null)
        RoomStoreRepository(db).saveSettings(StoreSettings(storeName = "Adega Teste", isOpen = false))
        val coord = roomCoordinator()

        val firstAsk = coord.process(turn("Oi", eventId = "st-1", clientId = "c-st"), preservePendingPrompt = true)
        assertTrue(firstAsk.reply!!.contains("como posso te chamar?"))
        markSent(requireNotNull(firstAsk.outboxId))

        val status = coord.process(turn("status", eventId = "st-2", clientId = "c-st", now = baseNow + 1_000L), preservePendingPrompt = true)
        markSent(requireNotNull(status.outboxId), now = baseNow + 1_000L)
        assertEquals("START", db.dao().conversation(chat)?.step)

        val secondAsk = coord.process(turn("Oi", eventId = "st-3", clientId = "c-st", now = baseNow + 60_000L), preservePendingPrompt = true)
        assertTrue(secondAsk.reply!!.contains("como posso te chamar?"))

        // O balão que chega antes da pergunta nova sair não é nome: a pergunta velha foi de outra fase.
        val swallowed = coord.process(
            turn("Heineken gelada", eventId = "st-4", clientId = "c-st", now = baseNow + 60_500L),
            preservePendingPrompt = true,
        )
        assertNull(swallowed.reply)
        assertEquals(secondAsk.outboxId, swallowed.outboxId)
        assertFalse(db.dao().client("c-st")!!.nameConfirmed)
    }

    @Test
    fun `after a timeout the old name question does not count for the new one`() = runBlocking<Unit> {
        seedClient(clientId = "c-new", name = "Contato", nameConfirmed = false, age18ConfirmedAt = null)
        val coord = coordinator()

        val firstAsk = coord.process(turn("Oi", eventId = "to-1", clientId = "c-new"), preservePendingPrompt = true)
        markSent(requireNotNull(firstAsk.outboxId))

        val later = baseNow + 31 * 60_000L
        val secondAsk = coord.process(turn("Oi", eventId = "to-2", clientId = "c-new", now = later), preservePendingPrompt = true)
        assertTrue(secondAsk.reply!!.contains("como posso te chamar?"))

        val swallowed = coord.process(
            turn("Heineken gelada", eventId = "to-3", clientId = "c-new", now = later + 500L),
            preservePendingPrompt = true,
        )
        assertNull(swallowed.reply)
        assertEquals(secondAsk.outboxId, swallowed.outboxId)
        assertFalse(db.dao().client("c-new")!!.nameConfirmed)

        markSent(requireNotNull(secondAsk.outboxId))
        coord.process(turn("Lucas", eventId = "to-4", clientId = "c-new", now = later + 2_000L), preservePendingPrompt = true)
        assertEquals("Lucas", db.dao().client("c-new")!!.name)
    }

    @Test
    fun `atendente in bold or with an emoji while the name question is queued calls the store instead of being swallowed`() = runBlocking<Unit> {
        seedClient(clientId = "c-new", name = "Contato", nameConfirmed = false, age18ConfirmedAt = null)
        val coord = coordinator()
        coord.process(turn("Oi", eventId = "hu-1", clientId = "c-new"), preservePendingPrompt = true)

        val human = coord.process(
            turn("*Atendente* 🙏", eventId = "hu-2", clientId = "c-new", now = baseNow + 500L),
            preservePendingPrompt = true,
        )
        assertTrue(human.humanRequested)
        assertTrue(human.reply!!.contains("Já avisei a *Adega do Zé*"))
        assertEquals("HANDOFF", db.dao().conversation(chat)?.step)
        assertFalse(db.dao().client("c-new")!!.nameConfirmed)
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

        for (input in listOf("Oi", "1", "1", "1", "1", "1")) {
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
                updatedAt = oldTime,
                orderKey = "agenda-key",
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
        assertTrue(res.reply!!.contains("*Oi, Lucas!*"))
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
        assertTrue("Primeira resposta deve perguntar o nome", first.reply!!.contains("como posso te chamar?"))
        assertEquals(OrderStep.ASK_NAME, RoomOrderSessionStore(db).load(chat)?.state?.step)

        val askAge = send("Maria")
        assertTrue(askAge.reply!!.contains("18 anos ou mais"))

        // 1 (18+) -> CATEGORY; 1 (Cervejas) -> PRODUCT; 1 (Heineken) -> TEMPERATURE; 1 (Gelada) -> QUANTITY; 1 (1x) -> CART;
        // 1 (Fechar) -> NEIGHBORHOOD (sem oferecer endereço antigo); 1 (Centro) -> ADDRESS_TEXT;
        // "Rua Nova, 10" -> PAYMENT; 1 (Pix) -> REVIEW.
        var lastOutbox: String? = null
        for (stepInput in listOf("1", "1", "1", "1", "1", "1", "1", "Rua Nova, 10", "1")) {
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
        // O aviso do pedido de uma pessoa da loja leva a hora na chave (a fila não tem coluna de hora; ver HumanWaiting).
        val handoffKey = requireNotNull(db.dao().outboxMessage("reply:anon-confirm")).deduplicationKey
        assertTrue(handoffKey, handoffKey.startsWith("handoff:$chat:") && handoffKey.endsWith(":anon-confirm"))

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
        assertFalse(engine.handlesMedia(MediaKind.REACTION))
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
        assertEquals(10, MediaKind.entries.size)
        assertEquals(7, MediaKind.entries.count { engine.handlesMedia(it) })
        assertTrue(engine.open(db) { false } is OrderConversationCoordinator)
    }

    @Test
    fun `coordinator saves session once per turn across full order and handoff`() = runBlocking<Unit> {
        seedClient()
        val countingStore = CountingOrderSessionStore(RoomOrderSessionStore(db))
        val coord = coordinator(runner = newRunner(keyPrefix = "cnt", sessions = countingStore))

        suspend fun processAndCountSaves(
            body: String,
            eventId: String = "cnt-${++seq}",
            preservePendingPrompt: Boolean = false,
            now: Long = baseNow + seq * 1_000L,
        ): Pair<InboundTurnResult, Int> {
            val before = countingStore.saveCount
            val result = coord.process(
                turn(body = body, eventId = eventId, now = now),
                preservePendingPrompt = preservePendingPrompt,
            )
            return result to (countingStore.saveCount - before)
        }

        // Oi -> MAIN_MENU; 1 -> CATEGORY; 1 -> PRODUCT; 1 -> TEMPERATURE; 1 -> QUANTITY; 1 -> CART; 1 -> NEIGHBORHOOD; 1 -> ADDRESS_TEXT.
        for (input in listOf("Oi", "1", "1", "1", "1", "1", "1", "1")) {
            val (res, saves) = processAndCountSaves(input)
            assertNotNull(res.reply)
            assertEquals("Turno '$input' deve salvar a sessão exatamente 1 vez", 1, saves)
        }
        assertEquals(OrderStep.ADDRESS_TEXT, RoomOrderSessionStore(db).load(chat)?.state?.step)

        // ADDRESS_TEXT -> PAYMENT grava addressPromptOutboxId no mesmo save (antes gravava 2x).
        val (addrRes, addrSaves) = processAndCountSaves("Rua B, 45", preservePendingPrompt = true)
        assertEquals(1, addrSaves)
        assertEquals(addrRes.outboxId, RoomOrderSessionStore(db).load(chat)?.state?.addressPromptOutboxId)

        // Rajada de endereço anexada antes do envio salva 1 vez.
        val (burstRes, burstSaves) = processAndCountSaves("portão azul", preservePendingPrompt = true)
        assertEquals(1, burstSaves)
        assertNull(burstRes.reply)
        assertEquals("Rua B, 45, portão azul", RoomOrderSessionStore(db).load(chat)?.state?.address)

        markSent(requireNotNull(addrRes.outboxId))

        // PAYMENT -> REVIEW limpa addressPromptOutboxId e grava reviewOutboxId num único save (antes gravava 2x).
        val (reviewRes, reviewSaves) = processAndCountSaves("1", preservePendingPrompt = true)
        assertEquals(1, reviewSaves)
        val reviewLoaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(OrderStep.REVIEW, reviewLoaded.state.step)
        assertNull(reviewLoaded.state.addressPromptOutboxId)
        assertEquals(reviewRes.outboxId, reviewLoaded.state.reviewOutboxId)

        markSent(requireNotNull(reviewRes.outboxId))

        // REVIEW -> COMPLETE salva 1 vez e cria o pedido.
        val (confirmRes, confirmSaves) = processAndCountSaves("1", eventId = "cnt-confirm")
        assertEquals(1, confirmSaves)
        assertTrue(confirmRes.reply!!.contains("Pedido #14 recebido"))
        assertEquals(OrderStep.COMPLETE, RoomOrderSessionStore(db).load(chat)?.state?.step)

        // Evento duplicado não grava nada.
        val (dupRes, dupSaves) = processAndCountSaves("1", eventId = "cnt-confirm")
        assertTrue(dupRes.duplicate)
        assertEquals(0, dupSaves)

        // Pedido de atendimento humano grava handoffOutboxId num único save (antes gravava 2x).
        val (handoffRes, handoffSaves) = processAndCountSaves("loja", preservePendingPrompt = true)
        assertEquals(1, handoffSaves)
        assertEquals(OrderStep.HANDOFF, RoomOrderSessionStore(db).load(chat)?.state?.step)
        assertEquals(handoffRes.outboxId, RoomOrderSessionStore(db).load(chat)?.state?.handoffOutboxId)

        // Em HANDOFF não grava novamente.
        val (_, afterHandoffSaves) = processAndCountSaves("alô?", preservePendingPrompt = true)
        assertEquals(0, afterHandoffSaves)
    }

    @Test
    fun `runner run directly still persists once for robot simulator`() = runBlocking<Unit> {
        seedClient()
        val countingStore = CountingOrderSessionStore(RoomOrderSessionStore(db))
        val runner = newRunner(keyPrefix = "sim", sessions = countingStore)

        val first = runner.run(
            conversationId = chat,
            clientId = "c-1",
            input = OrderInput("Oi"),
            now = baseNow,
            withEmojis = true,
            timeoutMinutes = 30,
        )
        assertEquals(OrderStep.MAIN_MENU, first.step)
        assertEquals(1, countingStore.saveCount)

        val second = runner.run(
            conversationId = chat,
            clientId = "c-1",
            input = OrderInput("1"),
            now = baseNow + 1_000L,
            withEmojis = true,
            timeoutMinutes = 30,
        )
        assertEquals(OrderStep.CATEGORY, second.step)
        assertEquals(2, countingStore.saveCount)
    }

    @Test
    fun `reopened review in coordinator keeps price updated notice twice`() = runBlocking<Unit> {
        seedClient()
        val countingStore = CountingOrderSessionStore(RoomOrderSessionStore(db))
        val coord = coordinator(runner = newRunner(keyPrefix = "prc", sessions = countingStore))
        advanceToAddressText(coord)

        val addrRes = coord.process(turn("Rua B, 45"), preservePendingPrompt = false)
        markSent(requireNotNull(addrRes.outboxId))
        val firstReview = coord.process(turn("1"), preservePendingPrompt = false)
        markSent(requireNotNull(firstReview.outboxId))
        assertEquals(OrderStep.REVIEW, RoomOrderSessionStore(db).load(chat)?.state?.step)

        // Preço da Heineken sobe de R$ 64,90 para R$ 69,90 (total vai a R$ 74,90).
        val heineken = adega.snapshot().variant(SampleCatalog.VAR_HEINEKEN_FARDO_ID)!!
        assertTrue(adega.saveVariant(heineken.copy(coldPriceCents = 6990L)))

        // 1º aviso de preço atualizado (não marcado como SENT, simulando cancelamento/falha).
        val savesBeforeNotice = countingStore.saveCount
        val notice = coord.process(turn("1", now = baseNow + 10_000L), preservePendingPrompt = false)
        assertEquals(1, countingStore.saveCount - savesBeforeNotice)
        assertTrue(notice.reply!!.contains("O preço de *Heineken 350 ml (fardo c/ 12) · gelada* foi atualizado."))
        assertTrue(notice.reply!!.contains("R$ 74,90"))
        assertTrue(adega.allOrders().isEmpty())

        // 1ª reabertura do resumo (sem envio anterior concluído): destaque mantido e 1 escrita.
        val savesBeforeReopen1 = countingStore.saveCount
        val reopen1 = coord.process(turn("1", now = baseNow + 11_000L), preservePendingPrompt = false)
        assertEquals(1, countingStore.saveCount - savesBeforeReopen1)
        assertTrue(reopen1.reply!!.contains("O preço de *Heineken 350 ml (fardo c/ 12) · gelada* foi atualizado."))
        assertTrue(reopen1.reply!!.contains("R$ 74,90"))
        assertTrue(adega.allOrders().isEmpty())

        // 2ª reabertura do resumo (ainda sem envio concluído): destaque continua mantido e 1 escrita.
        val savesBeforeReopen2 = countingStore.saveCount
        val reopen2 = coord.process(turn("1", now = baseNow + 12_000L), preservePendingPrompt = false)
        assertEquals(1, countingStore.saveCount - savesBeforeReopen2)
        assertTrue(reopen2.reply!!.contains("O preço de *Heineken 350 ml (fardo c/ 12) · gelada* foi atualizado."))
        assertTrue(reopen2.reply!!.contains("R$ 74,90"))
        assertTrue(adega.allOrders().isEmpty())

        // Depois que o resumo atualizado finalmente sai, "1" grava o pedido com o preço novo.
        markSent(requireNotNull(reopen2.outboxId), now = baseNow + 12_500L)
        val confirmed = coord.process(turn("1", now = baseNow + 13_000L), preservePendingPrompt = false)
        assertTrue(confirmed.reply!!.contains("Pedido #14 recebido"))
        assertEquals(1, adega.allOrders().size)
        assertEquals(7490L, adega.allOrders().single().order.totalCents)
    }

    @Test
    fun `unregistered store without settings row stays silent and claims event`() = runBlocking<Unit> {
        clearStoreSettings()
        seedClient()
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(chat, "Lucas", "c-1", paused = false, lastSeenAt = baseNow),
        )
        assertNull(db.store().settings())

        val result = roomCoordinator().process(
            turn("oi", eventId = "unreg-missing", detectedPhone = "5511999990003"),
            preservePendingPrompt = false,
        )

        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = null, unrecognizedInput = false),
            result,
        )
        assertTrue(db.dao().outboxMessages().isEmpty())
        assertNull(db.dao().conversation(chat))
        assertNull(db.menus().get(chat))
        assertNull(db.dao().messagingBinding(chat)?.detectedPhone)
        assertEquals(-1L, db.dao().insertEvent(InboundEventEntity("unreg-missing", baseNow)))

        // Depois de cadastrar a loja, o evento já reivindicado não é respondido tardiamente.
        RoomStoreRepository(db).saveSettings(StoreSettings(storeName = "Adega Teste", isOpen = true))
        val replay = roomCoordinator().process(
            turn("oi", eventId = "unreg-missing", now = baseNow + 1_000L),
            preservePendingPrompt = false,
        )
        assertEquals(
            InboundTurnResult(duplicate = true, reply = null, outboxId = null, unrecognizedInput = false),
            replay,
        )
        assertTrue(db.dao().outboxMessages().isEmpty())
        assertNull(db.dao().conversation(chat))
    }

    @Test
    fun `store with blank name stays silent even when marked open`() = runBlocking<Unit> {
        clearStoreSettings()
        seedClient()
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(chat, "Lucas", "c-1", paused = false, lastSeenAt = baseNow),
        )
        val storeRepo = RoomStoreRepository(db)
        storeRepo.setOpen(true)
        val blankRow = requireNotNull(db.store().settings())
        assertTrue(blankRow.isOpen)
        assertTrue(blankRow.storeName.isBlank())

        val resultEmpty = roomCoordinator().process(
            turn("oi", eventId = "unreg-empty", detectedPhone = "5511999990004"),
            preservePendingPrompt = false,
        )

        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = null, unrecognizedInput = false),
            resultEmpty,
        )
        assertTrue(db.dao().outboxMessages().isEmpty())
        assertNull(db.dao().conversation(chat))
        assertNull(db.dao().messagingBinding(chat)?.detectedPhone)
        assertEquals(-1L, db.dao().insertEvent(InboundEventEntity("unreg-empty", baseNow)))

        // Nome só com espaços também é não cadastrada e cancela fila pendente prévia.
        storeRepo.saveSettings(StoreSettings(storeName = "   ", isOpen = true))
        db.dao().enqueue(OutboxEntity("pre-unreg", chat, "menu anterior", "pre-unreg"))
        val resultSpaces = roomCoordinator().process(
            turn("oi", eventId = "unreg-spaces", now = baseNow + 1_000L),
            preservePendingPrompt = false,
        )

        assertEquals(
            InboundTurnResult(duplicate = false, reply = null, outboxId = null, unrecognizedInput = false),
            resultSpaces,
        )
        assertEquals("CANCELLED", db.dao().outboxMessage("pre-unreg")?.state)
        assertTrue(db.dao().pendingOutboxForConversation(chat).isEmpty())
        assertNull(db.dao().outboxMessage("reply:unreg-spaces"))
        assertNull(db.dao().conversation(chat))
    }

    @Test
    fun `registered open store replies to oi with pending outbox`() = runBlocking<Unit> {
        clearStoreSettings()
        seedClient()
        RoomStoreRepository(db).saveSettings(StoreSettings(storeName = "Adega Teste", isOpen = true))

        val result = roomCoordinator().process(
            turn("oi", eventId = "reg-open"),
            preservePendingPrompt = false,
        )

        assertFalse(result.duplicate)
        assertEquals("reply:reg-open", result.outboxId)
        assertNotNull(result.reply)
        assertFalse(result.unrecognizedInput)
        val outbox = requireNotNull(db.dao().outboxMessage("reply:reg-open"))
        assertEquals("PENDING", outbox.state)
        assertEquals(result.reply, outbox.body)
        assertEquals("MAIN_MENU", db.dao().conversation(chat)?.step)
    }

    @Test
    fun `registered closed store still replies that it is closed`() = runBlocking<Unit> {
        clearStoreSettings()
        seedClient()
        RoomStoreRepository(db).saveSettings(StoreSettings(storeName = "Adega Teste", isOpen = false))

        val result = roomCoordinator().process(
            turn("oi", eventId = "reg-closed"),
            preservePendingPrompt = false,
        )

        assertFalse(result.duplicate)
        assertEquals("reply:reg-closed", result.outboxId)
        assertNotNull(result.reply)
        assertTrue(
            "Loja cadastrada mas fechada deve avisar que está fechada; veio: ${result.reply}",
            result.reply!!.contains("Agora estamos fechados"),
        )
        val outbox = requireNotNull(db.dao().outboxMessage("reply:reg-closed"))
        assertEquals("PENDING", outbox.state)
        assertEquals(result.reply, outbox.body)
        assertNotNull(db.dao().conversation(chat))
    }

    @Test
    fun `address burst in payment appends decorated numbers and keeps only plain digits while prompt is pending`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)

        val first = coord.process(turn("Rua B, 45", eventId = "addr-dec-1"), preservePendingPrompt = true)
        assertEquals("reply:addr-dec-1", first.outboxId)

        for ((idx, fragment) in listOf("2)", "1-", "1.", "*1*", "opção 1", "bloco 0", "0 12").withIndex()) {
            val res = coord.process(
                turn(fragment, eventId = "addr-dec-b$idx", now = baseNow + (idx + 1) * 1_000L),
                preservePendingPrompt = true,
            )
            assertEquals("'$fragment' deve anexar ao endereço", "reply:addr-dec-1", res.outboxId)
            assertNull("'$fragment' não gera resposta nova", res.reply)
            assertEquals(OrderStep.PAYMENT, RoomOrderSessionStore(db).load(chat)?.state?.step)
        }

        val loaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals("Rua B, 45, 2), 1-, 1., *1*, opção 1, bloco 0, 0 12", loaded.state.address)

        // Dígito puro segue aceito como escolha de pagamento mesmo antes do envio.
        val plain = coord.process(
            turn("1", eventId = "addr-dec-plain", now = baseNow + 10_000L),
            preservePendingPrompt = true,
        )
        assertNotNull(plain.reply)
        val afterPlain = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(OrderStep.REVIEW, afterPlain.state.step)
        assertEquals(PaymentMethod.PIX, afterPlain.state.paymentMethod)
    }

    @Test
    fun `decorated payment option works after payment prompt was sent`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)

        val first = coord.process(turn("Rua B, 45", eventId = "pay-dec-1"), preservePendingPrompt = true)
        assertEquals("reply:pay-dec-1", first.outboxId)
        markSent("reply:pay-dec-1")

        val chosen = coord.process(
            turn("2)", eventId = "pay-dec-2", now = baseNow + 1_000L),
            preservePendingPrompt = true,
        )
        assertFalse(chosen.duplicate)
        assertFalse(chosen.unrecognizedInput)
        val loaded = requireNotNull(RoomOrderSessionStore(db).load(chat))
        assertEquals(OrderStep.REVIEW, loaded.state.step)
        assertEquals(PaymentMethod.CARD, loaded.state.paymentMethod)
        assertEquals("Rua B, 45", loaded.state.address)
    }

    @Test
    fun `house number after street name containing digits joins address instead of picking payment`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)
        RoomOrderSessionStore(db).load(chat)?.state?.screenOutboxId?.let { markSent(it) }

        val addr = coord.process(turn("Rua 15 de Novembro", eventId = "r15-0"), preservePendingPrompt = true)
        assertNotNull(addr.reply)
        val house = coord.process(turn("2", eventId = "r15-1", now = baseNow + 1_000L), preservePendingPrompt = true)
        assertNull("2 deve juntar ao endereço sem escolher pagamento", house.reply)
        assertEquals(addr.outboxId, house.outboxId)
        val joined = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
        assertEquals(OrderStep.PAYMENT, joined.step)
        assertNull(joined.paymentMethod)
        assertEquals("Rua 15 de Novembro, 2", joined.address)

        // Endereço com marcador explícito ("nº 2") já tem número da casa: "2" escolhe pagamento.
        db.dao().deleteConversation(chat)
        val coord2 = coordinator()
        advanceToAddressText(coord2)
        RoomOrderSessionStore(db).load(chat)?.state?.screenOutboxId?.let { markSent(it) }
        coord2.process(turn("Rua 15 de Novembro nº 2", eventId = "r15n-0"), preservePendingPrompt = true)
        val payReply = coord2.process(turn("2", eventId = "r15n-1", now = baseNow + 1_000L), preservePendingPrompt = true)
        assertNotNull(payReply.reply)
        assertEquals(OrderStep.REVIEW, RoomOrderSessionStore(db).load(chat)?.state?.step)
        assertEquals(PaymentMethod.CARD, RoomOrderSessionStore(db).load(chat)?.state?.paymentMethod)

        // Endereços sem número da casa ainda anexam "2" antes de aceitar como opção.
        for (streetOnly in listOf("Av 7 de Setembro", "Quadra 3", "Rua N10")) {
            db.dao().deleteConversation(chat)
            val c = coordinator()
            advanceToAddressText(c)
            RoomOrderSessionStore(db).load(chat)?.state?.screenOutboxId?.let { markSent(it) }
            val a = c.process(turn(streetOnly, eventId = "no-num-$streetOnly-0"), preservePendingPrompt = true)
            val b = c.process(turn("2", eventId = "no-num-$streetOnly-1", now = baseNow + 1_000L), preservePendingPrompt = true)
            assertNull("'$streetOnly' + '2' deve anexar ao endereço", b.reply)
            assertEquals(a.outboxId, b.outboxId)
            val st = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
            assertEquals(OrderStep.PAYMENT, st.step)
            assertNull(st.paymentMethod)
            assertEquals("$streetOnly, 2", st.address)
        }

        // Endereços com número da casa (inclusive no fim sem vírgula) aceitam "2" como escolha de pagamento.
        for (withNumber in listOf("Rua das Flores 120", "Rua das Flores, 120", "Rua das Flores 120, casa 2")) {
            db.dao().deleteConversation(chat)
            val c = coordinator()
            advanceToAddressText(c)
            RoomOrderSessionStore(db).load(chat)?.state?.screenOutboxId?.let { markSent(it) }
            c.process(turn(withNumber, eventId = "with-num-$withNumber-0"), preservePendingPrompt = true)
            val b = c.process(turn("2", eventId = "with-num-$withNumber-1", now = baseNow + 1_000L), preservePendingPrompt = true)
            assertNotNull("'$withNumber' + '2' deve aceitar '2' como pagamento", b.reply)
            val st = requireNotNull(RoomOrderSessionStore(db).load(chat)).state
            assertEquals(OrderStep.REVIEW, st.step)
            assertEquals(PaymentMethod.CARD, st.paymentMethod)
        }
    }

    @Test
    fun `address burst truncation never splits UTF-16 surrogate pair`() = runBlocking<Unit> {
        seedClient()
        val coord = coordinator()
        advanceToAddressText(coord)
        RoomOrderSessionStore(db).load(chat)?.state?.screenOutboxId?.let { markSent(it) }

        val base = "A".repeat(235)
        coord.process(turn(base, eventId = "sur-0"), preservePendingPrompt = true)
        // "${base}, " tem 237 chars; "XX🏠" coloca o emoji nas posições 239..240, exatamente na fronteira de 240.
        coord.process(turn("XX\uD83C\uDFE0", eventId = "sur-1", now = baseNow + 1_000L), preservePendingPrompt = true)
        val merged = requireNotNull(RoomOrderSessionStore(db).load(chat)?.state?.address)
        assertTrue("tamanho <= 240: ${merged.length}", merged.length <= 240)
        assertFalse("não pode terminar com high surrogate isolado", Character.isHighSurrogate(merged.last()))
        assertEquals("$base, XX", merged)
    }

    @Test
    fun `erasing client skips saving an empty session afterwards`() = runBlocking<Unit> {
        seedClient()
        val counting = CountingOrderSessionStore(RoomOrderSessionStore(db))
        val runner = OrderTurnRunner(
            catalog = RoomCatalogRepository(db),
            store = RoomStoreRepository(db),
            orders = OrderStore(db),
            customers = RoomCustomerRepository(db),
            writes = RoomOrderCustomerWrites(db),
            sessions = counting,
            storeStatus = DefaultStoreStatusProvider,
            newOrderKey = { "er-key" },
        )
        val coord = coordinator(runner = runner)
        val ask = coord.process(turn("apagar", eventId = "er-1"), preservePendingPrompt = false)
        assertNotNull(ask.reply)
        val savesBefore = counting.saveCount
        val confirm = coord.process(turn("1", eventId = "er-2", now = baseNow + 1_000L), preservePendingPrompt = false)
        assertNotNull(confirm.reply)
        assertNotNull("cliente deve ter sido anonimizado pelo eraseClient real", db.dao().client("c-1")?.anonymizedAt)
        assertEquals("APAGAR não deve chamar runner.saveSession", savesBefore, counting.saveCount)
        assertNull("sessão não deve ser recriada após APAGAR", db.dao().conversation(chat))
        assertNull("menu não deve ser recriado após APAGAR", db.menus().get(chat))
    }
}
