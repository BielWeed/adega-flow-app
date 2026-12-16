package com.barberflow.app.conversation

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

@Entity(tableName = "conversation_menus")
data class ConversationMenuEntity(@PrimaryKey val conversationId: String, val kind: String, val itemsJson: String, val createdAt: Long)

@Dao
interface ConversationMenuDao {
    @Query("SELECT * FROM conversation_menus WHERE conversationId=:id") suspend fun get(id: String): ConversationMenuEntity?
    @Upsert suspend fun save(value: ConversationMenuEntity)
    @Query("DELETE FROM conversation_menus WHERE conversationId=:id") suspend fun delete(id: String)
}

/** The number is the position in this committed snapshot, never in a newly queried catalog. */
internal data class MenuChoice(val id: String, val label: String, val revision: String) {
    fun json(): JSONObject = JSONObject().put("id", id).put("label", label).put("revision", revision)
    companion object {
        fun read(value: JSONObject) = MenuChoice(value.getString("id"), value.getString("label"), value.getString("revision"))
    }
}

internal data class MenuSnapshot(
    val kind: String,
    val items: List<MenuChoice> = emptyList(),
    val service: MenuChoice? = null,
    val professional: MenuChoice? = null,
    val target: MenuChoice? = null,
    val page: Int = 0,
    val hasMore: Boolean = false,
    val hasPrevious: Boolean = false,
) {
    fun lines(): String {
        val optionLines = items.mapIndexed { index, item -> "${MenuCopy.numberPrefix(index + 1)} ${item.label}" }.joinToString("\n")
        val navigation = buildList {
            moreOptionNumber()?.let { add("${MenuCopy.numberPrefix(it)} ${MenuCopy.MORE_OPTIONS_LABEL}") }
            previousOptionNumber()?.let { add("${MenuCopy.numberPrefix(it)} ${MenuCopy.PREVIOUS_OPTIONS_LABEL}") }
        }.joinToString("\n")
        return joinBlocks(optionLines, navigation)
    }
    /** Next free option number for "Ver mais" (0 is reserved for the main menu). */
    fun moreOptionNumber(): Int? = if (hasMore) items.size + 1 else null
    fun isMoreChoice(text: String): Boolean = moreOptionNumber()?.let { text.trim().toIntOrNull() == it } == true
    /** Next free option number for "Anteriores" (immediately after "Ver mais", if present). */
    fun previousOptionNumber(): Int? = if (hasPrevious) items.size + (if (hasMore) 2 else 1) else null
    fun isPreviousChoice(text: String): Boolean = previousOptionNumber()?.let { text.trim().toIntOrNull() == it } == true
    /** Formats time slots grouped into Manhã (< 12:00), Tarde (12:00–17:59) and Noite (18:00+), omitting empty groups. */
    fun timeLines(withEmojis: Boolean = true): String {
        val morning = mutableListOf<String>()
        val afternoon = mutableListOf<String>()
        val evening = mutableListOf<String>()
        items.forEachIndexed { index, item ->
            val line = "${MenuCopy.numberPrefix(index + 1)} ${item.label}"
            val hour = item.id.substringBefore(":").toIntOrNull()
            when {
                hour == null || hour < 12 -> morning += line
                hour < 18 -> afternoon += line
                else -> evening += line
            }
        }
        val navigation = buildList {
            moreOptionNumber()?.let { add("${MenuCopy.numberPrefix(it)} ${MenuCopy.MORE_TIMES_LABEL}") }
            previousOptionNumber()?.let { add("${MenuCopy.numberPrefix(it)} ${MenuCopy.PREVIOUS_TIMES_LABEL}") }
        }
        val sections = buildList {
            if (morning.isNotEmpty()) add("${MenuCopy.morningHeader(withEmojis)}\n${morning.joinToString("\n")}")
            if (afternoon.isNotEmpty()) add("${MenuCopy.afternoonHeader(withEmojis)}\n${afternoon.joinToString("\n")}")
            if (evening.isNotEmpty()) add("${MenuCopy.eveningHeader(withEmojis)}\n${evening.joinToString("\n")}")
            if (navigation.isNotEmpty()) add(navigation.joinToString("\n"))
        }
        return sections.joinToString("\n\n")
    }
    fun choice(text: String): MenuChoice? = text.trim().toIntOrNull()?.let { if (it > 0) items.getOrNull(it - 1) else null }
    fun entity(id: String, now: Long): ConversationMenuEntity {
        val json = JSONObject().put("items", JSONArray().also { array -> items.forEach { array.put(it.json()) } })
        service?.let { json.put("service", it.json()) }
        professional?.let { json.put("professional", it.json()) }
        target?.let { json.put("target", it.json()) }
        if (kind == "TIME" || page > 0) json.put("page", page)
        if (hasMore) json.put("hasMore", true)
        if (hasPrevious) json.put("hasPrevious", true)
        return ConversationMenuEntity(id, kind, json.toString(), now)
    }
    companion object {
        fun read(value: ConversationMenuEntity?): MenuSnapshot? {
            if (value == null) return null
            return try {
                val json = JSONObject(value.itemsJson)
                val items = json.getJSONArray("items")
                MenuSnapshot(
                    value.kind,
                    (0 until items.length()).map { MenuChoice.read(items.getJSONObject(it)) },
                    json.optJSONObject("service")?.let(MenuChoice::read),
                    json.optJSONObject("professional")?.let(MenuChoice::read),
                    json.optJSONObject("target")?.let(MenuChoice::read),
                    json.optInt("page", 0).coerceAtLeast(0),
                    json.optBoolean("hasMore", false),
                    json.optBoolean("hasPrevious", false),
                )
            } catch (_: JSONException) { null }
        }
    }
}
