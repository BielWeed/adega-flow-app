package com.barberflow.app.conversation

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.messaging.MessagingAdapter
import com.barberflow.app.messaging.SendResult
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException

class OutboxDispatcher(private val db: AppDatabase, private val adapter: MessagingAdapter) {
    suspend fun dispatch(id: String): SendResult? {
        val message = db.withTransaction {
            val dao = db.dao()
            val item = dao.outboxMessage(id) ?: return@withTransaction null
            val conversation = dao.conversation(item.conversationId)
            if (dao.settingsValue()?.paused != false || conversation?.paused == true || conversation?.step == "HUMAN") return@withTransaction null
            if (dao.claimOutbox(id) != 1) return@withTransaction null
            item
        } ?: return null
        // Claim before the external side effect. Process death or uncertain failure must never replay it.
        val result = try { adapter.send(message.conversationId, message.body) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return SendResult.Failed("Resultado incerto; verifique a conversa antes de qualquer novo envio.") }
        db.dao().finishOutbox(id, if (result is SendResult.Sent) "SENT" else "FAILED")
        return result
    }
}
