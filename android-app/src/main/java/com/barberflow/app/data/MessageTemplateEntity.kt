package com.barberflow.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "message_templates")
data class MessageTemplateEntity(@PrimaryKey val key: String, val body: String)

@Dao
interface MessageTemplateDao {
    @Query("SELECT * FROM message_templates ORDER BY `key`")
    fun observe(): Flow<List<MessageTemplateEntity>>
    @Query("SELECT * FROM message_templates WHERE `key`=:key")
    suspend fun get(key: String): MessageTemplateEntity?
    @Upsert suspend fun save(value: MessageTemplateEntity)
    @Query("DELETE FROM message_templates WHERE `key`=:key")
    suspend fun delete(key: String)
}
