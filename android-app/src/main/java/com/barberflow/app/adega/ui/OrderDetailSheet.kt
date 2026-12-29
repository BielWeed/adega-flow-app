package com.barberflow.app.adega.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.StatusChangeResult
import com.barberflow.app.conversas.BlockConfirmationDialog
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.messaging.BlockResult
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.StoreRequestAlerts
import com.barberflow.app.messaging.recordUnsentConfirmationWarning
import com.barberflow.app.distinctSafeDatabaseFlow
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.AoLadoOuEmbaixo
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.FolhaSemVoltarProprio
import com.barberflow.app.ui.RapidTapGuard
import com.barberflow.app.ui.VoltarDaFolha
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.ladosLivres
import com.barberflow.app.ui.rememberFechamentoDaFolha
import com.barberflow.app.ui.runInsideOverlay
import com.barberflow.app.ui.topoLivreDaFolha
import com.barberflow.app.ui.updateScreenAfterSave
import com.barberflow.app.ui.theme.BarberColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import java.time.ZoneId

private val SheetItemsBoxColor = Color(0xFFF5F2EC)
private val SheetOchreText = Color(0xFF9A5B00)
private val SheetWarningBg = Color(0xFFFFF4D6)
private val SheetWarningBorder = Color(0xFFEED38B)
private val SheetWarningText = Color(0xFF7A4900)
private val SheetSoftPinkBg = Color(0xFFF9E5E9)
private val SheetSoftPinkDisabledBg = Color(0xFFF4ECEE)
private val SheetSoftPinkDisabledText = Color(0xFF7A5C64)

/**
 * Localiza a conversa EXATA do pedido (`order.conversationId`) em `messaging_bindings`.
 * Pedido sem conversa (feito à mão) devolve `null` e o botão não aparece; conversa que sumiu também
 * devolve `null`, e o botão avisa a dona em vez de bloquear outro número. Conversa já bloqueada
 * volta para a folha mostrar "Número bloqueado".
 */
internal fun resolveOrderConversationBinding(
    order: Order,
    bindings: List<MessagingBindingEntity>,
): MessagingBindingEntity? {
    // Só a conversa EXATA do pedido e ainda vinculada ao mesmo cliente: bloquear outra conversa do
    // mesmo cliente, ou uma conversa religada a outro cliente após APAGAR, é pior que não bloquear.
    val orderConversationId = order.conversationId ?: return null
    val orderClientId = order.clientId ?: return null
    return bindings.firstOrNull {
        it.conversationId == orderConversationId && it.clientId == orderClientId
    }
}

/** Aviso quando a conversa do pedido não está mais entre as conversas do aparelho. */
internal const val ORDER_CONVERSATION_NOT_FOUND = "Não achei a conversa deste pedido. Bloqueie pelo WhatsApp."

/** Aviso quando a conversa do pedido foi religada a outro cliente depois do pedido. */
internal const val ORDER_CONVERSATION_RELINKED_MESSAGE =
    "Esta conversa está ligada a outro cliente. Não bloqueamos por aqui para não bloquear a pessoa errada."

/** Aviso quando o cliente do pedido foi apagado (APAGAR) ou não existe mais. */
internal const val ORDER_CLIENT_ERASED_CANNOT_BLOCK_MESSAGE =
    "Este cliente foi apagado. Não bloqueamos a conversa por aqui."

internal fun orderBlockUnavailableMessage(
    order: Order,
    bindings: List<MessagingBindingEntity>,
    clientAnonymizedOrMissing: Boolean,
): String? {
    val orderConversationId = order.conversationId ?: return ORDER_CONVERSATION_NOT_FOUND
    val rawBinding = bindings.firstOrNull { it.conversationId == orderConversationId }
        ?: return ORDER_CONVERSATION_NOT_FOUND
    val orderClientId = order.clientId
        ?: return if (rawBinding.clientId != null) {
            ORDER_CONVERSATION_RELINKED_MESSAGE
        } else {
            ORDER_CLIENT_ERASED_CANNOT_BLOCK_MESSAGE
        }
    if (rawBinding.clientId != orderClientId) {
        return if (rawBinding.clientId == null && clientAnonymizedOrMissing) {
            ORDER_CLIENT_ERASED_CANNOT_BLOCK_MESSAGE
        } else {
            ORDER_CONVERSATION_RELINKED_MESSAGE
        }
    }
    if (clientAnonymizedOrMissing) {
        return ORDER_CLIENT_ERASED_CANNOT_BLOCK_MESSAGE
    }
    return null
}

/** Aviso quando a leitura das conversas do aparelho falha na folha do pedido. */
internal const val ORDER_BINDINGS_READ_FAILED_MESSAGE =
    "Não foi possível conferir se este número está bloqueado."

/** Aviso quando a primeira carga dos detalhes/itens do pedido falha. */
internal const val ORDER_LOAD_FAILED_MESSAGE =
    "Não foi possível carregar os detalhes deste pedido."

/** Aviso quando a recarga dos detalhes/itens do pedido falha após já ter carregado. */
internal const val ORDER_RELOAD_FAILED_MESSAGE =
    "Não foi possível atualizar os detalhes deste pedido. Mostrando os últimos dados carregados."

private sealed interface OrderLoadResult {
    data class Loaded(val order: OrderWithItems?) : OrderLoadResult
    data object Failed : OrderLoadResult
}

internal data class LoadedBindings(
    val seq: Int,
    val items: List<MessagingBindingEntity>,
)

internal data class LoadedOrderClient(
    val seq: Int,
    val exists: Boolean,
    val anonymized: Boolean,
) {
    val erasedOrMissing: Boolean get() = !exists || anonymized
}

internal fun activeBindingsForRetry(
    loaded: LoadedBindings?,
    currentRetry: Int,
    readFailed: Boolean,
): List<MessagingBindingEntity>? =
    if (readFailed) null else loaded?.takeIf { it.seq == currentRetry }?.items

internal fun activeOrderClientForRetry(
    loaded: LoadedOrderClient?,
    currentRetry: Int,
    readFailed: Boolean,
): LoadedOrderClient? =
    if (readFailed) null else loaded?.takeIf { it.seq == currentRetry }

internal fun orderBlockButtonBorder(
    enabled: Boolean,
    errorColor: Color,
    disabledBorder: BorderStroke,
): BorderStroke = if (enabled) BorderStroke(1.dp, errorColor) else disabledBorder

/**
 * Folha do pedido (`06-pedido-aberto.png`): etapas, itens + entrega + casco + total, endereço,
 * pagamento, aviso de documento, ação principal, "Mandar ao entregador", "Avisar cliente" (só
 * habilitado depois de "Saiu"), "Bloquear número" e "Cancelar pedido" com confirmação.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrderDetailSheet(
    db: AppDatabase,
    host: ScreenHost,
    orderId: String,
    liveOrder: Order?,
    nowEpochMs: Long,
    zone: ZoneId,
    // O mesmo da lista: "Entregue" e "Confirmar cancelamento" fecham a folha e deixam os botões da lista sob o dedo.
    tapGuard: RapidTapGuard = remember { RapidTapGuard() },
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val messagingSettings = remember(appContext) { MessagingSettings(appContext) }
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val busyNow by rememberUpdatedState(host.busy)
    val hostOrExecBusy = host.busy || executionState?.busy == true
    fun isBusyNow(): Boolean =
        busyNow ||
            currentExecutionState?.busy == true ||
            currentExecutionState?.inFlight?.get() == true
    val executionFailureSeq = executionState?.failureSeq ?: 0
    val executionCommitSeq = executionState?.commitSeq ?: 0
    val orderStore = remember(db) { OrderStore(db) }
    var loadedOrder by remember(orderId) { mutableStateOf<OrderWithItems?>(null) }
    var loadCompleted by remember(orderId) { mutableStateOf(false) }
    var loadError by remember(orderId) { mutableStateOf<String?>(null) }
    var loadErrorTick by remember(orderId) { mutableIntStateOf(0) }
    var isLoadingOrder by remember(orderId) { mutableStateOf(false) }
    var reloadTick by remember(orderId) { mutableIntStateOf(0) }
    var sheetNotice by rememberSaveable(orderId) { mutableStateOf<String?>(null) }
    var sheetNoticeIsWarning by rememberSaveable(orderId) { mutableStateOf(false) }
    // Contador só na memória: ao girar o celular o aviso antigo volta (rememberSaveable), mas
    // não puxa a rolagem. Cada ação nova incrementa e faz a folha rolar até o aviso.
    var sheetNoticeSeq by remember(orderId) { mutableIntStateOf(0) }
    var noticePlaced by remember(orderId) { mutableStateOf(false) }
    var noticeTop by remember(orderId) { mutableIntStateOf(0) }
    var noticeHeight by remember(orderId) { mutableIntStateOf(0) }
    var confirmCancel by rememberSaveable(orderId) { mutableStateOf(false) }
    var confirmBlock by rememberSaveable(orderId) { mutableStateOf(false) }
    // Ação iniciada nesta folha: após giro, fecha ou traz o aviso/erro para dentro da folha recriada.
    var acaoEmCurso by rememberSaveable(orderId) { mutableStateOf<String?>(null) }
    var acaoFechaFolha by rememberSaveable(orderId) { mutableStateOf(false) }
    var acaoAlvoStatus by rememberSaveable(orderId) { mutableStateOf<String?>(null) }
    var falhaSeqAoIniciar by rememberSaveable(orderId) { mutableIntStateOf(0) }
    var commitSeqAoIniciar by rememberSaveable(orderId) { mutableIntStateOf(0) }
    // Não zera no retry: o collectAsState guarda a última emissão até o novo fluxo responder, e o
    // seq impede que um snapshot antigo pisque "Bloquear número" habilitado antes do novo envio.
    var bindingsRetry by remember(db) { mutableIntStateOf(0) }
    var bindingsReadFailed by remember(db) { mutableStateOf(false) }
    val loadedBindings: LoadedBindings? by remember(db, bindingsRetry) {
        val seq = bindingsRetry
        distinctSafeDatabaseFlow(
            create = {
                db.dao().messagingBindings()
                    .map { LoadedBindings(seq, it) }
                    .onEach {
                        if (seq == bindingsRetry) {
                            bindingsReadFailed = false
                        }
                    }
            },
            onFailure = {
                if (seq == bindingsRetry) {
                    bindingsReadFailed = true
                }
            },
        )
    }.collectAsState(initial = null)
    val allBindings: List<MessagingBindingEntity>? =
        activeBindingsForRetry(loadedBindings, bindingsRetry, bindingsReadFailed)

    LaunchedEffect(orderId, liveOrder, reloadTick) {
        isLoadingOrder = true
        val result = withContext(Dispatchers.IO) {
            try {
                OrderLoadResult.Loaded(orderStore.order(orderId))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                OrderLoadResult.Failed
            }
        }
        when (result) {
            is OrderLoadResult.Loaded -> {
                loadedOrder = result.order
                loadError = null
                loadErrorTick = 0
                loadCompleted = true
            }
            OrderLoadResult.Failed -> {
                // Mantém o último loadedOrder válido para não apagar itens nem fechar a folha calado.
                val baseMessage = if (loadedOrder == null) {
                    ORDER_LOAD_FAILED_MESSAGE
                } else {
                    ORDER_RELOAD_FAILED_MESSAGE
                }
                // Alterna o caractere invisível a cada falha repetida para o leitor de tela reanunciar.
                loadErrorTick += 1
                loadError = baseMessage + if (loadErrorTick % 2 == 0) "\u200B" else ""
                loadCompleted = true
            }
        }
        isLoadingOrder = false
    }

    val currentOrder = remember(loadedOrder, liveOrder) {
        loadedOrder ?: liveOrder?.let { OrderWithItems(it, emptyList()) }
    }

    if (currentOrder == null) {
        val errorMessage = loadError
        if (errorMessage != null) {
            OrderLoadErrorSheet(
                message = errorMessage,
                busy = hostOrExecBusy,
                retrying = isLoadingOrder,
                onRetry = { reloadTick += 1 },
                onDismiss = onDismiss,
            )
        } else if (loadCompleted) {
            LaunchedEffect(orderId) { onDismiss() }
        }
        return
    }

    val order = currentOrder.order
    val orderClientId = order.clientId
    var clientReadFailed by remember(db, orderClientId) { mutableStateOf(false) }
    val loadedOrderClient: LoadedOrderClient? by remember(db, orderClientId, bindingsRetry) {
        val seq = bindingsRetry
        if (orderClientId == null) {
            flowOf(LoadedOrderClient(seq = seq, exists = false, anonymized = true))
        } else {
            distinctSafeDatabaseFlow(
                create = {
                    db.dao().observeClient(orderClientId)
                        .map { match ->
                            LoadedOrderClient(
                                seq = seq,
                                exists = match != null,
                                anonymized = match?.anonymizedAt != null,
                            )
                        }
                        .onEach {
                            if (seq == bindingsRetry) {
                                clientReadFailed = false
                            }
                        }
                },
                onFailure = {
                    if (seq == bindingsRetry) {
                        clientReadFailed = true
                    }
                },
            )
        }
    }.collectAsState(initial = null)
    val activeOrderClient = activeOrderClientForRetry(loadedOrderClient, bindingsRetry, clientReadFailed)
    val orderBinding = remember(order, allBindings) {
        allBindings?.let { resolveOrderConversationBinding(order, it) }
    }
    LaunchedEffect(order.status) {
        if (!order.status.isOpen) {
            confirmCancel = false
        }
    }
    LaunchedEffect(
        bindingsReadFailed,
        clientReadFailed,
        allBindings != null,
        orderBinding?.conversationId,
        orderBinding?.blocked,
        activeOrderClient?.erasedOrMissing,
    ) {
        if (bindingsReadFailed ||
            clientReadFailed ||
            activeOrderClient?.erasedOrMissing == true ||
            (allBindings != null && (orderBinding == null || orderBinding.blocked))
        ) {
            confirmBlock = false
        }
    }

    val sheet = remember(currentOrder, nowEpochMs, zone) {
        orderSheetModel(currentOrder, nowEpochMs, zone)
    }
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> target != SheetValue.Hidden || !isBusyNow() },
    )

    fun clearNotice() {
        sheetNotice = null
        sheetNoticeIsWarning = false
    }

    fun showNotice(message: String, isWarning: Boolean) {
        if (message.isBlank()) {
            clearNotice()
            return
        }
        sheetNotice = message
        sheetNoticeIsWarning = isWarning
        sheetNoticeSeq += 1
    }

    fun clearPendingAction() {
        acaoEmCurso = null
        acaoFechaFolha = false
        acaoAlvoStatus = null
    }

    fun startPendingAction(acao: String, closeOnSuccess: Boolean, targetStatus: OrderStatus? = null) {
        falhaSeqAoIniciar = executionState?.failureSeq ?: 0
        commitSeqAoIniciar = executionState?.commitSeq ?: 0
        acaoEmCurso = acao
        acaoFechaFolha = closeOnSuccess
        acaoAlvoStatus = targetStatus?.name
    }

    LaunchedEffect(executionState, host.busy, executionState?.busy, acaoEmCurso, falhaSeqAoIniciar, executionFailureSeq) {
        if (executionState == null || acaoEmCurso == null || host.busy) return@LaunchedEffect
        if (currentExecutionState?.busy == true || currentExecutionState?.inFlight?.get() == true) {
            return@LaunchedEffect
        }
        if (executionFailureSeq < falhaSeqAoIniciar) {
            falhaSeqAoIniciar = executionFailureSeq
        } else if (executionFailureSeq != falhaSeqAoIniciar) {
            clearPendingAction()
            currentExecutionState?.claimFailure()?.let { showNotice(it, isWarning = true) }
        }
    }
    LaunchedEffect(
        executionState,
        host.busy,
        executionState?.busy,
        acaoEmCurso,
        acaoFechaFolha,
        acaoAlvoStatus,
        order.status,
        orderBinding?.blocked,
        falhaSeqAoIniciar,
        executionFailureSeq,
        commitSeqAoIniciar,
        executionCommitSeq,
    ) {
        val acao = acaoEmCurso ?: return@LaunchedEffect
        if (executionState == null || host.busy || executionFailureSeq != falhaSeqAoIniciar) return@LaunchedEffect
        if (currentExecutionState?.busy == true || currentExecutionState?.inFlight?.get() == true) {
            return@LaunchedEffect
        }
        if (executionCommitSeq < commitSeqAoIniciar) {
            commitSeqAoIniciar = executionCommitSeq
        }
        val concluidaNoHost = executionCommitSeq != commitSeqAoIniciar
        val concluidaNoBanco = when (acao) {
            "move" -> acaoAlvoStatus != null && order.status.name == acaoAlvoStatus
            "block" -> orderBinding?.blocked == true
            else -> false
        }
        if (concluidaNoHost || concluidaNoBanco) {
            val fechar = acaoFechaFolha
            clearPendingAction()
            if (fechar) {
                clearNotice()
                onDismiss()
            } else {
                reloadTick += 1
                currentExecutionState?.claimNotice()?.let { showNotice(it, isWarning = false) }
            }
        }
    }

    fun moveOrderFromSheet(target: OrderStatus, closeOnSuccess: Boolean, cancelReason: String? = null) {
        if (isBusyNow()) return
        clearNotice()
        startPendingAction(acao = "move", closeOnSuccess = closeOnSuccess, targetStatus = target)
        host.execute {
            runInsideOverlay(
                onError = { message ->
                    clearPendingAction()
                    showNotice(message, isWarning = true)
                },
            ) {
                val result = finishDespiteRotation {
                    orderStore.moveStatus(orderId, target, pedidosNowEpochMs(), cancelReason)
                }
                when (result) {
                    is StatusChangeResult.Moved -> {
                        executionState?.markCommitted()
                        val successText = statusMovedMessage(result.order.orderNumber, target, result.order.isPickup)
                        if (closeOnSuccess) {
                            updateScreenAfterSave {
                                clearPendingAction()
                                clearNotice()
                                onDismiss()
                            }
                            successText
                        } else {
                            val atualizou = updateScreenAfterSave {
                                clearPendingAction()
                                loadedOrder = loadedOrder?.copy(order = result.order)
                                reloadTick += 1
                                showNotice(successText, isWarning = false)
                            }
                            if (atualizou) "" else successText
                        }
                    }

                    is StatusChangeResult.Unchanged -> {
                        executionState?.markCommitted()
                        if (closeOnSuccess) {
                            updateScreenAfterSave {
                                clearPendingAction()
                                clearNotice()
                                onDismiss()
                            }
                        } else {
                            updateScreenAfterSave {
                                clearPendingAction()
                                loadedOrder = loadedOrder?.copy(order = result.order)
                                reloadTick += 1
                                clearNotice()
                            }
                        }
                        ""
                    }

                    StatusChangeResult.NotFound,
                    is StatusChangeResult.NotAllowed -> {
                        updateScreenAfterSave { reloadTick += 1 }
                        throw FeedbackNotice(ORDER_ALREADY_CHANGED_MESSAGE)
                    }

                    StatusChangeResult.Maintenance -> {
                        throw FeedbackNotice(ORDER_MAINTENANCE_MESSAGE)
                    }
                }
            }
        }
    }

    val fechamento = rememberFechamentoDaFolha(
        sheetState = sheetState,
        podeFechar = !hostOrExecBusy,
        onFechar = { if (!isBusyNow()) onDismiss() },
        podeFecharAoVivo = { !isBusyNow() },
    )
    ModalBottomSheet(
        onDismissRequest = fechamento.aoDispensar,
        modifier = Modifier.topoLivreDaFolha(),
        sheetState = sheetState,
        properties = FolhaSemVoltarProprio,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outlineVariant) },
    ) {
        VoltarDaFolha(fechamento)
        val scrollState = rememberScrollState()
        LaunchedEffect(orderId, sheetNoticeSeq, noticePlaced) {
            if (sheetNoticeSeq > 0 && noticePlaced && !sheetNotice.isNullOrBlank()) {
                scrollState.rolarAteMostrar { noticeTop to noticeHeight }
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .ladosLivres()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Cabeçalho vinho ("#24 · 21:38 · CLIENTE NOVO") + nome grande negrito.
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val baseHeader = sheet.card.header.substringBefore(" · há ")
                val overlineText = buildString {
                    append(baseHeader)
                    if (order.status == OrderStatus.CANCELLED) {
                        append(" · CANCELADO")
                    } else if (order.isNewCustomer) {
                        append(" · CLIENTE NOVO")
                    }
                }
                Text(
                    text = overlineText,
                    style = MaterialTheme.typography.labelMedium.copy(
                        letterSpacing = 0.6.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (order.status == OrderStatus.CANCELLED) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                )
                Text(
                    text = sheet.card.customerName,
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
            }

            // Quatro pílulas de etapa lado a lado (quebram em FlowRow com fonte muito grande).
            OrderStepsStrip(steps = sheet.steps)

            if (order.status == OrderStatus.CANCELLED) {
                val reason = order.cancelReason?.trim().orEmpty()
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (reason.isNotEmpty()) "Pedido cancelado · $reason" else "Pedido cancelado",
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            // Caixa cinza clara arredondada com itens, entrega, casco (se houver) e total.
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = SheetItemsBoxColor,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val itemCount = currentOrder.items.size
                    sheet.lines.forEachIndexed { index, (label, amount) ->
                        val isItemLine = index < itemCount
                        val lineColor = if (isItemLine) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        AoLadoOuEmbaixo(
                            principal = {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lineColor,
                                )
                            },
                            lateral = {
                                Text(
                                    text = amount,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = lineColor,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                            vao = 12.dp,
                            vaoEmbaixo = 2.dp,
                            alinhamento = Alignment.Top,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 2.dp),
                        color = MaterialTheme.colorScheme.outlineVariant,
                    )
                    AoLadoOuEmbaixo(
                        principal = {
                            Text(
                                text = "Total",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        lateral = {
                            Text(
                                text = sheet.totalText,
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                softWrap = false,
                            )
                        },
                        vao = 12.dp,
                        vaoEmbaixo = 2.dp,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            loadError?.let { errorMessage ->
                OrderReadErrorCard(
                    message = errorMessage,
                    busy = hostOrExecBusy,
                    retrying = isLoadingOrder,
                    onRetry = { reloadTick += 1 },
                )
            }

            // Endereço em linhas (rua + referência / bairro / localização na conversa).
            if (sheet.addressBlock.isNotBlank()) {
                val addressLines = sheet.addressBlock.split('\n').filter { it.isNotBlank() }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    addressLines.forEachIndexed { index, line ->
                        Text(
                            text = line,
                            style = if (index == 0) {
                                MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                            } else {
                                MaterialTheme.typography.bodySmall
                            },
                            color = if (index == 0) {
                                MaterialTheme.colorScheme.onSurface
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }

            // Linha de pagamento ocre.
            Text(
                text = sheet.paymentLine,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = SheetOchreText,
            )

            if (order.needsBottleExchange) {
                Text(
                    text = if (order.isPickup) "Trocar casco na retirada." else "Trocar casco na entrega.",
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = SheetOchreText,
                )
            }

            // Caixa amarela do documento (+18).
            sheet.documentWarning?.let { warning ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = SheetWarningBg,
                    border = BorderStroke(1.dp, SheetWarningBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = warning,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = SheetWarningText,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            // Aviso da ação dentro da própria folha (nunca escondido atrás do scrim).
            sheetNotice?.takeIf { it.isNotBlank() }?.let { message ->
                DisposableEffect(orderId) {
                    onDispose { noticePlaced = false }
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (sheetNoticeIsWarning) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .onPlaced { coordinates ->
                            if (coordinates.size.height > 0) {
                                noticeTop = coordinates.positionInParent().y.toInt()
                                noticeHeight = coordinates.size.height
                                noticePlaced = true
                            }
                        }
                        .semantics {
                            liveRegion = if (sheetNoticeIsWarning) {
                                LiveRegionMode.Assertive
                            } else {
                                LiveRegionMode.Polite
                            }
                        },
                ) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = if (sheetNoticeIsWarning) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            BarberColors.OkText
                        },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            // Botão primário vinho (Aceitar / Saiu para entrega / Entregue).
            sheet.primaryAction?.let { primary ->
                val (label, targetStatus, closeOnSuccess) = when (primary) {
                    OrderAction.ACCEPT -> Triple("Aceitar", OrderStatus.ACCEPTED, false)
                    OrderAction.DISPATCH -> Triple(
                        if (order.isPickup) "Pronto para retirada" else "Saiu para entrega",
                        OrderStatus.OUT_FOR_DELIVERY,
                        false,
                    )
                    OrderAction.DELIVER -> Triple("Entregue", OrderStatus.DELIVERED, true)
                    else -> null
                } ?: return@let

                Button(
                    onClick = {
                        tapGuard.tap {
                            if (isBusyNow()) return@tap
                            moveOrderFromSheet(target = targetStatus, closeOnSuccess = closeOnSuccess)
                        }
                    },
                    enabled = !hostOrExecBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            // Botões secundários lado a lado: "Mandar ao entregador" e "Avisar cliente".
            // "Avisar cliente" aparece também em ACCEPTED (como no PNG), mas desligado até "Saiu".
            val showSecondaryActions =
                order.status == OrderStatus.ACCEPTED || order.status == OrderStatus.OUT_FOR_DELIVERY
            if (showSecondaryActions) {
                val canNotifyCustomer = !hostOrExecBusy && order.status == OrderStatus.OUT_FOR_DELIVERY
                val sendToCourierButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                    OutlinedButton(
                        onClick = {
                            if (isBusyNow()) return@OutlinedButton
                            clearNotice()
                            startPendingAction(acao = "share", closeOnSuccess = false)
                            host.execute {
                                runInsideOverlay(
                                    onError = { message ->
                                        clearPendingAction()
                                        showNotice(message, isWarning = true)
                                    },
                                ) {
                                    val full = orderStore.order(orderId)
                                        ?: throw FeedbackNotice(ORDER_ALREADY_CHANGED_MESSAGE)
                                    val withEmojis = readOrderMessagesUseEmojis(db)
                                    val text = OrderMessages.courierText(
                                        order = full,
                                        withEmojis = withEmojis,
                                        zone = zone,
                                    )
                                    withContext(Dispatchers.Main.immediate) {
                                        clearPendingAction()
                                        shareWithCourier(context, text)
                                    }
                                    ""
                                }
                            }
                        },
                        enabled = !hostOrExecBusy,
                        modifier = buttonModifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "Mandar ao entregador",
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val notifyCustomerButton: @Composable (Modifier) -> Unit = { buttonModifier ->
                    Button(
                        onClick = {
                            if (isBusyNow()) return@Button
                            clearNotice()
                            startPendingAction(acao = "notify", closeOnSuccess = false)
                            host.execute {
                                runInsideOverlay(
                                    onError = { message ->
                                        clearPendingAction()
                                        showNotice(message, isWarning = true)
                                    },
                                ) {
                                    val full = orderStore.order(orderId)
                                        ?: throw FeedbackNotice(ORDER_ALREADY_CHANGED_MESSAGE)
                                    val withEmojis = readOrderMessagesUseEmojis(db)
                                    val result = notifyCustomerDetailed(
                                        context = context,
                                        db = db,
                                        order = full,
                                        withEmojis = withEmojis,
                                    )
                                    when {
                                        result.outcome == NotifyOutcome.WHATSAPP_MISSING ->
                                            throw FeedbackNotice(WHATSAPP_BUSINESS_MISSING_MESSAGE)
                                        result.echoRecordFailed ->
                                            throw FeedbackNotice(ECHO_RECORD_FAILED_WARNING)
                                        else -> {
                                            updateScreenAfterSave { clearPendingAction() }
                                            ""
                                        }
                                    }
                                }
                            }
                        },
                        enabled = canNotifyCustomer,
                        modifier = buttonModifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SheetSoftPinkBg,
                            contentColor = MaterialTheme.colorScheme.primary,
                            disabledContainerColor = SheetSoftPinkDisabledBg,
                            disabledContentColor = SheetSoftPinkDisabledText,
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    ) {
                        Text(
                            text = "Avisar cliente",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                // Retirada não tem entregador: só "Avisar cliente" (que manda o "pode vir buscar").
                if (order.isPickup) notifyCustomerButton(Modifier.fillMaxWidth())
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val labelStyle = MaterialTheme.typography.labelLarge
                val courierWordPx = remember(labelStyle, density, measurer) {
                    maxOf(
                        measurer.measure("entregador", labelStyle).size.width,
                        measurer.measure("Mandar ao", labelStyle).size.width,
                    )
                }
                if (!order.isPickup) BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    // 10 dp do vão entre os botões e 20 dp do padding horizontal de cada botão; se "entregador" ou "Mandar ao" não couber, empilha.
                    val halfTextWidthPx = with(density) { ((maxWidth - 10.dp) / 2 - 20.dp).toPx() }
                    if (courierWordPx > halfTextWidthPx) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            sendToCourierButton(Modifier.fillMaxWidth())
                            notifyCustomerButton(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            sendToCourierButton(Modifier.weight(1f))
                            notifyCustomerButton(Modifier.weight(1f))
                        }
                    }
                }
            }

            if (order.conversationId != null) {
                if (bindingsReadFailed || clientReadFailed) {
                    OrderReadErrorCard(
                        message = ORDER_BINDINGS_READ_FAILED_MESSAGE,
                        busy = hostOrExecBusy,
                        onRetry = { bindingsRetry += 1 },
                    )
                }
                if (orderBinding?.blocked == true) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Número bloqueado",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                        )
                    }
                } else {
                    val canBlock = !hostOrExecBusy &&
                        !bindingsReadFailed &&
                        !clientReadFailed &&
                        allBindings != null &&
                        activeOrderClient != null
                    OutlinedButton(
                        onClick = {
                            if (isBusyNow()) return@OutlinedButton
                            val bindingsSnapshot = allBindings ?: return@OutlinedButton
                            val clientSnapshot = activeOrderClient ?: return@OutlinedButton
                            if (bindingsReadFailed || clientReadFailed) return@OutlinedButton
                            val unavailable = orderBlockUnavailableMessage(
                                order = order,
                                bindings = bindingsSnapshot,
                                clientAnonymizedOrMissing = clientSnapshot.erasedOrMissing,
                            )
                            if (unavailable != null) {
                                showNotice(unavailable, isWarning = true)
                            } else {
                                // Evita que o segundo toque confirme "Bloquear" no diálogo que acabou de abrir.
                                tapGuard.screenChanged()
                                confirmBlock = true
                            }
                        },
                        enabled = canBlock,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = orderBlockButtonBorder(
                            enabled = canBlock,
                            errorColor = MaterialTheme.colorScheme.error,
                            disabledBorder = ButtonDefaults.outlinedButtonBorder(enabled = false),
                        ),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(
                            text = "Bloquear número",
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }

            if (order.status.isOpen) {
                TextButton(
                    onClick = {
                        if (isBusyNow()) return@TextButton
                        // "Confirmar cancelamento" pode surgir sob o dedo, e pedido cancelado não volta.
                        tapGuard.screenChanged()
                        confirmCancel = true
                    },
                    enabled = !hostOrExecBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
                ) {
                    Text(
                        text = "Cancelar pedido",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            } else {
                TextButton(
                    onClick = { if (!isBusyNow()) onDismiss() },
                    enabled = !hostOrExecBusy,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Text("Fechar", style = MaterialTheme.typography.labelLarge)
                }
            }

            Spacer(Modifier.height(4.dp))
        }
    }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { if (!isBusyNow()) confirmCancel = false },
            title = { Text("Cancelar o pedido #${order.orderNumber}?") },
            text = {
                Text(
                    text = "O cliente não é avisado sozinho.",
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !hostOrExecBusy,
                    onClick = {
                        tapGuard.tap {
                            if (isBusyNow()) return@tap
                            confirmCancel = false
                            moveOrderFromSheet(
                                target = OrderStatus.CANCELLED,
                                closeOnSuccess = true,
                                cancelReason = null,
                            )
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Confirmar cancelamento")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !hostOrExecBusy,
                    onClick = { if (!isBusyNow()) confirmCancel = false },
                ) {
                    Text("Voltar")
                }
            },
        )
    }

    if (confirmBlock &&
        !bindingsReadFailed &&
        !clientReadFailed &&
        orderBinding != null &&
        !orderBinding.blocked &&
        activeOrderClient != null &&
        !activeOrderClient.erasedOrMissing
    ) {
        val conversationIdToBlock = orderBinding.conversationId
        val expectedClientId = order.clientId
        BlockConfirmationDialog(
            name = sheet.card.customerName,
            busy = hostOrExecBusy,
            onConfirm = {
                // Evita que o segundo toque em "Bloquear" caia no botão principal da folha quando o diálogo fecha.
                tapGuard.tap {
                    if (isBusyNow()) return@tap
                    confirmBlock = false
                    clearNotice()
                    startPendingAction(acao = "block", closeOnSuccess = false)
                    host.execute {
                        runInsideOverlay(
                            onError = { message ->
                                clearPendingAction()
                                showNotice(message, isWarning = true)
                            },
                        ) {
                            val clientIdToMatch = expectedClientId
                                ?: throw FeedbackNotice(ORDER_CLIENT_ERASED_CANNOT_BLOCK_MESSAGE)
                            val blockResult = finishDespiteRotation {
                                ConversationBindings(
                                    db,
                                    onLeftWaiting = { StoreRequestAlerts(appContext).ownerReturned(it) },
                                    onLabelBlockedConfirmations = { blockedClientId, confirmations ->
                                        recordUnsentConfirmationWarning(db, messagingSettings, blockedClientId, confirmations)
                                    },
                                ).blockIfOwnedBy(conversationIdToBlock, clientIdToMatch)
                            }
                            when (blockResult) {
                                BlockResult.BLOCKED -> Unit
                                BlockResult.NOT_FOUND -> throw FeedbackNotice(ORDER_CONVERSATION_NOT_FOUND)
                                BlockResult.RELINKED -> throw FeedbackNotice(ORDER_CONVERSATION_RELINKED_MESSAGE)
                                BlockResult.CLIENT_ERASED -> throw FeedbackNotice(ORDER_CLIENT_ERASED_CANNOT_BLOCK_MESSAGE)
                                BlockResult.MAINTENANCE -> throw FeedbackNotice(ORDER_MAINTENANCE_MESSAGE)
                            }
                            executionState?.markCommitted()
                            val aviso = "Conversa bloqueada. Para desbloquear, abra Clientes › Bloqueados."
                            val atualizou = updateScreenAfterSave {
                                clearPendingAction()
                                showNotice(aviso, isWarning = false)
                            }
                            if (atualizou) "" else aviso
                        }
                    }
                }
            },
            onDismiss = { if (!isBusyNow()) confirmBlock = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OrderStepsStrip(steps: List<Pair<String, StepState>>) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val pillMeasureStyle = MaterialTheme.typography.labelMedium.copy(
        letterSpacing = 0.sp,
        fontWeight = FontWeight.SemiBold,
    )
    val widestPillPx = remember(steps, pillMeasureStyle, density) {
        val horizontalPaddingPx = with(density) { 20.dp.toPx() }
        steps.maxOfOrNull { (label, state) ->
            val text = if (state == StepState.DONE) "✓ $label" else label
            measurer.measure(text, pillMeasureStyle).size.width + horizontalPaddingPx
        } ?: 0f
    }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        // 4 pílulas iguais em linha têm 3 vãos de 6 dp; se a mais larga não couber na fatia, passa para FlowRow.
        val slotWidthPx = with(density) { ((maxWidth - 6.dp * 3) / 4).toPx() }
        if (density.fontScale > 1.3f || widestPillPx > slotWidthPx) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                steps.forEach { (label, state) ->
                    OrderStepPill(label = label, state = state)
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                steps.forEach { (label, state) ->
                    OrderStepPill(
                        label = label,
                        state = state,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun OrderStepPill(
    label: String,
    state: StepState,
    modifier: Modifier = Modifier,
) {
    val (bgColor, textColor, text) = when (state) {
        StepState.DONE -> Triple(
            MaterialTheme.colorScheme.tertiaryContainer,
            BarberColors.OkText,
            "✓ $label",
        )
        StepState.CURRENT -> Triple(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.onPrimary,
            label,
        )
        StepState.TODO -> Triple(
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
            label,
        )
    }
    Surface(
        shape = CircleShape,
        color = bgColor,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium.copy(
                letterSpacing = 0.sp,
                fontWeight = if (state == StepState.CURRENT) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = textColor,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OrderLoadErrorSheet(
    message: String,
    busy: Boolean,
    retrying: Boolean,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val busyNow by rememberUpdatedState(busy)
    val hostOrExecBusy = busy || executionState?.busy == true
    fun isBusyNow(): Boolean =
        busyNow ||
            currentExecutionState?.busy == true ||
            currentExecutionState?.inFlight?.get() == true
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { target -> target != SheetValue.Hidden || !isBusyNow() },
    )
    val fechamento = rememberFechamentoDaFolha(
        sheetState = sheetState,
        podeFechar = !hostOrExecBusy,
        onFechar = { if (!isBusyNow()) onDismiss() },
        podeFecharAoVivo = { !isBusyNow() },
    )
    ModalBottomSheet(
        onDismissRequest = fechamento.aoDispensar,
        modifier = Modifier.topoLivreDaFolha(),
        sheetState = sheetState,
        properties = FolhaSemVoltarProprio,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outlineVariant) },
    ) {
        VoltarDaFolha(fechamento)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .ladosLivres()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            OrderReadErrorCard(
                message = message,
                busy = hostOrExecBusy,
                retrying = retrying,
                onRetry = onRetry,
            )
            TextButton(
                onClick = { if (!isBusyNow()) onDismiss() },
                enabled = !hostOrExecBusy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Fechar", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun OrderReadErrorCard(
    message: String,
    busy: Boolean,
    retrying: Boolean = false,
    onRetry: () -> Unit,
) {
    val retryEnabled = !busy && !retrying
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            OutlinedButton(
                onClick = onRetry,
                enabled = retryEnabled,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp),
                border = ButtonDefaults.outlinedButtonBorder(enabled = retryEnabled),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    disabledContainerColor = MaterialTheme.colorScheme.surface,
                ),
            ) {
                if (retrying) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Carregando…",
                            style = MaterialTheme.typography.labelLarge,
                            textAlign = TextAlign.Center,
                        )
                    }
                } else {
                    Text(
                        text = "Tentar de novo",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}
