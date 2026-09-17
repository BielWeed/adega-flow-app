package com.barberflow.app.conversation

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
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
class BookingActionsConversationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var coordinator: PersistentConversationCoordinator
    private val now = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private val minute = 60_000L
    private var event = 0
    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, "booking-actions.db").build()
    private fun booking(id: String = "mine", client: String = "client", start: Long = now + 60 * minute) =
        AppointmentEntity(id, client, "barber", "cut", start, start + 30 * minute, "CONFIRMED")
    private suspend fun send(text: String) = coordinator.process("event${event++}", "chat", "client", text, now)
    @Before fun setUp() = runBlocking {
        context.deleteDatabase("booking-actions.db")
        db = open()
        coordinator = PersistentConversationCoordinator(db)
        db.dao().saveSettings(BotSettingsEntity(paused = false))
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        db.dao().saveClient(ClientEntity("client", "Maria", ""))
        db.dao().saveClient(ClientEntity("other", "Outra pessoa", ""))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
        assertTrue(BookingStore(db).reserve(booking()))
    }
    @After fun tearDown() { db.close(); context.deleteDatabase("booking-actions.db") }

    @Test fun `appointments command lists only own future confirmed bookings`() = runBlocking {
        assertTrue(BookingStore(db).reserve(booking("foreign", "other", now + 120 * minute)))
        db.dao().insertAppointment(booking("past", start = now - 120 * minute))
        db.dao().insertAppointment(booking("cancelled", start = now + 240 * minute).copy(status = "CANCELLED"))
        val result = send("agendamentos")
        assertTrue(result.reply!!.contains("1 — Corte"))
        assertFalse(result.reply.contains("mine"))
        assertFalse(result.reply.contains("foreign"))
        assertFalse(result.reply.contains("past"))
        assertFalse(result.reply.contains("cancelled"))
    }
    @Test fun `cancellation requires explicit review and confirmation remains idempotent`() = runBlocking {
        assertEquals(Step.REVIEW, send("cancelar mine").session.step)
        assertEquals("CONFIRMED", db.dao().appointment("mine")!!.status)
        val confirmed = coordinator.process("cancel-confirm", "chat", "client", "confirmar", now)
        assertEquals(Step.COMPLETE, confirmed.session.step)
        assertEquals("mine", confirmed.bookingId)
        assertTrue(confirmed.reply!!.contains("cancelado", ignoreCase = true))
        assertEquals("CANCELLED", db.dao().appointment("mine")!!.status)
        assertTrue(coordinator.process("cancel-confirm", "chat", "client", "confirmar", now).duplicate)
        send("confirmar")
        assertEquals("CANCELLED", db.dao().appointment("mine")!!.status)
    }
    @Test fun `other client booking cannot be cancelled or rescheduled`() = runBlocking {
        assertTrue(BookingStore(db).reserve(booking("foreign", "other", now + 120 * minute)))
        assertNotEquals(Step.REVIEW, send("cancelar foreign").session.step)
        assertNotEquals(Step.DATE, send("reagendar foreign").session.step)
        send("confirmar")
        assertEquals("CONFIRMED", db.dao().appointment("foreign")!!.status)
        assertEquals(now + 120 * minute, db.dao().appointment("foreign")!!.startsAtEpochMs)
    }
    @Test fun `ownership is checked again when cancellation is confirmed`() = runBlocking {
        send("cancelar mine")
        db.dao().updateAppointment(db.dao().appointment("mine")!!.copy(clientId = "other"))
        assertNotEquals(Step.COMPLETE, send("confirmar").session.step)
        assertEquals("CONFIRMED", db.dao().appointment("mine")!!.status)
    }
    @Test fun `reschedule preserves original duration despite catalog change and restart`() = runBlocking {
        db.dao().saveService(ServiceEntity("cut", "Corte", 15, 1990))
        assertEquals(Step.DATE, send("reagendar mine").session.step)
        assertEquals(Step.TIME, send("16/09").session.step)
        assertEquals(Step.REVIEW, send("12:00").session.step)
        val operation = db.dao().conversation("chat")!!.bookingKey
        db.close()
        db = open()
        coordinator = PersistentConversationCoordinator(db)
        val result = coordinator.process("reschedule-confirm", "chat", "client", "confirmar", now)
        assertEquals(Step.COMPLETE, result.session.step)
        assertEquals("mine", result.bookingId)
        assertEquals(now + 180 * minute, db.dao().appointment("mine")!!.startsAtEpochMs)
        assertEquals(now + 210 * minute, db.dao().appointment("mine")!!.endsAtEpochMs)
        assertNotNull(db.dao().bookingOperation(operation))
        assertTrue(coordinator.process("reschedule-confirm", "chat", "client", "confirmar", now).duplicate)
    }
    @Test fun `reschedule conflict keeps original booking and returns to time selection`() = runBlocking {
        assertTrue(BookingStore(db).reserve(booking("occupied", "other", now + 180 * minute)))
        listOf("reagendar mine", "16/09", "12:00").forEach { send(it) }
        val result = send("confirmar")
        assertEquals(Step.TIME, result.session.step)
        assertEquals(now + 60 * minute, db.dao().appointment("mine")!!.startsAtEpochMs)
        assertFalse(result.reply!!.contains("confirmado", ignoreCase = true))
        send("13:00")
        assertEquals(Step.COMPLETE, send("confirmar").session.step)
        assertEquals(now + 240 * minute, db.dao().appointment("mine")!!.startsAtEpochMs)
    }
    @Test fun `unknown and incomplete action commands do not alter bookings`() = runBlocking {
        for (input in listOf("cancelar", "reagendar", "cancelar missing", "reagendar missing")) {
            assertNotEquals(Step.REVIEW, send(input).session.step)
        }
        assertEquals("CONFIRMED", db.dao().appointment("mine")!!.status)
        assertEquals(now + 60 * minute, db.dao().appointment("mine")!!.startsAtEpochMs)
    }
    @Test fun `delayed reschedule event replay cannot revert a newer manual change`() = runBlocking {
        listOf("reagendar mine", "16/09", "12:00").forEach { send(it) }
        assertEquals(Step.COMPLETE, coordinator.process("confirmed", "chat", "client", "confirmar", now).session.step)
        assertTrue(BookingStore(db).reschedule("mine", now + 240 * minute, now + 270 * minute, "manual-change"))
        assertTrue(coordinator.process("confirmed", "chat", "client", "confirmar", now).duplicate)
        assertEquals(now + 240 * minute, db.dao().appointment("mine")!!.startsAtEpochMs)
    }
    @Test fun `back keeps reschedule target while menu abandons action`() = runBlocking {
        listOf("reagendar mine", "16/09", "12:00").forEach { send(it) }
        assertEquals(Step.TIME, send("voltar").session.step)
        assertEquals(Step.DATE, send("voltar").session.step)
        assertEquals(Step.DATE, send("voltar").session.step)
        listOf("16/09", "13:00").forEach { send(it) }
        assertEquals(Step.COMPLETE, send("confirmar").session.step)
        assertEquals(now + 240 * minute, db.dao().appointment("mine")!!.startsAtEpochMs)
        send("cancelar mine")
        assertEquals(Step.SERVICE, send("menu").session.step)
        send("confirmar")
        assertEquals("CONFIRMED", db.dao().appointment("mine")!!.status)
    }
    @Test fun `failed action selection cannot leave previous cancellation armed`() = runBlocking {
        send("cancelar mine")
        send("cancelar missing")
        send("confirmar")
        assertEquals("CONFIRMED", db.dao().appointment("mine")!!.status)
    }
    @Test fun `failed outbox insertion rolls back cancellation and allows safe event retry`() = runBlocking {
        send("cancelar mine")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER fail_action_reply BEFORE INSERT ON outbox BEGIN SELECT RAISE(ABORT, 'test rollback'); END")
        try {
            coordinator.process("cancel-event", "chat", "client", "confirmar", now)
            fail("Expected rollback")
        } catch (_: android.database.sqlite.SQLiteException) { }
        assertEquals("CONFIRMED", db.dao().appointment("mine")!!.status)
        assertEquals("REVIEW", db.dao().conversation("chat")!!.step)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_action_reply")
        assertEquals(Step.COMPLETE, coordinator.process("cancel-event", "chat", "client", "confirmar", now).session.step)
    }
}
