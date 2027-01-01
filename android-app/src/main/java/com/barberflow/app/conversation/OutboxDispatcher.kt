package com.barberflow.app.conversation

import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.messaging.MAX_OUTBOUND_BODY_LENGTH
import com.barberflow.app.messaging.MessagingAdapter
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.SendResult
import com.barberflow.app.messaging.addSuppressedToSameClassRoot
import com.barberflow.app.messaging.isLegacyHumanStep
import com.barberflow.app.messaging.isWaitingForStoreNow
import com.barberflow.app.messaging.runCommittedTransaction
import com.barberflow.app.messaging.truncateOutboundBody
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Diz, pelo contexto da corrotina, QUAL linha da fila está saindo agora (e, no envio combinado, as confirmações embutidas no
 * texto). O despachante o coloca em volta de `adapter.send`; as camadas de baixo (`ConversationBindings.deliverIfCurrent`)
 * leem para conferir, na transação da entrega, que a linha e as parceiras seguem reivindicadas (`UNCERTAIN`), e para saber
 * se a linha é a única que a espera da loja deixa passar. Assim a interface `MessagingAdapter` não muda.
 */
class OutboxSend(
    val outboxId: String,
    val partnerIds: List<String> = emptyList(),
    @Volatile var trayUnreadable: Boolean = false,
) : AbstractCoroutineContextElement(OutboxSend) {
    /** Marcado imediatamente antes do efeito externo irreversível (`PendingIntent.send()`): daqui em diante o envio pode ter saído. */
    val sendStarted: AtomicBoolean = AtomicBoolean(false)

    /** Marcado por adaptadores que controlam [sendStarted] de forma explícita (ex.: `OperationalAndroidAdapter`). */
    val tracksSendStart: AtomicBoolean = AtomicBoolean(false)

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

    /** A linha reivindicada e as confirmações de pedido gravado que foram reivindicadas JUNTO com ela (a mesma mensagem). */
    private class Claim(val message: OutboxEntity, val partners: List<OutboxEntity>)

    /**
     * Despacha a linha [id]. Com [withConfirmations], as confirmações de PEDIDO GRAVADO (`confirm:...|o:<pedido>`) indicadas
     * saem NA MESMA mensagem: confirmação(ões), uma linha em branco e o texto da linha [id] (o aviso da loja, ou o menu de quem
     * voltou ao robô com "0"). Duas respostas seguidas não servem: no celular o WhatsApp troca ou fecha a notificação logo
     * depois da primeira e a segunda se perde. É UM envio ao adaptador, e as linhas andam juntas: reivindicadas na mesma
     * transação, devolvidas ou terminadas juntas. A linha [id] passa a guardar o texto que de fato foi entregue (é com ele que
     * o eco do robô é reconhecido). O texto é montado AQUI, na hora do envio, só com as confirmações que ainda estão de pé: uma
     * confirmação cancelada enquanto a resposta esperava (o dono cancelou o pedido no app) fica FORA do texto.
     *
     * Se a confirmação for cancelada JÁ no meio do envio, a porta de entrega recusa tudo (nada saiu), a linha [id] volta sem
     * gastar tentativa e este mesmo chamado tenta de novo só com as parceiras que sobraram: sem isso o aviso ou o menu ficaria
     * parado até o cliente escrever outra vez. Cada volta tem menos parceiras que a anterior, então o laço termina.
     */
    suspend fun dispatch(id: String, withConfirmations: List<String> = emptyList()): SendResult? {
        var remainingConfirmations = withConfirmations
        while (true) {
            // Cancelado durante a reivindicação, a transação ainda pode gravar UNCERTAIN: nada saiu, então a linha volta para a fila.
            var committedClaim: Claim? = null
            val claim = try {
                db.runCommittedTransaction<Claim?>(
                    needsPostCommit = { it != null },
                    postCommit = { committedClaim = it },
                ) {
                    val dao = db.dao()
                    if (DataMaintenanceLock.isMaintenanceActive) return@runCommittedTransaction null
                    val item = dao.outboxMessage(id) ?: return@runCommittedTransaction null
                    if (pauseGate(item.conversationId) || deferGate(item.conversationId) || waitingBlocks(item.deduplicationKey, item.conversationId)) {
                        return@runCommittedTransaction null
                    }
                    val claimedAt = now()
                    if (dao.claimOutbox(id, claimedAt) != 1) return@runCommittedTransaction null
                    // Aviso/lembrete adiado: a janela de 10 min conta de quando a linha SAI, não de quando foi criada.
                    HumanWaiting.rekeyedAt(item.conversationId, item.deduplicationKey, claimedAt)?.let { dao.rekeyClaimedOutbox(id, it) }
                    val candidates = remainingConfirmations.distinct().filter { it != id }.mapNotNull { partnerId ->
                        dao.outboxMessage(partnerId)?.takeIf {
                            it.conversationId == item.conversationId &&
                                HumanWaiting.isCommittedOrderConfirmation(it.deduplicationKey) &&
                                it.state == "PENDING" &&
                                it.nextAttemptAt <= claimedAt &&
                                it.attempts < 3
                        }
                    }
                    // Se o texto combinado passar do limite seguro (4000), envia SÓ a linha principal e mantém a confirmação como linha própria.
                    val partners = if (
                        candidates.isNotEmpty() &&
                        combinedFitsLimit(candidates.map { it.body }, item.body)
                    ) {
                        candidates.filter { partner -> dao.claimOutbox(partner.id, claimedAt) == 1 }
                    } else {
                        emptyList()
                    }
                    Claim(item, partners)
                }
            } catch (cancelled: CancellationException) {
                committedClaim?.let { lost ->
                    withContext(NonCancellable) {
                        try {
                            db.withTransaction {
                                val dao = db.dao()
                                dao.unclaimOutbox(id)
                                for (partner in lost.partners) dao.unclaimOutbox(partner.id)
                            }
                        } catch (unclaimError: Exception) {
                            addSuppressedToSameClassRoot(cancelled, unclaimError)
                        }
                    }
                }
                throw cancelled
            } ?: return null
            val message = claim.message
            val claimedPartners = claim.partners
            // Mudam dentro do `try` abaixo (só depois de a confirmação cancelada sair do grupo e do texto ser montado);
            // o desfazer do claim e o fim do laço leem o valor corrente.
            var partners: List<OutboxEntity> = claimedPartners
            var bodyOverwritten = false
            suspend fun forGroup(action: suspend (String) -> Unit) {
                action(id)
                for (partner in claimedPartners) action(partner.id)
            }
            /**
             * Devolve a linha e as parceiras à fila (PENDING, sem gastar tentativa), em transação própria e SEM cancelamento.
             * O try/catch fica DENTRO do `withContext(NonCancellable)`: uma falha ao devolver nunca mascara o erro que levou
             * a devolver. Com [onError] nulo a falha é relançada; com [onError] ela é entregue a quem chamou (que a anexa
             * como `suppressed` do erro principal).
             */
            suspend fun unclaimGroup(
                targetPartners: List<OutboxEntity>,
                onError: ((Exception) -> Unit)?,
            ) {
                withContext(NonCancellable) {
                    try {
                        db.withTransaction {
                            val dao = db.dao()
                            if (bodyOverwritten) dao.setClaimedOutboxBody(id, message.body)
                            dao.unclaimOutbox(id)
                            for (partner in targetPartners) dao.unclaimOutbox(partner.id)
                        }
                    } catch (error: Exception) {
                        if (onError != null) onError(error) else throw error
                    }
                }
            }
            // Claim before the external side effect. Process death or uncertain failure must never replay it.
            // withContext relança o cancelamento na saída mesmo quando o envio já voltou: guarda o resultado para gravar
            // o estado real (SENT etc.) e só depois devolve o cancelamento. Antes de o efeito externo começar (nenhum
            // adaptador chamado, ou adaptador que marca `sendStarted` e ainda não marcou), desfaz o claim em NonCancellable
            // para a linha não ficar UNCERTAIN para sempre; depois de iniciado, ou com adaptador que não marca, segue incerto.
            var delivered: SendResult? = null
            var cancelledAfterResult: CancellationException? = null
            var activeSend: OutboxSend? = null
            var enteredAdapter = false
            var finishDecisionStarted = false
            var unclaimStarted = false
            val result = try {
                // Consent/license may have changed while the durable claim was being committed.
                if (DataMaintenanceLock.isMaintenanceActive) {
                    unclaimStarted = true
                    unclaimGroup(claimedPartners, onError = null)
                    return null
                }
                if (pauseGate(message.conversationId) || waitingBlocks(message.deduplicationKey, message.conversationId)) {
                    finishDecisionStarted = true
                    withContext(NonCancellable) {
                        db.withTransaction { forGroup { db.dao().finishOutbox(it, "CANCELLED") } }
                    }
                    return null
                }
                if (deferGate(message.conversationId) || DataMaintenanceLock.isMaintenanceActive) {
                    unclaimStarted = true
                    unclaimGroup(claimedPartners, onError = null)
                    return null
                }
                if (db.dao().outboxMessage(id)?.state != "UNCERTAIN") {
                    return null
                }
                // Uma confirmação cancelada depois da reivindicação (o dono cancelou o pedido) não vai no texto.
                partners = claimedPartners.filter { db.dao().outboxMessage(it.id)?.state == "UNCERTAIN" }
                val rawBody = if (partners.isEmpty()) message.body else HumanWaiting.withOrderConfirmations(partners.map { it.body }, message.body)
                val body = truncateOutboundBody(rawBody)
                bodyOverwritten = body != message.body
                if (bodyOverwritten) db.dao().setClaimedOutboxBody(id, body)
                val sendContext = OutboxSend(id, partners.map { it.id })
                activeSend = sendContext
                // `enteredAdapter` só liga de fato DENTRO do bloco: um cancelamento que `withContext` vê na entrada (antes de o
                // adaptador rodar) ainda é "nada saiu" e desfaz o claim, em vez de deixar a linha UNCERTAIN para sempre.
                withContext(sendContext) {
                    enteredAdapter = true
                    adapter.send(message.conversationId, body).also { delivered = it }
                }
            } catch (cancelled: CancellationException) {
                cancelledAfterResult = cancelled
                val sendStarted = activeSend?.sendStarted?.get() == true
                val tracksSendStart = activeSend?.tracksSendStart?.get() == true
                val safeToUnclaimBeforeSend = !finishDecisionStarted &&
                    !unclaimStarted &&
                    delivered == null &&
                    !sendStarted &&
                    (!enteredAdapter || tracksSendStart)
                if (safeToUnclaimBeforeSend) {
                    try {
                        unclaimGroup(partners) { unclaimError ->
                            addSuppressedToSameClassRoot(cancelled, unclaimError)
                        }
                    } catch (_: CancellationException) {
                        // Na saída de withContext(NonCancellable), o stack-trace recovery pode relançar um clone do cancelamento.
                    }
                    throw cancelled
                }
                delivered ?: throw cancelled
            } catch (error: Exception) {
                if (!enteredAdapter) {
                    // Antes de chamar o adaptador, nada saiu: desfaz o claim (salvo cancelamento/unclaim já iniciado) sem mascarar o erro.
                    if (!finishDecisionStarted && !unclaimStarted) {
                        try {
                            unclaimGroup(partners) { cleanupError ->
                                if (cleanupError !== error) error.addSuppressed(cleanupError)
                            }
                        } catch (_: CancellationException) {
                            // Não mascara o erro original se a corrotina cancelar concorrentemente durante o unclaim.
                        }
                    }
                    throw error
                }
                return SendResult.Failed("Resultado incerto; verifique a conversa antes de qualquer novo envio.")
            }
            val quotaBlocked = MessagingSettings.isQuotaUnavailable(result)
            // `sendStarted` ligado = o efeito externo já começou: nunca devolve para nova tentativa por "bandeja ilegível".
            val trayUnreadable = activeSend?.let { it.trayUnreadable && !it.sendStarted.get() } == true &&
                result is SendResult.Unavailable &&
                !quotaBlocked
            val canRetryUnavailable = retryUnavailable && !quotaBlocked && !cancelOnUnavailable && result is SendResult.Unavailable
            // Não nulo: uma parceira caiu no meio do envio; tentar já de novo com estas que sobraram.
            val survivingPartners: List<String>? = withContext(NonCancellable) {
                db.withTransaction {
                    val dao = db.dao()
                    val partnerDropped = result is SendResult.Unavailable &&
                        !quotaBlocked &&
                        partners.isNotEmpty() &&
                        dao.outboxMessage(id)?.state == "UNCERTAIN" &&
                        partners.any { dao.outboxMessage(it.id)?.state != "UNCERTAIN" }
                    if (partnerDropped) {
                        // `Unavailable` garante que nada saiu: a linha volta com o próprio texto e sem gastar tentativa.
                        if (bodyOverwritten) dao.setClaimedOutboxBody(id, message.body)
                        val mainBack = dao.unclaimOutboxForRetry(id, 0L) == 1
                        val survived = partners.mapNotNull { partner ->
                            partner.id.takeIf { dao.unclaimOutboxForRetry(it, 0L) == 1 }
                        }
                        survived.takeIf { mainBack && it.size < partners.size }
                    } else if (trayUnreadable && retryUnavailable && !cancelOnUnavailable) {
                        // Falha transitória de IPC dentro de `adapter.send`: devolve sem queimar tentativa nem virar FAILED.
                        val next = Math.addExact(now(), 1_000L)
                        if (bodyOverwritten) dao.setClaimedOutboxBody(id, message.body)
                        dao.unclaimOutboxForRetry(id, next)
                        for (partner in partners) {
                            dao.unclaimOutboxForRetry(partner.id, next)
                        }
                        null
                    } else if (canRetryUnavailable && (message.attempts < 2 || partners.any { it.attempts < 2 })) {
                        // Avalia tentativa por linha: uma confirmação parceira esgotada vira FAILED sem encerrar
                        // a linha principal (ex.: aviso `handoff:`) que ainda tem tentativas disponíveis.
                        val maxRetryAttempts = (listOf(message) + partners)
                            .filter { it.attempts < 2 }
                            .maxOf { it.attempts }
                        val delay = if (maxRetryAttempts == 0) 1_000L else 5_000L
                        val next = Math.addExact(now(), delay)
                        // Nada foi entregue: a linha volta com o próprio texto, e a próxima tentativa monta o texto de novo.
                        if (bodyOverwritten) dao.setClaimedOutboxBody(id, message.body)
                        if (message.attempts < 2) {
                            dao.retryOutbox(id, next)
                        } else {
                            dao.finishOutbox(id, "FAILED")
                        }
                        for (partner in partners) {
                            if (partner.attempts < 2) {
                                dao.retryOutbox(partner.id, next)
                            } else {
                                dao.finishOutbox(partner.id, "FAILED")
                            }
                        }
                        null
                    } else {
                        val terminalState = when {
                            result is SendResult.Sent -> "SENT"
                            result is SendResult.Unavailable && (quotaBlocked || cancelOnUnavailable) -> "CANCELLED"
                            else -> "FAILED"
                        }
                        // Recusada de vez: o histórico não pode mostrar uma confirmação que nunca saiu.
                        if (bodyOverwritten && result is SendResult.Unavailable) dao.setClaimedOutboxBody(id, message.body)
                        dao.finishOutbox(id, terminalState)
                        for (partner in partners) dao.finishOutbox(partner.id, terminalState)
                        if (terminalState == "SENT") dao.recordOutboxSentAt(id, now())
                        null
                    }
                }
            }
            cancelledAfterResult?.let { throw it }
            if (survivingPartners == null) return result
            remainingConfirmations = survivingPartners
        }
    }

    companion object {
        /** Confere se confirmações + linha principal unidos por `"\n\n"` cabem no limite seguro de envio ([MAX_OUTBOUND_BODY_LENGTH]). */
        internal fun combinedFitsLimit(confirmationBodies: List<String>, noticeBody: String): Boolean {
            var total = noticeBody.length.toLong()
            for (confirmation in confirmationBodies) {
                total += 2L + confirmation.length.toLong()
                if (total > MAX_OUTBOUND_BODY_LENGTH.toLong()) return false
            }
            return total <= MAX_OUTBOUND_BODY_LENGTH.toLong()
        }
    }
}
