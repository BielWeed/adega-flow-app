package com.barberflow.app.messaging

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.ProfessionalEntity
import com.barberflow.app.data.ServiceEntity
import com.barberflow.app.data.WorkingHoursEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class InboundConversationPortTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private val chat = "wa:" + "a".repeat(64)
    private val clock = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private val fake = FakeMessagingAdapter()

    private class FakeInboundEngine(
        private val handles: (MediaKind) -> Boolean = { false },
    ) : InboundConversationEngine {
        val turns = mutableListOf<InboundTurn>()

        override fun handlesMedia(kind: MediaKind): Boolean = handles(kind)

        override fun open(
            db: AppDatabase,
            isBlocked: suspend (conversationId: String) -> Boolean,
        ): InboundConversationCoordinator = object : InboundConversationCoordinator {
            override suspend fun process(
                turn: InboundTurn,
                preservePendingPrompt: Boolean,
            ): InboundTurnResult {
                // Same claim a real engine makes (contract in InboundConversationCoordinator).
                if (db.dao().insertEvent(InboundEventEntity(turn.eventId, turn.now)) == -1L) {
                    return InboundTurnResult(true, null, null, false)
                }
                turns += turn
                return InboundTurnResult(false, null, null, false)
            }
        }
    }

    private fun event(id: String, body: String = "oi", own: Boolean = false, time: Long = clock) =
        OperationalEvent(id, body, time, own)

    private fun processor(engine: InboundConversationEngine = AgendaInboundEngine) =
        OperationalMessageProcessor(db, fake, { true }, now = { clock }, conversationEngine = engine)

    private fun hasInboundEvent(eventKey: String): Boolean =
        db.openHelper.writableDatabase.query(
            SimpleSQLiteQuery("SELECT 1 FROM inbound_events WHERE eventKey = ? LIMIT 1", arrayOf<Any>(eventKey)),
        ).use { cursor -> cursor.moveToFirst() }

    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, "inbound-port-test.db").build()

    @Before fun setup() = runBlocking<Unit> {
        context.deleteDatabase("inbound-port-test.db")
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
        context.deleteDatabase("inbound-port-test.db")
    }

    @Test fun `default engine ignores media like before`() = runBlocking<Unit> {
        val batch = OperationalBatch(
            chat,
            OperationalIdentitySource.SHORTCUT,
            "Cliente",
            listOf(
                OperationalEvent(
                    "loc",
                    "📍 Localização",
                    clock,
                    false,
                    media = true,
                    mediaKind = MediaKind.LOCATION,
                ),
            ),
        )

        val result = OperationalMessageProcessor(db, fake, { true }, now = { clock }).process(batch)

        assertNull(result)
        assertNull(db.dao().conversation(chat))
        assertTrue(hasInboundEvent("loc"))
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `engine receives text turn with phone and kind`() = runBlocking<Unit> {
        val engine = FakeInboundEngine(handles = { false })
        val batch = OperationalBatch(
            chat,
            OperationalIdentitySource.SHORTCUT,
            "Cliente",
            listOf(event("t1", "oi")),
            detectedPhone = "5534999990000",
        )

        val result = processor(engine).process(batch)

        assertNull(result)
        assertEquals(1, engine.turns.size)
        val turn = engine.turns.single()
        assertEquals("t1", turn.eventId)
        assertEquals("oi", turn.body)
        assertEquals(MediaKind.TEXT, turn.mediaKind)
        assertEquals("5534999990000", turn.detectedPhone)
        assertEquals("client", turn.clientId)
        assertEquals(chat, turn.conversationId)
        assertEquals(clock, turn.now)
        assertEquals("", db.dao().client("client")!!.phone)
    }

    @Test fun `engine that handles location receives location turn`() = runBlocking<Unit> {
        val engine = FakeInboundEngine(handles = { it == MediaKind.LOCATION })
        val locationEvent = OperationalEvent(
            "loc",
            "📍 Localização",
            clock - 1,
            false,
            media = true,
            mediaKind = MediaKind.LOCATION,
        )
        val audioEvent = OperationalEvent(
            "aud",
            "🎤 Mensagem de voz",
            clock,
            false,
            media = true,
            mediaKind = MediaKind.AUDIO,
        )
        val batch = OperationalBatch(
            chat,
            OperationalIdentitySource.SHORTCUT,
            "Cliente",
            listOf(locationEvent, audioEvent),
        )

        val result = processor(engine).process(batch)

        assertNull(result)
        assertEquals(1, engine.turns.size)
        val turn = engine.turns.single()
        assertEquals("loc", turn.eventId)
        assertEquals("📍 Localização", turn.body)
        assertEquals(MediaKind.LOCATION, turn.mediaKind)
        assertEquals("client", turn.clientId)
        assertEquals(chat, turn.conversationId)
        assertTrue(hasInboundEvent("loc"))
        assertTrue(hasInboundEvent("aud"))
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `owner media still pauses whatever the engine handles`() = runBlocking<Unit> {
        val engine = FakeInboundEngine(handles = { true })
        val ownerMedia = OperationalEvent(
            "own-img",
            "📷 Foto",
            clock,
            true,
            media = true,
            mediaKind = MediaKind.IMAGE,
        )
        val batch = OperationalBatch(
            chat,
            OperationalIdentitySource.SHORTCUT,
            "Cliente",
            listOf(ownerMedia),
        )

        val result = processor(engine).process(batch)

        assertNull(result)
        assertTrue(bindings.get(chat)!!.paused)
        assertTrue(engine.turns.isEmpty())
        assertTrue(hasInboundEvent("own-img"))
        assertTrue(fake.sent.isEmpty())
    }
}
