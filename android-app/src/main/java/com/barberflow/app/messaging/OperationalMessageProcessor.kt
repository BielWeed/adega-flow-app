package com.barberflow.app.messaging

import android.os.Build
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import com.barberflow.app.adega.conversation.ProductionOrderEngine
import com.barberflow.app.adega.data.ANONYMIZED_CLIENT_NAME
import com.barberflow.app.contatos.AgendaLeituraPedido
import com.barberflow.app.contatos.LeituraContatos
import com.barberflow.app.contatos.contactDisplayName
import com.barberflow.app.contatos.isReadableDisplayName
import com.barberflow.app.contatos.lerFonteContatos
import com.barberflow.app.contatos.precisaLerAgendaParaReconhecer
import com.barberflow.app.contatos.takeCodePointsSafe
import com.barberflow.app.contatos.truncateLabelPreservingKey
import com.barberflow.app.conversation.ConversationStyles
import com.barberflow.app.conversation.HumanWaiting
import com.barberflow.app.conversation.OutboxDispatcher
import com.barberflow.app.conversas.safeConversationName
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal fun processorHandles(
    event: OperationalEvent,
    engine: InboundConversationEngine,
): Boolean = !event.media || engine.handlesMedia(event.mediaKind)

internal const val STORE_NOT_REGISTERED_SILENCE =
    "Loja não cadastrada; o robô não respondeu. Cadastre a loja na aba Adega."

class OperationalMessageProcessor(
    private val db: AppDatabase,
    private val adapter: MessagingAdapter,
    private val enabled: suspend () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
    // Pass by name only: a trailing lambda would bind here instead of `now`.
    private val onDispatch: (ConversationBinding) -> Unit = {},
    private val settings: MessagingSettings? = null,
    // Pass by name only; defaults to ReplyPacing.None so existing tests never sleep. Production injects ReplyPacing.Default.
    private val replyPacing: ReplyPacing = ReplyPacing.None,
    // Pass by name only: separates "notification snapshot still matches" from robot authorization (`enabled`).
    private val snapshotCurrent: suspend () -> Boolean = { true },
    // Pass by name only: distinguishes a dismissed notification (currentNotification() == null) from an updated one.
    private val notificationDismissed: suspend () -> Boolean = { false },
    // Pass by name only: true when a fresh notification superseded a sleeping retry timer in WhatsAppNotificationService.
    private val resetBackoffOnEmpty: Boolean = false,
    // Pass by name only: Android API level (defaults to Build.VERSION.SDK_INT).
    private val sdkInt: Int = Build.VERSION.SDK_INT,
    // Pass by name only: conversation engine that handles routable inbound turns (defaults to the order engine).
    private val conversationEngine: InboundConversationEngine = ProductionOrderEngine,
    // Pass by name only: avisos ao dono (cliente pediu a loja, pedido novo). Chamado DEPOIS que a transação do lote
    // gravou, nunca dentro dela, e uma falha aqui nunca derruba o robô.
    private val onOwnerNotice: suspend (OwnerNotice) -> Unit = {},
    // Pass by name only: devolve `(blindFrom, blindUntil)` ativos em `now` (limpando janela expirada). `(0L, 0L)` = sem janela.
    private val blindWindow: (Long) -> Pair<Long, Long> = { 0L to 0L },
    // Pass by name only: primeira reconexão da janela ativa em `now` (janela juntada); 0 = sem registro, vale `blindUntil`.
    private val blindResumeAt: (Long) -> Long = { 0L },
    // Pass by name only: coleta clientes nascidos no escuro que passaram de 60 min (aviso único por janela à dona).
    // `windowFrom` identifica a janela pelo INÍCIO: uma 2ª queda que junta as janelas avança o fim, não o início.
    private val onBlindOverdue: suspend (conversationId: String, displayName: String, windowFrom: Long) -> Unit = { _, _, _ -> },
    // Pass by name only: conversas exclusivas do cliente apagado (`APAGAR`) via WhatsApp. Chamado DEPOIS que a transação
    // do lote gravou (ainda sob `DataMaintenanceLock.processingMutex`), nunca dentro dela nem após rollback.
    private val onClientErasedConversations: (List<String>) -> Unit = {},
    // Pass by name only: todos os pedidos (abertos e fechados) do cliente apagado (`APAGAR`) via WhatsApp, para cancelar
    // avisos `OrderAlerts` pós-commit (ainda sob `DataMaintenanceLock.processingMutex`), nunca dentro da transação nem após rollback.
    private val onClientErasedOrders: (List<String>) -> Unit = {},
) {
    /** O despacho em andamento, para avisar o dono se o serviço for encerrado no meio. Só se mexe sob [processorMutex]. */
    private var dispatching: DispatchState? = null

    /** Linha de outbox preservada de um balão anterior (ex.: lista reconstruída ou pergunta do nome) tentada neste lote. */
    @Volatile
    internal var lastCarriedOutboxId: String? = null
        private set

    /** Instante seguro para reprocessar um lote recusado só por pequeno adiantamento do relógio (<= MAX_RETRY_DELAY_MS). */
    @Volatile
    internal var futureSkewRetryAt: Long? = null
        private set

    /** Instante pendente de uma linha de outbox adiada apenas porque nextAttemptAt > now() (recuo de relógio). */
    @Volatile
    internal var pendingBackoffRetryAt: Long? = null
        private set

    /** Esgotadas as novas tentativas por relógio adiantado: só então o aviso é gravado (uma vez, e só se havia mensagem a responder). */
    internal fun recordFutureSkewSilence(batch: OperationalBatch) {
        if (settings != null && batch.events.any { !it.own && routable(it) && !isEventSeen(it.eventKey) }) {
            recordSilence(batch, FUTURE_TIMESTAMP_SILENCE_REASON)
        }
    }

    /**
     * Hierarquia de travas:
     * `processorMutex` -> `DataMaintenanceLock.processingMutex` -> Room `withTransaction` -> `RobotAlerts.LOCK`.
     * Libera `processingMutex` (mantendo `processorMutex`) durante `lerFonteContatos`, `replyPacing.beforeSend()`
     * e `notificationDismissed()`, readquirindo sempre via [withProcessingSameEpoch].
     */
    suspend fun process(
        batch: OperationalBatch,
        receivedAt: Map<String, Long> = emptyMap(),
        carriedOwnEvents: List<OperationalEvent> = emptyList(),
    ): SendResult? {
        check(!DataMaintenanceLock.isHoldingProcessingLock(coroutineContext)) {
            "OperationalMessageProcessor.process não pode rodar dentro de withProcessingIfIdle"
        }
        return processorMutex.withLock {
            dispatching = null
            try {
                processSerialized(batch, receivedAt, carriedOwnEvents)
            } catch (cancelled: CancellationException) {
                dispatching?.let { warnLostConfirmationsAfterCancellation(it, cancelled) }
                throw cancelled
            } finally {
                dispatching = null
            }
        }
    }

    /**
     * Serviço encerrado no meio do despacho: a confirmação que já ficou FAILED ou CANCELLED no banco não volta para a fila e
     * ninguém mais a procura, então o aviso ao dono sai agora. A que continua PENDING segue o caminho de sempre.
     */
    private suspend fun warnLostConfirmationsAfterCancellation(state: DispatchState, cancelled: CancellationException) {
        withContext(NonCancellable) {
            try {
                withProcessingSameEpoch(state.capturedEpoch) {
                    val lost = state.items.filter { it.isConfirmation }
                        .flatMap { it.confirmationIds.ifEmpty { listOf(it.outboxId) } }
                        .mapNotNull { db.dao().outboxMessage(it) }
                        .filter { it.state == "FAILED" || it.state == "CANCELLED" }
                    warnUnsentConfirmations(state.expectedClient, lost, state.erasedClientIdSet)
                }
            } catch (error: Exception) {
                addSuppressedToSameClassRoot(cancelled, error)
            }
        }
    }

    private suspend fun processSerialized(
        batch: OperationalBatch,
        receivedAt: Map<String, Long>,
        carriedOwnEvents: List<OperationalEvent>,
    ): SendResult? {
        val phaseA = DataMaintenanceLock.withProcessingIfIdle<PhaseAResult> phaseALock@{
            val capturedEpoch = DataMaintenanceLock.currentMaintenanceEpoch
            runPhaseA(
                capturedEpoch = capturedEpoch,
                batch = batch,
                receivedAt = receivedAt,
                carriedOwnEvents = carriedOwnEvents,
            )
        } ?: return null

        var step: DispatchStep = when (phaseA) {
            is PhaseAResult.Step -> phaseA.step
            is PhaseAResult.ReadAgenda -> {
                val agenda = lerFonteContatos(phaseA.pedido)
                withProcessingSameEpoch(phaseA.capturedEpoch) {
                    val recheckedEnabled = enabled()
                    if (!recheckedEnabled && listenerDroppedWhileOn()) {
                        pauseForOwnerSpeechOfStaleBatch(
                            batch.identityHash,
                            batch.displayLabel,
                            phaseA.eventsAndCarried.filter { it.own },
                            phaseA.currentTime,
                        )
                        return@withProcessingSameEpoch DispatchStep.Finished(null)
                    }
                    val recheckedNeedsObserve = recheckedEnabled && (
                        phaseA.events.any { !it.own && routable(it) } ||
                            phaseA.bindings.get(batch.identityHash) != null
                        )
                    if (recheckedNeedsObserve) {
                        runObserveWithLabelBlockDelivery(
                            batch = batch,
                            bindings = phaseA.bindings,
                            currentTime = phaseA.currentTime,
                            agenda = agenda,
                            observedLeftWaiting = phaseA.observedLeftWaiting,
                            labelBlockedClientIdRef = phaseA.labelBlockedClientIdRef,
                            labelBlockedConfirmationsRef = phaseA.labelBlockedConfirmationsRef,
                        )
                    }
                    continueAfterObserveCheck(
                        capturedEpoch = phaseA.capturedEpoch,
                        batch = batch,
                        currentTime = phaseA.currentTime,
                        blindFrom = phaseA.blindFrom,
                        blindUntil = phaseA.blindUntil,
                        blindOverdueEvents = phaseA.blindOverdueEvents,
                        events = phaseA.events,
                        carriedOwn = phaseA.carriedOwn,
                        carriedOwnEvents = carriedOwnEvents,
                        eventsAndCarried = phaseA.eventsAndCarried,
                        expiredOutboxIds = phaseA.expiredOutboxIds,
                        wasEnabled = recheckedEnabled,
                        bindings = phaseA.bindings,
                        observedLeftWaiting = phaseA.observedLeftWaiting,
                    )
                } ?: DispatchStep.Finished(null)
            }
        }

        var result: SendResult? = null
        while (true) {
            step = when (val current = step) {
                is DispatchStep.Finished -> {
                    result = current.result
                    break
                }
                is DispatchStep.NeedsPacing -> {
                    // Espera fora de processingMutex (mantendo processorMutex) e antes de reivindicar a linha da outbox.
                    replyPacing.beforeSend()
                    withProcessingSameEpoch(current.state.capturedEpoch) {
                        continueDispatchLoop(
                            state = current.state,
                            startIndex = current.index,
                            pacedNow = true,
                            batch = batch,
                        )
                    } ?: DispatchStep.Finished(current.state.finalResult)
                }
                is DispatchStep.NeedsDismissedCheck -> {
                    val dismissed = notificationDismissed()
                    withProcessingSameEpoch(current.state.capturedEpoch) {
                        handleDismissedCheckResult(
                            check = current,
                            dismissed = dismissed,
                            batch = batch,
                        )
                    } ?: DispatchStep.Finished(current.state.finalResult)
                }
            }
        }
        return result
    }

    private suspend fun <T> withProcessingSameEpoch(
        expectedEpoch: Long,
        block: suspend () -> T,
    ): T? {
        if (DataMaintenanceLock.isMaintenanceActive ||
            DataMaintenanceLock.currentMaintenanceEpoch != expectedEpoch
        ) {
            return null
        }
        var executed = false
        var out: T? = null
        DataMaintenanceLock.withProcessingIfIdle {
            if (DataMaintenanceLock.currentMaintenanceEpoch == expectedEpoch) {
                out = block()
                executed = true
            }
        }
        return if (executed) out else null
    }

    private suspend fun runPhaseA(
        capturedEpoch: Long,
        batch: OperationalBatch,
        receivedAt: Map<String, Long>,
        carriedOwnEvents: List<OperationalEvent>,
    ): PhaseAResult {
        lastCarriedOutboxId = null
        futureSkewRetryAt = null
        pendingBackoffRetryAt = null
        val currentTime = now()
        if (!batch.identityHash.matches(IDENTITY_HASH_REGEX)) {
            return PhaseAResult.Step(DispatchStep.Finished(null))
        }
        if (currentTime < 0) {
            if (batch.events.any { !it.own && routable(it) }) {
                recordSilence(batch, "Horário do aparelho inválido; o robô não respondeu")
            }
            return PhaseAResult.Step(DispatchStep.Finished(null))
        }
        if (batch.events.isEmpty() || batch.events.size > 25 || batch.events.any {
                it.eventKey.isBlank() || it.body.isBlank() || it.body.length > 4096
            }
        ) {
            return PhaseAResult.Step(DispatchStep.Finished(null))
        }
        if (checkInvalidOrFutureTimestamps(batch, carriedOwnEvents, currentTime)) {
            return PhaseAResult.Step(DispatchStep.Finished(null))
        }
        val (blindFrom, blindUntil) = blindWindow(currentTime)
        val blindResumedAt = blindResumeAt(currentTime)
        val blindActive = OperationalEventAge.blindWindowActive(blindFrom, blindUntil, currentTime)
        val effectiveReceivedAt = resolveOperationalReceivedAt(db, batch.events + carriedOwnEvents, receivedAt)
        val blindOverdueEvents = mutableListOf<OperationalEvent>()
        val answerableEvents = filterAnswerableEvents(
            batch = batch,
            effectiveReceivedAt = effectiveReceivedAt,
            currentTime = currentTime,
            blindFrom = blindFrom,
            blindUntil = blindUntil,
            blindResumedAt = blindResumedAt,
            blindActive = blindActive,
            blindOverdueEvents = blindOverdueEvents,
        )
        val events = mergeBlindOwnEvents(
            batch = batch,
            answerableEvents = answerableEvents,
            currentTime = currentTime,
            blindUntil = blindUntil,
            blindActive = blindActive,
        )
        val answerableKeys = events.mapTo(HashSet()) { it.eventKey }
        val expiredOutboxIds = batch.events.asSequence()
            .filter { !it.own && routable(it) && it.eventKey !in answerableKeys }
            .map { "reply:${it.eventKey}" }
            .toSet()
        // Mensagem antiga demais para responder ("tira uma cerveja" que chegou atrasada): o "1" de agora não confirma por cima dela.
        batch.events.filter { !it.own && routable(it) && it.eventKey !in answerableKeys && !isEventSeen(it.eventKey) }
            .maxOfOrNull { it.timestamp }
            ?.let { if (snapshotCurrent()) db.dao().leaveOutboxBehind(batch.identityHash, it) }
        val batchKeys = batch.events.mapTo(HashSet()) { it.eventKey }
        val oldestAnsweredClient = if (blindActive) {
            answerableEvents.filter { !it.own && routable(it) }.minOfOrNull { it.timestamp }
        } else {
            null
        }
        val carriedOwn = filterCarriedOwnEvents(
            carriedOwnEvents = carriedOwnEvents,
            batchKeys = batchKeys,
            currentTime = currentTime,
            blindUntil = blindUntil,
            oldestAnsweredClient = oldestAnsweredClient,
        )
        val eventsAndCarried = events + carriedOwn
        if (eventsAndCarried.isEmpty()) {
            handleEmptyEventsAndCarried(
                batch = batch,
                expiredOutboxIds = expiredOutboxIds,
                blindOverdueEvents = blindOverdueEvents,
                carriedOwnEvents = carriedOwnEvents,
                currentTime = currentTime,
                blindFrom = blindFrom,
                blindUntil = blindUntil,
            )
            return PhaseAResult.Step(DispatchStep.Finished(null))
        }
        if (!snapshotCurrent()) {
            pauseForOwnerSpeechOfStaleBatch(
                batch.identityHash,
                batch.displayLabel,
                eventsAndCarried.filter { it.own },
                currentTime,
            )
            return PhaseAResult.Step(DispatchStep.Finished(null))
        }
        if (!isAndroidSupportedForRobot(sdkInt)) {
            if (settings != null && events.any { !it.own && routable(it) && !isEventSeen(it.eventKey) }) {
                recordSilence(batch, UNSUPPORTED_ANDROID_ROBOT_MESSAGE)
            }
            return PhaseAResult.Step(DispatchStep.Finished(null))
        }
        val observedLeftWaiting = mutableListOf<String>()
        val labelBlockedClientIdRef = arrayOfNulls<String>(1)
        val labelBlockedConfirmationsRef = mutableListOf<OutboxEntity>()
        val bindings = ConversationBindings(
            db,
            onLeftWaiting = { observedLeftWaiting += it },
            onLabelBlockedConfirmations = { clientId, confirmations ->
                labelBlockedClientIdRef[0] = clientId
                labelBlockedConfirmationsRef.clear()
                labelBlockedConfirmationsRef += confirmations
            },
        )
        val wasEnabled = enabled()
        // Ouvinte caiu entre a checagem do serviço e aqui: a mensagem do cliente não é gravada (a releitura da bandeja na
        // reconexão a traz de volta), mas a fala do dono no lote é fato e precisa pausar a conversa (43561456).
        if (!wasEnabled && listenerDroppedWhileOn()) {
            pauseForOwnerSpeechOfStaleBatch(
                batch.identityHash,
                batch.displayLabel,
                eventsAndCarried.filter { it.own },
                currentTime,
            )
            return PhaseAResult.Step(DispatchStep.Finished(null))
        }
        val needsObserve = wasEnabled && (
            events.any { !it.own && routable(it) } || bindings.get(batch.identityHash) != null
            )
        if (needsObserve) {
            val cleanLabel = truncateLabelPreservingKey(batch.displayLabel, 120)
            val pedido = precisaLerAgendaParaReconhecer(db, batch.identityHash, cleanLabel)
            if (pedido != null) {
                return PhaseAResult.ReadAgenda(
                    capturedEpoch = capturedEpoch,
                    pedido = pedido,
                    currentTime = currentTime,
                    blindFrom = blindFrom,
                    blindUntil = blindUntil,
                    blindOverdueEvents = blindOverdueEvents,
                    events = events,
                    carriedOwn = carriedOwn,
                    eventsAndCarried = eventsAndCarried,
                    expiredOutboxIds = expiredOutboxIds,
                    bindings = bindings,
                    observedLeftWaiting = observedLeftWaiting,
                    labelBlockedClientIdRef = labelBlockedClientIdRef,
                    labelBlockedConfirmationsRef = labelBlockedConfirmationsRef,
                )
            }
            runObserveWithLabelBlockDelivery(
                batch = batch,
                bindings = bindings,
                currentTime = currentTime,
                agenda = null,
                observedLeftWaiting = observedLeftWaiting,
                labelBlockedClientIdRef = labelBlockedClientIdRef,
                labelBlockedConfirmationsRef = labelBlockedConfirmationsRef,
            )
        }
        return PhaseAResult.Step(
            continueAfterObserveCheck(
                capturedEpoch = capturedEpoch,
                batch = batch,
                currentTime = currentTime,
                blindFrom = blindFrom,
                blindUntil = blindUntil,
                blindOverdueEvents = blindOverdueEvents,
                events = events,
                carriedOwn = carriedOwn,
                carriedOwnEvents = carriedOwnEvents,
                eventsAndCarried = eventsAndCarried,
                expiredOutboxIds = expiredOutboxIds,
                wasEnabled = wasEnabled,
                bindings = bindings,
                observedLeftWaiting = observedLeftWaiting,
            ),
        )
    }

    private fun checkInvalidOrFutureTimestamps(
        batch: OperationalBatch,
        carriedOwnEvents: List<OperationalEvent>,
        currentTime: Long,
    ): Boolean {
        val hasInvalidTimestamp = batch.events.any { it.timestamp <= 0 }
        var maxFutureTimestamp = Long.MIN_VALUE
        for (event in batch.events) {
            if (event.timestamp > currentTime && event.timestamp > maxFutureTimestamp) {
                maxFutureTimestamp = event.timestamp
            }
        }
        for (event in carriedOwnEvents) {
            if (event.own && event.timestamp > currentTime && event.timestamp > maxFutureTimestamp) {
                maxFutureTimestamp = event.timestamp
            }
        }
        val hasFutureTimestamp = maxFutureTimestamp > currentTime
        if (!hasInvalidTimestamp && !hasFutureTimestamp) return false
        val retryableFutureSkew = !hasInvalidTimestamp &&
            hasFutureTimestamp &&
            (maxFutureTimestamp - currentTime) <= OperationalEventDispatcher.MAX_RETRY_DELAY_MS
        if (retryableFutureSkew) {
            futureSkewRetryAt = if (maxFutureTimestamp > Long.MAX_VALUE - FUTURE_SKEW_BUFFER_MS) {
                Long.MAX_VALUE
            } else {
                maxFutureTimestamp + FUTURE_SKEW_BUFFER_MS
            }
        } else if (settings != null && batch.events.any { !it.own && routable(it) && !isEventSeen(it.eventKey) }) {
            val reason = if (hasFutureTimestamp) {
                FUTURE_TIMESTAMP_SILENCE_REASON
            } else {
                "Mensagem com horário inválido; o robô não respondeu"
            }
            recordSilence(batch, reason)
        }
        return true
    }

    private suspend fun filterAnswerableEvents(
        batch: OperationalBatch,
        effectiveReceivedAt: Map<String, Long>,
        currentTime: Long,
        blindFrom: Long,
        blindUntil: Long,
        blindResumedAt: Long,
        blindActive: Boolean,
        blindOverdueEvents: MutableList<OperationalEvent>,
    ): List<OperationalEvent> {
        val blindRetryInProgress = blindActive && batch.events.any {
            !it.own && !it.media && hasPendingReplyOutbox(batch.identityHash, "reply:${it.eventKey}")
        }
        return batch.events.filter { event ->
            when {
                event.own -> OperationalEventAge.observableOwn(event.timestamp, currentTime)
                event.media || !blindActive ->
                    OperationalEventAge.answerable(event.timestamp, effectiveReceivedAt[event.eventKey], currentTime)
                else -> {
                    val regular = OperationalEventAge.answerable(
                        event.timestamp,
                        effectiveReceivedAt[event.eventKey],
                        currentTime,
                    )
                    if (regular) {
                        true
                    } else {
                        val storedAt = storedInboundReceivedAt(db, event.eventKey)
                        val bornInDark = OperationalEventAge.bornInBlindWindow(
                            timestamp = event.timestamp,
                            receivedAt = effectiveReceivedAt[event.eventKey],
                            now = currentTime,
                            blindFrom = blindFrom,
                            blindUntil = blindUntil,
                            seenInDb = storedAt != null,
                            resumedAt = blindResumedAt,
                        )
                        if (bornInDark) {
                            if (currentTime - event.timestamp <= OperationalEventAge.BLIND_ANSWER_LIMIT_MS) {
                                true
                            } else {
                                blindOverdueEvents += event
                                false
                            }
                        } else {
                            storedAt != null &&
                                storedAt >= blindFrom &&
                                event.timestamp in blindFrom..blindUntil &&
                                currentTime - event.timestamp <= OperationalEventAge.BLIND_ANSWER_LIMIT_MS &&
                                blindRetryInProgress
                        }
                    }
                }
            }
        }
    }

    private fun mergeBlindOwnEvents(
        batch: OperationalBatch,
        answerableEvents: List<OperationalEvent>,
        currentTime: Long,
        blindUntil: Long,
        blindActive: Boolean,
    ): List<OperationalEvent> {
        val blindOwnKeys: Set<String> = run {
            if (!blindActive) return@run emptySet()
            val oldestAnswered = answerableEvents.filter { !it.own && routable(it) }.minOfOrNull { it.timestamp }
                ?: return@run emptySet()
            val answeredKeys = answerableEvents.mapTo(HashSet()) { it.eventKey }
            batch.events.asSequence()
                .filter {
                    it.own && it.eventKey !in answeredKeys &&
                        it.timestamp <= blindUntil &&
                        it.timestamp <= currentTime &&
                        it.timestamp > oldestAnswered - PAUSE_AUTO_RESUME_MS
                }
                .mapTo(HashSet()) { it.eventKey }
        }
        return (
            if (blindOwnKeys.isEmpty()) {
                answerableEvents
            } else {
                val answeredKeys = answerableEvents.mapTo(HashSet()) { it.eventKey }
                batch.events.filter { it.eventKey in answeredKeys || it.eventKey in blindOwnKeys }
            }
            ).sortedBy { it.timestamp }
    }

    private fun filterCarriedOwnEvents(
        carriedOwnEvents: List<OperationalEvent>,
        batchKeys: Set<String>,
        currentTime: Long,
        blindUntil: Long,
        oldestAnsweredClient: Long?,
    ): List<OperationalEvent> = carriedOwnEvents.asSequence()
        .filter {
            it.own && it.eventKey !in batchKeys && it.eventKey.isNotBlank() && it.body.isNotBlank() &&
                it.body.length <= 4096 && it.timestamp > 0 && it.timestamp <= currentTime &&
                (
                    OperationalEventAge.observableOwn(it.timestamp, currentTime) ||
                        (
                            oldestAnsweredClient != null &&
                                it.timestamp <= blindUntil &&
                                it.timestamp > oldestAnsweredClient - PAUSE_AUTO_RESUME_MS
                            )
                    )
        }
        .distinctBy { it.eventKey }
        .sortedBy { it.timestamp }
        .toList()
        .takeLast(25)

    private suspend fun handleEmptyEventsAndCarried(
        batch: OperationalBatch,
        expiredOutboxIds: Set<String>,
        blindOverdueEvents: List<OperationalEvent>,
        carriedOwnEvents: List<OperationalEvent>,
        currentTime: Long,
        blindFrom: Long,
        blindUntil: Long,
    ) {
        val expiredConfirmations = if (expiredOutboxIds.isNotEmpty() && snapshotCurrent()) {
            cancelExpiredPendingConfirmations(batch.identityHash, expiredOutboxIds)
        } else {
            null
        }
        val collectedBlindOverdue = maybeCollectBlindOverdue(
            batch = batch,
            blindOverdueEvents = blindOverdueEvents,
            carriedOwnEvents = carriedOwnEvents,
            currentTime = currentTime,
            blindFrom = blindFrom,
            blindUntil = blindUntil,
        )
        if (expiredConfirmations == null && !collectedBlindOverdue && settings != null && batch.events.any { !it.own && routable(it) && !isEventSeen(it.eventKey) }) {
            recordSilence(batch, "Mensagem com mais de 5 minutos; o robô não responde mensagens antigas")
        }
    }

    private suspend fun runObserveWithLabelBlockDelivery(
        batch: OperationalBatch,
        bindings: ConversationBindings,
        currentTime: Long,
        agenda: LeituraContatos?,
        observedLeftWaiting: MutableList<String>,
        labelBlockedClientIdRef: Array<String?>,
        labelBlockedConfirmationsRef: MutableList<OutboxEntity>,
    ) {
        var observeCancelled: CancellationException? = null
        try {
            bindings.observeComAgenda(batch.identityHash, batch.displayLabel, currentTime, agenda)
        } catch (cancelled: CancellationException) {
            observeCancelled = cancelled
        }
        val hasLeftWaiting = observedLeftWaiting.isNotEmpty()
        val hasConfirmations = labelBlockedConfirmationsRef.isNotEmpty()
        if (hasLeftWaiting || hasConfirmations) {
            val capturedLeft = observedLeftWaiting.distinct()
            val capturedClientId = labelBlockedClientIdRef[0]?.takeIf { it.isNotBlank() }
            val capturedConfirmations = labelBlockedConfirmationsRef.distinctBy { it.id }
            var firstError: Throwable? = null
            var vmError: VirtualMachineError? = null
            withContext(NonCancellable) {
                if (capturedConfirmations.isNotEmpty()) {
                    try {
                        val unwarned = capturedConfirmations.filter {
                            settings?.isConfirmationWarningRecorded(it.id) != true &&
                                savedOrderStillStands(it.deduplicationKey)
                        }
                        if (unwarned.isNotEmpty()) {
                            recordUnsentConfirmationWarning(
                                capturedClientId,
                                unwarned,
                                fallbackConversationId = batch.identityHash,
                            )
                        }
                    } catch (vm: VirtualMachineError) {
                        vmError = vm
                    } catch (error: Throwable) {
                        firstError = mergePostCommitError(firstError, error)
                    }
                }
                if (vmError == null && capturedLeft.isNotEmpty()) {
                    try {
                        deliverOwnerNotices(
                            capturedLeft.map { OwnerNotice.LeftWaiting(it, resetThrottle = true) },
                        )
                    } catch (vm: VirtualMachineError) {
                        vmError = vm
                    } catch (error: Throwable) {
                        firstError = mergePostCommitError(firstError, error)
                    }
                }
                observedLeftWaiting.clear()
                labelBlockedClientIdRef[0] = null
                labelBlockedConfirmationsRef.clear()
            }
            val fatal = vmError
            if (fatal != null) throw fatal
            val secondary = firstError
            if (secondary != null) {
                if (observeCancelled != null) {
                    addSuppressedToSameClassRoot(observeCancelled, secondary)
                } else {
                    throw secondary
                }
            }
        }
        if (observeCancelled != null) throw observeCancelled
    }

    private suspend fun continueAfterObserveCheck(
        capturedEpoch: Long,
        batch: OperationalBatch,
        currentTime: Long,
        blindFrom: Long,
        blindUntil: Long,
        blindOverdueEvents: List<OperationalEvent>,
        events: List<OperationalEvent>,
        carriedOwn: List<OperationalEvent>,
        carriedOwnEvents: List<OperationalEvent>,
        eventsAndCarried: List<OperationalEvent>,
        expiredOutboxIds: Set<String>,
        wasEnabled: Boolean,
        bindings: ConversationBindings,
        observedLeftWaiting: MutableList<String>,
    ): DispatchStep {
        val collectors = ContinueTxCollectors(observedLeftWaiting)
        val txContext = ContinueTxContext(
            batch = batch,
            currentTime = currentTime,
            events = events,
            carriedOwn = carriedOwn,
            eventsAndCarried = eventsAndCarried,
            expiredOutboxIds = expiredOutboxIds,
            wasEnabled = wasEnabled,
            bindings = bindings,
            outboxOwnCutoff = activeOwnSpeechCutoff(currentTime),
        )
        val txResult: ContinueTxResult = try {
            db.runCommittedTransaction<ContinueTxResult>(
                needsPostCommit = { result -> needsContinuePostCommit(result) },
                postCommit = { result -> runContinuePostCommit(batch.identityHash, result) },
            ) {
                collectors.clear()
                val txOutcome = evaluateContinueTransaction(txContext, collectors)
                collectors.toResult(txOutcome)
            }
        } catch (_: StaleBatchException) {
            collectors.clear()
            pauseForOwnerSpeechOfStaleBatch(
                batch.identityHash,
                batch.displayLabel,
                eventsAndCarried.filter { it.own },
                currentTime,
            )
            ContinueTxResult(outcome = TransactionOutcome.Nothing)
        }

        // Avisos, limpeza LGPD e efeitos de cota já rodaram em postCommit sob NonCancellable.
        // Aqui seguem apenas fluxos canceláveis (Nothing/blindOverdue, Silent e Dispatch).
        return when (val outcome = txResult.outcome) {
            TransactionOutcome.Nothing -> {
                if (blindOverdueEvents.isNotEmpty() && events.none { !it.own && !it.media }) {
                    maybeCollectBlindOverdue(
                        batch = batch,
                        blindOverdueEvents = blindOverdueEvents,
                        carriedOwnEvents = carriedOwnEvents,
                        currentTime = currentTime,
                        blindFrom = blindFrom,
                        blindUntil = blindUntil,
                    )
                }
                DispatchStep.Finished(null)
            }
            is TransactionOutcome.Silent -> {
                if (txResult.erasedClientIds.isEmpty() && txResult.erasedExclusiveConversationIds.isEmpty()) {
                    recordSilence(batch, outcome.reason, outcome.clientId)
                }
                DispatchStep.Finished(null)
            }
            TransactionOutcome.GlobalQuotaPaused,
            is TransactionOutcome.ConversationQuotaPaused,
            -> DispatchStep.Finished(null)
            is TransactionOutcome.Dispatch -> {
                lastCarriedOutboxId = outcome.carriedOutboxId
                onDispatch(outcome.binding)
                val state = DispatchState(
                    capturedEpoch = capturedEpoch,
                    expectedClient = requireNotNull(outcome.binding.clientId),
                    generation = outcome.binding.automationSince,
                    items = outcome.items,
                    erasedClientIds = txResult.erasedClientIds,
                    erasedClientIdSet = txResult.erasedClientIds.toSet(),
                    erasedExclusiveConversationIds = txResult.erasedExclusiveConversationIds,
                )
                dispatching = state
                continueDispatchLoop(
                    state = state,
                    startIndex = 0,
                    pacedNow = false,
                    batch = batch,
                )
            }
        }
    }

    private fun needsContinuePostCommit(txResult: ContinueTxResult): Boolean =
        txResult.ownerNotices.isNotEmpty() ||
            txResult.expiredConfirmationRows.isNotEmpty() ||
            txResult.droppedConfirmationRows.isNotEmpty() ||
            txResult.unsentConfirmationRows.isNotEmpty() ||
            txResult.erasedClientIds.isNotEmpty() ||
            txResult.erasedExclusiveConversationIds.isNotEmpty() ||
            txResult.erasedOrderIds.isNotEmpty() ||
            (
                settings != null && (
                    txResult.outcome == TransactionOutcome.GlobalQuotaPaused ||
                        txResult.outcome is TransactionOutcome.ConversationQuotaPaused
                    )
                )

    private suspend fun runContinuePostCommit(
        conversationId: String,
        txResult: ContinueTxResult,
    ) {
        var firstError: Throwable? = null
        suspend fun runStep(step: suspend () -> Unit) {
            try {
                step()
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (error: Throwable) {
                firstError = mergePostCommitError(firstError, error)
            }
        }
        val erasedClientIdSet = txResult.erasedClientIds.toSet()
        val noticesToDeliver = if (txResult.erasedOrderIds.isEmpty()) {
            txResult.ownerNotices
        } else {
            val erasedOrderSet = txResult.erasedOrderIds.toSet()
            txResult.ownerNotices.filterNot { it is OwnerNotice.OrderCreated && it.orderId in erasedOrderSet }
        }
        if (noticesToDeliver.isNotEmpty()) {
            runStep { deliverOwnerNotices(noticesToDeliver) }
        }
        if (txResult.expiredConfirmationRows.isNotEmpty()) {
            runStep {
                recordUnsentConfirmationWarning(
                    txResult.expiredConfirmationClientId,
                    txResult.expiredConfirmationRows,
                    fallbackConversationId = conversationId,
                    erasedClientIds = erasedClientIdSet,
                )
            }
        }
        if (txResult.droppedConfirmationRows.isNotEmpty()) {
            runStep {
                recordUnsentConfirmationWarning(
                    txResult.droppedConfirmationClientId,
                    txResult.droppedConfirmationRows,
                    fallbackConversationId = conversationId,
                    erasedClientIds = erasedClientIdSet,
                )
            }
        }
        if (txResult.unsentConfirmationRows.isNotEmpty()) {
            runStep {
                recordUnsentConfirmationWarning(
                    txResult.unsentConfirmationClientId,
                    txResult.unsentConfirmationRows,
                    fallbackConversationId = conversationId,
                    erasedClientIds = erasedClientIdSet,
                )
            }
        }
        if (txResult.erasedClientIds.isNotEmpty() || txResult.erasedExclusiveConversationIds.isNotEmpty()) {
            runStep {
                settings?.clearErasedClientData(
                    txResult.erasedClientIds,
                    txResult.erasedExclusiveConversationIds,
                )
            }
        }
        if (txResult.erasedExclusiveConversationIds.isNotEmpty()) {
            runStep { deliverErasedConversations(txResult.erasedExclusiveConversationIds) }
        }
        if (txResult.erasedOrderIds.isNotEmpty()) {
            runStep { deliverErasedOrders(txResult.erasedOrderIds) }
        }
        when (val outcome = txResult.outcome) {
            TransactionOutcome.GlobalQuotaPaused -> runStep { settings?.pauseForGlobalHourlyLimit() }
            is TransactionOutcome.ConversationQuotaPaused ->
                runStep { settings?.recordConversationQuotaPause(conversationId, outcome.reason, outcome.generation) }
            else -> Unit
        }
        val error = firstError
        if (error != null) throw error
    }

    // ---- Etapas fatiadas da transação de continueAfterObserveCheck (mantém DEX < 256 regs) ----

    private suspend fun cancelAllPendingInTx(
        conversationId: String,
        collectors: ContinueTxCollectors,
    ) {
        val dao = db.dao()
        val unwarned = dao.pendingConfirmations(conversationId).filter {
            settings?.isConfirmationWarningRecorded(it.id) != true && savedOrderStillStands(it.deduplicationKey)
        }
        dao.cancelPendingOutbox(conversationId)
        if (unwarned.isNotEmpty()) {
            collectors.unsentConfirmationRows += unwarned
            collectors.unsentConfirmationClientId = dao.messagingBinding(conversationId)?.clientId
                ?: dao.conversation(conversationId)?.clientId ?: ""
        }
    }

    private suspend fun evaluateContinueTransaction(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
    ): TransactionOutcome {
        if (!snapshotCurrent()) throw StaleBatchException()
        val dao = db.dao()
        val loadedBinding = ctx.bindings.get(ctx.batch.identityHash)
        if (loadedBinding != null && loadedBinding.blocked) {
            return handleBlockedBindingInTx(ctx, loadedBinding)
        }
        cancelExpiredOutboxInTx(ctx, loadedBinding, collectors)
        val resumeState = resolveAutoResumeInTx(ctx, loadedBinding, collectors)
        val resumedBinding = resumeState.resumedBinding
        val initialClientId = resumedBinding?.clientId
        val missingLinkedClient = initialClientId != null && dao.client(initialClientId) == null
        val duplicateLinkedClient = initialClientId != null &&
            ctx.bindings.clientLinkedElsewhere(ctx.batch.identityHash, initialClientId)
        val disabled = !(resumedBinding == null || resumedBinding.paused || missingLinkedClient || duplicateLinkedClient) && !enabled()
        if ((disabled || (resumeState.expiredPause && !resumeState.canAutoResume)) && listenerDroppedWhileOn()) {
            throw StaleBatchException()
        }
        val initialBinding = resumedBinding?.let { ctx.bindings.pullBackFutureMarksIfNeeded(it, ctx.currentTime) ?: it }
        val ownAutomationSince = maxOf(
            resumedBinding?.let { effectiveOwnClockMark(it.automationSince, ctx.currentTime) } ?: 0L,
            ctx.outboxOwnCutoff,
        )
        if (initialBinding == null || initialBinding.paused || missingLinkedClient || duplicateLinkedClient || disabled) {
            return handleInactiveOrPausedBindingInTx(
                ctx = ctx,
                collectors = collectors,
                resumedBinding = resumedBinding,
                initialBinding = initialBinding,
                ownAutomationSince = ownAutomationSince,
                missingLinkedClient = missingLinkedClient,
                duplicateLinkedClient = duplicateLinkedClient,
                disabled = disabled,
            )
        }
        val ownState = evaluateOwnAndSuppressedInTx(
            ctx = ctx,
            collectors = collectors,
            initialBinding = initialBinding,
            ownAutomationSince = ownAutomationSince,
            initialSuppressedExpiry = resumeState.suppressedExpiredOwnExpiry,
        )
        if (ownState.pausedOutcome != null) return ownState.pausedOutcome
        val classified = classifyInboundEventsInTx(
            ctx = ctx,
            initialBinding = initialBinding,
            suppressedByExpiredOwnEvents = ownState.suppressedEvents,
            suppressedByExpiredOwnKeys = ownState.suppressedKeys,
        )
        if (classified.ignoredInbound.isNotEmpty()) {
            if (!snapshotCurrent()) throw StaleBatchException()
            for (event in classified.ignoredInbound) {
                dao.insertEvent(InboundEventEntity(event.eventKey, ctx.currentTime))
            }
        }
        if (classified.eligibleInbound.isEmpty()) {
            claimRepeatsInTx(classified.repeatedInbound, ctx.currentTime)
        }
        if (!conversationEngine.acceptsTurns(db)) {
            return handleStoreNotRegisteredInTx(ctx, initialBinding, classified)
        }
        if (classified.eligibleInbound.isEmpty()) {
            return resolveNoEligibleInboundInTx(
                ctx = ctx,
                collectors = collectors,
                initialBinding = initialBinding,
                classified = classified,
                newOwnEcho = ownState.newOwnEcho,
            )
        }
        return resolveEligibleInboundInTx(
            ctx = ctx,
            collectors = collectors,
            initialBinding = initialBinding,
            classified = classified,
        )
    }

    private suspend fun handleBlockedBindingInTx(
        ctx: ContinueTxContext,
        loadedBinding: ConversationBinding,
    ): TransactionOutcome {
        val dao = db.dao()
        dao.cancelPendingOutbox(ctx.batch.identityHash)
        var newInbound = false
        for (event in ctx.eventsAndCarried) {
            if (dao.insertEvent(InboundEventEntity(event.eventKey, ctx.currentTime)) != -1L &&
                !event.own &&
                routable(event)
            ) {
                newInbound = true
            }
        }
        if (newInbound) dao.leaveOutboxBehind(ctx.batch.identityHash, Long.MAX_VALUE)
        return if (newInbound) {
            TransactionOutcome.Silent(
                "Conversa bloqueada; o robô não responde",
                activeClientId(loadedBinding.clientId),
            )
        } else {
            TransactionOutcome.Nothing
        }
    }

    private suspend fun cancelExpiredOutboxInTx(
        ctx: ContinueTxContext,
        loadedBinding: ConversationBinding?,
        collectors: ContinueTxCollectors,
    ) {
        if (ctx.expiredOutboxIds.isEmpty()) return
        val dao = db.dao()
        val cancelledExpired = mutableListOf<OutboxEntity>()
        for (row in dao.pendingConfirmations(ctx.batch.identityHash)) {
            if (row.id in ctx.expiredOutboxIds &&
                dao.cancelOutboxById(row.id) == 1 &&
                settings?.isConfirmationWarningRecorded(row.id) != true
            ) {
                cancelledExpired += row
            }
        }
        if (cancelledExpired.isNotEmpty()) {
            collectors.expiredConfirmationClientId = loadedBinding?.clientId
                ?: dao.conversation(ctx.batch.identityHash)?.clientId ?: ""
            collectors.expiredConfirmationRows += cancelledExpired
        }
    }

    private suspend fun resolveAutoResumeInTx(
        ctx: ContinueTxContext,
        loadedBinding: ConversationBinding?,
        collectors: ContinueTxCollectors,
    ): AutoResumeTxState {
        val dao = db.dao()
        val expiredByPause = loadedBinding != null && pauseExpired(loadedBinding, ctx.currentTime)
        val expiredByLoop = loadedBinding != null && !expiredByPause &&
            loopHandoffExpired(loadedBinding, dao.conversation(ctx.batch.identityHash), ctx.currentTime)
        val expiredPause = expiredByPause || expiredByLoop
        val canAutoResume = expiredPause && ctx.wasEnabled && enabled()
        if (!canAutoResume) {
            return AutoResumeTxState(
                resumedBinding = loadedBinding,
                expiredPause = expiredPause,
                canAutoResume = false,
                suppressedExpiredOwnExpiry = null,
            )
        }
        val binding = requireNotNull(loadedBinding)
        val pauseOriginAt = if (expiredByPause) binding.pausedAt else requireNotNull(binding.attentionAt)
        val ownSpeechAfter = maxOf(
            effectiveOwnClockMark(pauseOriginAt, ctx.currentTime),
            effectiveOwnClockMark(binding.automationSince, ctx.currentTime),
            ctx.outboxOwnCutoff,
        )
        val ownSpeechCandidates = ctx.eventsAndCarried.filter { it.own && it.timestamp > ownSpeechAfter }
        val seenOwnKeys = if (ownSpeechCandidates.isEmpty()) {
            emptySet()
        } else {
            dao.inboundEventsByKeys(ownSpeechCandidates.map { it.eventKey }).mapTo(HashSet()) { it.eventKey }
        }
        val unseenCandidateOwn = ownSpeechCandidates.filter { it.eventKey !in seenOwnKeys }
        val newOwnSpeech = unseenCandidateOwn.filter { isHumanOwnSpeech(ctx.batch.identityHash, it) }
        val maxNewOwnAt = newOwnSpeech.maxOfOrNull { it.timestamp }
        val expiredOwnExpiry = if (
            maxNewOwnAt != null &&
            ctx.currentTime - maxNewOwnAt >= PAUSE_AUTO_RESUME_MS
        ) {
            addClampedPauseWindow(maxNewOwnAt)
        } else {
            null
        }
        val resumeFloor = if (
            ctx.currentTime <= Long.MAX_VALUE - FUTURE_GENERATION_TOLERANCE_MS &&
            binding.automationSince > ctx.currentTime + FUTURE_GENERATION_TOLERANCE_MS
        ) {
            0L
        } else {
            binding.automationSince
        }
        val hasClientAfterExpiredOwn = expiredOwnExpiry != null &&
            ctx.events.any { !it.own && routable(it) && it.timestamp > resumeFloor && it.timestamp >= expiredOwnExpiry }
        val hasNewOwnerSpeech = newOwnSpeech.isNotEmpty() && !hasClientAfterExpiredOwn
        var suppressedExpiry: Long? = null
        if (hasClientAfterExpiredOwn) {
            if (!snapshotCurrent()) throw StaleBatchException()
            for (event in unseenCandidateOwn) {
                dao.insertEvent(InboundEventEntity(event.eventKey, ctx.currentTime))
            }
            suppressedExpiry = expiredOwnExpiry
        }
        if (expiredByLoop && !hasNewOwnerSpeech) {
            cancelAllPendingInTx(ctx.batch.identityHash, collectors)
        }
        val resumedBinding = if (!hasNewOwnerSpeech && ctx.bindings.autoResumeIfExpired(ctx.batch.identityHash, ctx.currentTime)) {
            collectors.ownerNotices += OwnerNotice.LeftWaiting(ctx.batch.identityHash, resetThrottle = true)
            ctx.bindings.get(ctx.batch.identityHash)
        } else {
            loadedBinding
        }
        return AutoResumeTxState(
            resumedBinding = resumedBinding,
            expiredPause = expiredPause,
            canAutoResume = true,
            suppressedExpiredOwnExpiry = suppressedExpiry,
        )
    }

    private suspend fun handleInactiveOrPausedBindingInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        resumedBinding: ConversationBinding?,
        initialBinding: ConversationBinding?,
        ownAutomationSince: Long,
        missingLinkedClient: Boolean,
        duplicateLinkedClient: Boolean,
        disabled: Boolean,
    ): TransactionOutcome {
        if (!snapshotCurrent()) throw StaleBatchException()
        val dao = db.dao()
        cancelAllPendingInTx(ctx.batch.identityHash, collectors)
        var ownSeen = false
        var ownSpeechAt = 0L
        var newInbound = false
        for (event in ctx.eventsAndCarried) {
            if (dao.insertEvent(InboundEventEntity(event.eventKey, ctx.currentTime)) != -1L) {
                if (event.own) {
                    if (event.timestamp > ownAutomationSince && isHumanOwnSpeech(ctx.batch.identityHash, event)) {
                        ownSeen = true
                        ownSpeechAt = maxOf(ownSpeechAt, event.timestamp)
                    }
                } else if (routable(event)) {
                    newInbound = true
                }
            }
        }
        if (newInbound) dao.leaveOutboxBehind(ctx.batch.identityHash, Long.MAX_VALUE)
        if (initialBinding != null) {
            when {
                duplicateLinkedClient -> ctx.bindings.pause(ctx.batch.identityHash, now = 0L)
                ownSeen -> {
                    if (stoppedNotUnderstanding(initialBinding, dao.conversation(ctx.batch.identityHash))) {
                        collectors.ownerNotices += OwnerNotice.LeftWaiting(ctx.batch.identityHash, resetThrottle = true)
                    }
                    ctx.bindings.pause(
                        ctx.batch.identityHash,
                        now = ownPauseAt(ownSpeechAt, ctx.currentTime, resumedBinding?.pausedAt ?: 0L),
                    )
                }
            }
        }
        if (ownSeen && initialBinding == null) {
            dao.saveMessagingBinding(
                ownerPausedBinding(ctx.batch.identityHash, ctx.batch.displayLabel, ownSpeechAt, ctx.currentTime),
            )
        }
        val silenceReason = when {
            duplicateLinkedClient && (newInbound || (initialBinding != null && !initialBinding.paused)) ->
                "Cliente ligado a mais de uma conversa; o robô pausou por segurança"
            missingLinkedClient && newInbound ->
                "Vínculo da conversa sem cliente cadastrado; o robô não respondeu"
            ownSeen && initialBinding != null && !initialBinding.paused ->
                "Você respondeu nesta conversa; o robô volta nela 1 hora depois da sua última mensagem"
            (disabled || !ctx.wasEnabled) && newInbound ->
                "Robô desligado; não respondeu"
            initialBinding?.paused == true && newInbound ->
                pausedConversationReason(initialBinding)
            initialBinding == null && newInbound ->
                "Conversa sem vínculo disponível; o robô não respondeu"
            else -> null
        }
        val silentClientId = activeClientId(initialBinding?.clientId)
        return silenceReason?.let { TransactionOutcome.Silent(it, silentClientId) } ?: TransactionOutcome.Nothing
    }

    private suspend fun evaluateOwnAndSuppressedInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        initialBinding: ConversationBinding,
        ownAutomationSince: Long,
        initialSuppressedExpiry: Long?,
    ): OwnEvaluationTxState {
        val dao = db.dao()
        var unseenOwn = false
        var unseenOwnAt = 0L
        var newOwnEcho = false
        var suppressedExpiry = initialSuppressedExpiry
        for (event in ctx.eventsAndCarried.filter { it.own && it.timestamp > ownAutomationSince }) {
            if (dao.insertEvent(InboundEventEntity(event.eventKey, ctx.currentTime)) != -1L) {
                if (isHumanOwnSpeech(ctx.batch.identityHash, event)) {
                    unseenOwn = true
                    unseenOwnAt = maxOf(unseenOwnAt, event.timestamp)
                } else {
                    newOwnEcho = true
                }
            }
        }
        if (unseenOwn) {
            val withinPause = ctx.currentTime - unseenOwnAt < PAUSE_AUTO_RESUME_MS
            val ownExpiry = addClampedPauseWindow(unseenOwnAt)
            val hasClientAfterOwn = !withinPause && ctx.events.any {
                !it.own && routable(it) && it.timestamp > initialBinding.automationSince && it.timestamp >= ownExpiry
            }
            if (withinPause || !hasClientAfterOwn) {
                if (!snapshotCurrent()) throw StaleBatchException()
                cancelAllPendingInTx(ctx.batch.identityHash, collectors)
                if (stoppedNotUnderstanding(initialBinding, dao.conversation(ctx.batch.identityHash))) {
                    collectors.ownerNotices += OwnerNotice.LeftWaiting(ctx.batch.identityHash, resetThrottle = true)
                }
                ctx.bindings.pause(ctx.batch.identityHash, now = ownPauseAt(unseenOwnAt, ctx.currentTime))
                return OwnEvaluationTxState(
                    pausedOutcome = TransactionOutcome.Silent(
                        "Você respondeu nesta conversa; o robô volta nela 1 hora depois da sua última mensagem",
                        activeClientId(initialBinding.clientId),
                    ),
                )
            }
            suppressedExpiry = maxOf(suppressedExpiry ?: Long.MIN_VALUE, ownExpiry)
        }
        val suppressedEvents = suppressedExpiry?.let { expiry ->
            ctx.events.filter { !it.own && routable(it) && it.timestamp < expiry }
        }.orEmpty()
        val suppressedKeys = suppressedEvents.mapTo(HashSet()) { it.eventKey }
        if (suppressedKeys.isNotEmpty()) {
            if (!snapshotCurrent()) throw StaleBatchException()
            claimUnanswered(ctx, suppressedEvents)
            val suppressedOutboxIds = suppressedKeys.mapTo(HashSet()) { "reply:$it" }
            val cancelledRows = mutableListOf<OutboxEntity>()
            for (row in dao.pendingConfirmations(ctx.batch.identityHash)) {
                if (row.id in suppressedOutboxIds &&
                    dao.cancelOutboxById(row.id) == 1 &&
                    settings?.isConfirmationWarningRecorded(row.id) != true
                ) {
                    cancelledRows += row
                }
            }
            if (cancelledRows.isNotEmpty()) {
                collectors.droppedConfirmationClientId = initialBinding.clientId
                    ?: dao.conversation(ctx.batch.identityHash)?.clientId ?: ""
                collectors.droppedConfirmationRows += cancelledRows
            }
        }
        return OwnEvaluationTxState(
            newOwnEcho = newOwnEcho,
            suppressedEvents = suppressedEvents,
            suppressedKeys = suppressedKeys,
        )
    }

    private suspend fun classifyInboundEventsInTx(
        ctx: ContinueTxContext,
        initialBinding: ConversationBinding,
        suppressedByExpiredOwnEvents: List<OperationalEvent>,
        suppressedByExpiredOwnKeys: Set<String>,
    ): ClassifiedInboundTx {
        val dao = db.dao()
        val inboundInWindow = ctx.events.filter {
            !it.own && it.eventKey !in suppressedByExpiredOwnKeys && it.timestamp > initialBinding.automationSince
        }
        val seenInboundKeys = if (inboundInWindow.isEmpty()) {
            emptySet()
        } else {
            dao.inboundEventsByKeys(inboundInWindow.map { it.eventKey }).mapTo(HashSet()) { it.eventKey }
        }
        val seenInboundTimestamps = inboundInWindow.asSequence()
            .filter { it.eventKey in seenInboundKeys }
            .map { it.timestamp }
            .toSet()
        val ownInEvents = ctx.events.withIndex()
            .filter { it.value.own && it.value.timestamp > initialBinding.automationSince }
        val ownInCarried = ctx.carriedOwn.filter { it.timestamp > initialBinding.automationSince }
        fun hasOwnBetween(prev: OperationalEvent, prevIdx: Int, curr: OperationalEvent, currIdx: Int): Boolean {
            val inBatch = ownInEvents.any { (ownIdx, own) ->
                (own.timestamp > prev.timestamp || (own.timestamp == prev.timestamp && ownIdx > prevIdx)) &&
                    (own.timestamp < curr.timestamp || (own.timestamp == curr.timestamp && ownIdx < currIdx))
            }
            if (inBatch) return true
            return ownInCarried.any { own -> own.timestamp in prev.timestamp..curr.timestamp }
        }
        val ignoredInbound = suppressedByExpiredOwnEvents.toMutableList()
        val repeatedInbound = mutableListOf<OperationalEvent>()
        val eligibleInbound = mutableListOf<OperationalEvent>()
        var prevCustomer: OperationalEvent? = null
        var prevCustomerIdx = -1
        var prevAwaitingReply = false
        var prevInThisBatch = false
        var prevReplyKey: String? = null
        fun forgetPrev() {
            prevCustomer = null
            prevCustomerIdx = -1
            prevAwaitingReply = false
            prevInThisBatch = false
            prevReplyKey = null
        }
        for ((eventIdx, event) in ctx.events.withIndex()) {
            if (event.own || event.eventKey in suppressedByExpiredOwnKeys || event.timestamp <= initialBinding.automationSince) {
                continue
            }
            val normalizedBody = if (event.media) "" else normalizeRepeatBody(event.body)
            if (event.eventKey in seenInboundKeys) {
                if (normalizedBody.isEmpty()) {
                    forgetPrev()
                } else {
                    val outbox = dao.outboxMessage("reply:${event.eventKey}")
                        ?.takeIf { it.conversationId == ctx.batch.identityHash }
                    val prior = prevCustomer
                    val continuedPendingRepeat = outbox == null &&
                        prior != null &&
                        prevAwaitingReply &&
                        normalizeRepeatBody(prior.body) == normalizedBody &&
                        !hasOwnBetween(prior, prevCustomerIdx, event, eventIdx)
                    if (!continuedPendingRepeat) {
                        prevInThisBatch = false
                        prevReplyKey = outbox?.deduplicationKey
                    }
                    prevCustomer = event
                    prevCustomerIdx = eventIdx
                    prevAwaitingReply = (outbox?.state == "PENDING" && outbox.attempts < 3) || continuedPendingRepeat
                }
                continue
            }
            if (!routable(event)) {
                ignoredInbound += event
                forgetPrev()
                continue
            }
            if (event.timestamp < initialBinding.lastProcessedAt) continue
            if (event.timestamp == initialBinding.lastProcessedAt && event.timestamp !in seenInboundTimestamps) {
                ignoredInbound += event
                forgetPrev()
                continue
            }
            val prior = prevCustomer
            val priorIsFirstToProcess = if (prevInThisBatch) eligibleInbound.size == 1 else eligibleInbound.isEmpty()
            val isUnansweredRepeat = normalizedBody.isNotEmpty() &&
                prior != null &&
                prevAwaitingReply &&
                normalizeRepeatBody(prior.body) == normalizedBody &&
                !hasOwnBetween(prior, prevCustomerIdx, event, eventIdx) &&
                priorIsFirstToProcess &&
                conversationEngine.isRedundantRepeat(
                    db,
                    ctx.batch.identityHash,
                    event.body,
                    if (prevInThisBatch) null else prevReplyKey,
                    ctx.currentTime,
                )
            if (isUnansweredRepeat) {
                repeatedInbound += event
                prevCustomer = event
                prevCustomerIdx = eventIdx
                continue
            }
            eligibleInbound += event
            if (normalizedBody.isNotEmpty()) {
                prevCustomer = event
                prevCustomerIdx = eventIdx
                prevAwaitingReply = true
                prevInThisBatch = true
                prevReplyKey = null
            } else {
                forgetPrev()
            }
        }
        return ClassifiedInboundTx(
            inboundInWindow = inboundInWindow,
            ignoredInbound = ignoredInbound,
            repeatedInbound = repeatedInbound,
            eligibleInbound = eligibleInbound,
            repeatedMaxTimestamp = repeatedInbound.maxOfOrNull { it.timestamp } ?: 0L,
        )
    }

    /** O robô viu [events] e não vai responder: ficam gravadas, e a confirmação que vier depois não vale para o que já tinha saído. */
    private suspend fun claimUnanswered(ctx: ContinueTxContext, events: List<OperationalEvent>) {
        val dao = db.dao()
        val fresh = events.filter { dao.insertEvent(InboundEventEntity(it.eventKey, ctx.currentTime)) != -1L }
        if (fresh.any { !it.own && routable(it) }) dao.leaveOutboxBehind(ctx.batch.identityHash, Long.MAX_VALUE)
    }

    private suspend fun claimRepeatsInTx(repeatedInbound: List<OperationalEvent>, currentTime: Long) {
        if (repeatedInbound.isEmpty()) return
        if (!snapshotCurrent()) throw StaleBatchException()
        val dao = db.dao()
        for (event in repeatedInbound) {
            dao.insertEvent(InboundEventEntity(event.eventKey, currentTime))
        }
    }

    private suspend fun handleStoreNotRegisteredInTx(
        ctx: ContinueTxContext,
        initialBinding: ConversationBinding,
        classified: ClassifiedInboundTx,
    ): TransactionOutcome {
        if (classified.eligibleInbound.isEmpty()) return TransactionOutcome.Nothing
        if (!snapshotCurrent()) throw StaleBatchException()
        val dao = db.dao()
        dao.cancelPendingOutbox(ctx.batch.identityHash)
        claimUnanswered(ctx, classified.eligibleInbound)
        claimRepeatsInTx(classified.repeatedInbound, ctx.currentTime)
        dao.saveMessagingBinding(
            initialBinding.copy(
                lastProcessedAt = maxOf(
                    initialBinding.lastProcessedAt,
                    classified.eligibleInbound.maxOf { it.timestamp },
                    classified.repeatedMaxTimestamp,
                ),
            ),
        )
        return TransactionOutcome.Silent(
            STORE_NOT_REGISTERED_SILENCE,
            activeClientId(initialBinding.clientId),
        )
    }

    private suspend fun resolveNoEligibleInboundInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        initialBinding: ConversationBinding,
        classified: ClassifiedInboundTx,
        newOwnEcho: Boolean,
    ): TransactionOutcome {
        val dao = db.dao()
        val existingClient = initialBinding.clientId ?: return TransactionOutcome.Nothing
        val effectiveBinding = if (classified.repeatedInbound.isNotEmpty()) {
            val nextProcessedAt = maxOf(initialBinding.lastProcessedAt, classified.repeatedMaxTimestamp)
            if (nextProcessedAt > initialBinding.lastProcessedAt) {
                initialBinding.copy(lastProcessedAt = nextProcessedAt).also { dao.saveMessagingBinding(it) }
            } else {
                initialBinding
            }
        } else {
            initialBinding
        }
        val inboundEvents = classified.inboundInWindow.filter { routable(it) }
        val batchOutboxIds = inboundEvents.asSequence().map { "reply:${it.eventKey}" }.toSet()
        val latestInbound = inboundEvents.lastOrNull()
        val watermarkCheck = checkNoEligibleAfterWatermarkInTx(
            ctx = ctx,
            collectors = collectors,
            initialBinding = initialBinding,
            effectiveBinding = effectiveBinding,
            existingClient = existingClient,
            inboundInWindow = classified.inboundInWindow,
            batchOutboxIds = batchOutboxIds,
            latestInbound = latestInbound,
        ) ?: return TransactionOutcome.Nothing
        val shouldResetBackoff = resetBackoffOnEmpty || classified.ignoredInbound.isNotEmpty() || newOwnEcho
        val session = dao.conversation(ctx.batch.identityHash)
        val stillWaitingForStore = isWaitingForStore(initialBinding, session)
        val activePromptSession = session != null &&
            !initialBinding.paused &&
            !initialBinding.blocked &&
            !stillWaitingForStore &&
            session.step != "HANDOFF" &&
            !isLegacyHumanStep(session)
        val collected = collectNoEligiblePendingRowsInTx(
            conversationId = ctx.batch.identityHash,
            existingClient = existingClient,
            batchOutboxIds = batchOutboxIds,
            latestInbound = requireNotNull(latestInbound),
            confirmationsOnly = watermarkCheck.confirmationsOnly,
            stillWaitingForStore = stillWaitingForStore,
            activePromptSession = activePromptSession,
            collectors = collectors,
        )
        if (collected.pendingRows.isEmpty()) return TransactionOutcome.Nothing
        if (!snapshotCurrent()) throw StaleBatchException()
        val quota = settings?.checkOperationalQuota(ctx.batch.identityHash, ctx.currentTime, initialBinding.automationSince)
            ?: OperationalQuotaResult.ALLOWED
        return buildNoEligibleQuotaOutcomeInTx(
            ctx = ctx,
            collectors = collectors,
            effectiveBinding = effectiveBinding,
            existingClient = existingClient,
            quota = quota,
            shouldResetBackoff = shouldResetBackoff,
            collected = collected,
        )
    }

    private suspend fun checkNoEligibleAfterWatermarkInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        initialBinding: ConversationBinding,
        effectiveBinding: ConversationBinding,
        existingClient: String,
        inboundInWindow: List<OperationalEvent>,
        batchOutboxIds: Set<String>,
        latestInbound: OperationalEvent?,
    ): WatermarkRetryCheck? {
        if (latestInbound != null && latestInbound.timestamp == effectiveBinding.lastProcessedAt) {
            return WatermarkRetryCheck(confirmationsOnly = false)
        }
        val dao = db.dao()
        val latestSeenTimestamp = inboundInWindow.lastOrNull()?.timestamp
        val withinWatermark = latestSeenTimestamp != null && latestSeenTimestamp >= effectiveBinding.lastProcessedAt
        // Caminho frio (43561456 + 24ca3c62): quando a mensagem regular posterior que avançou lastProcessedAt já expirou
        // aos 30 min mas segue no lote e em inbound_events, permite apenas confirmationsOnly (nunca survivorRetry).
        val hasExpiredSeenAfterWatermark = if (latestSeenTimestamp != null && latestSeenTimestamp < effectiveBinding.lastProcessedAt) {
            val answerableKeys = ctx.events.mapTo(HashSet()) { it.eventKey }
            val expiredCandidateKeys = ctx.batch.events.asSequence()
                .filter {
                    !it.own &&
                        it.eventKey !in answerableKeys &&
                        it.timestamp >= effectiveBinding.lastProcessedAt &&
                        it.timestamp > initialBinding.automationSince
                }
                .map { it.eventKey }
                .toList()
            expiredCandidateKeys.isNotEmpty() && dao.inboundEventsByKeys(expiredCandidateKeys).isNotEmpty()
        } else {
            false
        }
        var confirmationsOnly = false
        var survivorRetry = false
        if (withinWatermark || hasExpiredSeenAfterWatermark) {
            val confirmationResult = eligiblePendingConfirmations(ctx.batch.identityHash, batchOutboxIds)
            if (confirmationResult.cancelledUnwarned.isNotEmpty()) {
                if (!snapshotCurrent()) throw StaleBatchException()
                collectors.droppedConfirmationClientId = existingClient
                collectors.droppedConfirmationRows += confirmationResult.cancelledUnwarned
            }
            confirmationsOnly = confirmationResult.eligible.isNotEmpty()
            if (withinWatermark && !confirmationsOnly && latestInbound != null) {
                val latestOutbox = dao.outboxMessage("reply:${latestInbound.eventKey}")
                    ?.takeIf { it.conversationId == ctx.batch.identityHash }
                survivorRetry = if (latestOutbox != null) {
                    latestOutbox.state == "PENDING" && latestOutbox.attempts < 3
                } else {
                    dao.pendingOutboxForConversation(ctx.batch.identityHash).any {
                        it.state == "PENDING" &&
                            it.attempts < 3 &&
                            !it.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX) &&
                            it.id in batchOutboxIds
                    }
                }
            }
        }
        if ((!confirmationsOnly && !survivorRetry) || latestInbound == null) return null
        return WatermarkRetryCheck(confirmationsOnly = confirmationsOnly)
    }

    private suspend fun collectNoEligiblePendingRowsInTx(
        conversationId: String,
        existingClient: String,
        batchOutboxIds: Set<String>,
        latestInbound: OperationalEvent,
        confirmationsOnly: Boolean,
        stillWaitingForStore: Boolean,
        activePromptSession: Boolean,
        collectors: ContinueTxCollectors,
    ): NoEligiblePendingRows {
        val dao = db.dao()
        val waitingConfirmationsResult = if (stillWaitingForStore) {
            committedConfirmationsForNotice(conversationId, batchOutboxIds)
        } else {
            null
        }
        val nonWaitingConfirmationsResult = if (!stillWaitingForStore) {
            eligiblePendingConfirmations(conversationId, batchOutboxIds)
        } else {
            null
        }
        if (waitingConfirmationsResult?.cancelledUnwarned?.isNotEmpty() == true ||
            nonWaitingConfirmationsResult?.cancelledUnwarned?.isNotEmpty() == true
        ) {
            if (!snapshotCurrent()) throw StaleBatchException()
            collectors.droppedConfirmationClientId = existingClient
            waitingConfirmationsResult?.let { collectors.droppedConfirmationRows += it.cancelledUnwarned }
            nonWaitingConfirmationsResult?.let { collectors.droppedConfirmationRows += it.cancelledUnwarned }
        }
        val waitingConfirmations = waitingConfirmationsResult?.eligible ?: emptyList()
        var carriedRetryId: String? = null
        val pendingRows = buildList {
            if (nonWaitingConfirmationsResult != null) {
                for (confirmation in nonWaitingConfirmationsResult.eligible) {
                    add(confirmation to true)
                }
            }
            if (confirmationsOnly) {
                if (stillWaitingForStore) {
                    dao.pendingOutboxForConversation(conversationId)
                        .lastOrNull { HumanWaiting.isNotice(it.deduplicationKey) && it.attempts < 3 }
                        ?.let { notice ->
                            if (none { it.first.id == notice.id }) add(notice to false)
                        }
                }
                return@buildList
            }
            val latestOutboxId = "reply:${latestInbound.eventKey}"
            val pendingPrompt = dao.outboxMessage(latestOutboxId)
                ?.takeIf { it.conversationId == conversationId && it.state == "PENDING" && it.attempts < 3 }
                ?: dao.pendingOutboxForConversation(conversationId)
                    .lastOrNull {
                        !it.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX) &&
                            it.id in batchOutboxIds &&
                            it.attempts < 3
                    }
                ?: dao.pendingOutboxForConversation(conversationId)
                    .lastOrNull { stillWaitingForStore && HumanWaiting.isNotice(it.deduplicationKey) && it.attempts < 3 }
                ?: dao.pendingOutboxForConversation(conversationId)
                    .lastOrNull {
                        activePromptSession &&
                            !it.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX) &&
                            !HumanWaiting.isNotice(it.deduplicationKey) &&
                            it.attempts < 3
                    }
            if (pendingPrompt != null && none { it.first.id == pendingPrompt.id }) {
                if (pendingPrompt.id !in batchOutboxIds) carriedRetryId = pendingPrompt.id
                add(pendingPrompt to false)
            }
        }
        return NoEligiblePendingRows(
            pendingRows = pendingRows,
            waitingConfirmations = waitingConfirmations,
            carriedRetryId = carriedRetryId,
        )
    }

    private suspend fun buildNoEligibleQuotaOutcomeInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        effectiveBinding: ConversationBinding,
        existingClient: String,
        quota: OperationalQuotaResult,
        shouldResetBackoff: Boolean,
        collected: NoEligiblePendingRows,
    ): TransactionOutcome {
        val dao = db.dao()
        return when (quota) {
            OperationalQuotaResult.ALLOWED -> {
                val noticeRow = collected.pendingRows
                    .firstOrNull { HumanWaiting.isNotice(it.first.deduplicationKey) }
                    ?.first
                val partners = if (
                    noticeRow != null &&
                    collected.waitingConfirmations.isNotEmpty() &&
                    OutboxDispatcher.combinedFitsLimit(collected.waitingConfirmations.map { it.body }, noticeRow.body)
                ) {
                    collected.waitingConfirmations
                } else {
                    emptyList()
                }
                if (noticeRow == null) {
                    for (row in collected.waitingConfirmations) {
                        if (dao.cancelOutboxById(row.id) == 1 &&
                            settings?.isConfirmationWarningRecorded(row.id) != true
                        ) {
                            collectors.droppedConfirmationClientId = existingClient
                            collectors.droppedConfirmationRows += row
                        }
                    }
                }
                val pendingItems = collected.pendingRows.map { (row, isConfirmation) ->
                    if (shouldResetBackoff && row.nextAttemptAt > ctx.currentTime) {
                        dao.resetPendingOutboxBackoff(row.id)
                    }
                    if (row.id == noticeRow?.id && partners.isNotEmpty()) {
                        for (partner in partners) {
                            if (shouldResetBackoff && partner.nextAttemptAt > ctx.currentTime) {
                                dao.resetPendingOutboxBackoff(partner.id)
                            }
                        }
                        DispatchItem(row.id, isConfirmation = true, confirmationIds = partners.map { it.id })
                    } else {
                        DispatchItem(row.id, isConfirmation = isConfirmation)
                    }
                }
                TransactionOutcome.Dispatch(
                    binding = effectiveBinding.copy(clientId = existingClient),
                    items = pendingItems,
                    carriedOutboxId = collected.carriedRetryId,
                )
            }
            OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT,
            OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT,
            -> {
                pauseForConversationQuota(effectiveBinding, ctx.currentTime)
                cancelAllPendingInTx(ctx.batch.identityHash, collectors)
                TransactionOutcome.ConversationQuotaPaused(quota, effectiveBinding.automationSince)
            }
            OperationalQuotaResult.GLOBAL_HOURLY_LIMIT -> {
                cancelAllPendingInTx(ctx.batch.identityHash, collectors)
                TransactionOutcome.GlobalQuotaPaused
            }
            OperationalQuotaResult.REJECTED ->
                TransactionOutcome.Silent(
                    "Limite temporário de envio; o robô não respondeu",
                    activeClientId(existingClient),
                )
        }
    }

    private suspend fun resolveEligibleInboundInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        initialBinding: ConversationBinding,
        classified: ClassifiedInboundTx,
    ): TransactionOutcome {
        val prep = prepareEligibleInboundInTx(ctx, collectors, initialBinding, classified)
        if (prep.earlyOutcome != null) return prep.earlyOutcome
        val activeBinding = requireNotNull(prep.activeBinding)
        val loopResult = processEligibleInboundLoopInTx(
            ctx = ctx,
            collectors = collectors,
            activeBinding = activeBinding,
            classified = classified,
            waitingPlan = prep.waitingPlan,
            returnInBatch = prep.returnInBatch,
        )
        return finalizeEligibleInboundInTx(
            ctx = ctx,
            collectors = collectors,
            activeBinding = activeBinding,
            classified = classified,
            waitingPlan = prep.waitingPlan,
            loopResult = loopResult,
        )
    }

    private suspend fun prepareEligibleInboundInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        initialBinding: ConversationBinding,
        classified: ClassifiedInboundTx,
    ): EligibleInboundPrep {
        val dao = db.dao()
        val initialSession = dao.conversation(ctx.batch.identityHash)
        val waitingPlan = if (isWaitingForStore(initialBinding, initialSession)) {
            HumanWaiting.plan(dao.humanNoticeRows(ctx.batch.identityHash), ctx.batch.identityHash, ctx.currentTime)
        } else {
            null
        }
        val returnInBatch = classified.eligibleInbound.any {
            it.mediaKind == MediaKind.TEXT && HumanWaiting.isReturnCommand(it.body)
        }
        val waitingNeedsAction = waitingPlan != null &&
            (returnInBatch || waitingPlan.carry != null || waitingPlan.reminderDue)
        if ((waitingPlan != null && !waitingNeedsAction) || isLegacyHumanStep(initialSession)) {
            if (!snapshotCurrent()) throw StaleBatchException()
            cancelAllPendingInTx(ctx.batch.identityHash, collectors)
            claimUnanswered(ctx, classified.eligibleInbound)
            claimRepeatsInTx(classified.repeatedInbound, ctx.currentTime)
            dao.saveMessagingBinding(
                initialBinding.copy(
                    lastProcessedAt = maxOf(
                        initialBinding.lastProcessedAt,
                        classified.eligibleInbound.maxOf { it.timestamp },
                        classified.repeatedMaxTimestamp,
                    ),
                ),
            )
            return EligibleInboundPrep(
                earlyOutcome = TransactionOutcome.Silent(
                    "Conversa com você; o robô não responde até você devolver",
                    activeClientId(initialBinding.clientId),
                ),
            )
        }
        val quota = settings?.checkOperationalQuota(ctx.batch.identityHash, ctx.currentTime, initialBinding.automationSince)
            ?: OperationalQuotaResult.ALLOWED
        when (quota) {
            OperationalQuotaResult.ALLOWED -> claimRepeatsInTx(classified.repeatedInbound, ctx.currentTime)
            OperationalQuotaResult.CONVERSATION_MINUTE_LIMIT,
            OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT,
            -> {
                if (!snapshotCurrent()) throw StaleBatchException()
                pauseForConversationQuota(initialBinding, ctx.currentTime)
                cancelAllPendingInTx(ctx.batch.identityHash, collectors)
                claimUnanswered(ctx, ctx.events)
                return EligibleInboundPrep(
                    earlyOutcome = TransactionOutcome.ConversationQuotaPaused(quota, initialBinding.automationSince),
                )
            }
            OperationalQuotaResult.GLOBAL_HOURLY_LIMIT -> {
                if (!snapshotCurrent()) throw StaleBatchException()
                cancelAllPendingInTx(ctx.batch.identityHash, collectors)
                claimUnanswered(ctx, ctx.events)
                return EligibleInboundPrep(earlyOutcome = TransactionOutcome.GlobalQuotaPaused)
            }
            OperationalQuotaResult.REJECTED ->
                return EligibleInboundPrep(
                    earlyOutcome = TransactionOutcome.Silent(
                        "Limite temporário de envio; o robô não respondeu",
                        activeClientId(initialBinding.clientId),
                    ),
                )
        }
        val retiredClient = initialBinding.clientId != null &&
            conversationEngine.clientRetired(db, initialBinding.clientId)
        val activeBinding = if (initialBinding.clientId == null || retiredClient) {
            if (retiredClient) {
                dao.cancelPendingOutbox(ctx.batch.identityHash)
                if (initialBinding.clientId != null && dao.client(initialBinding.clientId)?.anonymizedAt != null) {
                    dao.clearAnonymizedOutboxBodiesForConversation(ctx.batch.identityHash)
                }
                dao.deleteConversation(ctx.batch.identityHash)
                db.menus().delete(ctx.batch.identityHash)
            }
            val provisionalId = UUID.randomUUID().toString()
            val cleanLabel = contactDisplayName(ctx.batch.displayLabel)
            val provisionalName = if (!isReadableDisplayName(cleanLabel)) {
                "Cliente WhatsApp"
            } else {
                safeTake(cleanLabel, 40).trim().takeIf(::isReadableDisplayName) ?: "Cliente WhatsApp"
            }
            dao.saveClient(
                ClientEntity(
                    id = provisionalId,
                    name = provisionalName,
                    phone = "",
                    source = "whatsapp",
                    nameConfirmed = false,
                ),
            )
            val newAutomationSince = maxOf(
                initialBinding.automationSince,
                (classified.eligibleInbound.first().timestamp - 1L).coerceAtLeast(0L),
            )
            initialBinding.copy(
                clientId = provisionalId,
                paused = false,
                automationSince = newAutomationSince,
                attentionReason = null,
                attentionAt = null,
            ).also { dao.saveMessagingBinding(it) }
        } else {
            initialBinding
        }
        return EligibleInboundPrep(
            activeBinding = activeBinding,
            waitingPlan = waitingPlan,
            returnInBatch = returnInBatch,
        )
    }

    private suspend fun processEligibleInboundLoopInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        activeBinding: ConversationBinding,
        classified: ClassifiedInboundTx,
        waitingPlan: HumanWaiting.Plan?,
        returnInBatch: Boolean,
    ): EligibleInboundLoopResult {
        val dao = db.dao()
        val clientId = requireNotNull(activeBinding.clientId)
        val generation = activeBinding.automationSince
        val coordinator = conversationEngine.open(db) { id ->
            if (!snapshotCurrent()) throw StaleBatchException()
            blocked(id, clientId, generation)
        }
        var lastReply: String? = null
        var streak = activeBinding.invalidStreak
        var loopPaused = false
        var humanNoticeId: String? = null
        var reminderPending = waitingPlan?.reminderDue == true && !returnInBatch
        var returnedToRobotInBatch = false
        var retiredInBatch = false
        for (event in classified.eligibleInbound) {
            if (externallyBlocked(ctx.batch.identityHash, clientId, generation)) throw StaleBatchException()
            if (retiredInBatch) {
                dao.insertEvent(InboundEventEntity(event.eventKey, ctx.currentTime))
                continue
            }
            val session = dao.conversation(ctx.batch.identityHash)
            val liveBinding = dao.messagingBinding(ctx.batch.identityHash)
            val waiting = !loopPaused && liveBinding != null && isWaitingForStore(liveBinding, session)
            var leftWaiting = false
            if (waiting && event.mediaKind == MediaKind.TEXT && HumanWaiting.isReturnCommand(event.body)) {
                dao.cancelPendingOutboxExceptCommittedConfirmations(ctx.batch.identityHash)
                dao.deleteConversation(ctx.batch.identityHash)
                db.menus().delete(ctx.batch.identityHash)
                dao.saveMessagingBinding(requireNotNull(liveBinding).copy(attentionReason = null, attentionAt = null))
                collectors.ownerNotices.removeAll {
                    it is OwnerNotice.StoreRequested && it.conversationId == ctx.batch.identityHash
                }
                collectors.ownerNotices += OwnerNotice.LeftWaiting(ctx.batch.identityHash)
                humanNoticeId = null
                lastReply = null
                leftWaiting = true
                returnedToRobotInBatch = true
            } else if (loopPaused || waiting || isLegacyHumanStep(session)) {
                dao.insertEvent(InboundEventEntity(event.eventKey, ctx.currentTime))
                if (waiting) {
                    dao.cancelPendingOutboxExceptHumanNotices(ctx.batch.identityHash)
                } else {
                    dao.cancelPendingOutbox(ctx.batch.identityHash)
                }
                if (waiting && reminderPending) {
                    reminderPending = false
                    val id = "reply:${event.eventKey}"
                    val key = HumanWaiting.waitKey(ctx.batch.identityHash, ctx.currentTime, event.eventKey)
                    val style = (dao.conversationPreferences() ?: ConversationPreferencesEntity()).stylePresetId
                    val text = HumanWaiting.reminder(ConversationStyles.usesDecorativeEmojis(style))
                    if (dao.enqueue(OutboxEntity(id, ctx.batch.identityHash, text, key)) != -1L) {
                        humanNoticeId = id
                    }
                }
                if (lastReply != humanNoticeId) lastReply = null
                continue
            }
            val result = coordinator.process(
                InboundTurn(
                    eventId = event.eventKey,
                    conversationId = ctx.batch.identityHash,
                    clientId = clientId,
                    body = event.body,
                    mediaKind = event.mediaKind,
                    now = ctx.currentTime,
                    detectedPhone = ctx.batch.detectedPhone,
                    sentAt = event.timestamp,
                ),
                preservePendingPrompt = true,
            )
            retiredInBatch = conversationEngine.clientRetired(db, clientId)
            if (!result.duplicate) {
                if (result.erasedExclusiveConversationIds.isNotEmpty()) {
                    collectors.erasedExclusiveConversationIds += result.erasedExclusiveConversationIds
                }
                if (result.erasedOrderIds.isNotEmpty()) {
                    collectors.erasedOrderIds += result.erasedOrderIds
                }
                result.erasedClientId?.takeIf { it.isNotBlank() }?.let { collectors.erasedClientIds += it }
            }
            if (!result.duplicate && result.reply != null) {
                if (result.unrecognizedInput) {
                    streak += 1
                    if (streak >= LOOP_BREAKER_LIMIT) {
                        loopPaused = true
                        collectors.ownerNotices += OwnerNotice.RobotGaveUp(ctx.batch.identityHash, ctx.currentTime)
                        cancelAllPendingInTx(ctx.batch.identityHash, collectors)
                        lastReply = null
                        continue
                    }
                } else if (!result.humanRequested && !leftWaiting) {
                    streak = 0
                }
            }
            if (!result.duplicate) {
                lastReply = result.outboxId
                if (result.humanRequested) {
                    humanNoticeId = result.outboxId
                    collectors.ownerNotices += OwnerNotice.StoreRequested(ctx.batch.identityHash, ctx.currentTime)
                }
                if (result.robotGaveUp) collectors.ownerNotices += OwnerNotice.RobotGaveUp(ctx.batch.identityHash, ctx.currentTime)
                result.orderCreatedId?.let { collectors.ownerNotices += OwnerNotice.OrderCreated(it) }
            }
        }
        return EligibleInboundLoopResult(
            lastReply = lastReply,
            streak = streak,
            loopPaused = loopPaused,
            humanNoticeId = humanNoticeId,
            returnedToRobotInBatch = returnedToRobotInBatch,
        )
    }

    private suspend fun finalizeEligibleInboundInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        activeBinding: ConversationBinding,
        classified: ClassifiedInboundTx,
        waitingPlan: HumanWaiting.Plan?,
        loopResult: EligibleInboundLoopResult,
    ): TransactionOutcome {
        val dao = db.dao()
        val clientId = requireNotNull(activeBinding.clientId)
        val generation = activeBinding.automationSince
        if (!enabled() || !snapshotCurrent()) throw StaleBatchException()
        val currentBinding = ctx.bindings.get(ctx.batch.identityHash) ?: throw StaleBatchException()
        if (currentBinding.blocked || currentBinding.clientId != clientId || currentBinding.automationSince != generation ||
            currentBinding.paused || ctx.bindings.clientLinkedElsewhere(ctx.batch.identityHash, clientId)
        ) {
            throw StaleBatchException()
        }
        val savedBinding = currentBinding.copy(
            lastProcessedAt = maxOf(
                currentBinding.lastProcessedAt,
                classified.eligibleInbound.maxOf { it.timestamp },
                classified.repeatedMaxTimestamp,
            ),
            invalidStreak = loopResult.streak,
            paused = currentBinding.paused || loopResult.loopPaused,
            pausedAt = if (!currentBinding.paused && loopResult.loopPaused) ctx.currentTime else currentBinding.pausedAt,
        )
        dao.saveMessagingBinding(savedBinding)
        val finalSession = dao.conversation(ctx.batch.identityHash)
        val finalWaiting = !savedBinding.paused && isWaitingForStore(savedBinding, finalSession)
        if (savedBinding.paused || finalWaiting || isLegacyHumanStep(finalSession)) {
            return dispatchHumanNoticeInTx(
                ctx = ctx,
                collectors = collectors,
                savedBinding = savedBinding,
                finalWaiting = finalWaiting,
                finalSession = finalSession,
                waitingPlan = waitingPlan,
                loopResult = loopResult,
                generation = generation,
            )
        }
        val batchOutboxIds = snapshotOutboxIds(ctx.events, generation)
        val confirmationResult = eligiblePendingConfirmations(ctx.batch.identityHash, batchOutboxIds)
        if (confirmationResult.cancelledUnwarned.isNotEmpty()) {
            collectors.droppedConfirmationClientId = savedBinding.clientId
                ?: dao.conversation(ctx.batch.identityHash)?.clientId ?: ""
            collectors.droppedConfirmationRows += confirmationResult.cancelledUnwarned
        }
        val eligibleConfirmations = confirmationResult.eligible
        val lastReply = loopResult.lastReply
        val lastReplyRow = lastReply?.let { dao.outboxMessage(it) }
            ?.takeIf { it.conversationId == ctx.batch.identityHash && it.state == "PENDING" && it.attempts < 3 }
        val foldIntoReply = if (
            loopResult.returnedToRobotInBatch &&
            lastReplyRow != null &&
            !HumanWaiting.isNotice(lastReplyRow.deduplicationKey) &&
            !lastReplyRow.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX)
        ) {
            val committed = eligibleConfirmations.filter { HumanWaiting.isCommittedOrderConfirmation(it.deduplicationKey) }
            if (committed.isNotEmpty() && OutboxDispatcher.combinedFitsLimit(committed.map { it.body }, lastReplyRow.body)) {
                committed
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }
        val dispatchItems = buildList {
            for (confirmation in eligibleConfirmations) {
                if (foldIntoReply.any { it.id == confirmation.id }) continue
                if (confirmation.nextAttemptAt > ctx.currentTime) {
                    dao.resetPendingOutboxBackoff(confirmation.id)
                }
                add(DispatchItem(confirmation.id, isConfirmation = true))
            }
            if (lastReply != null && none { it.outboxId == lastReply } && lastReplyRow != null) {
                if (lastReplyRow.nextAttemptAt > ctx.currentTime) {
                    dao.resetPendingOutboxBackoff(lastReplyRow.id)
                }
                for (confirmation in foldIntoReply) {
                    if (confirmation.nextAttemptAt > ctx.currentTime) dao.resetPendingOutboxBackoff(confirmation.id)
                }
                add(
                    DispatchItem(
                        lastReply,
                        isConfirmation = foldIntoReply.isNotEmpty(),
                        confirmationIds = foldIntoReply.map { it.id },
                    ),
                )
            }
        }
        return if (dispatchItems.isEmpty()) {
            cancelAllPendingInTx(ctx.batch.identityHash, collectors)
            TransactionOutcome.Nothing
        } else {
            val carriedId = lastReply?.takeIf { id -> id !in batchOutboxIds && dispatchItems.any { it.outboxId == id } }
            TransactionOutcome.Dispatch(savedBinding, dispatchItems, carriedOutboxId = carriedId)
        }
    }

    private suspend fun dispatchHumanNoticeInTx(
        ctx: ContinueTxContext,
        collectors: ContinueTxCollectors,
        savedBinding: ConversationBinding,
        finalWaiting: Boolean,
        finalSession: com.barberflow.app.data.ConversationSessionEntity?,
        waitingPlan: HumanWaiting.Plan?,
        loopResult: EligibleInboundLoopResult,
        generation: Long,
    ): TransactionOutcome {
        val dao = db.dao()
        val noticeId = if (finalWaiting) loopResult.humanNoticeId ?: waitingPlan?.carry?.id else null
        val notice = noticeId?.let { dao.outboxMessage(it) }
            ?.takeIf {
                it.conversationId == ctx.batch.identityHash &&
                    it.state == "PENDING" &&
                    it.attempts < 3 &&
                    HumanWaiting.isNotice(it.deduplicationKey)
            }
        if (notice != null) {
            val waitBatchOutboxIds = snapshotOutboxIds(ctx.events, generation)
            val confirmationResult = committedConfirmationsForNotice(ctx.batch.identityHash, waitBatchOutboxIds)
            val confirmations = confirmationResult.eligible
            dao.cancelPendingOutboxExceptHumanNotices(ctx.batch.identityHash)
            if (confirmationResult.cancelledUnwarned.isNotEmpty()) {
                collectors.droppedConfirmationClientId = savedBinding.clientId
                    ?: dao.conversation(ctx.batch.identityHash)?.clientId ?: ""
                collectors.droppedConfirmationRows += confirmationResult.cancelledUnwarned
            }
            val combinedConfirmations = if (
                confirmations.isNotEmpty() &&
                OutboxDispatcher.combinedFitsLimit(confirmations.map { it.body }, notice.body)
            ) {
                confirmations
            } else {
                emptyList()
            }
            for (confirmation in combinedConfirmations) {
                if (confirmation.nextAttemptAt > ctx.currentTime) dao.resetPendingOutboxBackoff(confirmation.id)
            }
            if (notice.nextAttemptAt > ctx.currentTime) dao.resetPendingOutboxBackoff(notice.id)
            return TransactionOutcome.Dispatch(
                savedBinding,
                listOf(
                    DispatchItem(
                        notice.id,
                        isConfirmation = combinedConfirmations.isNotEmpty(),
                        confirmationIds = combinedConfirmations.map { it.id },
                    ),
                ),
                carriedOutboxId = notice.id.takeIf { it !in waitBatchOutboxIds },
            )
        }
        cancelAllPendingInTx(ctx.batch.identityHash, collectors)
        val reason = when {
            loopResult.loopPaused -> "O cliente mandou mensagens que o robô não entendeu; a conversa precisa de você"
            finalWaiting || isLegacyHumanStep(finalSession) ->
                "O cliente pediu para falar com você; até você devolver, o robô só avisa que a loja vai responder"
            else -> "Conversa com você; o robô não responde até você devolver"
        }
        return TransactionOutcome.Silent(reason, activeClientId(savedBinding.clientId))
    }

    // ---- Loop de envio (fora de processingMutex apenas em pacing e notificationDismissed) ----

    private suspend fun continueDispatchLoop(
        state: DispatchState,
        startIndex: Int,
        pacedNow: Boolean,
        batch: OperationalBatch,
    ): DispatchStep {
        val deferGate: suspend (String) -> Boolean = {
            DataMaintenanceLock.isMaintenanceActive || !enabled() || !snapshotCurrent()
        }
        var paced = state.paced || pacedNow
        state.paced = paced
        for (index in startIndex until state.items.size) {
            val item = state.items[index]
            val isSecondaryAfterSent = state.anySent && index > 0 && !item.isConfirmation
            val hasConfirmationAhead = (index until state.items.size).any { state.items[it].isConfirmation }
            when (val gate = evaluateDispatchGate(item.outboxId, state.expectedClient, state.generation, hasConfirmationAhead)) {
                DispatchGate.Ready -> Unit
                is DispatchGate.Cancel -> {
                    cancelRemainingItems(state.items, index, state.expectedClient, state.erasedClientIdSet)
                    if (!state.anySent && state.erasedClientIds.isEmpty() && state.erasedExclusiveConversationIds.isEmpty()) {
                        recordSilence(batch, gate.reason, activeClientId(state.expectedClient))
                    }
                    return DispatchStep.Finished(state.finalResult)
                }
                is DispatchGate.Defer -> {
                    if (isSecondaryAfterSent) {
                        db.dao().cancelOutboxById(item.outboxId)
                        break
                    }
                    if (confirmationCancelledWithItsOrder(item)) continue
                    if (gate.needsDismissedCheck) {
                        return DispatchStep.NeedsDismissedCheck(
                            state = state,
                            index = index,
                            item = item,
                            kind = DismissedCheckKind.GATE_DEFER,
                            retryAt = gate.retryAt,
                        )
                    }
                    warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.erasedClientIdSet)
                    if (state.finalResult == null && gate.retryAt != null) {
                        pendingBackoffRetryAt = gate.retryAt
                    }
                    return DispatchStep.Finished(state.finalResult)
                }
            }
            if (replyPacing !== ReplyPacing.None && !paced) {
                paced = true
                state.paced = true
                return DispatchStep.NeedsPacing(state = state, index = index, item = item)
            }
            val result = OutboxDispatcher(
                db = db,
                adapter = adapter,
                pauseGate = { id -> dispatchBlocked(id, state.expectedClient, state.generation, item.outboxId) },
                retryUnavailable = !isSecondaryAfterSent,
                now = now,
                cancelOnUnavailable = isSecondaryAfterSent,
                deferGate = deferGate,
            ).dispatch(item.outboxId, item.confirmationIds)
            if (result == SendResult.Sent) {
                state.anySent = true
                state.finalResult = SendResult.Sent
            } else if (result != null) {
                if (isSecondaryAfterSent) break
                if (result is SendResult.Unavailable &&
                    !DataMaintenanceLock.isMaintenanceActive &&
                    dispatchBlocked(batch.identityHash, state.expectedClient, state.generation, item.outboxId)
                ) {
                    cancelRemainingItems(state.items, index, state.expectedClient, state.erasedClientIdSet)
                    warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.erasedClientIdSet)
                    if (item.isConfirmation) {
                        val failed = item.confirmationIds.ifEmpty { listOf(item.outboxId) }.mapNotNull { id ->
                            db.dao().outboxMessage(id)?.takeIf { row ->
                                row.state == "FAILED" && settings?.isConfirmationWarningRecorded(id) != true &&
                                    savedOrderStillStands(row.deduplicationKey)
                            }
                        }
                        if (failed.isNotEmpty()) {
                            recordUnsentConfirmationWarning(
                                state.expectedClient,
                                failed,
                                erasedClientIds = state.erasedClientIdSet,
                            )
                        }
                    }
                    return DispatchStep.Finished(state.finalResult ?: result)
                }
                if (item.isConfirmation) {
                    val currentState = db.dao().outboxMessage(item.outboxId)?.state
                    if (currentState == "FAILED" || currentState == "UNCERTAIN") {
                        if (!snapshotCurrent()) {
                            return DispatchStep.NeedsDismissedCheck(
                                state = state,
                                index = index,
                                item = item,
                                kind = DismissedCheckKind.AFTER_FAILED_CONFIRMATION,
                                currentState = currentState,
                                returnResult = result,
                            )
                        }
                        finishFailedOrUncertainConfirmation(
                            state = state,
                            index = index,
                            item = item,
                            currentState = currentState,
                            mayStillGo = false,
                        )
                        return DispatchStep.Finished(result)
                    } else if (currentState == "CANCELLED") {
                        if (result is SendResult.Unavailable && confirmationCancelledWithItsOrder(item)) {
                            state.cancelledResult = result
                            continue
                        }
                        for (j in (index + 1) until state.items.size) cancelItem(state.items[j])
                        warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.erasedClientIdSet)
                    } else if (currentState == "PENDING") {
                        val failedPartners = item.confirmationIds.mapNotNull { id ->
                            db.dao().outboxMessage(id)?.takeIf { it.state == "FAILED" }
                        }
                        if (failedPartners.isNotEmpty()) {
                            warnUnsentConfirmations(state.expectedClient, failedPartners, state.erasedClientIdSet)
                        }
                    }
                }
                return DispatchStep.Finished(result)
            } else if (isSecondaryAfterSent) {
                db.dao().cancelOutboxById(item.outboxId)
                break
            } else {
                if (confirmationCancelledWithItsOrder(item)) continue
                if (!DataMaintenanceLock.isMaintenanceActive &&
                    dispatchBlocked(batch.identityHash, state.expectedClient, state.generation, item.outboxId)
                ) {
                    cancelRemainingItems(state.items, index, state.expectedClient, state.erasedClientIdSet)
                    warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.erasedClientIdSet)
                    return DispatchStep.Finished(state.finalResult)
                }
                val currentRow = if (!DataMaintenanceLock.isMaintenanceActive) {
                    db.dao().outboxMessage(item.outboxId)
                } else {
                    null
                }
                if (currentRow?.state == "PENDING" &&
                    state.finalResult == null &&
                    currentRow.attempts < 3 &&
                    currentRow.nextAttemptAt > now() &&
                    enabled() &&
                    snapshotCurrent()
                ) {
                    pendingBackoffRetryAt = currentRow.nextAttemptAt
                }
                warnConfirmationsCancelledElsewhere(state.items, index, state.expectedClient, state.erasedClientIdSet)
                return DispatchStep.Finished(state.finalResult)
            }
        }
        return DispatchStep.Finished(state.finalResult ?: state.cancelledResult)
    }

    private suspend fun handleDismissedCheckResult(
        check: DispatchStep.NeedsDismissedCheck,
        dismissed: Boolean,
        batch: OperationalBatch,
    ): DispatchStep = when (check.kind) {
        DismissedCheckKind.GATE_DEFER -> {
            warnConfirmationsCancelledElsewhere(
                check.state.items,
                check.index,
                check.state.expectedClient,
                check.state.erasedClientIdSet,
            )
            if (check.state.finalResult == null && check.retryAt != null && !dismissed) {
                pendingBackoffRetryAt = check.retryAt
            }
            DispatchStep.Finished(check.state.finalResult)
        }
        DismissedCheckKind.AFTER_FAILED_CONFIRMATION -> {
            val mayStillGo = !dismissed && !snapshotCurrent()
            finishFailedOrUncertainConfirmation(
                state = check.state,
                index = check.index,
                item = check.item,
                currentState = check.currentState.orEmpty(),
                mayStillGo = mayStillGo,
            )
            DispatchStep.Finished(check.returnResult)
        }
    }

    private suspend fun finishFailedOrUncertainConfirmation(
        state: DispatchState,
        index: Int,
        item: DispatchItem,
        currentState: String,
        mayStillGo: Boolean,
    ) {
        val unsent = mutableListOf<OutboxEntity>()
        for (j in (index + 1) until state.items.size) {
            val next = state.items[j]
            if (!next.isConfirmation) {
                db.dao().cancelOutboxById(next.outboxId)
            } else if (!mayStillGo) {
                unsent += cancelItem(next)
            }
        }
        if (currentState == "FAILED") {
            unsent += item.confirmationIds.ifEmpty { listOf(item.outboxId) }
                .mapNotNull { id ->
                    db.dao().outboxMessage(id)?.takeIf { it.state == "FAILED" }
                }
        }
        warnUnsentConfirmations(state.expectedClient, unsent, state.erasedClientIdSet)
    }

    private fun routable(event: OperationalEvent): Boolean =
        processorHandles(event, conversationEngine)

    private suspend fun hasPendingReplyOutbox(conversationId: String, outboxId: String): Boolean =
        db.dao().outboxMessage(outboxId)
            ?.let { it.conversationId == conversationId && it.state == "PENDING" && it.attempts < 3 } == true

    private suspend fun maybeCollectBlindOverdue(
        batch: OperationalBatch,
        blindOverdueEvents: List<OperationalEvent>,
        carriedOwnEvents: List<OperationalEvent>,
        currentTime: Long,
        blindFrom: Long,
        blindUntil: Long,
    ): Boolean {
        if (blindOverdueEvents.isEmpty() || blindUntil <= 0L) return false
        if (!snapshotCurrent()) return false
        if (!isAndroidSupportedForRobot(sdkInt)) return false
        if (settings != null && (!settings.operationalEnabled || settings.paused)) return false
        if (!enabled()) return false
        if (!conversationEngine.acceptsTurns(db)) return false
        val latestOverdueAt = blindOverdueEvents.maxOf { it.timestamp }
        val outboxOwnCutoff = activeOwnSpeechCutoff(currentTime)
        val ownCutoff = (latestOverdueAt - PAUSE_AUTO_RESUME_MS).coerceAtLeast(0L)
        val ownCandidates = (batch.events.asSequence() + carriedOwnEvents.asSequence())
            .filter { it.own && it.timestamp > outboxOwnCutoff && it.timestamp <= currentTime && it.timestamp >= ownCutoff }
        for (own in ownCandidates) {
            if (isHumanOwnSpeech(batch.identityHash, own)) return false
        }
        val nameAndClient = db.withTransaction<Pair<ConversationBinding, ClientEntity?>?> {
            val dao = db.dao()
            val binding = dao.messagingBinding(batch.identityHash)
            val session = dao.conversation(batch.identityHash)
            val rawClient = binding?.clientId?.let { dao.client(it) }
            val pauseExpiredBeforeOverdue = binding != null && (
                (pauseExpired(binding, latestOverdueAt) && pauseExpired(binding, currentTime)) ||
                    (loopHandoffExpired(binding, session, latestOverdueAt) && loopHandoffExpired(binding, session, currentTime))
                )
            if (binding != null) {
                if (binding.blocked) return@withTransaction null
                if (binding.paused && !pauseExpiredBeforeOverdue) return@withTransaction null
                val clientId = binding.clientId
                if (clientId != null &&
                    (rawClient == null || ConversationBindings(db).clientLinkedElsewhere(batch.identityHash, clientId))
                ) {
                    return@withTransaction null
                }
                val anonymizedAt = rawClient?.anonymizedAt
                if (anonymizedAt != null && latestOverdueAt <= anonymizedAt) {
                    return@withTransaction null
                }
                fun blindOverdueClockMark(mark: Long): Long =
                    if (mark - currentTime > FUTURE_GENERATION_TOLERANCE_MS) 0L else mark
                val minRelevantTimestamp = maxOf(
                    blindOverdueClockMark(binding.automationSince),
                    blindOverdueClockMark(binding.lastProcessedAt),
                )
                if (blindOverdueEvents.none { it.timestamp > minRelevantTimestamp }) return@withTransaction null
            }
            if (session != null && stepNeedsOwner(session.step) && !pauseExpiredBeforeOverdue) return@withTransaction null
            val client = binding?.clientId
                ?.takeUnless { conversationEngine.clientRetired(db, it) }
                ?.let { rawClient }
            val nameBinding = when {
                binding == null -> ConversationBinding(
                    conversationId = batch.identityHash,
                    displayLabel = takeCodePointsSafe(contactDisplayName(batch.displayLabel), 120),
                    clientId = null,
                    paused = false,
                    lastSeenAt = currentTime,
                    automationSince = 0L,
                    lastProcessedAt = 0L,
                    blocked = false,
                    invalidStreak = 0,
                    pausedAt = 0L,
                )
                binding.clientId == null && (binding.displayLabel.isBlank() || binding.displayLabel == "Conversa") ->
                    if (binding.displayLabel == "Conversa") binding else binding.copy(displayLabel = "Conversa")
                (binding.displayLabel.isBlank() || binding.displayLabel == "Conversa") &&
                    batch.displayLabel.isNotBlank() && batch.displayLabel != "Conversa" -> {
                    val cleaned = takeCodePointsSafe(contactDisplayName(batch.displayLabel), 120)
                    if (cleaned.isNotBlank() && cleaned != "Conversa") binding.copy(displayLabel = cleaned) else binding
                }
                else -> binding
            }
            nameBinding to client
        } ?: return false
        val displayName = safeConversationName(nameAndClient.first, nameAndClient.second)
        try {
            onBlindOverdue(batch.identityHash, displayName, blindFrom)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // O aviso é um extra: nunca pausa nem derruba o robô.
        }
        return true
    }

    private fun deliverErasedConversations(conversationIds: List<String>) {
        if (conversationIds.isEmpty()) return
        try {
            onClientErasedConversations(conversationIds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A limpeza do aviso é um extra: nunca pausa nem derruba o robô.
        }
    }

    private fun deliverErasedOrders(orderIds: List<String>) {
        if (orderIds.isEmpty()) return
        try {
            onClientErasedOrders(orderIds)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A limpeza do aviso é um extra: nunca pausa nem derruba o robô.
        }
    }

    private suspend fun deliverOwnerNotices(notices: List<OwnerNotice>) {
        var firstCancel: CancellationException? = null
        for (notice in notices) {
            try {
                onOwnerNotice(notice)
            } catch (cancelled: CancellationException) {
                val primary = firstCancel
                if (primary == null) {
                    firstCancel = cancelled
                } else {
                    addSuppressedToSameClassRoot(primary, cancelled)
                }
            } catch (_: Exception) {
                // O aviso é um extra: nunca pausa nem derruba o robô.
            }
        }
        if (firstCancel != null) throw firstCancel
    }

    private suspend fun activeClientId(clientId: String?): String? {
        val clean = clientId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return clean.takeIf { db.dao().client(it)?.anonymizedAt == null }
    }

    private fun recordSilence(
        batch: OperationalBatch,
        reason: String,
        clientId: String? = null,
    ) {
        val label = batch.displayLabel.trim().ifBlank { "Conversa" }
        val cleanClientId = clientId?.trim()?.takeIf { it.isNotEmpty() }
        settings?.diagnostic(
            "$reason ($label)",
            clientId = cleanClientId,
            conversationId = batch.identityHash,
        )
    }

    private suspend fun recordUnsentConfirmationWarning(
        clientId: String?,
        warnedConfirmations: Collection<OutboxEntity> = emptyList(),
        fallbackConversationId: String? = null,
        erasedClientIds: Set<String> = emptySet(),
    ) {
        val currentSettings = settings ?: return
        try {
            val cleanClientId = clientId?.trim()?.takeIf { it.isNotEmpty() }
            val client = cleanClientId?.let { db.dao().client(it) }
            val isErased = cleanClientId != null && (cleanClientId in erasedClientIds || client?.anonymizedAt != null)
            val clientName = if (isErased) ANONYMIZED_CLIENT_NAME else client?.name?.trim()?.takeIf { name -> name.isNotBlank() }
            val effectiveClientId = if (isErased) null else cleanClientId
            val at = now()
            // Pedido já entregue ou cancelado: não há o que conferir no WhatsApp.
            val distinctRows = warnedConfirmations.distinctBy { it.id }.filter { savedOrderStillStands(it.deduplicationKey) }
            if (distinctRows.isEmpty() && warnedConfirmations.isNotEmpty()) return
            if (distinctRows.isNotEmpty()) {
                val grouped = distinctRows.groupBy { row ->
                    confirmationOrderId(row.deduplicationKey) ?: row.conversationId.trim().takeIf { it.isNotEmpty() }
                }
                for (rows in grouped.values) {
                    val ids = rows.map { it.id }
                    val orderId = rows.firstNotNullOfOrNull { confirmationOrderId(it.deduplicationKey) }
                    val conversationId = if (isErased) {
                        null
                    } else {
                        rows.firstNotNullOfOrNull { it.conversationId.trim().takeIf(String::isNotEmpty) }
                            ?: fallbackConversationId?.trim()?.takeIf { it.isNotEmpty() }
                    }
                    val orderNumber = orderId?.let { db.orders().order(it)?.orderNumber }?.takeIf { it > 0 }
                    currentSettings.recordUnsentConfirmationWarningIfNew(
                        clientName = clientName,
                        warnedOutboxIds = ids,
                        atEpochMs = at,
                        clientId = effectiveClientId,
                        orderId = orderId,
                        conversationId = conversationId,
                        orderNumber = orderNumber,
                    )
                }
            } else {
                val message = unsentConfirmationWarningMessage(clientName)
                val cleanConv = if (isErased) null else fallbackConversationId?.trim()?.takeIf { it.isNotEmpty() }
                currentSettings.recordDismissedConfirmationWarning(
                    message = message,
                    atEpochMs = at,
                    clientId = effectiveClientId,
                    conversationId = cleanConv,
                )
                currentSettings.diagnostic(message, clientId = effectiveClientId, conversationId = cleanConv)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A gravação no banco já valeu; falha ao registrar o aviso não pode impedir a limpeza pós-commit.
        }
    }

    private suspend fun warnUnsentConfirmations(
        clientId: String?,
        confirmations: List<OutboxEntity>,
        erasedClientIds: Set<String> = emptySet(),
    ) {
        val lost = confirmations.filter { row ->
            settings?.isConfirmationWarningRecorded(row.id) != true &&
                savedOrderStillStands(row.deduplicationKey)
        }
        if (lost.isNotEmpty()) recordUnsentConfirmationWarning(clientId, lost, erasedClientIds = erasedClientIds)
    }

    internal suspend fun hasUnsentConfirmation(conversationId: String, outboxIds: Set<String>?): Boolean =
        DataMaintenanceLock.withProcessingIfIdle {
            db.dao().pendingConfirmations(conversationId)
                .any { (outboxIds == null || it.id in outboxIds) && it.attempts < 3 }
        } == true

    internal suspend fun closeUnsentConfirmations(
        conversationId: String,
        outboxIds: Set<String>? = null,
        unsendable: () -> Boolean = { true },
    ) {
        DataMaintenanceLock.withProcessingIfIdle {
            val dao = db.dao()
            val stuck = dao.pendingConfirmations(conversationId).filter { outboxIds == null || it.id in outboxIds }
            if (stuck.isEmpty() || !unsendable()) return@withProcessingIfIdle
            db.runCommittedTransaction<List<OutboxEntity>>(
                needsPostCommit = { it.isNotEmpty() },
                postCommit = { closed ->
                    val clientId = dao.messagingBinding(conversationId)?.clientId ?: dao.conversation(conversationId)?.clientId
                    warnUnsentConfirmations(clientId, closed.filterNot { isOfOldOrder(it.deduplicationKey) })
                },
            ) { stuck.filter { dao.cancelOutboxById(it.id) == 1 } }
        }
    }

    /**
     * O Android matou o app entre encerrar a confirmação no banco e anotar o aviso: ao voltar, o dono fica sabendo. A que já foi avisada
     * não repete, mesmo depois de o dono limpar a lista.
     */
    internal suspend fun warnConfirmationsLostWithTheApp() {
        DataMaintenanceLock.withProcessingIfIdle {
            for (row in db.dao().lostConfirmations(now() - UNSENT_WARNING_MAX_ORDER_AGE_MS)) {
                // O dono do pedido, não o da conversa: ela pode ter sido ligada a outro cliente depois.
                val clientId = confirmationOrderId(row.deduplicationKey)?.let { db.orders().order(it)?.clientId }
                warnUnsentConfirmations(clientId, listOf(row))
            }
        }
    }

    private suspend fun isOfOldOrder(deduplicationKey: String): Boolean {
        val orderId = confirmationOrderId(deduplicationKey) ?: return false
        val createdAt = db.orders().order(orderId)?.createdAt ?: return false
        return now() - createdAt > UNSENT_WARNING_MAX_ORDER_AGE_MS
    }

    /** Cancela as confirmações vencidas e avisa o dono, mesmo se o serviço for encerrado no meio. */
    private suspend fun cancelExpiredPendingConfirmations(
        conversationId: String,
        expiredOutboxIds: Set<String>,
    ): CancelledConfirmations? = db.runCommittedTransaction<CancelledConfirmations?>(
        needsPostCommit = { it != null },
        postCommit = { expired ->
            recordUnsentConfirmationWarning(
                expired?.clientId?.takeIf { it.isNotBlank() },
                expired?.rows.orEmpty(),
                fallbackConversationId = conversationId,
            )
        },
    ) {
        val dao = db.dao()
        val binding = dao.messagingBinding(conversationId)
        if (binding?.blocked == true) return@runCommittedTransaction null
        val cancelled = mutableListOf<OutboxEntity>()
        for (row in dao.pendingConfirmations(conversationId)) {
            if (row.id in expiredOutboxIds &&
                dao.cancelOutboxById(row.id) == 1 &&
                settings?.isConfirmationWarningRecorded(row.id) != true
            ) {
                cancelled += row
            }
        }
        if (cancelled.isEmpty()) return@runCommittedTransaction null
        val clientId = binding?.clientId ?: dao.conversation(conversationId)?.clientId ?: ""
        CancelledConfirmations(clientId = clientId, rows = cancelled)
    }

    private fun isEventSeen(eventKey: String): Boolean =
        db.openHelper.writableDatabase.query(
            SimpleSQLiteQuery("SELECT 1 FROM inbound_events WHERE eventKey = ? LIMIT 1", arrayOf<Any>(eventKey)),
        ).use { cursor -> cursor.moveToFirst() }

    private suspend fun isHumanOwnSpeech(conversationId: String, event: OperationalEvent): Boolean {
        if (event.media && !event.mediaFromBodyOnly) return true
        return !isRobotEcho(conversationId, event.body)
    }

    private suspend fun isRobotEcho(conversationId: String, body: String): Boolean {
        val normalized = normalizeBody(body)
        if (normalized.isEmpty()) return false
        return db.dao().echoCandidatesForConversation(conversationId, ROBOT_ECHO_LOOKBACK).any { row ->
            val echoCandidate = row.state == "SENT" ||
                row.state == "UNCERTAIN" ||
                row.state == ManualNotifyEcho.STATE ||
                (row.state == "FAILED" && row.attempts > 0) ||
                (row.state == "CANCELLED" &&
                    row.attempts > 0 &&
                    (row.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX) || HumanWaiting.isNotice(row.deduplicationKey)))
            if (!echoCandidate) return@any false
            val sentDelivered = if (row.body.length > MAX_OUTBOUND_BODY_LENGTH) truncateOutboundBody(row.body) else row.body
            matchesNormalizedOutboundEcho(normalized, normalizeBody(sentDelivered)) ||
                (row.body.length > MAX_OUTBOUND_BODY_LENGTH && normalizeBody(row.body) == normalized)
        }
    }

    private fun normalizeRepeatBody(body: String): String =
        body.trim().lowercase(Locale.ROOT)

    private fun listenerDroppedWhileOn(): Boolean =
        settings != null && settings.operationalEnabled && !settings.paused && !settings.listenerConnected

    private fun ownPauseAt(ownSpeechAt: Long, currentTime: Long, previousPausedAt: Long = 0L): Long {
        val previous = if (previousPausedAt - currentTime > FUTURE_GENERATION_TOLERANCE_MS) 0L else previousPausedAt
        return maxOf(previous, ownSpeechAt).coerceIn(1L, maxOf(1L, currentTime))
    }

    private fun addClampedPauseWindow(startAt: Long): Long =
        if (startAt <= Long.MAX_VALUE - PAUSE_AUTO_RESUME_MS) {
            startAt + PAUSE_AUTO_RESUME_MS
        } else {
            Long.MAX_VALUE
        }

    private fun ownerPausedBinding(
        conversationId: String,
        displayLabel: String,
        ownSpeechAt: Long,
        currentTime: Long,
    ): ConversationBinding = ConversationBinding(
        conversationId = conversationId,
        displayLabel = truncateLabelPreservingKey(displayLabel, 120),
        clientId = null,
        paused = true,
        lastSeenAt = currentTime,
        automationSince = 0,
        lastProcessedAt = 0,
        blocked = false,
        invalidStreak = 0,
        pausedAt = ownPauseAt(ownSpeechAt, currentTime),
    )

    private fun activeOwnSpeechCutoff(currentTime: Long): Long {
        val fromSettings = try {
            settings?.activeOwnSpeechCutoff(currentTime)
        } catch (_: RuntimeException) {
            null
        }
        if (fromSettings != null) return fromSettings
        val context = AppDatabase.appContextFor(db) ?: return 0L
        return try {
            RobotWatchState(context).activeOwnSpeechCutoff(currentTime)
        } catch (_: RuntimeException) {
            0L
        }
    }

    private suspend fun pauseForOwnerSpeechOfStaleBatch(
        conversationId: String,
        displayLabel: String,
        ownEvents: List<OperationalEvent>,
        currentTime: Long,
    ) {
        if (ownEvents.isEmpty() || !isAndroidSupportedForRobot(sdkInt)) return
        val outboxOwnCutoff = activeOwnSpeechCutoff(currentTime)
        db.runCommittedTransaction<StaleOwnerSpeechOutcome>(
            needsPostCommit = { it.unsentConfirmationRows.isNotEmpty() || it.answeredNotUnderstood },
            postCommit = { outcome ->
                var firstError: Throwable? = null
                if (outcome.unsentConfirmationRows.isNotEmpty()) {
                    try {
                        recordUnsentConfirmationWarning(
                            outcome.clientId,
                            outcome.unsentConfirmationRows,
                            fallbackConversationId = conversationId,
                        )
                    } catch (vm: VirtualMachineError) {
                        throw vm
                    } catch (error: Throwable) {
                        firstError = mergePostCommitError(firstError, error)
                    }
                }
                if (outcome.answeredNotUnderstood) {
                    try {
                        deliverOwnerNotices(listOf(OwnerNotice.LeftWaiting(conversationId, resetThrottle = true)))
                    } catch (vm: VirtualMachineError) {
                        throw vm
                    } catch (error: Throwable) {
                        firstError = mergePostCommitError(firstError, error)
                    }
                }
                val error = firstError
                if (error != null) throw error
            },
        ) {
            val dao = db.dao()
            val binding = dao.messagingBinding(conversationId)
            if (binding != null && binding.blocked) {
                return@runCommittedTransaction StaleOwnerSpeechOutcome()
            }
            if (binding != null && binding.paused &&
                binding.clientId?.let { ConversationBindings(db).clientLinkedElsewhere(conversationId, it) } == true
            ) {
                return@runCommittedTransaction StaleOwnerSpeechOutcome()
            }
            val automationSince = maxOf(
                binding?.let { effectiveOwnClockMark(it.automationSince, currentTime) } ?: 0L,
                outboxOwnCutoff,
            )
            val pausedAt = binding?.let { effectiveOwnClockMark(it.pausedAt, currentTime) } ?: 0L
            val alreadyPaused = binding?.paused == true
            var ownerSpoke = false
            var ownerSpokeAt = 0L
            for (event in ownEvents) {
                if (event.timestamp <= automationSince) continue
                if (dao.insertEvent(InboundEventEntity(event.eventKey, currentTime)) != -1L &&
                    (!alreadyPaused || event.timestamp > pausedAt) &&
                    isHumanOwnSpeech(conversationId, event)
                ) {
                    ownerSpoke = true
                    ownerSpokeAt = maxOf(ownerSpokeAt, event.timestamp)
                }
            }
            if (!ownerSpoke) return@runCommittedTransaction StaleOwnerSpeechOutcome()
            val unwarned = dao.pendingConfirmations(conversationId).filter {
                settings?.isConfirmationWarningRecorded(it.id) != true && savedOrderStillStands(it.deduplicationKey)
            }
            var answeredNotUnderstood = false
            val paused = if (binding == null) {
                dao.saveMessagingBinding(ownerPausedBinding(conversationId, displayLabel, ownerSpokeAt, currentTime))
                dao.cancelPendingOutbox(conversationId)
                true
            } else {
                answeredNotUnderstood = stoppedNotUnderstanding(binding, dao.conversation(conversationId))
                ConversationBindings(db).pause(conversationId, now = ownPauseAt(ownerSpokeAt, currentTime, binding.pausedAt))
            }
            if (paused && unwarned.isNotEmpty()) {
                val clientId = (binding?.clientId ?: dao.conversation(conversationId)?.clientId)?.takeIf { it.isNotBlank() }
                StaleOwnerSpeechOutcome(
                    clientId = clientId,
                    unsentConfirmationRows = unwarned.distinctBy { it.id },
                    answeredNotUnderstood = answeredNotUnderstood,
                )
            } else {
                StaleOwnerSpeechOutcome(answeredNotUnderstood = answeredNotUnderstood)
            }
        }
    }

    internal suspend fun recordOwnerSpeechOfStaleBatch(
        batch: OperationalBatch,
        carriedOwnEvents: List<OperationalEvent> = emptyList(),
    ) {
        DataMaintenanceLock.withProcessingIfIdle {
            val currentTime = now()
            if (currentTime < 0 || !batch.identityHash.matches(IDENTITY_HASH_REGEX)) return@withProcessingIfIdle Unit
            val own = (batch.events + carriedOwnEvents).asSequence()
                .filter {
                    it.own && it.eventKey.isNotBlank() && it.body.isNotBlank() && it.body.length <= 4096 &&
                        it.timestamp > 0 && it.timestamp <= currentTime &&
                        OperationalEventAge.observableOwn(it.timestamp, currentTime)
                }
                .distinctBy { it.eventKey }
                .sortedBy { it.timestamp }
                .toList()
                .takeLast(25)
            pauseForOwnerSpeechOfStaleBatch(batch.identityHash, batch.displayLabel, own, currentTime)
        }
    }

    private suspend fun cancelItem(item: DispatchItem): List<OutboxEntity> {
        val dao = db.dao()
        val cancelledConfirmations = mutableListOf<OutboxEntity>()
        if (dao.cancelOutboxById(item.outboxId) == 1 && item.isConfirmation && item.confirmationIds.isEmpty()) {
            dao.outboxMessage(item.outboxId)?.let { cancelledConfirmations += it }
        }
        for (id in item.confirmationIds) {
            if (dao.cancelOutboxById(id) == 1) {
                dao.outboxMessage(id)?.let { cancelledConfirmations += it }
            }
        }
        return cancelledConfirmations
    }

    private suspend fun cancelRemainingItems(
        items: List<DispatchItem>,
        fromIndex: Int,
        clientId: String,
        erasedClientIds: Set<String> = emptySet(),
    ) {
        val unsent = mutableListOf<OutboxEntity>()
        for (j in fromIndex until items.size) unsent += cancelItem(items[j])
        val unwarned = unsent.filter { settings?.isConfirmationWarningRecorded(it.id) != true }
        if (unwarned.isNotEmpty()) recordUnsentConfirmationWarning(clientId, unwarned, erasedClientIds = erasedClientIds)
    }

    private suspend fun warnConfirmationsCancelledElsewhere(
        items: List<DispatchItem>,
        fromIndex: Int,
        clientId: String,
        erasedClientIds: Set<String> = emptySet(),
    ) {
        val dao = db.dao()
        val lost = items.drop(fromIndex)
            .filter { it.isConfirmation }
            .flatMap { it.confirmationIds.ifEmpty { listOf(it.outboxId) } }
            .mapNotNull { id ->
                dao.outboxMessage(id)?.takeIf { row ->
                    row.state == "CANCELLED" && settings?.isConfirmationWarningRecorded(id) != true &&
                        savedOrderStillStands(row.deduplicationKey)
                }
            }
        if (lost.isNotEmpty()) recordUnsentConfirmationWarning(clientId, lost, erasedClientIds = erasedClientIds)
    }

    private suspend fun confirmationCancelledWithItsOrder(item: DispatchItem): Boolean {
        if (DataMaintenanceLock.isMaintenanceActive || !item.isConfirmation || item.confirmationIds.isNotEmpty()) return false
        val row = db.dao().outboxMessage(item.outboxId) ?: return false
        return row.state == "CANCELLED" && !savedOrderStillStands(row.deduplicationKey)
    }

    private suspend fun savedOrderStillStands(deduplicationKey: String): Boolean =
        com.barberflow.app.messaging.savedOrderStillStands(db, deduplicationKey)

    private fun snapshotOutboxIds(events: List<OperationalEvent>, generation: Long): Set<String> =
        events.asSequence()
            .filter { !it.own && routable(it) && it.timestamp > generation }
            .map { "reply:${it.eventKey}" }
            .toSet()

    private suspend fun committedConfirmationsForNotice(
        conversationId: String,
        batchOutboxIds: Set<String>,
    ): PendingConfirmationsResult {
        val dao = db.dao()
        val base = eligiblePendingConfirmations(conversationId, batchOutboxIds)
        val committed = base.eligible.filter { HumanWaiting.isCommittedOrderConfirmation(it.deduplicationKey) }
        val cancelledUnwarned = base.cancelledUnwarned.toMutableList()
        for (row in dao.pendingConfirmations(conversationId)) {
            if (committed.none { it.id == row.id } &&
                dao.cancelOutboxById(row.id) == 1 &&
                HumanWaiting.isCommittedOrderConfirmation(row.deduplicationKey) &&
                settings?.isConfirmationWarningRecorded(row.id) != true
            ) {
                cancelledUnwarned += row
            }
        }
        return PendingConfirmationsResult(committed, cancelledUnwarned)
    }

    private suspend fun eligiblePendingConfirmations(
        conversationId: String,
        batchOutboxIds: Set<String>,
    ): PendingConfirmationsResult {
        val dao = db.dao()
        val eligible = mutableListOf<OutboxEntity>()
        val cancelledUnwarned = mutableListOf<OutboxEntity>()
        for (row in dao.pendingConfirmations(conversationId)) {
            if (row.id in batchOutboxIds) {
                if (row.attempts < 3) eligible += row
            } else if (dao.cancelOutboxById(row.id) == 1 &&
                settings?.isConfirmationWarningRecorded(row.id) != true
            ) {
                cancelledUnwarned += row
            }
        }
        return PendingConfirmationsResult(eligible, cancelledUnwarned)
    }

    private suspend fun blocked(conversationId: String, expectedClient: String, generation: Long): Boolean {
        if (externallyBlocked(conversationId, expectedClient, generation)) return true
        val session = db.dao().conversation(conversationId)
        return session != null && (session.clientId != expectedClient || session.step == "HUMAN")
    }

    private suspend fun externallyBlocked(conversationId: String, expectedClient: String, generation: Long): Boolean {
        if (!enabled() || !snapshotCurrent()) return true
        val dao = db.dao()
        val current = dao.messagingBinding(conversationId) ?: return true
        if (current.blocked || current.paused || current.clientId != expectedClient || current.automationSince != generation ||
            dao.client(expectedClient) == null || dao.bindingsForClient(expectedClient).any { it.conversationId != conversationId }
        ) {
            return true
        }
        val session = dao.conversation(conversationId)
        return session != null && session.clientId != expectedClient
    }

    private suspend fun dispatchBlocked(
        conversationId: String,
        expectedClient: String,
        generation: Long,
        outboxId: String,
    ): Boolean {
        if (settings != null && (settings.paused || !settings.operationalEnabled)) return true
        if (!enabled() && !listenerDroppedWhileOn()) return true
        val dao = db.dao()
        val current = dao.messagingBinding(conversationId) ?: return true
        if (current.blocked || current.paused || current.clientId != expectedClient || current.automationSince != generation ||
            dao.client(expectedClient) == null || dao.bindingsForClient(expectedClient).any { it.conversationId != conversationId }
        ) {
            return true
        }
        val session = dao.conversation(conversationId)
        val waiting = isWaitingForStore(current, session)
        if (isLegacyHumanStep(session)) return true
        val notice = HumanWaiting.isNotice(dao.outboxMessage(outboxId)?.deduplicationKey)
        if (notice) return session == null || session.clientId != expectedClient || !waiting
        return session != null && (session.clientId != expectedClient || waiting)
    }

    private suspend fun evaluateDispatchGate(
        outboxId: String,
        expectedClient: String,
        generation: Long,
        hasConfirmationAhead: Boolean,
    ): DispatchGate {
        if (DataMaintenanceLock.isMaintenanceActive) return DispatchGate.Defer()
        val dao = db.dao()
        val row = dao.outboxMessage(outboxId) ?: return DispatchGate.Defer()
        if (row.state != "PENDING" || row.attempts >= 3) return DispatchGate.Defer()
        if (row.nextAttemptAt > now()) return DispatchGate.Defer(retryAt = row.nextAttemptAt)
        val current = dao.messagingBinding(row.conversationId)
            ?: return DispatchGate.Cancel("Conversa sem vínculo disponível; o robô não respondeu")
        if (current.blocked) {
            return DispatchGate.Cancel("Conversa bloqueada; o robô não responde")
        }
        if (current.paused) {
            return DispatchGate.Cancel(pausedConversationReason(current))
        }
        if (current.clientId != expectedClient || current.automationSince != generation) {
            return DispatchGate.Cancel("Vínculo da conversa mudou; o robô não respondeu")
        }
        if (dao.client(expectedClient) == null) {
            return DispatchGate.Cancel("Vínculo da conversa sem cliente cadastrado; o robô não respondeu")
        }
        if (dao.bindingsForClient(expectedClient).any { it.conversationId != row.conversationId }) {
            return DispatchGate.Cancel("Cliente ligado a mais de uma conversa; o robô pausou por segurança")
        }
        val session = dao.conversation(row.conversationId)
        val waiting = isWaitingForStore(current, session)
        if (isLegacyHumanStep(session)) {
            return DispatchGate.Cancel("Conversa com você; o robô não responde até você devolver")
        }
        if (HumanWaiting.isNotice(row.deduplicationKey)) {
            if (session == null || session.clientId != expectedClient || !waiting) {
                return DispatchGate.Cancel("Conversa com você; o robô não responde até você devolver")
            }
        } else if (session != null && (session.clientId != expectedClient || waiting)) {
            val reason = if (session.clientId != expectedClient) {
                "Vínculo da conversa mudou; o robô não respondeu"
            } else {
                "Conversa com você; o robô não responde até você devolver"
            }
            return DispatchGate.Cancel(reason)
        }
        if (settings != null && (settings.paused || !settings.operationalEnabled)) {
            return DispatchGate.Cancel("Robô desligado; não respondeu")
        }
        if (!enabled()) {
            return if (listenerDroppedWhileOn()) {
                DispatchGate.Defer()
            } else {
                DispatchGate.Cancel("Robô desligado; não respondeu")
            }
        }
        if (!snapshotCurrent()) {
            return DispatchGate.Defer(needsDismissedCheck = hasConfirmationAhead)
        }
        return DispatchGate.Ready
    }

    private suspend fun pauseForConversationQuota(binding: ConversationBinding, currentTime: Long) {
        val dao = db.dao()
        val session = dao.conversation(binding.conversationId)
        if (quotaKeepsLoopStop(binding, session)) {
            dao.saveMessagingBinding(binding)
            return
        }
        dao.saveMessagingBinding(
            binding.copy(
                paused = true,
                invalidStreak = maxOf(binding.invalidStreak, LOOP_BREAKER_LIMIT),
                pausedAt = if (parkedWithoutDeadline(binding, session)) 0L else currentTime,
            ),
        )
    }

    private fun mergePostCommitError(first: Throwable?, next: Throwable): Throwable {
        if (first == null) return next
        if (first !== next) {
            addSuppressedToSameClassRoot(first, next)
        }
        return first
    }

    private data class CancelledConfirmations(
        val clientId: String?,
        val rows: List<OutboxEntity>,
    )

    private data class StaleOwnerSpeechOutcome(
        val clientId: String? = null,
        val unsentConfirmationRows: List<OutboxEntity> = emptyList(),
        val answeredNotUnderstood: Boolean = false,
    )

    private data class PendingConfirmationsResult(
        val eligible: List<OutboxEntity>,
        val cancelledUnwarned: List<OutboxEntity>,
    )

    private data class ContinueTxResult(
        val outcome: TransactionOutcome,
        val ownerNotices: List<OwnerNotice> = emptyList(),
        val expiredConfirmationClientId: String? = null,
        val expiredConfirmationRows: List<OutboxEntity> = emptyList(),
        val droppedConfirmationClientId: String? = null,
        val droppedConfirmationRows: List<OutboxEntity> = emptyList(),
        val unsentConfirmationClientId: String? = null,
        val unsentConfirmationRows: List<OutboxEntity> = emptyList(),
        val erasedClientIds: List<String> = emptyList(),
        val erasedExclusiveConversationIds: List<String> = emptyList(),
        val erasedOrderIds: List<String> = emptyList(),
    )

    private class ContinueTxContext(
        val batch: OperationalBatch,
        val currentTime: Long,
        val events: List<OperationalEvent>,
        val carriedOwn: List<OperationalEvent>,
        val eventsAndCarried: List<OperationalEvent>,
        val expiredOutboxIds: Set<String>,
        val wasEnabled: Boolean,
        val bindings: ConversationBindings,
        val outboxOwnCutoff: Long,
    )

    private class ContinueTxCollectors(
        private val observedLeftWaiting: MutableList<String>,
    ) {
        val ownerNotices = mutableListOf<OwnerNotice>()
        val erasedExclusiveConversationIds = mutableListOf<String>()
        val erasedOrderIds = mutableListOf<String>()
        val erasedClientIds = mutableListOf<String>()
        var expiredConfirmationClientId: String? = null
        val expiredConfirmationRows = mutableListOf<OutboxEntity>()
        var droppedConfirmationClientId: String? = null
        val droppedConfirmationRows = mutableListOf<OutboxEntity>()
        var unsentConfirmationClientId: String? = null
        val unsentConfirmationRows = mutableListOf<OutboxEntity>()

        fun clear() {
            ownerNotices.clear()
            erasedExclusiveConversationIds.clear()
            erasedOrderIds.clear()
            erasedClientIds.clear()
            expiredConfirmationClientId = null
            expiredConfirmationRows.clear()
            droppedConfirmationClientId = null
            droppedConfirmationRows.clear()
            unsentConfirmationClientId = null
            unsentConfirmationRows.clear()
        }

        fun toResult(outcome: TransactionOutcome): ContinueTxResult {
            val leftWaiting = observedLeftWaiting.distinct()
            observedLeftWaiting.clear()
            return ContinueTxResult(
                outcome = outcome,
                ownerNotices = (leftWaiting.map { OwnerNotice.LeftWaiting(it, resetThrottle = true) } + ownerNotices).distinct(),
                expiredConfirmationClientId = expiredConfirmationClientId?.takeIf { it.isNotBlank() },
                expiredConfirmationRows = expiredConfirmationRows.distinctBy { it.id },
                droppedConfirmationClientId = droppedConfirmationClientId?.takeIf { it.isNotBlank() },
                droppedConfirmationRows = droppedConfirmationRows.distinctBy { it.id },
                unsentConfirmationClientId = unsentConfirmationClientId?.takeIf { it.isNotBlank() },
                unsentConfirmationRows = unsentConfirmationRows.distinctBy { it.id },
                erasedClientIds = erasedClientIds.distinct(),
                erasedExclusiveConversationIds = erasedExclusiveConversationIds.distinct(),
                erasedOrderIds = erasedOrderIds.distinct(),
            )
        }
    }

    private data class AutoResumeTxState(
        val resumedBinding: ConversationBinding?,
        val expiredPause: Boolean,
        val canAutoResume: Boolean,
        val suppressedExpiredOwnExpiry: Long?,
    )

    private data class OwnEvaluationTxState(
        val pausedOutcome: TransactionOutcome? = null,
        val newOwnEcho: Boolean = false,
        val suppressedEvents: List<OperationalEvent> = emptyList(),
        val suppressedKeys: Set<String> = emptySet(),
    )

    private data class ClassifiedInboundTx(
        val inboundInWindow: List<OperationalEvent>,
        val ignoredInbound: List<OperationalEvent>,
        val repeatedInbound: List<OperationalEvent>,
        val eligibleInbound: List<OperationalEvent>,
        val repeatedMaxTimestamp: Long,
    )

    private data class WatermarkRetryCheck(val confirmationsOnly: Boolean)

    private data class NoEligiblePendingRows(
        val pendingRows: List<Pair<OutboxEntity, Boolean>>,
        val waitingConfirmations: List<OutboxEntity>,
        val carriedRetryId: String?,
    )

    private data class EligibleInboundPrep(
        val earlyOutcome: TransactionOutcome? = null,
        val activeBinding: ConversationBinding? = null,
        val waitingPlan: HumanWaiting.Plan? = null,
        val returnInBatch: Boolean = false,
    )

    private data class EligibleInboundLoopResult(
        val lastReply: String?,
        val streak: Int,
        val loopPaused: Boolean,
        val humanNoticeId: String?,
        val returnedToRobotInBatch: Boolean,
    )

    private sealed interface DispatchGate {
        data object Ready : DispatchGate
        data class Defer(val retryAt: Long? = null, val needsDismissedCheck: Boolean = false) : DispatchGate
        data class Cancel(val reason: String) : DispatchGate
    }

    private enum class DismissedCheckKind {
        GATE_DEFER,
        AFTER_FAILED_CONFIRMATION,
    }

    private class DispatchState(
        val capturedEpoch: Long,
        val expectedClient: String,
        val generation: Long,
        val items: List<DispatchItem>,
        val erasedClientIds: List<String>,
        val erasedClientIdSet: Set<String>,
        val erasedExclusiveConversationIds: List<String>,
        var finalResult: SendResult? = null,
        var cancelledResult: SendResult? = null,
        var anySent: Boolean = false,
        var paced: Boolean = false,
    )

    private sealed interface DispatchStep {
        data class Finished(val result: SendResult?) : DispatchStep
        data class NeedsPacing(
            val state: DispatchState,
            val index: Int,
            val item: DispatchItem,
        ) : DispatchStep
        data class NeedsDismissedCheck(
            val state: DispatchState,
            val index: Int,
            val item: DispatchItem,
            val kind: DismissedCheckKind,
            val currentState: String? = null,
            val returnResult: SendResult? = null,
            val retryAt: Long? = null,
        ) : DispatchStep
    }

    private sealed interface PhaseAResult {
        data class Step(val step: DispatchStep) : PhaseAResult
        data class ReadAgenda(
            val capturedEpoch: Long,
            val pedido: AgendaLeituraPedido,
            val currentTime: Long,
            val blindFrom: Long,
            val blindUntil: Long,
            val blindOverdueEvents: List<OperationalEvent>,
            val events: List<OperationalEvent>,
            val carriedOwn: List<OperationalEvent>,
            val eventsAndCarried: List<OperationalEvent>,
            val expiredOutboxIds: Set<String>,
            val bindings: ConversationBindings,
            val observedLeftWaiting: MutableList<String>,
            val labelBlockedClientIdRef: Array<String?>,
            val labelBlockedConfirmationsRef: MutableList<OutboxEntity>,
        ) : PhaseAResult
    }

    /**
     * [confirmationIds]: confirmações de pedido já gravado que saem NA MESMA mensagem desta linha (o aviso da loja, ou o menu de
     * quem voltou ao robô); o item conta como confirmação ([isConfirmation]) para o resto do despacho, mas o gate é o da linha.
     */
    private data class DispatchItem(
        val outboxId: String,
        val isConfirmation: Boolean,
        val confirmationIds: List<String> = emptyList(),
    )

    private sealed interface TransactionOutcome {
        data object Nothing : TransactionOutcome
        data class Silent(val reason: String, val clientId: String? = null) : TransactionOutcome
        data object GlobalQuotaPaused : TransactionOutcome
        data class ConversationQuotaPaused(val reason: OperationalQuotaResult, val generation: Long) : TransactionOutcome
        data class Dispatch(
            val binding: ConversationBinding,
            val items: List<DispatchItem>,
            val carriedOutboxId: String? = null,
        ) : TransactionOutcome
    }

    private class StaleBatchException : RuntimeException()

    companion object {
        // The service may be recreated while a callback is finishing. Serialize all instances in this process.
        private val processorMutex = Mutex()
        internal const val LOOP_BREAKER_LIMIT = 3
        internal const val FUTURE_SKEW_BUFFER_MS = 50L
        internal const val FUTURE_TIMESTAMP_SILENCE_REASON =
            "Mensagem com horário adiantado em relação ao relógio; o robô não respondeu"
        private const val ROBOT_ECHO_LOOKBACK = 30
        private const val MIN_TRUNCATED_ECHO_EXPAND_PREFIX_LENGTH = 60
        private const val MIN_TRUNCATED_ECHO_ELLIPSIS_PREFIX_LENGTH = 120
        private const val UNSENT_WARNING_MAX_ORDER_AGE_MS = 24 * 60 * 60_000L
        private val IDENTITY_HASH_REGEX = Regex("wa:[0-9a-f]{64}")
        private val HORIZONTAL_SPACES = Regex("[ \\t\\u00A0\\u202F]+")
        private val REPEATED_BLANK_LINES = Regex("\n{3,}")
        private val EXPAND_TRUNCATION_SUFFIX = Regex(
            "(?i)(?:\\.{3}|\\u2026)\\s*(?:ler\\s+mais|read\\s+more|ver\\s+mais|see\\s+more|leer\\s+m[aáAÁ]s)\\z",
        )

        /**
         * Confere se [receivedBody] (vindo da notificação como fala própria) corresponde ao [sentBody] entregue
         * pelo robô: aceita igualdade exata após normalização e também o truncamento aplicado pelo Android/WhatsApp
         * em mensagens longas (`"… Ler mais"`, `"... Read more"`, `"… Ver mais"`, etc. com piso de 60 chars, ou
         * reticências puras `"..."` / `"…"` com piso de 120 chars), protegendo contra falso eco em falas do dono.
         */
        internal fun matchesOutboundEcho(receivedBody: String, sentBody: String): Boolean =
            matchesNormalizedOutboundEcho(normalizeBody(receivedBody), normalizeBody(sentBody))

        private fun matchesNormalizedOutboundEcho(received: String, sent: String): Boolean {
            if (received.isEmpty() || sent.isEmpty()) return false
            if (received == sent) return true
            if (sent.length <= received.length) return false

            val expandMatch = EXPAND_TRUNCATION_SUFFIX.find(received)
            if (expandMatch != null) {
                val prefix = stripTrailingTruncationArtifacts(received.substring(0, expandMatch.range.first))
                return prefix.length >= MIN_TRUNCATED_ECHO_EXPAND_PREFIX_LENGTH && sent.startsWith(prefix)
            }

            val ellipsisTrimmed = when {
                received.endsWith("...") -> received.dropLast(3)
                received.endsWith("\u2026") -> received.dropLast(1)
                else -> return false
            }
            val prefix = stripTrailingTruncationArtifacts(ellipsisTrimmed)
            return prefix.length >= MIN_TRUNCATED_ECHO_ELLIPSIS_PREFIX_LENGTH && sent.startsWith(prefix)
        }

        private fun stripTrailingTruncationArtifacts(text: String): String {
            var end = text.length
            while (end > 0) {
                val ch = text[end - 1]
                if (ch.isWhitespace() || ch.isHighSurrogate() || ch == '\uFFFD') {
                    end--
                } else {
                    break
                }
            }
            return if (end == text.length) text else text.substring(0, end)
        }

        private fun normalizeBody(body: String): String =
            body
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .filterNot { it == '*' || it == '_' || it == '~' || it == '`' || it == '\uFE0F' }
                .split('\n')
                .joinToString("\n") { line -> line.replace(HORIZONTAL_SPACES, " ").trim() }
                .replace(REPEATED_BLANK_LINES, "\n\n")
                .trim()
    }
}

internal fun resolveOperationalReceivedAt(
    db: AppDatabase,
    events: List<OperationalEvent>,
    inMemory: Map<String, Long>,
): Map<String, Long> {
    var resolved: HashMap<String, Long>? = null
    for (event in events) {
        if (event.eventKey.isBlank()) continue
        val existing = inMemory[event.eventKey]
        // Se já chegou fresco na memória, o prazo de 30 min já está ativo: não precisa consultar o banco.
        if (existing != null && existing - event.timestamp <= OperationalEventAge.ARRIVAL_LIMIT_MS) continue
        val stored = storedInboundReceivedAt(db, event.eventKey) ?: continue
        val effective = if (existing == null) stored else minOf(existing, stored)
        if (resolved == null) {
            resolved = HashMap<String, Long>(inMemory.size + events.size).apply { putAll(inMemory) }
        }
        resolved[event.eventKey] = effective
    }
    return resolved ?: inMemory
}

private fun storedInboundReceivedAt(db: AppDatabase, eventKey: String): Long? =
    db.openHelper.writableDatabase.query(
        SimpleSQLiteQuery("SELECT receivedAt FROM inbound_events WHERE eventKey = ? LIMIT 1", arrayOf<Any>(eventKey)),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
