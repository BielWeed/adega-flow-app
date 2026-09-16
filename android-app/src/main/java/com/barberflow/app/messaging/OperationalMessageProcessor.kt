package com.barberflow.app.messaging

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.conversation.OutboxDispatcher
import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class OperationalMessageProcessor(
    private val db: AppDatabase,
    private val adapter: MessagingAdapter,
    private val enabled: suspend () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun process(batch: OperationalBatch): SendResult? = processing.withLock {
        val currentTime = now()
        if (currentTime < 0 || !batch.identityHash.matches(Regex("wa:[0-9a-f]{64}"))) return@withLock null
        if (batch.events.isEmpty() || batch.events.size > 25 || batch.events.any {
                it.timestamp <= 0 || it.timestamp > currentTime || it.eventKey.isBlank() || it.body.isBlank() || it.body.length > 4096
            }) return@withLock null
        val events = batch.events.filter { currentTime - it.timestamp <= 300_000 }.sortedBy { it.timestamp }
        if (events.isEmpty()) return@withLock null
        val bindings = ConversationBindings(db)
        if (enabled()) bindings.observe(batch.identityHash, batch.displayLabel, currentTime)
        val candidate = try { db.withTransaction {
            val dao = db.dao()
            val binding = bindings.get(batch.identityHash)
            val clientId = binding?.clientId
            if (binding == null || clientId == null || binding.paused || dao.client(clientId) == null || !enabled()) {
                dao.cancelPendingOutbox(batch.identityHash)
                var ownSeen = false
                for (event in events) {
                    if (dao.insertEvent(InboundEventEntity(event.eventKey, currentTime)) != -1L && event.own) ownSeen = true
                }
                if (ownSeen && binding != null) bindings.pause(batch.identityHash)
                return@withTransaction null
            }
            val eligible = events.filter { it.timestamp > maxOf(binding.automationSince, binding.lastProcessedAt) }
            // Check the entire batch before any booking transition, even when a confirmation precedes the own message.
            // An own event may only become visible after a newer inbound event; the inbound watermark must not hide it.
            var unseenOwn = false
            for (event in events.filter { it.own && it.timestamp > binding.automationSince }) {
                if (dao.insertEvent(InboundEventEntity(event.eventKey, currentTime)) != -1L) unseenOwn = true
            }
            if (unseenOwn) {
                bindings.pause(batch.identityHash)
                return@withTransaction null
            }
            if (eligible.isEmpty()) {
                val latest = events.lastOrNull { !it.own } ?: return@withTransaction null
                if (latest.timestamp != binding.lastProcessedAt || latest.timestamp <= binding.automationSince) return@withTransaction null
                val pending = dao.outboxMessage("reply:${latest.eventKey}") ?: return@withTransaction null
                if (pending.conversationId != batch.identityHash || pending.state != "PENDING" || pending.attempts >= 3) return@withTransaction null
                return@withTransaction Triple(clientId, pending.id, binding.automationSince)
            }
            val coordinator = PersistentConversationCoordinator(db, operational = true) { id -> blocked(id, clientId, binding.automationSince) }
            var lastReply: String? = null
            for (event in eligible.filterNot { it.own }) {
                if (externallyBlocked(batch.identityHash, clientId, binding.automationSince)) throw StaleBatchException()
                val session = dao.conversation(batch.identityHash)
                if (session?.paused == true || session?.step == "HUMAN") {
                    // Handoff is an intentional transition, not a stale external snapshot. Preserve it and consume history.
                    dao.insertEvent(InboundEventEntity(event.eventKey, currentTime))
                    dao.cancelPendingOutbox(batch.identityHash)
                    lastReply = null
                    continue
                }
                val result = coordinator.process(event.eventKey, batch.identityHash, clientId, event.body, currentTime)
                lastReply = result.outboxId
            }
            // A newer notification can replace this snapshot while a confirmation is being persisted.
            // Roll back the entire batch, including booking and inbound claims, instead of committing a partial transition.
            if (!enabled()) throw StaleBatchException()
            val currentBinding = bindings.get(batch.identityHash) ?: throw StaleBatchException()
            if (currentBinding.clientId != clientId || currentBinding.automationSince != binding.automationSince || currentBinding.paused)
                throw StaleBatchException()
            dao.saveMessagingBinding(currentBinding.copy(lastProcessedAt = eligible.maxOf { it.timestamp }))
            if (lastReply == null) {
                // Replaying notification history is not authorization to resurrect an older unsent prompt.
                dao.cancelPendingOutbox(batch.identityHash)
                null
            } else Triple(clientId, lastReply, binding.automationSince)
        } } catch (_: StaleBatchException) { null } ?: return@withLock null
        OutboxDispatcher(db, adapter, pauseGate = { id -> blocked(id, candidate.first, candidate.third) },
            retryUnavailable = true, now = now).dispatch(candidate.second)
    }

    private suspend fun blocked(conversationId: String, expectedClient: String, generation: Long): Boolean {
        if (externallyBlocked(conversationId, expectedClient, generation)) return true
        val session = db.dao().conversation(conversationId)
        return session != null && (session.clientId != expectedClient || session.paused || session.step == "HUMAN")
    }

    private suspend fun externallyBlocked(conversationId: String, expectedClient: String, generation: Long): Boolean {
        if (!enabled()) return true
        val dao = db.dao()
        val current = dao.messagingBinding(conversationId) ?: return true
        if (current.paused || current.clientId != expectedClient || current.automationSince != generation || dao.client(expectedClient) == null) return true
        val session = dao.conversation(conversationId)
        return session != null && session.clientId != expectedClient
    }

    private class StaleBatchException : RuntimeException()

    companion object {
        // The service may be recreated while a callback is finishing. Serialize all instances in this process.
        private val processing = Mutex()
    }
}
