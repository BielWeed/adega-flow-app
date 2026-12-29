package com.barberflow.app.data

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.LocalDataTransfer
import com.barberflow.app.testOrderEntity
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Migração aditiva Room 4 -> 5: 10 índices secundários em `outbox`, `messaging_bindings`, `clients`,
 * `conversation_sessions` e `orders`, mais rewrite sargável de `ClientesDao.clientsFromContacts()`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class IndexMigration4To5Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val name = "migration-indexes-4-5.db"

    private val expectedNewIndices = mapOf(
        "outbox" to setOf(
            "index_outbox_conversationId",
            "index_outbox_state_conversationId",
        ),
        "messaging_bindings" to setOf(
            "index_messaging_bindings_clientId_blocked",
            "index_messaging_bindings_lastSeenAt",
        ),
        "clients" to setOf(
            "index_clients_name",
            "index_clients_source",
        ),
        "conversation_sessions" to setOf(
            "index_conversation_sessions_updatedAt",
        ),
        "orders" to setOf(
            "index_orders_acceptedAt",
            "index_orders_deliveredAt",
            "index_orders_cancelledAt",
        ),
    )

    private fun schemaFile(version: Int): File {
        val relative = "schemas/com.barberflow.app.data.AppDatabase/$version.json"
        return File(relative).takeIf { it.isFile } ?: File("android-app/$relative")
    }

    @Before
    fun setUp() {
        context.deleteDatabase(name)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(name)
    }

    private fun createVersion4(): SupportSQLiteOpenHelper {
        val schema = JSONObject(schemaFile(4).readText(Charsets.UTF_8)).getJSONObject("database")
        assertEquals(4, schema.getInt("version"))
        val statements = ArrayList<String>()
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            statements += entity.getString("createSql").replace("\${TABLE_NAME}", table)
            val indices = entity.optJSONArray("indices")
            if (indices != null) {
                for (j in 0 until indices.length()) {
                    statements += indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table)
                }
            }
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) statements += setup.getString(i)

        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        statements.forEach(db::execSQL)
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        helper.writableDatabase
        return helper
    }

    private fun indexNames(db: SupportSQLiteDatabase, table: String): Set<String> {
        val names = mutableSetOf<String>()
        db.query("PRAGMA index_list(`$table`)").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) names += cursor.getString(nameIdx)
        }
        return names
    }

    private fun explainPlan(db: SupportSQLiteDatabase, sql: String): String {
        val lines = mutableListOf<String>()
        db.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
            while (cursor.moveToNext()) {
                val detail = cursor.getString(cursor.columnCount - 1)
                if (detail != null) lines += detail
            }
        }
        return lines.joinToString("\n")
    }

    private fun seedVersion4Data(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO clients (id, name, phone, source, nameConfirmed, createdAt) " +
                "VALUES ('c-puro', 'Carlos Mendes', '34993214455', 'contatos', 1, 10)",
        )
        db.execSQL(
            "INSERT INTO clients (id, name, phone, source, nameConfirmed, createdAt) " +
                "VALUES ('c-sep', 'Diego Costa', '34996547788', 'contatos' || char(8291) || 'Diego', 1, 20)",
        )
        db.execSQL(
            "INSERT INTO clients (id, name, phone, source, nameConfirmed, createdAt) " +
                "VALUES ('c-multi', 'Paulo Freitas', '34998761122', 'contatos' || char(8291) || 'Paulo' || char(8291) || 'P', 1, 30)",
        )
        db.execSQL(
            "INSERT INTO clients (id, name, phone, source, nameConfirmed, createdAt) " +
                "VALUES ('c-x', 'Rafael', '34997710045', 'contatosX', 1, 40)",
        )
        db.execSQL(
            "INSERT INTO clients (id, name, phone, source, nameConfirmed, createdAt) " +
                "VALUES ('c-upper', 'Rodrigo', '34992586610', 'Contatos', 1, 50)",
        )
        db.execSQL(
            "INSERT INTO clients (id, name, phone, source, nameConfirmed, createdAt) " +
                "VALUES ('c-after', 'Zeca', '34991112233', 'contatos' || char(8292) || 'Z', 1, 60)",
        )
        db.execSQL(
            "INSERT INTO clients (id, name, phone, source, nameConfirmed, createdAt) " +
                "VALUES ('c-null', 'Ana', '34990001122', NULL, 1, 70)",
        )
        val chat1 = "wa:" + "1".repeat(64)
        val chat2 = "wa:" + "2".repeat(64)
        db.execSQL(
            "INSERT INTO messaging_bindings (conversationId, displayLabel, clientId, paused, lastSeenAt, automationSince, lastProcessedAt, blocked, invalidStreak, pausedAt) " +
                "VALUES ('$chat1', 'Carlos', 'c-puro', 0, 1000, 500, 900, 0, 0, 0)",
        )
        db.execSQL(
            "INSERT INTO messaging_bindings (conversationId, displayLabel, clientId, paused, lastSeenAt, automationSince, lastProcessedAt, blocked, invalidStreak, pausedAt) " +
                "VALUES ('$chat2', 'PreBlock', NULL, 1, 0, 0, 0, 1, 0, 0)",
        )
        db.execSQL(
            "INSERT INTO conversation_sessions (conversationId, clientId, step, updatedAt, orderKey) " +
                "VALUES ('$chat1', 'c-puro', 'MAIN_MENU', 2000, 'ok-1')",
        )
        db.execSQL(
            "INSERT INTO outbox (id, conversationId, body, deduplicationKey, state, attempts, nextAttemptAt) " +
                "VALUES ('o-1', '$chat1', 'Oi', 'confirm:1', 'PENDING', 0, 0)",
        )
        db.execSQL(
            "INSERT INTO outbox (id, conversationId, body, deduplicationKey, state, attempts, nextAttemptAt) " +
                "VALUES ('o-2', '$chat1', 'Enviada', 'reply:1', 'SENT', 1, 0)",
        )
        db.execSQL("INSERT INTO inbound_events (eventKey, receivedAt) VALUES ('ev-1', 1234)")
        db.execSQL(
            "INSERT INTO orders (id, orderNumber, clientId, conversationId, status, subtotalCents, depositTotalCents, deliveryFeeCents, totalCents, " +
                "paymentMethod, cashChangeForCents, pixPrepayRequired, neighborhoodId, neighborhoodName, deliveryAddress, deliveryReference, hasLocationPin, " +
                "customerNameSnapshot, customerPhoneSnapshot, isNewCustomer, containsAlcohol, age18ConfirmedAt, needsBottleExchange, estimatedDeliveryLabel, " +
                "createdAt, acceptedAt, dispatchedAt, deliveredAt, cancelledAt, cancelReason) " +
                "VALUES ('ord-1', 1, 'c-puro', '$chat1', 'DELIVERED', 1000, 0, 500, 1500, 'PIX', NULL, 0, NULL, 'Centro', 'Rua 1', '', 0, " +
                "'Carlos', '34993214455', 0, 0, NULL, 0, '30-45 min', 1000, 1100, 1200, 1300, NULL, NULL)",
        )
    }

    @Test
    fun `v4 migrates to the current version creating all 10 indexes and preserving every row`() = runBlocking {
        val v4 = createVersion4()
        val sqlite = v4.writableDatabase
        seedVersion4Data(sqlite)
        for ((table, expected) in expectedNewIndices) {
            val existing = indexNames(sqlite, table)
            for (idx in expected) {
                assertFalse("$idx não deve existir na v4", idx in existing)
            }
        }
        v4.close()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*AppMigrations.ALL)
            .build()
        try {
            val readable = db.openHelper.readableDatabase
            assertEquals(6, readable.version)
            for ((table, expected) in expectedNewIndices) {
                val actual = indexNames(readable, table)
                for (idx in expected) {
                    assertTrue("Índice esperado ausente em $table: $idx (encontrados=$actual)", idx in actual)
                }
            }
            // Índices pré-existentes preservados.
            assertTrue("index_outbox_deduplicationKey" in indexNames(readable, "outbox"))
            assertTrue("index_conversation_sessions_clientId" in indexNames(readable, "conversation_sessions"))
            assertTrue("index_orders_orderNumber" in indexNames(readable, "orders"))
            assertTrue("index_orders_status_createdAt" in indexNames(readable, "orders"))
            assertTrue("index_orders_createdAt" in indexNames(readable, "orders"))
            assertTrue("index_orders_clientId_createdAt" in indexNames(readable, "orders"))

            // Rewrite de clientsFromContacts mantém bordas U+2063 / U+2064 / contatosX / Contatos / NULL.
            assertEquals(
                listOf("c-puro", "c-sep", "c-multi"),
                db.clientesDao().clientsFromContacts().map { it.id },
            )
            assertEquals(1, db.dao().inboundEventCount("ev-1"))
            assertEquals(1, db.dao().inboundEventsByKeys(listOf("ev-1", "inexistente")).size)
            assertEquals(1, db.orders().order("ord-1")?.orderNumber)
            assertEquals(2, db.dao().outboxMessages().size)
            assertEquals(2, db.dao().allMessagingBindings().size)
            assertEquals(1, db.dao().allConversations().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun `running migration 4 to 5 twice is idempotent and preserves data`() {
        val v4 = createVersion4()
        val sqlite = v4.writableDatabase
        seedVersion4Data(sqlite)

        AppMigrations.MIGRATION_4_5.migrate(sqlite)
        AppMigrations.MIGRATION_4_5.migrate(sqlite)

        for ((table, expected) in expectedNewIndices) {
            val actual = indexNames(sqlite, table)
            for (idx in expected) {
                assertTrue("Índice ausente após segunda execução: $idx", idx in actual)
            }
        }
        val clientsCount = sqlite.query("SELECT COUNT(*) FROM clients").use {
            assertTrue(it.moveToFirst())
            it.getInt(0)
        }
        assertEquals(7, clientsCount)
        v4.close()
    }

    @Test
    fun `fresh install matches sealed 6 json identityHash and index_list`() {
        val schema = JSONObject(schemaFile(6).readText(Charsets.UTF_8)).getJSONObject("database")
        assertEquals(6, schema.getInt("version"))
        val expectedHash = schema.getString("identityHash")

        val fresh = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*AppMigrations.ALL)
            .allowMainThreadQueries()
            .build()
        try {
            val readable = fresh.openHelper.readableDatabase
            assertEquals(6, readable.version)
            val actualHash = readable.query("SELECT identity_hash FROM room_master_table WHERE id = 42").use {
                assertTrue(it.moveToFirst())
                it.getString(0)
            }
            assertEquals(expectedHash, actualHash)

            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val entity = entities.getJSONObject(i)
                val table = entity.getString("tableName")
                val declaredIndices = mutableSetOf<String>()
                val indices = entity.optJSONArray("indices")
                if (indices != null) {
                    for (j in 0 until indices.length()) {
                        declaredIndices += indices.getJSONObject(j).getString("name")
                    }
                }
                val actualIndices = indexNames(readable, table).filterNot { it.startsWith("sqlite_autoindex_") }.toSet()
                assertEquals("Índices divergem na tabela $table", declaredIndices, actualIndices)
            }
        } finally {
            fresh.close()
        }
    }

    @Test
    fun `explain query plan uses new indexes before and after analyze`() = runBlocking {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*AppMigrations.ALL)
            .allowMainThreadQueries()
            .build()
        try {
            val writable = db.openHelper.writableDatabase
            // Popula volume modesto para o otimizador preferir índices após ANALYZE.
            writable.beginTransaction()
            try {
                for (i in 1..200) {
                    val src = if (i <= 5) "contatos\u2063N$i" else "manual"
                    val chat = "wa:" + i.toString(16).padStart(64, '0')
                    db.dao().saveClient(ClientEntity("c-$i", "Cliente ${i.toString().padStart(3, '0')}", "3499999${i.toString().padStart(4, '0')}", source = src))
                    db.dao().saveMessagingBinding(MessagingBindingEntity(chat, "L$i", "c-$i", paused = false, lastSeenAt = i.toLong(), blocked = false))
                    db.dao().saveConversation(ConversationSessionEntity(chat, "c-$i", "MAIN_MENU", i.toLong(), "ok-$i"))
                    db.dao().enqueue(OutboxEntity("out-$i", chat, "body", "k-$i", state = if (i % 10 == 0) "PENDING" else "SENT"))
                    db.orders().insertOrder(
                        testOrderEntity(
                            "ord-$i",
                            orderNumber = i,
                            clientId = "c-$i",
                            status = if (i % 5 == 0) "CANCELLED" else "DELIVERED",
                            createdAt = i.toLong(),
                        ).copy(
                            acceptedAt = i.toLong() + 10,
                            deliveredAt = if (i % 5 == 0) null else i.toLong() + 20,
                            cancelledAt = if (i % 5 == 0) i.toLong() + 30 else null,
                        ),
                    )
                }
                writable.setTransactionSuccessful()
            } finally {
                writable.endTransaction()
            }

            val queries = listOf(
                Triple(
                    "clientsFromContacts",
                    "SELECT * FROM clients WHERE source = 'contatos' OR (source >= 'contatos' || char(8291) AND source < 'contatos' || char(8292)) ORDER BY name, id",
                    listOf("index_clients_source"),
                ),
                Triple(
                    "ordersSinceFlow",
                    "SELECT * FROM orders WHERE createdAt >= 190 OR acceptedAt >= 190 OR deliveredAt >= 190 OR cancelledAt >= 190 ORDER BY createdAt DESC, orderNumber DESC",
                    listOf("index_orders_createdAt"),
                ),
                Triple(
                    "ordersByAcceptedAt",
                    "SELECT * FROM orders WHERE acceptedAt >= 190",
                    listOf("index_orders_acceptedAt"),
                ),
                Triple(
                    "ordersByDeliveredAt",
                    "SELECT * FROM orders WHERE deliveredAt >= 190",
                    listOf("index_orders_deliveredAt"),
                ),
                Triple(
                    "ordersByCancelledAt",
                    "SELECT * FROM orders WHERE cancelledAt >= 190",
                    listOf("index_orders_cancelledAt"),
                ),
                Triple(
                    "outboxForConversation",
                    "SELECT * FROM outbox WHERE conversationId='wa:${"1".padStart(64, '0')}' ORDER BY rowid DESC LIMIT 20",
                    listOf("index_outbox_conversationId"),
                ),
                Triple(
                    "pendingOutboxForConversation",
                    "SELECT * FROM outbox WHERE conversationId='wa:${"1".padStart(64, '0')}' AND state='PENDING' ORDER BY rowid LIMIT 100",
                    listOf("index_outbox_state_conversationId"),
                ),
                Triple(
                    "bindingsForClient",
                    "SELECT * FROM messaging_bindings WHERE clientId='c-1' AND blocked = 0",
                    listOf("index_messaging_bindings_clientId_blocked"),
                ),
                Triple(
                    "messagingBindings",
                    "SELECT * FROM messaging_bindings ORDER BY lastSeenAt DESC",
                    listOf("index_messaging_bindings_lastSeenAt"),
                ),
                Triple(
                    "clients",
                    "SELECT * FROM clients ORDER BY name",
                    listOf("index_clients_name"),
                ),
                Triple(
                    "conversations",
                    "SELECT * FROM conversation_sessions ORDER BY updatedAt DESC",
                    listOf("index_conversation_sessions_updatedAt"),
                ),
            )

            for (phase in listOf("before ANALYZE", "after ANALYZE")) {
                if (phase == "after ANALYZE") {
                    writable.execSQL("ANALYZE")
                }
                for ((label, sql, expectedIdxList) in queries) {
                    val plan = explainPlan(writable, sql)
                    for (idx in expectedIdxList) {
                        assertTrue(
                            "$label ($phase) deve usar $idx; plano:\n$plan",
                            plan.contains(idx),
                        )
                    }
                }
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `backup export erase restore works cleanly on the current schema`() = runBlocking {
        val db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(*AppMigrations.ALL)
            .build()
        try {
            val chat = "wa:" + "a".repeat(64)
            db.dao().saveClient(ClientEntity("c-1", "Maria", "34999990001", source = "contatos\u2063Maria"))
            db.dao().saveMessagingBinding(MessagingBindingEntity(chat, "Maria", "c-1", paused = false, lastSeenAt = 100L))
            db.dao().saveConversation(ConversationSessionEntity(chat, "c-1", "MAIN_MENU", 200L, "ok-1"))
            db.orders().insertOrder(testOrderEntity("o-1", orderNumber = 1, clientId = "c-1", status = "DELIVERED", createdAt = 300L))

            val transfer = LocalDataTransfer(db)
            val json = transfer.exportJson()
            transfer.erase()
            assertTrue(db.clientesDao().clientsFromContacts().isEmpty())
            assertNotNull(transfer.restoreJson(json))

            assertEquals(6, db.openHelper.readableDatabase.version)
            assertEquals(listOf("c-1"), db.clientesDao().clientsFromContacts().map { it.id })
            assertEquals(1, db.orders().order("o-1")?.orderNumber)
            // Sessões em andamento (`conversation_sessions`) são estado efêmero e são limpas na restauração.
            assertNull(db.dao().conversation(chat))
            assertEquals(chat, db.dao().bindingsForClient("c-1").single().conversationId)
        } finally {
            db.close()
        }
    }
}
