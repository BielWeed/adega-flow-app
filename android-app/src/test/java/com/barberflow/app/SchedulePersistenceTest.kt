package com.barberflow.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SchedulePersistenceTest {
    @Test fun batchConflictDoesNotPartiallySaveEarlierDays() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        try {
            db.dao().saveProfessional(ProfessionalEntity("p","Barbeiro"))
            db.dao().saveWorkingHours(WorkingHoursEntity("old","p",5,540,1080))
            try { saveScheduleDraft(db,"p",ScheduleDraft(setOf(1,5),540,1080,720,780)); fail("Expected overlap") }
            catch (_: IllegalArgumentException) { }
            assertEquals(listOf("old"),db.dao().workingHours().first().map { it.id })
        } finally { db.close() }
    }
    @Test fun editPreservesSiblingsAndSavesSplitAtomically() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        try {
            db.dao().saveProfessional(ProfessionalEntity("p","Barbeiro"))
            db.dao().saveWorkingHours(WorkingHoursEntity("old","p",1,540,1080))
            db.dao().saveWorkingHours(WorkingHoursEntity("sibling","p",2,540,1080))
            saveScheduleDraft(db,"p",ScheduleDraft(setOf(1),540,1080,720,780),"old")
            val rows=db.dao().workingHours().first()
            assertEquals(3,rows.size)
            assertTrue(rows.any { it.id=="sibling" })
            assertFalse(rows.any { it.id=="old" })
        } finally { db.close() }
    }
}
