package com.barberflow.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class LocalDataTransferTest {
    @Test fun `export includes exact money and client data and schema version`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        try {
            db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
            db.dao().saveClient(ClientEntity("client", "Pessoa fictícia", "+5511999999999"))
            val json = JSONObject(LocalDataTransfer(db).exportJson())
            assertEquals(2, json.getInt("databaseVersion"))
            assertEquals(1990L, json.getJSONObject("tables").getJSONArray("services").getJSONObject(0).getLong("priceCents"))
            assertEquals("Pessoa fictícia", json.getJSONObject("tables").getJSONArray("clients").getJSONObject(0).getString("name"))
            assertFalse(json.getJSONObject("tables").has("room_master_table"))
        } finally { db.close() }
    }

    @Test fun `erase removes local business data`() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        try {
            db.dao().saveClient(ClientEntity("client", "Pessoa fictícia", ""))
            LocalDataTransfer(db).erase()
            assertNull(db.dao().client("client"))
        } finally { db.close() }
    }
}
