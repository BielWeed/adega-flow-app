package com.barberflow.app.messaging

import com.barberflow.app.data.AppDatabase
import androidx.room.withTransaction

typealias ConversationBinding = com.barberflow.app.data.MessagingBindingEntity

/** Linking is an explicit operator action; notification names never select customers. */
class ConversationBindings(private val db: AppDatabase) {
    suspend fun observe(id: String, label: String, now: Long) = db.withTransaction {
        require(id.matches(Regex("wa:[0-9a-f]{64}")) && now >= 0)
        val dao = db.dao()
        val current = dao.messagingBinding(id)
        if (current != null && current.lastSeenAt > now) return@withTransaction
        dao.pruneUnknownBindings(now - 7 * 86_400_000L)
        if (current == null && dao.unknownBindingCount() >= 100) return@withTransaction
        dao.saveMessagingBinding(ConversationBinding(id, label.take(120), current?.clientId, current?.paused ?: true, now, current?.automationSince ?: 0, current?.lastProcessedAt ?: 0))
    }
    suspend fun get(id: String): ConversationBinding? = db.dao().messagingBinding(id)
    suspend fun link(id: String, clientId: String): Boolean = db.withTransaction {
        val current = get(id) ?: return@withTransaction false
        if (db.dao().client(clientId) == null || current.clientId != null && current.clientId != clientId) return@withTransaction false
        db.dao().saveMessagingBinding(current.copy(clientId = clientId, paused = true))
        db.dao().cancelPendingOutbox(id)
        true
    }
    suspend fun pause(id: String): Boolean = db.withTransaction {
        val current = get(id) ?: return@withTransaction false
        db.dao().saveMessagingBinding(current.copy(paused = true))
        db.dao().cancelPendingOutbox(id)
        true
    }
    suspend fun resume(id: String, now: Long = System.currentTimeMillis()): Boolean = db.withTransaction {
        require(now >= 0)
        val current = get(id) ?: return@withTransaction false
        if (current.clientId == null || db.dao().client(current.clientId) == null) return@withTransaction false
        db.dao().cancelPendingOutbox(id)
        // A deliberate operator restart cannot resurrect a previous customer's selections.
        db.dao().deleteConversation(id)
        db.menus().delete(id)
        db.dao().saveMessagingBinding(current.copy(paused = false, automationSince = maxOf(now, current.automationSince + 1)))
        true
    }
    /** Serializes the final effect with operator rebind/pause transactions. Claim is committed separately. */
    suspend fun deliverIfCurrent(expected: ConversationBinding, permitted: () -> Boolean, effect: () -> SendResult): SendResult = db.withTransaction {
        val current = get(expected.conversationId)
        val session = db.dao().conversation(expected.conversationId)
        if (current == null || current.paused || current.clientId == null || current.clientId != expected.clientId ||
            current.automationSince != expected.automationSince || session?.paused == true || session?.step == "HUMAN" || !permitted()) {
            SendResult.Unavailable("Vínculo ou autorização alterados")
        } else effect()
    }
    suspend fun unlink(id: String): Boolean = db.withTransaction {
        val current = get(id) ?: return@withTransaction false
        db.dao().saveMessagingBinding(current.copy(clientId = null, paused = true))
        db.dao().cancelPendingOutbox(id)
        db.dao().deleteConversation(id)
        db.menus().delete(id)
        true
    }
}
