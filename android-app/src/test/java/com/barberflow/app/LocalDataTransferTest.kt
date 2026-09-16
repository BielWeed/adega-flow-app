package com.barberflow.app

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.json.JSONArray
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
            assertEquals(db.openHelper.readableDatabase.version, json.getInt("databaseVersion"))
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

    @Test fun `restore roundtrip preserves historical bookings and is repeatable`() = withDatabase { db ->
        seedBackup(db)
        val transfer = LocalDataTransfer(db)
        val backup = transfer.exportJson()
        transfer.erase()
        repeat(2) { transfer.restoreJson(backup) }
        assertEquals(ServiceEntity("cut", "Corte", 30, 1990, false), db.dao().service("cut"))
        assertEquals(ClientEntity("client", "Pessoa fictícia", "+5511999999999"), db.dao().client("client"))
        assertEquals(ProfessionalEntity("barber", "Barbeiro", false), db.dao().professional("barber"))
        assertEquals(AppointmentEntity("booking", "client", "barber", "cut", 1000L, 2701000L, "CONFIRMED"), db.dao().appointment("booking"))
        assertEquals(1, db.dao().appointments().first().size)
        assertEquals(WorkingHoursEntity("hours", "barber", 1, 540, 1080), db.dao().workingHours().first().single())
        assertEquals(TimeBlockEntity("block", "barber", 5000, 8000, "Folga"), db.dao().timeBlocks().first().single())
    }

    @Test fun `restore accepts exported schema versions two three and four`() = withDatabase { db ->
        seedBackup(db)
        val backup = JSONObject(LocalDataTransfer(db).exportJson())
        for (version in 2..4) {
            backup.put("databaseVersion", version)
            if (version == 2) backup.getJSONObject("tables").remove("conversation_sessions")
            LocalDataTransfer(db).restoreJson(backup.toString())
            assertNotNull(db.dao().appointment("booking"))
        }
    }

    @Test fun `restore resets operational state and forces automation paused`() = withDatabase { db ->
        seedBackup(db)
        val dao = db.dao()
        dao.saveSettings(BotSettingsEntity(paused = false, timezone = "UTC"))
        dao.enqueue(OutboxEntity("reply", "chat", "Conteúdo fictício", "key"))
        dao.saveConversation(ConversationSessionEntity("chat", "client", "CONFIRM", "cut", "barber", null, null, false, 1, "key"))
        dao.insertEvent(InboundEventEntity("event", 1))
        dao.recordOperation(BookingOperationEntity("operation", "booking", 1000, 2701000))
        val backup = LocalDataTransfer(db).exportJson()
        LocalDataTransfer(db).restoreJson(backup)
        assertEquals(BotSettingsEntity(paused = true, timezone = "UTC"), dao.settingsValue())
        assertTrue(dao.outboxMessages().isEmpty())
        assertNull(dao.conversation("chat"))
        assertNull(dao.bookingOperation("operation"))
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM inbound_events").use {
            assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
        }
    }

    @Test fun `invalid JSON cannot erase existing data`() = withDatabase { db ->
        seedBackup(db)
        for (json in listOf("", "{", "[]", "{}", "null")) assertRejectedPreservingData(db, json)
        assertRejectedPreservingData(db, LocalDataTransfer(db).exportJson() + "garbage")
    }

    @Test fun `overlap and missing references are rejected before modifying database`() = withDatabase { db ->
        seedBackup(db)
        val original = LocalDataTransfer(db).exportJson()
        val overlap = JSONObject(original)
        val bookings = overlap.getJSONObject("tables").getJSONArray("appointments")
        bookings.put(JSONObject(bookings.getJSONObject(0).toString()).put("id", "second").put("startsAtEpochMs", 2000))
        assertRejectedPreservingData(db, overlap.toString())
        for (field in listOf("clientId", "professionalId", "serviceId")) {
            val missing = JSONObject(original)
            missing.getJSONObject("tables").getJSONArray("appointments").getJSONObject(0).put(field, "missing")
            assertRejectedPreservingData(db, missing.toString())
        }
    }

    @Test fun `adjacent and cancelled appointments may share an interval boundary`() = withDatabase { db ->
        seedBackup(db)
        val json = JSONObject(LocalDataTransfer(db).exportJson())
        val bookings = json.getJSONObject("tables").getJSONArray("appointments")
        bookings.put(JSONObject(bookings.getJSONObject(0).toString()).put("id", "adjacent").put("startsAtEpochMs", 2701000).put("endsAtEpochMs", 4501000))
        bookings.put(JSONObject(bookings.getJSONObject(0).toString()).put("id", "cancelled").put("status", "CANCELLED"))
        LocalDataTransfer(db).restoreJson(json.toString())
        assertEquals(3, db.dao().appointments().first().size)
    }

    @Test fun `duplicate ids wrong types invalid values and timezone are rejected`() = withDatabase { db ->
        seedBackup(db)
        val original = LocalDataTransfer(db).exportJson()
        val duplicate = JSONObject(original)
        val services = duplicate.getJSONObject("tables").getJSONArray("services")
        services.put(JSONObject(services.getJSONObject(0).toString()))
        assertRejectedPreservingData(db, duplicate.toString())
        val mutations = listOf<Triple<String, String, Any>>(
            Triple("services", "id", ""), Triple("services", "name", JSONObject.NULL),
            Triple("services", "durationMinutes", 0), Triple("services", "durationMinutes", 2147483648L),
            Triple("services", "priceCents", -1), Triple("services", "priceCents", "1990"),
            Triple("services", "priceCents", 19.9), Triple("professionals", "active", 2),
            Triple("clients", "phone", 123), Triple("working_hours", "dayOfWeek", 8),
            Triple("working_hours", "startMinute", 1080), Triple("time_blocks", "endsAtEpochMs", 5000),
            Triple("appointments", "endsAtEpochMs", 1000), Triple("appointments", "status", "UNKNOWN"),
            Triple("bot_settings", "timezone", "Not/AZone"), Triple("bot_settings", "singleton", 2)
        )
        for ((table, field, value) in mutations) {
            val changed = JSONObject(original)
            changed.getJSONObject("tables").getJSONArray(table).getJSONObject(0).put(field, value)
            assertRejectedPreservingData(db, changed.toString())
        }
    }

    @Test fun `size row limits unsupported schema and unknown tables reject safely`() = withDatabase { db ->
        seedBackup(db)
        val original = LocalDataTransfer(db).exportJson()
        val oversized = JSONObject(original)
        oversized.getJSONObject("tables").getJSONArray("clients").getJSONObject(0).put("phone", "á".repeat(3 * 1024 * 1024))
        assertRejectedPreservingData(db, oversized.toString())
        val many = JSONObject(original)
        val sessions = JSONArray()
        repeat(10001) { sessions.put(JSONObject()) }
        many.getJSONObject("tables").put("conversation_sessions", sessions)
        assertRejectedPreservingData(db, many.toString())
        assertRejectedPreservingData(db, JSONObject(original).put("databaseVersion", 99).toString())
        val unknown = JSONObject(original)
        unknown.getJSONObject("tables").put("clients; DROP TABLE services", JSONArray())
        assertRejectedPreservingData(db, unknown.toString())
    }

    @Test fun `insertion failure rolls back deletion and all partial inserts`() = withDatabase { db ->
        seedBackup(db)
        db.dao().saveSettings(BotSettingsEntity(paused = false))
        db.dao().enqueue(OutboxEntity("old", "chat", "Preservar", "old-key"))
        val backup = JSONObject(LocalDataTransfer(db).exportJson())
        backup.getJSONObject("tables").getJSONArray("clients").getJSONObject(0).put("name", "Rejected fixture")
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_restore BEFORE INSERT ON clients WHEN NEW.name='Rejected fixture' BEGIN SELECT RAISE(ABORT, 'restore fixture failure'); END")
        val failure = runCatching { LocalDataTransfer(db).restoreJson(backup.toString()) }.exceptionOrNull()
        assertTrue("The deliberate insertion failure must surface", failure is SQLiteConstraintException)
        assertEquals("Pessoa fictícia", db.dao().client("client")?.name)
        assertNotNull(db.dao().appointment("booking"))
        assertEquals(false, db.dao().settingsValue()?.paused)
        assertEquals("old", db.dao().outboxMessages().single().id)
    }

    @Test fun `restoring an empty catalog clears old data but remains paused`() = withDatabase { db ->
        val empty = LocalDataTransfer(db).exportJson()
        seedBackup(db)
        LocalDataTransfer(db).restoreJson(empty)
        assertTrue(db.dao().services().first().isEmpty())
        assertTrue(db.dao().appointments().first().isEmpty())
        assertEquals(BotSettingsEntity(paused = true), db.dao().settingsValue())
    }

    @Test fun `export report identifies a small restorable backup`() = withDatabase { db ->
        seedBackup(db)
        val report = LocalDataTransfer(db).exportReport()
        assertTrue(report.supportsRestore)
        LocalDataTransfer(db).restoreJson(report.json)
        assertEquals("Pessoa fictícia", db.dao().client("client")?.name)
        assertNotNull(db.dao().appointment("booking"))
    }

    @Test fun `export remains complete above restore record limit and counts all tables`() = withDatabase { db ->
        db.withTransaction {
            repeat(9999) { db.dao().saveClient(ClientEntity("client-$it", "Cliente fictício $it", "")) }
            db.dao().enqueue(OutboxEntity("reply", "chat", "Mensagem fictícia", "reply-key"))
        }
        assertTrue("Exactly 10000 exported rows remain within the limit", LocalDataTransfer(db).exportReport().supportsRestore)
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990))
        val report = LocalDataTransfer(db).exportReport()
        assertFalse("10001 rows across all tables exceed the restore limit", report.supportsRestore)
        val tables = JSONObject(report.json).getJSONObject("tables")
        assertEquals(9999, tables.getJSONArray("clients").length())
        assertEquals(1, tables.getJSONArray("services").length())
        assertEquals(1, tables.getJSONArray("outbox").length())
        assertEquals(9999, JSONObject(LocalDataTransfer(db).exportJson()).getJSONObject("tables").getJSONArray("clients").length())
    }

    @Test fun `export remains complete when UTF8 bytes exceed restore limit`() = withDatabase { db ->
        val phone = "á".repeat(512 * 1024)
        db.withTransaction {
            repeat(6) { db.dao().saveClient(ClientEntity("client-$it", "Cliente fictício $it", phone)) }
        }
        val report = LocalDataTransfer(db).exportReport()
        assertTrue(report.json.length < 5 * 1024 * 1024)
        assertTrue(report.json.toByteArray(Charsets.UTF_8).size > 5 * 1024 * 1024)
        assertFalse(report.supportsRestore)
        val clients = JSONObject(report.json).getJSONObject("tables").getJSONArray("clients")
        assertEquals(6, clients.length())
        assertEquals(phone, clients.getJSONObject(5).getString("phone"))
    }

    private fun withDatabase(block: suspend (AppDatabase) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AppDatabase::class.java).build()
        try { block(db) } finally { db.close() }
    }

    private suspend fun seedBackup(db: AppDatabase) {
        db.dao().saveService(ServiceEntity("cut", "Corte", 30, 1990, false))
        db.dao().saveProfessional(ProfessionalEntity("barber", "Barbeiro", false))
        db.dao().saveClient(ClientEntity("client", "Pessoa fictícia", "+5511999999999"))
        db.dao().saveWorkingHours(WorkingHoursEntity("hours", "barber", 1, 540, 1080))
        db.dao().saveTimeBlock(TimeBlockEntity("block", "barber", 5000, 8000, "Folga"))
        db.dao().insertAppointment(AppointmentEntity("booking", "client", "barber", "cut", 1000L, 2701000L, "CONFIRMED"))
        db.dao().saveSettings(BotSettingsEntity())
    }

    private suspend fun assertRejectedPreservingData(db: AppDatabase, json: String) {
        val before = JSONObject(LocalDataTransfer(db).exportJson()).getJSONObject("tables").toString()
        val failure = runCatching { LocalDataTransfer(db).restoreJson(json) }.exceptionOrNull()
        assertTrue("Expected input rejection", failure is IllegalArgumentException)
        assertEquals(before, JSONObject(LocalDataTransfer(db).exportJson()).getJSONObject("tables").toString())
    }
}
