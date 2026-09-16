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
class DemoDataTest {
    @Test fun `demo creates labeled isolated records once and preserves existing business`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        try {
            db.dao().saveClient(ClientEntity("real", "Cliente existente", ""))
            assertTrue(DemoData.create(db))
            assertFalse(DemoData.create(db))
            assertEquals(2, db.dao().clients().first().size)
            assertEquals("Cliente existente", db.dao().client("real")!!.name)
            assertTrue(db.dao().professional("demo-professional")!!.name.contains("DEMONSTRAÇÃO"))
            assertEquals(7, db.dao().workingHours().first().size)
        } finally { db.close() }
    }
}
