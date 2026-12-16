package com.barberflow.app.messaging

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.conversation.OutboxDispatcher
import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class OperationalMessageProcessor(
    private val db: AppDatabase,
    private val adapter: MessagingAdapter,
    private val enabled: suspend () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    // Pass by name only: a trailing lambda would bind here instead of `now`.
    private val onDispatch: (ConversationBinding) -> Unit = {},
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
            val initialBinding = bindings.get(batch.identityHash)
            if (initialBinding != null && initialBinding.blocked) {
                dao.cancelPendingOutbox(batch.identityHash)
                for (event in events) dao.insertEvent(InboundEventEntity(event.eventKey, currentTime))
                return@withTransaction null
            }
            val initialClientId = initialBinding?.clientId
            val missingLinkedClient = initialClientId != null && dao.client(initialClientId) == null
            val duplicateLinkedClient = initialClientId != null && bindings.clientLinkedElsewhere(batch.identityHash, initialClientId)
            if (initialBinding == null || initialBinding.paused || missingLinkedClient || duplicateLinkedClient || !enabled()) {
                dao.cancelPendingOutbox(batch.identityHash)
                var ownSeen = false
                for (event in events) {
                    if (dao.insertEvent(InboundEventEntity(event.eventKey, currentTime)) != -1L && event.own) ownSeen = true
                }
                if ((ownSeen || duplicateLinkedClient) && initialBinding != null) bindings.pause(batch.identityHash)
                return@withTransaction null
            }
            val eligible = events.filter { it.timestamp > maxOf(initialBinding.automationSince, initialBinding.lastProcessedAt) }
            // Check the entire batch before any provisional client or booking transition, even when a confirmation precedes the own message.
            // An own event may only become visible after a newer inbound event; the inbound watermark must not hide it.
            var unseenOwn = false
            for (event in events.filter { it.own && it.timestamp > initialBinding.automationSince }) {
                if (dao.insertEvent(InboundEventEntity(event.eventKey, currentTime)) != -1L) unseenOwn = true
            }
            if (unseenOwn) {
                bindings.pause(batch.identityHash)
                return@withTransaction null
            }
            if (eligible.isEmpty()) {
                val existingClient = initialBinding.clientId ?: return@withTransaction null
                val latest = events.lastOrNull { !it.own } ?: return@withTransaction null
                if (latest.timestamp != initialBinding.lastProcessedAt || latest.timestamp <= initialBinding.automationSince) return@withTransaction null
                val pending = dao.outboxMessage("reply:${latest.eventKey}") ?: return@withTransaction null
                if (pending.conversationId != batch.identityHash || pending.state != "PENDING" || pending.attempts >= 3) return@withTransaction null
                return@withTransaction DispatchCandidate(initialBinding.copy(clientId = existingClient), pending.id)
            }
            val eligibleInbound = eligible.filterNot { it.own }
            val activeBinding = if (initialBinding.clientId == null) {
                if (eligibleInbound.isEmpty()) return@withTransaction null
                val provisionalId = UUID.randomUUID().toString()
                val provisionalName = batch.displayLabel.trim().take(40).ifBlank { "Cliente WhatsApp" }
                dao.saveClient(
                    ClientEntity(
                        id = provisionalId,
                        name = provisionalName,
                        phone = "",
                        source = "whatsapp",
                        nameConfirmed = false,
                    ),
                )
                val newAutomationSince = maxOf(initialBinding.automationSince, (eligibleInbound.first().timestamp - 1L).coerceAtLeast(0L))
                initialBinding.copy(
                    clientId = provisionalId,
                    paused = false,
                    automationSince = newAutomationSince,
                ).also { dao.saveMessagingBinding(it) }
            } else initialBinding
            val clientId = requireNotNull(activeBinding.clientId)
            val generation = activeBinding.automationSince
            val coordinator = PersistentConversationCoordinator(db, operational = true) { id -> blocked(id, clientId, generation) }
            var lastReply: String? = null
            var streak = activeBinding.invalidStreak
            var loopPaused = false
            for (event in eligibleInbound) {
                if (externallyBlocked(batch.identityHash, clientId, generation)) throw StaleBatchException()
                val session = dao.conversation(batch.identityHash)
                if (loopPaused || session?.paused == true || session?.step == "HUMAN") {
                    // Handoff or loop breaker is an intentional transition, not a stale external snapshot. Preserve it and consume history.
                    dao.insertEvent(InboundEventEntity(event.eventKey, currentTime))
                    dao.cancelPendingOutbox(batch.identityHash)
                    lastReply = null
                    continue
                }
                val result = coordinator.process(event.eventKey, batch.identityHash, clientId, event.body, currentTime)
                if (!result.duplicate && result.reply != null) {
                    if (result.unrecognizedInput) {
                        streak += 1
                        if (streak >= LOOP_BREAKER_LIMIT) {
                            loopPaused = true
                            dao.cancelPendingOutbox(batch.identityHash)
                            lastReply = null
                            continue
                        }
                    } else {
                        streak = 0
                    }
                }
                lastReply = result.outboxId
            }
            // A newer notification can replace this snapshot while a confirmation is being persisted.
            // Roll back the entire batch, including provisional client, booking and inbound claims, instead of committing a partial transition.
            if (!enabled()) throw StaleBatchException()
            val currentBinding = bindings.get(batch.identityHash) ?: throw StaleBatchException()
            if (currentBinding.blocked || currentBinding.clientId != clientId || currentBinding.automationSince != generation ||
                currentBinding.paused || bindings.clientLinkedElsewhere(batch.identityHash, clientId))
                throw StaleBatchException()
            val savedBinding = currentBinding.copy(
                lastProcessedAt = eligible.maxOf { it.timestamp },
                invalidStreak = streak,
                paused = currentBinding.paused || loopPaused,
            )
            dao.saveMessagingBinding(savedBinding)
            if (lastReply == null) {
                // Replaying notification history is not authorization to resurrect an older unsent prompt.
                dao.cancelPendingOutbox(batch.identityHash)
                null
            } else DispatchCandidate(savedBinding, lastReply)
        } } catch (_: StaleBatchException) { null } ?: return@withLock null
        onDispatch(candidate.binding)
        OutboxDispatcher(
            db,
            adapter,
            pauseGate = { id -> blocked(id, requireNotNull(candidate.binding.clientId), candidate.binding.automationSince) },
            retryUnavailable = true,
            now = now,
        ).dispatch(candidate.outboxId)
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
        if (current.blocked || current.paused || current.clientId != expectedClient || current.automationSince != generation ||
            dao.client(expectedClient) == null || dao.bindingsForClient(expectedClient).any { it.conversationId != conversationId }) return true
        val session = dao.conversation(conversationId)
        return session != null && session.clientId != expectedClient
    }

    private data class DispatchCandidate(val binding: ConversationBinding, val outboxId: String)
    private class StaleBatchException : RuntimeException()

    companion object {
        // The service may be recreated while a callback is finishing. Serialize all instances in this process.
        private val processing = Mutex()
        internal const val LOOP_BREAKER_LIMIT = 3
    }
}
