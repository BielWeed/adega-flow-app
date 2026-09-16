package com.barberflow.app

import com.barberflow.app.data.AppDatabase
import androidx.room.withTransaction
import android.database.Cursor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class LocalDataTransfer(private val db: AppDatabase) {
    /** Explicit export contains customer data; caller must use a user-selected destination. */
    suspend fun exportJson(): String = db.withTransaction {
        val tables = JSONObject()
        val names = listOf("services", "professionals", "clients", "working_hours", "time_blocks", "appointments", "bot_settings", "conversation_sessions", "outbox")
        for (name in names) {
            val rows = JSONArray()
            db.openHelper.readableDatabase.query("SELECT * FROM $name").use { cursor ->
                while (cursor.moveToNext()) {
                    val row = JSONObject()
                    cursor.columnNames.forEachIndexed { index, column ->
                        val value: Any = when (cursor.getType(index)) {
                            Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(index)
                            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(index)
                            else -> cursor.getString(index)
                        }
                        row.put(column, value)
                    }
                    rows.put(row)
                }
            }
            tables.put(name, rows)
        }
        JSONObject().put("application", "Barber Flow").put("databaseVersion", db.openHelper.readableDatabase.version)
            .put("exportedAt", java.time.Instant.now().toString()).put("tables", tables).toString(2)
    }

    suspend fun erase() = withContext(Dispatchers.IO) { db.clearAllTables() }
}
