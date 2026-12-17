package com.barberflow.app.adega.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.conversation.sample.SampleCatalog
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.PaymentMethod
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.FakeMessagingAdapter
import com.barberflow.app.messaging.OperationalBatch
import com.barberflow.app.messaging.OperationalEvent
import com.barberflow.app.messaging.OperationalIdentitySource
import com.barberflow.app.messaging.OperationalMessageProcessor
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/**
 * Exemplo (a) do roteiro de ponta a ponta SEM nenhuma imitação: processador real da Fase 1, motor
 * da adega e os repositórios Room da Fase 2 (`OrderStore.createOrder` de verdade). O pedido tem de
 * nascer no banco com os valores do resumo que o cliente viu.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OrderRealDatabaseFlowTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val zone: ZoneId = ZoneId.of("America/Sao_Paulo")
    private val clock: Long = LocalDate.of(2026, 12, 17).atTime(21, 0).atZone(zone).toInstant().toEpochMilli()
    private val chat: String = "wa:" + "c".repeat(64)

    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private lateinit var fake: FakeMessagingAdapter

    private fun engine(): OrderInboundEngine = OrderInboundEngine { database ->
        OrderTurnRunner(
            catalog = RoomCatalogRepository(database),
            store = RoomStoreRepository(database),
            orders = OrderStore(database),
            customers = RoomCustomerRepository(database),
            writes = RoomOrderCustomerWrites(database),
            sessions = RoomOrderSessionStore(database),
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

        val sample = SampleCatalog.adegaDoZe()
        val catalog = RoomCatalogRepository(db)
        val store = RoomStoreRepository(db)
        store.saveSettings(sample.settings)
        sample.hours.forEach { store.saveHours(it) }
        sample.neighborhoods.forEach { store.saveNeighborhood(it) }
        sample.categories.forEach { catalog.saveCategory(it) }
        sample.products.forEach { assertTrue("produto ${it.id}", catalog.saveProduct(it)) }
        sample.variants.forEach { assertTrue("variante ${it.id}", catalog.saveVariant(it)) }

        // Primeiro contato de verdade: binding sem cliente; o processador cria o provisório.
        bindings.observe(chat, "Lucas", clock - 60_000L)
        assertTrue(bindings.resume(chat, 0))
    }

    @After fun teardown() {
        db.close()
        context.deleteDatabase(DB_NAME)
    }

    @Test fun `example a closes a real order in the phase 2 database`() = runBlocking<Unit> {
        val proc = OperationalMessageProcessor(db, fake, { true }, now = { now }, conversationEngine = engine())
        val messages = listOf(
            "Oi, boa noite", "Lucas", "1", "1", "1", "7", "1", "1", "1",
            "Rua das Flores, 120, portão azul", "4", "100", "1",
        )
        messages.forEachIndexed { index, body ->
            now = clock + (index + 1) * 20_000L
            proc.process(batch("a-$index", body, now))
            assertEquals("cada mensagem recebe uma resposta (envio ${index + 1})", index + 1, fake.sent.size)
        }

        val orders = OrderStore(db).ordersBetween(0L, Long.MAX_VALUE)
        assertEquals(1, orders.size)
        val order = orders.single()
        assertEquals(9190L, order.totalCents)
        assertEquals(PaymentMethod.CASH, order.paymentMethod)
        assertEquals(10_000L, order.cashChangeForCents)
        assertEquals("Lucas", order.customerNameSnapshot)
        assertTrue(order.deliveryAddress.startsWith("Rua das Flores, 120"))
        assertEquals(bindings.get(chat)!!.clientId, order.clientId)

        val confirmation = fake.sent.last().second
        assertTrue(confirmation, confirmation.contains("Pedido #${order.orderNumber} recebido, Lucas!"))
        assertTrue(confirmation, confirmation.contains("R$ 91,90"))
        val confirmRow = db.dao().outboxForConversation(chat, 100).single { it.deduplicationKey.startsWith("confirm:") }
        assertEquals("SENT", confirmRow.state)
        assertTrue(confirmRow.deduplicationKey.endsWith("|o:${order.id}"))

        // A mesma notificação de novo e um "1" novo depois da confirmação não criam outro pedido.
        proc.process(batch("a-${messages.size - 1}", "1", now))
        now += 20_000L
        proc.process(batch("a-extra", "1", now))
        assertEquals(1, OrderStore(db).ordersBetween(0L, Long.MAX_VALUE).size)
        assertNotNull(db.adegaCustomers().client(order.clientId!!))
    }

    private var now: Long = clock

    private companion object {
        const val DB_NAME = "af3-real-order.db"
    }
}
