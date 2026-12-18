package com.barberflow.app.conversation

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.messaging.MessagingAdapter
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.SendResult
import com.barberflow.app.messaging.isLegacyHumanStep
import com.barberflow.app.messaging.isWaitingForStoreNow
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Diz, pelo contexto da corrotina, QUAL linha da fila está saindo agora. O despachante o coloca em volta de `adapter.send`;
 * as camadas de baixo (`ConversationBindings.deliverIfCurrent`) leem para saber se a linha é a única que a espera da loja
 * deixa passar. Assim a interface `MessagingAdapter` não muda.
 */
class OutboxSend(val outboxId: String) : AbstractCoroutineContextElement(OutboxSend) {
    companion object Key : CoroutineContext.Key<OutboxSend>
}

class OutboxDispatcher(
    private val db: AppDatabase,
    private val adapter: MessagingAdapter,
    private val pauseGate: suspend (String) -> Boolean = { db.dao().settingsValue()?.paused != false },
    private val retryUnavailable: Boolean = false,
    private val now: () -> Long = System::currentTimeMillis,
    private val cancelOnUnavailable: Boolean = false,
    private val deferGate: suspend (String) -> Boolean = { false },
) {
    /**
     * Conversa esperando a loja (`isWaitingForStore`): só o aviso e o lembrete (`handoff:`/`wait:`) saem; qualquer outra
     * linha segue barrada. Esses mesmos, se a conversa já NÃO espera (o dono devolveu), ficaram velhos e não saem.
     */
    private suspend fun waitingBlocks(deduplicationKey: String, conversationId: String): Boolean {
        val waiting = isWaitingForStoreNow(db, conversationId)
        // `HUMAN` (sessão antiga que o robô nunca grava hoje) segue calando tudo, inclusive aviso e lembrete.
        if (isLegacyHumanStep(db.dao().conversation(conversationId))) return true
        return if (HumanWaiting.isNotice(deduplicationKey)) !waiting else waiting
    }

    suspend fun dispatch(id: String): SendResult? {
        val message = db.withTransaction {
            val dao = db.dao()
            if (DataMaintenanceLock.isMaintenanceActive) return@withTransaction null
            val item = dao.outboxMessage(id) ?: return@withTransaction null
            if (pauseGate(item.conversationId) || deferGate(item.conversationId) || waitingBlocks(item.deduplicationKey, item.conversationId)) {
                return@withTransaction null
            }
            val claimedAt = now()
            if (dao.claimOutbox(id, claimedAt) != 1) return@withTransaction null
            // Aviso/lembrete adiado: a janela de 10 min conta de quando a linha SAI, não de quando foi criada.
            HumanWaiting.rekeyedAt(item.conversationId, item.deduplicationKey, claimedAt)?.let { dao.rekeyClaimedOutbox(id, it) }
            item
        } ?: return null
        // Consent/license may have changed while the durable claim was being committed.
        if (DataMaintenanceLock.isMaintenanceActive) {
            db.dao().unclaimOutbox(id)
            return null
        }
        if (pauseGate(message.conversationId) || waitingBlocks(message.deduplicationKey, message.conversationId)) {
            db.dao().finishOutbox(id, "CANCELLED")
            return null
        }
        if (deferGate(message.conversationId) || DataMaintenanceLock.isMaintenanceActive) {
            db.dao().unclaimOutbox(id)
            return null
        }
        if (db.dao().outboxMessage(id)?.state != "UNCERTAIN") {
            return null
        }
        // Claim before the external side effect. Process death or uncertain failure must never replay it.
        val result = try { withContext(OutboxSend(id)) { adapter.send(message.conversationId, message.body) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { return SendResult.Failed("Resultado incerto; verifique a conversa antes de qualquer novo envio.") }
        val quotaBlocked = MessagingSettings.isQuotaUnavailable(result)
        if (retryUnavailable && !quotaBlocked && result is SendResult.Unavailable && message.attempts < 2) {
            val delay = if (message.attempts == 0) 1_000L else 5_000L
            val next = Math.addExact(now(), delay)
            db.dao().retryOutbox(id, next)
        } else {
            val terminalState = when {
                result is SendResult.Sent -> "SENT"
                result is SendResult.Unavailable && (quotaBlocked || cancelOnUnavailable) -> "CANCELLED"
                else -> "FAILED"
            }
            db.dao().finishOutbox(id, terminalState)
        }
        return result
    }
}
