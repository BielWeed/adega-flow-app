package com.barberflow.app.messaging

import com.barberflow.app.adega.conversation.OrderInboundEngine
import com.barberflow.app.adega.conversation.OrderTurnRunner
import com.barberflow.app.adega.conversation.RoomOrderCustomerWrites
import com.barberflow.app.adega.conversation.RoomOrderSessionStore
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.data.AppDatabase

/**
 * Prefixo da chave de deduplicação das confirmações de pedido na caixa de saída (`confirm:<evento>...`).
 * O processador usa para saber que a confirmação não é "resposta do robô" comum.
 */
internal const val CONFIRMATION_DEDUP_PREFIX: String = "confirm:"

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
 * - enqueue outbox rows only as `PENDING`: the reply as `reply:<eventId>` (order confirmations use the
 *   `confirm:` deduplication prefix); the processor decides what is dispatched and when.
 * The processor never claims the event for the engine.
 */
interface InboundConversationCoordinator {
    suspend fun process(turn: InboundTurn, preservePendingPrompt: Boolean): InboundTurnResult
}

interface InboundConversationEngine {
    /** false = o processador ignora esse tipo de mídia em silêncio, como hoje. */
    fun handlesMedia(kind: MediaKind): Boolean
    /**
     * true = o cliente do binding foi aposentado (ex.: APAGAR/LGPD anonimizou o cadastro). O processador,
     * no INÍCIO do lote seguinte, religa a conversa a um cliente provisório NOVO, como faz quando o binding
     * não tem cliente. Nunca troca o cliente no meio do lote (isso viraria StaleBatchException e desfaria o APAGAR).
     */
    suspend fun clientRetired(db: AppDatabase, clientId: String): Boolean = false
    fun open(db: AppDatabase, isBlocked: suspend (conversationId: String) -> Boolean): InboundConversationCoordinator
}

// TEMPORÁRIO Fase 5: a Tarefa 1 troca o padrão para ProductionOrderEngine e apaga este objeto
// (o nome antigo só existe porque o OperationalMessageProcessor ainda o usa como padrão).
object AgendaInboundEngine : InboundConversationEngine by OrderInboundEngine({ db: AppDatabase ->
    OrderTurnRunner(
        catalog = RoomCatalogRepository(db),
        store = RoomStoreRepository(db),
        orders = OrderStore(db),
        customers = RoomCustomerRepository(db),
        writes = RoomOrderCustomerWrites(db),
        sessions = RoomOrderSessionStore(db),
    )
})
