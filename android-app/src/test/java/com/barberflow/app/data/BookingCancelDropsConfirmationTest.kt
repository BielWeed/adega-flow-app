package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A confirmation still waiting to go out must not describe a slot the barber already cancelled. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class BookingCancelDropsConfirmationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    private suspend fun state(id: String) = db.dao().outboxMessage(id)!!.state

    @Test(timeout = 30_000)
    fun `barber cancelling an appointment cancels only that client's pending confirmations`() = runBlocking {
        val dao = db.dao()
        dao.saveMessagingBinding(MessagingBindingEntity("wa:x", "X", "client-x", paused = false, lastSeenAt = 1))
        dao.saveMessagingBinding(MessagingBindingEntity("wa:y", "Y", "client-y", paused = false, lastSeenAt = 1))
        dao.insertAppointment(AppointmentEntity("a1", "client-x", "p1", "s1", 1_000, 2_000, "CONFIRMED"))
        dao.enqueue(OutboxEntity("reply:x-confirm", "wa:x", "✅ Horário confirmado", "confirm:x-confirm"))
        dao.enqueue(OutboxEntity("reply:x-menu", "wa:x", "menu", "reply:x-menu"))
        dao.enqueue(OutboxEntity("reply:y-confirm", "wa:y", "✅ Horário confirmado", "confirm:y-confirm"))

        assertTrue(BookingStore(db).cancel("a1"))

        assertEquals("CANCELLED", state("reply:x-confirm"))
        assertEquals("PENDING", state("reply:x-menu"))
        assertEquals("PENDING", state("reply:y-confirm"))
    }

    @Test(timeout = 30_000)
    fun `already sent confirmation is left untouched`() = runBlocking {
        val dao = db.dao()
        dao.saveMessagingBinding(MessagingBindingEntity("wa:x", "X", "client-x", paused = false, lastSeenAt = 1))
        dao.insertAppointment(AppointmentEntity("a1", "client-x", "p1", "s1", 1_000, 2_000, "CONFIRMED"))
        dao.enqueue(OutboxEntity("reply:x-confirm", "wa:x", "✅ Horário confirmado", "confirm:x-confirm", state = "SENT"))

        assertTrue(BookingStore(db).cancel("a1"))

        assertEquals("SENT", state("reply:x-confirm"))
    }
}
