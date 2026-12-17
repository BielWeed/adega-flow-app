package com.barberflow.app.messaging

import com.barberflow.app.conversation.PersistentConversationCoordinator
import com.barberflow.app.data.AppDatabase

data class InboundTurn(
    val eventId: String,
    val conversationId: String,
    val clientId: String,
    val body: String,
    val mediaKind: MediaKind,
    val now: Long,
    val detectedPhone: String? = null,
)

data class InboundTurnResult(
    val duplicate: Boolean,
    val reply: String?,
    val outboxId: String?,
    val unrecognizedInput: Boolean,
)

/**
 * Runs inside the processor's database transaction. Contract every engine must keep:
 * - claim the turn itself with `dao.insertEvent(InboundEventEntity(turn.eventId, turn.now))` and, when that
 *   returns -1 (already seen), change nothing and return `duplicate = true`;
 * - call `isBlocked(conversationId)` before any transition and stop when it is true;
 * - enqueue outbox rows only as `PENDING`: the reply as `reply:<eventId>` (agenda confirmations use the
 *   `confirm:` deduplication prefix); the processor decides what is dispatched and when.
 * The processor never claims the event for the engine.
 */
interface InboundConversationCoordinator {
    suspend fun process(turn: InboundTurn, preservePendingPrompt: Boolean): InboundTurnResult
}

interface InboundConversationEngine {
    /** false = o processador ignora esse tipo de mídia em silêncio, como hoje. */
    fun handlesMedia(kind: MediaKind): Boolean
    fun open(db: AppDatabase, isBlocked: suspend (conversationId: String) -> Boolean): InboundConversationCoordinator
}

object AgendaInboundEngine : InboundConversationEngine {
    override fun handlesMedia(kind: MediaKind): Boolean = false

    override fun open(
        db: AppDatabase,
        isBlocked: suspend (conversationId: String) -> Boolean,
    ): InboundConversationCoordinator =
        AgendaInboundCoordinator(
            PersistentConversationCoordinator(db, operational = true, pauseGate = isBlocked),
        )
}

private class AgendaInboundCoordinator(
    private val coordinator: PersistentConversationCoordinator,
) : InboundConversationCoordinator {
    override suspend fun process(turn: InboundTurn, preservePendingPrompt: Boolean): InboundTurnResult {
        val result = coordinator.process(
            eventId = turn.eventId,
            conversationId = turn.conversationId,
            clientId = turn.clientId,
            text = turn.body,
            now = turn.now,
            preservePendingPrompt = preservePendingPrompt,
        )
        return InboundTurnResult(
            duplicate = result.duplicate,
            reply = result.reply,
            outboxId = result.outboxId,
            unrecognizedInput = result.unrecognizedInput,
        )
    }
}
