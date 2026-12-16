package com.barberflow.app

import com.barberflow.app.data.*
import androidx.room.withTransaction
import android.database.Cursor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import org.json.JSONTokener
import java.time.Instant
import java.time.ZoneId

class LocalDataTransfer(private val db: AppDatabase) {
    companion object {
        const val MAX_RESTORE_BYTES = 5 * 1024 * 1024
        const val MAX_RESTORE_RECORDS = 10_000
        private val WA_CONVERSATION_ID = Regex("wa:[0-9a-f]{64}")
    }

    /** Size/record eligibility only; restore still validates row contents before changing any data. */
    data class ExportReport(val json: String, val supportsRestore: Boolean)

    /** Explicit export contains customer data; caller must use a user-selected destination. */
    suspend fun exportJson(): String = exportReport().json

    /** Exports all data even when the report must warn that restoration limits are exceeded. */
    suspend fun exportReport(): ExportReport = db.withTransaction {
        val tables = JSONObject()
        var recordCount = 0L
        val names = listOf("services", "professionals", "clients", "working_hours", "time_blocks", "appointments", "bot_settings", "conversation_sessions", "outbox", "messaging_bindings", "conversation_preferences", "conversation_metrics", "reminders", "local_audit_events", "conversation_menus", "message_templates")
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
            recordCount += rows.length()
        }
        val json = JSONObject().put("application", "Barber Flow").put("databaseVersion", db.openHelper.readableDatabase.version)
            .put("exportedAt", java.time.Instant.now().toString()).put("tables", tables).toString(2)
        ExportReport(json, supportsRestore = recordCount <= MAX_RESTORE_RECORDS &&
            json.length <= MAX_RESTORE_BYTES && json.toByteArray(Charsets.UTF_8).size <= MAX_RESTORE_BYTES)
    }

    /** Replaces business data atomically. Runtime delivery state is never replayed from a backup. */
    suspend fun restoreJson(json: String) = withContext(Dispatchers.IO) {
        require(json.length <= MAX_RESTORE_BYTES && json.toByteArray(Charsets.UTF_8).size <= MAX_RESTORE_BYTES) { "Backup exceeds 5 MiB" }
        val root = try {
            val parser = JSONTokener(json)
            val document = parser.nextValue() as? JSONObject ?: throw IllegalArgumentException("Invalid backup document")
            require(parser.nextClean() == '\u0000') { "Unexpected content after backup" }
            document
        } catch (_: JSONException) { throw IllegalArgumentException("Invalid backup document") }
        require(root.text("application") == "Barber Flow") { "Wrong backup application" }
        require(root.integer("databaseVersion") in 2L..11L) { "Unsupported backup version" }
        try { Instant.parse(root.text("exportedAt")) }
        catch (_: java.time.DateTimeException) { throw IllegalArgumentException("Invalid export timestamp") }
        val tables = root.opt("tables") as? JSONObject ?: throw IllegalArgumentException("Missing backup tables")
        val requiredTables = setOf("services", "professionals", "clients", "working_hours", "time_blocks", "appointments", "bot_settings")
        val allowedTables = requiredTables + setOf("conversation_sessions", "outbox", "messaging_bindings", "conversation_preferences", "conversation_metrics", "reminders", "local_audit_events", "conversation_menus", "message_templates")
        val names = tables.keys().asSequence().toSet()
        require(names.containsAll(requiredTables) && allowedTables.containsAll(names)) { "Invalid backup tables" }
        var count = 0
        for (name in names) {
            val rows = tables.opt(name) as? JSONArray ?: throw IllegalArgumentException("Invalid backup table")
            count += rows.length()
            require(count <= MAX_RESTORE_RECORDS) { "Backup exceeds 10000 records" }
        }
        fun rows(name: String): List<JSONObject> {
            val values = tables.opt(name) as JSONArray
            return (0 until values.length()).map { values.opt(it) as? JSONObject ?: throw IllegalArgumentException("Invalid backup row") }
        }
        val services = rows("services").map { ServiceEntity(it.text("id"), it.text("name"), it.intValue("durationMinutes"), it.integer("priceCents"), it.flag("active")) }
        val professionals = rows("professionals").map { ProfessionalEntity(it.text("id"), it.text("name"), it.flag("active")) }
        val clients = rows("clients").map {
            val rawSource = it.opt("source")
            val source = when {
                rawSource == null || rawSource == JSONObject.NULL -> null
                rawSource is String -> rawSource.takeIf { value -> value.isNotBlank() }
                else -> throw IllegalArgumentException("Invalid text field: source")
            }
            val nameConfirmed = if (it.has("nameConfirmed") && !it.isNull("nameConfirmed")) it.flag("nameConfirmed") else true
            ClientEntity(it.text("id"), it.text("name"), it.text("phone", allowBlank = true), source, nameConfirmed)
        }
        val hours = rows("working_hours").map { WorkingHoursEntity(it.text("id"), it.text("professionalId"), it.intValue("dayOfWeek"), it.intValue("startMinute"), it.intValue("endMinute")) }
        val blocks = rows("time_blocks").map { TimeBlockEntity(it.text("id"), it.text("professionalId"), it.integer("startsAtEpochMs"), it.integer("endsAtEpochMs"), it.text("reason", allowBlank = true)) }
        val appointments = rows("appointments").map { AppointmentEntity(it.text("id"), it.text("clientId"), it.text("professionalId"), it.text("serviceId"), it.integer("startsAtEpochMs"), it.integer("endsAtEpochMs"), it.text("status")) }
        val settingsRows = rows("bot_settings")
        require(settingsRows.size <= 1) { "Duplicate bot settings" }
        val settings = settingsRows.singleOrNull()?.let {
            require(it.integer("singleton") == 1L) { "Invalid settings identity" }
            it.flag("paused") // Validate the stored value even though restored automation always stays paused.
            val timezone = it.text("timezone")
            try { ZoneId.of(timezone) }
            catch (_: java.time.DateTimeException) { throw IllegalArgumentException("Invalid business timezone") }
            BotSettingsEntity(paused = true, timezone = timezone)
        } ?: BotSettingsEntity(paused = true)

        val serviceIds = uniqueIds(services.map { it.id })
        val professionalIds = uniqueIds(professionals.map { it.id })
        val clientIds = uniqueIds(clients.map { it.id })
        uniqueIds(hours.map { it.id })
        uniqueIds(blocks.map { it.id })
        uniqueIds(appointments.map { it.id })
        require(hours.all { it.professionalId in professionalIds } && blocks.all { it.professionalId in professionalIds }) { "Missing professional reference" }
        for (appointment in appointments) {
            require(appointment.clientId in clientIds && appointment.professionalId in professionalIds && appointment.serviceId in serviceIds) { "Missing appointment reference" }
            require(appointment.endsAtEpochMs > appointment.startsAtEpochMs) { "Invalid appointment interval" }
            require(appointment.status in setOf("CONFIRMED", "CANCELLED")) { "Invalid appointment status" }
        }
        appointments.filter { it.status == "CONFIRMED" }.groupBy { it.professionalId }.values.forEach { bookings ->
            val sorted = bookings.sortedBy { it.startsAtEpochMs }
            require(sorted.zipWithNext().all { (first, second) -> first.endsAtEpochMs <= second.startsAtEpochMs }) { "Overlapping confirmed appointments" }
        }
        val now = Instant.now().toEpochMilli()
        val bindingRows = if (tables.has("messaging_bindings")) rows("messaging_bindings") else emptyList()
        uniqueIds(bindingRows.map { it.text("conversationId") })
        val bindings = bindingRows.mapNotNull {
            val conversationId = it.text("conversationId")
            if (!WA_CONVERSATION_ID.matches(conversationId)) return@mapNotNull null
            val displayLabel = it.text("displayLabel", allowBlank = true).take(120)
            val rawClientId = it.opt("clientId")
            val rawClient = when {
                rawClientId == null || rawClientId == JSONObject.NULL -> null
                rawClientId is String -> rawClientId.takeIf { value -> value.isNotBlank() }
                else -> throw IllegalArgumentException("Invalid text field: clientId")
            }
            if (it.has("paused") && !it.isNull("paused")) it.flag("paused")
            val blocked = if (it.has("blocked") && !it.isNull("blocked")) it.flag("blocked") else false
            val lastSeenAt = if (it.has("lastSeenAt") && !it.isNull("lastSeenAt")) it.integer("lastSeenAt").coerceAtLeast(0L) else 0L
            val savedAutomationSince = if (it.has("automationSince") && !it.isNull("automationSince")) it.integer("automationSince").coerceAtLeast(0L) else 0L
            if (it.has("lastProcessedAt") && !it.isNull("lastProcessedAt")) it.integer("lastProcessedAt")
            if (it.has("invalidStreak") && !it.isNull("invalidStreak")) it.intValue("invalidStreak")
            val resolvedClientId = rawClient?.takeIf { id -> id in clientIds }
            if (!blocked && resolvedClientId == null) return@mapNotNull null
            MessagingBindingEntity(
                conversationId = conversationId,
                displayLabel = displayLabel,
                clientId = resolvedClientId,
                paused = true,
                lastSeenAt = lastSeenAt,
                automationSince = maxOf(savedAutomationSince, now),
                lastProcessedAt = 0L,
                blocked = blocked,
                invalidStreak = 0,
            )
        }
        val preferenceRows = if (tables.has("conversation_preferences")) rows("conversation_preferences") else emptyList()
        require(preferenceRows.size <= 1) { "Duplicate conversation preferences" }
        val defaultPreferences = ConversationPreferencesEntity()
        val preferences = preferenceRows.singleOrNull()?.let {
            require(it.integer("singleton") == 1L) { "Invalid conversation preferences identity" }
            ConversationPreferencesEntity(
                singleton = 1,
                timeoutMinutes = if (it.has("timeoutMinutes") && !it.isNull("timeoutMinutes")) it.intValue("timeoutMinutes") else defaultPreferences.timeoutMinutes,
                greeting = if (it.has("greeting") && !it.isNull("greeting")) it.text("greeting") else defaultPreferences.greeting,
                invalidInput = if (it.has("invalidInput") && !it.isNull("invalidInput")) it.text("invalidInput") else defaultPreferences.invalidInput,
                metricsConsent = if (it.has("metricsConsent") && !it.isNull("metricsConsent")) it.flag("metricsConsent") else defaultPreferences.metricsConsent,
                menusOnly = if (it.has("menusOnly") && !it.isNull("menusOnly")) it.flag("menusOnly") else defaultPreferences.menusOnly,
                stylePresetId = if (it.has("stylePresetId") && !it.isNull("stylePresetId")) it.text("stylePresetId") else defaultPreferences.stylePresetId,
                styleEmojis = if (it.has("styleEmojis") && !it.isNull("styleEmojis")) it.flag("styleEmojis") else defaultPreferences.styleEmojis,
                styleFormal = if (it.has("styleFormal") && !it.isNull("styleFormal")) it.flag("styleFormal") else defaultPreferences.styleFormal,
                styleConcise = if (it.has("styleConcise") && !it.isNull("styleConcise")) it.flag("styleConcise") else defaultPreferences.styleConcise,
                frameStyle = if (it.has("frameStyle") && !it.isNull("frameStyle")) it.text("frameStyle") else defaultPreferences.frameStyle,
                frameTitle = if (it.has("frameTitle") && !it.isNull("frameTitle")) it.text("frameTitle", allowBlank = true) else defaultPreferences.frameTitle,
            )
        }
        val metricRows = if (tables.has("conversation_metrics")) rows("conversation_metrics") else emptyList()
        uniqueIds(metricRows.map { it.text("source") })
        // Counter rows are validated so a malformed backup is rejected as a whole, but never imported:
        // metrics consent is an act on this device (LGPD) and is not restored from a file, so neither are
        // the counters it guards. Legacy greeting/invalidInput texts are unused by the robot and stay default.
        metricRows.forEach {
            when (val source = it.text("source")) {
                "simulator", "operational" -> ConversationMetricsEntity(
                    source = source,
                    started = it.integer("started"),
                    completed = it.integer("completed"),
                    failed = it.integer("failed"),
                    human = it.integer("human"),
                )
                else -> throw IllegalArgumentException("Invalid conversation metrics source")
            }
        }
        val restoredPreferences = preferences?.copy(
            metricsConsent = false,
            greeting = defaultPreferences.greeting,
            invalidInput = defaultPreferences.invalidInput,
        )

        db.withTransaction {
            // Table identifiers are fixed in code; no SQL is ever assembled from backup keys.
            for (name in listOf("conversation_menus", "message_templates", "reminders", "local_audit_events", "conversation_metrics", "conversation_preferences", "messaging_bindings", "conversation_sessions", "outbox", "inbound_events", "booking_operations", "appointments", "working_hours", "time_blocks", "clients", "professionals", "services", "bot_settings")) {
                db.openHelper.writableDatabase.execSQL("DELETE FROM $name")
            }
            val dao = db.dao()
            services.forEach { dao.saveService(it) }
            professionals.forEach { dao.saveProfessional(it) }
            clients.forEach { dao.saveClient(it) }
            hours.forEach { dao.saveWorkingHours(it) }
            blocks.forEach { dao.saveTimeBlock(it) }
            // Historical intervals survive changes to service duration, active flags and working hours.
            appointments.forEach { dao.insertAppointment(it) }
            bindings.forEach { dao.saveMessagingBinding(it) }
            restoredPreferences?.let { dao.saveConversationPreferences(it) }
            dao.saveSettings(settings)
        }
    }

    private fun uniqueIds(ids: List<String>): Set<String> = ids.toSet().also {
        require(it.size == ids.size) { "Duplicate backup identity" }
    }

    private fun JSONObject.text(name: String, allowBlank: Boolean = false): String {
        val value = opt(name)
        require(value is String && (allowBlank || value.isNotBlank())) { "Invalid text field: $name" }
        return value
    }

    private fun JSONObject.integer(name: String): Long {
        val value = opt(name)
        require(value is Int || value is Long) { "Invalid integer field: $name" }
        return (value as Number).toLong()
    }

    private fun JSONObject.intValue(name: String): Int {
        val value = integer(name)
        require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "Integer out of range: $name" }
        return value.toInt()
    }

    private fun JSONObject.flag(name: String): Boolean {
        val value = opt(name)
        if (value is Boolean) return value
        val number = integer(name)
        require(number == 0L || number == 1L) { "Invalid boolean field: $name" }
        return number == 1L
    }

    suspend fun erase() = withContext(Dispatchers.IO) { db.clearAllTables() }
}
