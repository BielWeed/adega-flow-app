package com.barberflow.app.messaging

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ManualNotifyEchoTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private val chat = "wa:" + "a".repeat(64)
    private val clock = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private val fake = FakeMessagingAdapter()

    private fun event(id: String, body: String = "oi", own: Boolean = false, time: Long = clock) =
        OperationalEvent(id, body, time, own)

    private fun batch(vararg events: OperationalEvent) =
        OperationalBatch(chat, OperationalIdentitySource.SHORTCUT, "Cliente", events.toList())

    private fun processor(gate: suspend () -> Boolean = { true }) =
        OperationalMessageProcessor(db, fake, gate, now = { clock }, conversationEngine = AgendaInboundEngine)

    private fun hasInboundEvent(eventKey: String): Boolean =
        db.openHelper.writableDatabase.query(
            SimpleSQLiteQuery("SELECT 1 FROM inbound_events WHERE eventKey = ? LIMIT 1", arrayOf<Any>(eventKey)),
        ).use { cursor -> cursor.moveToFirst() }

    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, "manual-notify-test.db").build()

    @Before fun setup() = runBlocking<Unit> {
        context.deleteDatabase("manual-notify-test.db")
        db = open()
        bindings = ConversationBindings(db)
        db.dao().saveSettings(BotSettingsEntity(paused = true))
        db.dao().saveClient(ClientEntity("client", "Cliente", ""))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
        bindings.observe(chat, "Cliente", clock)
        assertTrue(bindings.link(chat, "client"))
        assertTrue(bindings.resume(chat, 0))
    }

    @After fun teardown() {
        db.close()
        context.deleteDatabase("manual-notify-test.db")
    }

    @Test fun `manual notify text sent by owner does not pause robot`() = runBlocking<Unit> {
        val id = ManualNotifyEcho.record(db, chat, "Seu pedido *#12* saiu para entrega! 🛵")
        assertTrue(id.startsWith(ManualNotifyEcho.KEY_PREFIX))

        val result = processor().process(
            batch(event("aviso", "Seu pedido #12 saiu para entrega! 🛵", own = true, time = clock)),
        )

        assertNull(result)
        assertFalse(bindings.get(chat)!!.paused)
        assertTrue(hasInboundEvent("aviso"))
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `repeated manual notify text is echo both times`() = runBlocking<Unit> {
        ManualNotifyEcho.record(db, chat, "Seu pedido *#12* saiu para entrega! 🛵")

        assertNull(
            processor().process(
                batch(event("aviso-1", "Seu pedido #12 saiu para entrega! 🛵", own = true, time = clock - 2)),
            ),
        )
        assertNull(
            processor().process(
                batch(event("aviso-2", "Seu pedido #12 saiu para entrega! 🛵", own = true, time = clock - 1)),
            ),
        )

        assertFalse(bindings.get(chat)!!.paused)
        assertTrue(hasInboundEvent("aviso-1"))
        assertTrue(hasInboundEvent("aviso-2"))
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `different owner text still pauses`() = runBlocking<Unit> {
        ManualNotifyEcho.record(db, chat, "Seu pedido *#12* saiu para entrega! 🛵")

        val result = processor().process(
            batch(event("owner-free", "Já tô chegando aí", own = true, time = clock)),
        )

        assertNull(result)
        assertTrue(bindings.get(chat)!!.paused)
        assertTrue(hasInboundEvent("owner-free"))
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `owner media still pauses even with manual notify`() = runBlocking<Unit> {
        ManualNotifyEcho.record(db, chat, "Seu pedido *#12* saiu para entrega! 🛵")

        val result = processor().process(
            batch(
                OperationalEvent(
                    eventKey = "owner-media",
                    body = "Seu pedido #12 saiu para entrega! 🛵",
                    timestamp = clock,
                    own = true,
                    media = true,
                ),
            ),
        )

        assertNull(result)
        assertTrue(bindings.get(chat)!!.paused)
        assertTrue(hasInboundEvent("owner-media"))
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `manual notify row is never dispatched or cancelled`() = runBlocking<Unit> {
        val noticeText = "Seu pedido *#12* saiu para entrega! 🛵"
        val id = ManualNotifyEcho.record(db, chat, noticeText)

        val result = processor().process(batch(event("m1", "oi", time = clock)))

        assertEquals(SendResult.Sent, result)
        val row = requireNotNull(db.dao().outboxMessage(id))
        assertEquals(ManualNotifyEcho.STATE, row.state)
        assertEquals(0, row.attempts)
        assertFalse(fake.sent.isEmpty())
        assertTrue(fake.sent.none { (_, sentBody) -> sentBody == noticeText || sentBody.contains("saiu para entrega") })
    }

    @Test fun `record rejects bad input`() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ManualNotifyEcho.record(db, "wa:xyz", "Seu pedido saiu!")
                Unit
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ManualNotifyEcho.record(db, chat, "   ")
                Unit
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ManualNotifyEcho.record(db, chat, "")
                Unit
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                ManualNotifyEcho.record(db, chat, "a".repeat(4097))
                Unit
            }
        }
        runBlocking {
            assertTrue(db.dao().outboxMessages().isEmpty())
        }
    }
}
