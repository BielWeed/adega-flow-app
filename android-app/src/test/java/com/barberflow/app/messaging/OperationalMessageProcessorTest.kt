package com.barberflow.app.messaging

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OperationalMessageProcessorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private val chat = "wa:" + "a".repeat(64)
    private val clock = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private val fake = FakeMessagingAdapter()
    private fun event(id: String, body: String = "oi", own: Boolean = false, time: Long = clock) = OperationalEvent(id, body, time, own)
    private fun batch(vararg events: OperationalEvent) = OperationalBatch(chat, OperationalIdentitySource.SHORTCUT, "Cliente", events.toList())
    private fun processor(gate: suspend () -> Boolean = { true }) = OperationalMessageProcessor(db, fake, gate) { clock }
    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, "operational-processor-test.db").build()

    @Before fun setup() = runBlocking {
        context.deleteDatabase("operational-processor-test.db")
        db = open()
        bindings = ConversationBindings(db)
        db.dao().saveSettings(BotSettingsEntity(paused = true)) // Simulator consent must not authorize or block real mode.
        db.dao().saveClient(ClientEntity("client", "Cliente", ""))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
        bindings.observe(chat, "Cliente", clock)
        assertTrue(bindings.link(chat, "client"))
        assertTrue(bindings.resume(chat, 0))
    }
    @After fun teardown() { db.close(); context.deleteDatabase("operational-processor-test.db") }

    @Test fun `pending unavailable reply survives restart without replaying booking transition`() = runBlocking {
        var time = clock
        val unavailable = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String) = SendResult.Unavailable("No current action")
        }
        val snapshot = batch(event("retry-start"))
        assertTrue(OperationalMessageProcessor(db, unavailable, { true }, { time }).process(snapshot) is SendResult.Unavailable)
        assertEquals("PENDING", db.dao().outboxMessage("reply:retry-start")!!.state)
        val session = db.dao().conversation(chat)!!
        db.close()
        db = open()
        bindings = ConversationBindings(db)
        assertNull(OperationalMessageProcessor(db, fake, { true }, { time }).process(snapshot))
        time += 1000
        assertEquals(SendResult.Sent, OperationalMessageProcessor(db, fake, { true }, { time }).process(snapshot))
        assertEquals(session, db.dao().conversation(chat))
        assertEquals(1, db.dao().outboxMessages().size)
        assertEquals(2, db.dao().outboxMessage("reply:retry-start")!!.attempts)
        assertEquals(1, fake.sent.size)
    }

    @Test fun `ordered batch advances all transitions but dispatches only last reply`() = runBlocking {
        assertEquals(SendResult.Sent, processor().process(batch(event("e2", "cut", time = clock), event("e1", time = clock - 1))))
        assertEquals("PROFESSIONAL", db.dao().conversation(chat)?.step)
        assertEquals(1, fake.sent.size)
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:e1")?.state)
        assertEquals("SENT", db.dao().outboxMessage("reply:e2")?.state)
    }

    @Test fun `consent missing binding and paused binding never create session or send`() = runBlocking {
        processor { false }.process(batch(event("disabled")))
        bindings.pause(chat)
        processor().process(batch(event("paused")))
        bindings.unlink(chat)
        processor().process(batch(event("unlinked")))
        processor().process(batch(event("unknown")).copy(identityHash = "wa:" + "b".repeat(64)))
        assertNull(db.dao().conversation(chat))
        assertTrue(db.dao().outboxMessages().isEmpty())
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `stale and future events cannot transition or send`() = runBlocking {
        processor().process(batch(event("old", time = clock - 300001)))
        processor().process(batch(event("future", time = clock + 1)))
        assertNull(db.dao().conversation(chat))
        assertTrue(fake.sent.isEmpty())
        assertEquals(SendResult.Sent, processor().process(batch(event("boundary", time = clock - 300000))))
    }

    @Test fun `unseen own event pauses entire batch before earlier confirmation can book`() = runBlocking {
        val setup = listOf("oi", "cut", "barber", "16/09", "10:00")
        processor().process(batch(*setup.mapIndexed { i, text -> event("setup$i", text, time = clock - 20 + i) }.toTypedArray()))
        assertEquals("REVIEW", db.dao().conversation(chat)?.step)
        val count = fake.sent.size
        db.dao().enqueue(OutboxEntity("pending", chat, "aguarde", "pending"))
        processor().process(batch(event("confirm", "confirmar", time = clock - 1), event("manual", "Já respondi", own = true)))
        assertTrue(bindings.get(chat)!!.paused)
        assertTrue(db.dao().appointments().first().isEmpty())
        assertEquals(count, fake.sent.size)
        assertEquals("CANCELLED", db.dao().outboxMessage("pending")?.state)
    }

    @Test fun `own dedupe survives reopening and operator resume`() = runBlocking {
        val own = event("own", "manual", own = true, time = clock - 1)
        processor().process(batch(own))
        assertTrue(bindings.get(chat)!!.paused)
        db.close()
        db = open()
        bindings = ConversationBindings(db)
        assertTrue(bindings.resume(chat, 0))
        assertEquals(SendResult.Sent, processor().process(batch(own, event("new"))))
        assertFalse(bindings.get(chat)!!.paused)
        assertEquals("SERVICE", db.dao().conversation(chat)?.step)
    }

    @Test fun `duplicate delivery across concurrent instances never duplicates reply`() = runBlocking {
        coroutineScope {
            val one = async { processor().process(batch(event("once"))) }
            val two = async { processor().process(batch(event("once"))) }
            one.await(); two.await()
        }
        assertEquals(1, fake.sent.size)
        assertEquals(1, db.dao().outboxMessages().size)
    }

    @Test fun `license revoked before dispatch stops already persisted reply`() = runBlocking {
        val gate: suspend () -> Boolean = { db.inTransaction() || db.dao().outboxMessages().isEmpty() }
        processor(gate).process(batch(event("revoked")))
        assertEquals("SERVICE", db.dao().conversation(chat)?.step)
        assertTrue(fake.sent.isEmpty())
        assertNotEquals("SENT", db.dao().outboxMessage("reply:revoked")?.state)
    }

    @Test fun `relink before dispatch never sends old customer reply`() = runBlocking {
        db.dao().saveClient(ClientEntity("other", "Outro", ""))
        var changed = false
        val gate: suspend () -> Boolean = {
            if (!changed && !db.inTransaction() && db.dao().outboxMessages().isNotEmpty()) {
                changed = true
                bindings.unlink(chat)
                bindings.link(chat, "other")
                bindings.resume(chat, 0)
            }
            true
        }
        processor(gate).process(batch(event("old-customer")))
        assertEquals("other", bindings.get(chat)?.clientId)
        assertTrue(fake.sent.isEmpty())
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:old-customer")?.state)
    }

    @Test fun `confirmation observed while disabled never replays after enabling`() = runBlocking {
        val setup = listOf("oi", "cut", "barber", "16/09", "10:00")
        processor().process(batch(*setup.mapIndexed { i, text -> event("setup$i", text, time = clock - 20 + i) }.toTypedArray()))
        val ignored = event("disabled-confirm", "confirmar", time = clock - 1)
        processor { false }.process(batch(ignored))
        assertEquals("REVIEW", db.dao().conversation(chat)?.step)
        processor().process(batch(ignored, event("fresh", "mensagem inválida")))
        assertTrue(db.dao().appointments().first().isEmpty())
        assertEquals("REVIEW", db.dao().conversation(chat)?.step)
    }

    @Test fun `own event while disabled persists human pause`() = runBlocking {
        processor { false }.process(batch(event("disabled-own", "resposta manual", own = true)))
        assertTrue(bindings.get(chat)!!.paused)
        processor().process(batch(event("later")))
        assertTrue(fake.sent.isEmpty())
        assertNull(db.dao().conversation(chat))
    }

    @Test fun `resume excludes messages at or before activation boundary`() = runBlocking {
        bindings.resume(chat, clock - 1)
        processor().process(batch(event("before", "atendente", time = clock - 2),
            event("boundary", "atendente", time = clock - 1), event("after")))
        assertEquals("SERVICE", db.dao().conversation(chat)?.step)
        assertEquals(1, fake.sent.size)
    }

    @Test fun `snapshot invalidated during confirmation rolls back reservation state and claims`() = runBlocking {
        val setup = listOf("oi", "cut", "barber", "16/09", "10:00")
        processor().process(batch(*setup.mapIndexed { i, text -> event("setup$i", text, time = clock - 20 + i) }.toTypedArray()))
        val gate: suspend () -> Boolean = { db.dao().appointments().first().isEmpty() }
        processor(gate).process(batch(event("snapshot-confirm", "confirmar")))
        assertTrue(db.dao().appointments().first().isEmpty())
        assertEquals("REVIEW", db.dao().conversation(chat)?.step)
        assertNull(db.dao().outboxMessage("reply:snapshot-confirm"))
        assertEquals(SendResult.Sent, processor().process(batch(event("snapshot-confirm", "confirmar"))))
        assertEquals(1, db.dao().appointments().first().size)
    }

    @Test fun `older batch cannot confirm after newer event advances watermark`() = runBlocking {
        val setup = listOf("oi", "cut", "barber", "16/09", "10:00")
        processor().process(batch(*setup.mapIndexed { i, text -> event("setup$i", text, time = clock - 20 + i) }.toTypedArray()))
        processor().process(batch(event("newer-invalid", "inválido", time = clock)))
        processor().process(batch(event("delayed-confirm", "confirmar", time = clock - 1)))
        assertTrue(db.dao().appointments().first().isEmpty())
        assertEquals("REVIEW", db.dao().conversation(chat)?.step)
    }

    @Test fun `human handoff within batch stays committed despite later inbound messages`() = runBlocking {
        processor().process(batch(event("human", "atendente", time = clock - 1), event("later-menu", "oi")))
        assertEquals("HUMAN", db.dao().conversation(chat)?.step)
        assertTrue(fake.sent.isEmpty())
        assertTrue(db.dao().pendingOutboxForConversation(chat).isEmpty())
        assertEquals(-1L, db.dao().insertEvent(InboundEventEntity("later-menu", clock)))
    }

    @Test fun `newly revealed own event pauses even when older than inbound watermark`() = runBlocking {
        processor().process(batch(event("newer-inbound", time = clock)))
        assertEquals(1, fake.sent.size)
        processor().process(batch(event("late-own", "manual", own = true, time = clock - 1), event("newer-inbound", time = clock)))
        assertTrue(bindings.get(chat)!!.paused)
        assertEquals(1, fake.sent.size)
    }
}
