package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
class BookingStoreTest {
    private lateinit var db: AppDatabase
    private lateinit var store: BookingStore
    private val begins = Instant.parse("2026-09-16T13:00:00Z").toEpochMilli()
    private val duration = 30 * 60_000L
    private fun booking(id: String = "a", start: Long = begins, end: Long = start + duration) =
        AppointmentEntity(id, "client", "barber", "cut", start, end, "CONFIRMED")

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        store = BookingStore(db)
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        db.dao().saveProfessional(ProfessionalEntity("barber", "João"))
        db.dao().saveClient(ClientEntity("client", "Maria", "+5511999999999"))
        db.dao().saveWorkingHours(WorkingHoursEntity("wed", "barber", 3, 9 * 60, 18 * 60))
    }
    @After fun tearDown() { db.close() }

    @Test fun `repeated reservation succeeds without another row`() = runBlocking {
        assertTrue(store.reserve(booking()))
        assertTrue(store.reserve(booking()))
        assertEquals(1, db.dao().overlapCount("barber", begins, begins + duration))
    }
    @Test fun `invalid interval rejected`() = runBlocking {
        assertFalse(store.reserve(booking(end = 500)))
    }
    @Test fun `concurrent overlaps allow only one reservation`() = runBlocking {
        val results = (1..12).map { async { store.reserve(booking(id = it.toString())) } }.awaitAll()
        assertEquals(1, results.count { it })
    }
    @Test fun `adjacent intervals are allowed`() = runBlocking {
        assertTrue(store.reserve(booking()))
        assertTrue(store.reserve(booking("b", begins + duration)))
    }
}
