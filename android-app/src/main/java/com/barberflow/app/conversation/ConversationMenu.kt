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
    fun lines(): String = items.mapIndexed { index, item -> "${MenuCopy.numberPrefix(index + 1)} ${item.label}" }.joinToString("\n")
    /** Próxima opção numérica livre para "Ver mais horários" (0 já é reservado para Menu principal). */
    fun moreOptionNumber(): Int? = if (hasMore) items.size + 1 else null
    fun isMoreChoice(text: String): Boolean = moreOptionNumber()?.let { text.trim().toIntOrNull() == it } == true
    /** Próxima opção numérica livre para "Horários anteriores" (logo depois de "Ver mais horários", se houver). */
    fun previousOptionNumber(): Int? = if (hasPrevious) items.size + (if (hasMore) 2 else 1) else null
    fun isPreviousChoice(text: String): Boolean = previousOptionNumber()?.let { text.trim().toIntOrNull() == it } == true
    /** Formata horários agrupados em Manhã (< 12:00), Tarde (12:00–17:59) e Noite (18:00+), omitindo grupos vazios. */
    fun timeLines(): String {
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
            if (morning.isNotEmpty()) add("${MenuCopy.MORNING_HEADER}\n${morning.joinToString("\n")}")
            if (afternoon.isNotEmpty()) add("${MenuCopy.AFTERNOON_HEADER}\n${afternoon.joinToString("\n")}")
            if (evening.isNotEmpty()) add("${MenuCopy.EVENING_HEADER}\n${evening.joinToString("\n")}")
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
