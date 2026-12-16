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
) {
    fun lines(): String = items.mapIndexed { index, item -> "${MenuCopy.numberPrefix(index + 1)} ${item.label}" }.joinToString("\n")
    fun choice(text: String): MenuChoice? = text.trim().toIntOrNull()?.let { if (it > 0) items.getOrNull(it - 1) else null }
    fun entity(id: String, now: Long): ConversationMenuEntity {
        val json = JSONObject().put("items", JSONArray().also { array -> items.forEach { array.put(it.json()) } })
        service?.let { json.put("service", it.json()) }
        professional?.let { json.put("professional", it.json()) }
        target?.let { json.put("target", it.json()) }
        return ConversationMenuEntity(id, kind, json.toString(), now)
    }
    companion object {
        fun read(value: ConversationMenuEntity?): MenuSnapshot? {
            if (value == null) return null
            return try {
                val json = JSONObject(value.itemsJson)
                val items = json.getJSONArray("items")
                MenuSnapshot(value.kind, (0 until items.length()).map { MenuChoice.read(items.getJSONObject(it)) },
                    json.optJSONObject("service")?.let(MenuChoice::read), json.optJSONObject("professional")?.let(MenuChoice::read),
                    json.optJSONObject("target")?.let(MenuChoice::read))
            } catch (_: JSONException) { null }
        }
    }
}
