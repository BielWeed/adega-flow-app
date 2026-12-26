package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.FakeMessagingAdapter
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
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

/**
 * APAGAR de ponta a ponta com banco real: motor da adega (OrderInboundEngine), repositórios Room da
 * Fase 2 (eraseClient de verdade) e o processador da Fase 1 (religa o chat a um cliente novo no lote
 * seguinte quando `clientRetired` diz que o cliente foi anonimizado).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OrderEraseRelinkTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val clock: Long = LocalDate.of(2026, 12, 17).atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
    private val chat: String = "wa:" + "b".repeat(64)

    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private lateinit var fake: FakeMessagingAdapter
    private var keySeq = 0

    private fun engine(): OrderInboundEngine = OrderInboundEngine { database ->
        roomOrderTurnRunner(
            db = database,
            storeStatus = DefaultStoreStatusProvider,
            newOrderKey = { "k-${++keySeq}" },
        )
    }

    private fun batch(id: String, body: String, time: Long) = OperationalBatch(
        identityHash = chat,
        identitySource = OperationalIdentitySource.SHORTCUT,
        displayLabel = "Lucas",
        events = listOf(OperationalEvent(id, body, time, false)),
    )

    @Before fun setup() = runBlocking<Unit> {
        context.deleteDatabase(DB_NAME)
        db = Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME).build()
        bindings = ConversationBindings(db)
        fake = FakeMessagingAdapter()
        db.dao().saveSettings(BotSettingsEntity(paused = true))
        db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste", isOpen = true))
        db.dao().saveClient(
            ClientEntity(
                id = "client",
                name = "Lucas Silva",
                phone = "34999990000",
                source = "whatsapp",
                nameConfirmed = true,
                age18ConfirmedAt = clock - 86_400_000L,
                lgpdNoticeShownAt = clock - 86_400_000L,
                createdAt = clock - 86_400_000L,
                savedAddress = "Rua A, 10",
            ),
        )
        bindings.observe(chat, "Lucas", clock - 60_000L)
        assertTrue(bindings.link(chat, "client"))
        assertTrue(bindings.resume(chat, 0))
    }

    @After fun teardown() {
        db.close()
        context.deleteDatabase(DB_NAME)
    }

    @Test fun `apagar anonymizes the client and the next message starts with a new client`() = runBlocking<Unit> {
        val engine = engine()
        var now = clock
        val proc = OperationalMessageProcessor(db, fake, { true }, now = { now }, conversationEngine = engine)

        proc.process(batch("e1", "oi", clock))
        assertFalse("cliente ativo ainda não é aposentado", engine.clientRetired(db, "client"))

        now = clock + 1_000
        proc.process(batch("e2", "APAGAR", clock + 1_000))
        // APAGAR pede confirmação (LGPD_CONFIRM); nada é apagado antes do "1".
        assertNull(db.dao().client("client")!!.anonymizedAt)
        assertEquals("client", bindings.get(chat)!!.clientId)

        now = clock + 1_500
        proc.process(batch("e2b", "1", clock + 1_500))
        val erased = db.dao().client("client")!!
        assertNotNull("eraseClient real gravou anonymizedAt", erased.anonymizedAt)
        assertNotEquals("Lucas Silva", erased.name)
        assertNull(erased.savedAddress?.takeIf { it.isNotBlank() })
        assertTrue(engine.clientRetired(db, "client"))
        // No próprio lote do APAGAR o binding continua no cliente aposentado (troca só no lote seguinte).
        assertEquals("client", bindings.get(chat)!!.clientId)
        assertTrue("a resposta de dados apagados saiu", fake.sent.any { it.first == chat })

        now = clock + 2_000
        val sentBefore = fake.sent.size
        proc.process(batch("e3", "oi", clock + 2_000))
        val novo = bindings.get(chat)!!.clientId
        assertNotNull(novo)
        assertNotEquals("client", novo)
        val novoCliente = db.dao().client(novo!!)!!
        assertFalse(novoCliente.nameConfirmed)
        assertNull(novoCliente.anonymizedAt)
        assertFalse(bindings.get(chat)!!.paused)
        assertEquals(novo, db.dao().conversation(chat)!!.clientId)
        // O chat continua automático e o cliente novo recebe resposta como primeiro contato, sem dado antigo.
        assertTrue(fake.sent.size > sentBefore)
        val reply = fake.sent.last().second
        assertFalse(reply.contains("Lucas Silva"))
        assertFalse(reply.contains("Rua A"))
    }

    @Test fun `a message sent together with the erase confirmation does not store the phone again`() = runBlocking<Unit> {
        var now = clock
        val proc = OperationalMessageProcessor(db, fake, { true }, now = { now }, conversationEngine = engine())
        proc.process(batch("e1", "oi", clock).copy(detectedPhone = "5534999990000"))
        assertEquals("5534999990000", db.dao().messagingBinding(chat)!!.detectedPhone)
        now = clock + 1_000
        proc.process(batch("e2", "APAGAR", clock + 1_000).copy(detectedPhone = "5534999990000"))

        now = clock + 1_500
        val sentBefore = fake.sent.size
        proc.process(
            batch("e3", "1", clock + 1_400).copy(
                events = listOf(
                    OperationalEvent("e3", "1", clock + 1_400, false),
                    OperationalEvent("e4", "obrigado", clock + 1_500, false),
                ),
                detectedPhone = "5534999990000",
            ),
        )

        assertNotNull(db.dao().client("client")!!.anonymizedAt)
        assertNull("o telefone apagado não volta", db.dao().messagingBinding(chat)!!.detectedPhone)
        // O próprio APAGAR apaga a sessão e o menu sem recriá-los; a mensagem seguinte não pode movê-la.
        assertNull("a conversa apagada não é recriada", db.dao().conversation(chat))
        assertNull("o menu apagado não é recriado", db.menus().get(chat))
        assertEquals("a segunda mensagem foi consumida", 1, db.dao().inboundEventCount("e4"))
        assertEquals("sai só a resposta do APAGAR", sentBefore + 1, fake.sent.size)
    }

    @Test fun `retiredClient clears uncertain outbox body while preserving erase confirmation`() = runBlocking<Unit> {
        var now = clock
        val proc = OperationalMessageProcessor(db, fake, { true }, now = { now }, conversationEngine = engine())
        proc.process(batch("e1", "oi", clock))
        now = clock + 1_000
        proc.process(batch("e2", "APAGAR", clock + 1_000))
        now = clock + 1_500
        proc.process(batch("e2b", "1", clock + 1_500))
        assertNotNull(db.dao().client("client")!!.anonymizedAt)

        // Simula linha UNCERTAIN com dado pessoal e confirmação fixa ainda em UNCERTAIN antes da troca de cliente.
        db.dao().enqueue(
            com.barberflow.app.data.OutboxEntity(
                id = "pii-unc",
                conversationId = chat,
                body = "Resumo de Lucas Silva, Rua A, 10",
                deduplicationKey = "reply:pii-unc",
                state = "UNCERTAIN",
            ),
        )
        db.dao().enqueue(
            com.barberflow.app.data.OutboxEntity(
                id = "erase-unc",
                conversationId = chat,
                body = "Seus dados foram apagados deste atendimento. Se quiser fazer um novo pedido, mande oi.",
                deduplicationKey = "reply:erase-unc",
                state = "UNCERTAIN",
            ),
        )

        now = clock + 2_000
        proc.process(batch("e3", "oi", clock + 2_000))
        assertNotEquals("client", bindings.get(chat)!!.clientId)
        assertEquals("", db.dao().outboxMessage("pii-unc")?.body)
        assertTrue(
            db.dao().outboxMessage("erase-unc")!!.body.startsWith("Seus dados foram apagados deste atendimento."),
        )
    }

    private companion object {
        const val DB_NAME = "af3-erase-relink.db"
    }
}
