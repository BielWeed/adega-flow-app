package com.barberflow.app.adega.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.barberflow.app.BuildConfig
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.activation.TRIAL_EXPIRED_MESSAGE
import com.barberflow.app.activation.paidBannerText
import com.barberflow.app.activation.paidExpiredMessage
import com.barberflow.app.activation.shareDeviceCode
import com.barberflow.app.activation.trialBannerText
import com.barberflow.app.adega.data.DEFAULT_STORE_ZONE
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.CashierDay
import com.barberflow.app.adega.domain.Order
import com.barberflow.app.adega.domain.OrderItem
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.StatusChangeResult
import com.barberflow.app.adega.domain.StoreAvailability
import com.barberflow.app.adega.domain.StoreClosedReason
import com.barberflow.app.adega.domain.StoreHours
import com.barberflow.app.adega.domain.StoreSettings
import com.barberflow.app.adega.domain.StoreStatus
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.instalacao.ALERTS_OFF_TEXT
import com.barberflow.app.instalacao.TIMEZONE_MISMATCH_TEXT
import com.barberflow.app.instalacao.blockedAlertsText
import com.barberflow.app.instalacao.hasBrazilianTimezoneMismatch
import com.barberflow.app.messaging.BlindWindowNotice
import com.barberflow.app.messaging.RobotAlertsState
import com.barberflow.app.messaging.RobotStatus
import com.barberflow.app.messaging.rememberEnableAlerts
import com.barberflow.app.conversas.WaitingForStore
import com.barberflow.app.conversas.waitingForStore
import com.barberflow.app.messaging.rememberRobotStatus
import com.barberflow.app.distinctSafeDatabaseFlow
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.AoLadoOuEmbaixo
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.RapidTapGuard
import com.barberflow.app.ui.estiloSemPartirPalavra
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.tryAcquireTapWindow
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.TabHeader
import com.barberflow.app.ui.theme.BarberColors
import com.barberflow.app.update.UPDATE_BANNER_TITLE
import com.barberflow.app.update.rememberAvailableUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

private const val MINUTE_MS = 60_000L
private const val MIN_CLOCK_REFRESH_MS = 1_000L

internal fun millisUntilNextMinute(nowEpochMs: Long): Long {
    val intoMinute = Math.floorMod(nowEpochMs, MINUTE_MS)
    return (MINUTE_MS - intoMinute).coerceAtLeast(MIN_CLOCK_REFRESH_MS)
}
private val DarkCardDivider = Color(0xFF34373C)
private const val CASHIER_COUNT_WEIGHT = 0.9f
private const val CASHIER_TOTAL_WEIGHT = 1.2f
private val SoftPinkBg = Color(0xFFF9E5E9)
private val SoftWarningBg = Color(0xFFFFF4D6)
private val SoftWarningText = Color(0xFF8A5A00)
private val PaymentChipBg = Color(0xFFF2EFEA)
private val ClosedChipBg = Color(0xFFFBE9EC)

internal const val ORDER_ALREADY_CHANGED_MESSAGE = "Este pedido já mudou. Veja a lista."
internal const val ORDER_MAINTENANCE_MESSAGE = "Manutenção em andamento. Tente novamente em instantes."
internal const val REJECT_CANCEL_REASON = "Recusado pela loja"

@Volatile
internal var pedidosNowEpochMs: () -> Long = System::currentTimeMillis

internal fun statusMovedMessage(orderNumber: Int, to: OrderStatus, isPickup: Boolean = false): String = when (to) {
    OrderStatus.ACCEPTED -> "Pedido #$orderNumber aceito."
    OrderStatus.OUT_FOR_DELIVERY ->
        if (isPickup) "Pedido #$orderNumber pronto para retirada." else "Pedido #$orderNumber saiu para entrega."
    OrderStatus.DELIVERED -> "Pedido #$orderNumber entregue."
    OrderStatus.CANCELLED -> "Pedido #$orderNumber cancelado."
    OrderStatus.NEW -> ""
}

private fun adegaGreetingFor(time: LocalTime): String = when (time.hour) {
    in 5..11 -> "Bom dia"
    in 12..17 -> "Boa tarde"
    else -> "Boa noite"
}

/**
 * Aba Pedidos (`01-pedidos.png`): cabeçalho com data/saudação, chips do robô e da loja,
 * cartão escuro do caixa do dia (virando às 06:00), fila de pedidos abertos e opção "Ver todos"
 * para exibir os encerrados do dia de caixa. Assinatura congelada.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun PedidosScreen(db: AppDatabase, data: AppData, host: ScreenHost) {
    val context = LocalContext.current
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val busyNow by rememberUpdatedState(host.busy)
    val hostOrExecBusy = host.busy || executionState?.busy == true
    fun isBusyNow(): Boolean =
        busyNow ||
            currentExecutionState?.busy == true ||
            currentExecutionState?.inFlight?.get() == true
    val orderStore = remember(db) { OrderStore(db) }
    val storeRepo = remember(db) { RoomStoreRepository(db) }
    val robotStatus by rememberRobotStatus(db)
    val availableUpdate by rememberAvailableUpdate()
    val enableAlerts = rememberEnableAlerts()
    val lifecycleOwner = LocalLifecycleOwner.current
    var nowEpochMs by remember { mutableLongStateOf(pedidosNowEpochMs()) }

    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = pedidosNowEpochMs()
                nowEpochMs = now
                withContext(Dispatchers.Main.immediate) { delay(millisUntilNextMinute(now)) }
            }
        }
    }

    val zoneLoaded = data.botSettingsLoaded
    val zone = data.zone
    val conversationsRead = data.conversationsLoaded && !data.conversationsFailed && data.messagingBindingsLoaded && data.clientsLoaded
    val waiting = remember(data.messagingBindings, data.conversations, data.clients, nowEpochMs, conversationsRead) {
        if (!conversationsRead) emptyList() else waitingForStore(data.messagingBindings, data.conversations, data.clients, nowEpochMs)
    }
    val businessDate = CashierDay.businessDate(nowEpochMs, zone)
    // Falha de leitura nunca vira "sem pedidos": mostra aviso com "Tentar de novo" (revisão Opus T3, I1).
    var readRetry by remember(orderStore) { mutableIntStateOf(0) }
    var readFailed by remember(orderStore, readRetry) { mutableStateOf(false) }
    val onReadFailure: () -> Unit = { readFailed = true }
    var showClosedToday by rememberSaveable { mutableStateOf(false) }
    val ordersFlow = remember(orderStore, zoneLoaded, businessDate, zone, readRetry) {
        if (!zoneLoaded) {
            emptyFlow()
        } else {
            val fromEpochMs = ordersBoardFrom(nowEpochMs, zone)
            distinctSafeDatabaseFlow(
                {
                    combine(
                        orderStore.observeOpenOrders(),
                        orderStore.observeOrdersSince(fromEpochMs),
                    ) { openOrders, todayOrders ->
                        (openOrders + todayOrders).distinctBy { it.id }
                    }
                },
                onReadFailure,
            )
        }
    }
    val ordersOrNull: List<Order>? by ordersFlow.collectAsState(initial = null)
    val orders = ordersOrNull.orEmpty()
    val ordersReady = !readFailed && zoneLoaded && ordersOrNull != null
    // Leitura à parte: se falhar, o último dia só não aparece; a fila de pedidos segue na tela.
    val lastSaleDay by remember(orderStore, zoneLoaded, businessDate, zone, readRetry) {
        if (!zoneLoaded) {
            emptyFlow()
        } else {
            distinctSafeDatabaseFlow({ orderStore.observeLastSaleDay(ordersBoardFrom(nowEpochMs, zone), zone) })
        }
    }.collectAsState(initial = null)
    val lastSale = remember(lastSaleDay) { lastSaleDay?.let(::buildLastSale) }

    val storeSettingsOrNull: StoreSettings? by remember(storeRepo, readRetry) {
        distinctSafeDatabaseFlow({ storeRepo.observeSettings() }, onReadFailure)
    }.collectAsState(initial = null)

    val storeHoursOrNull: List<StoreHours>? by remember(storeRepo, readRetry) {
        distinctSafeDatabaseFlow({ storeRepo.observeHours() }, onReadFailure)
    }.collectAsState(initial = null)

    // Só avalia "Loja aberta / Fora do horário / Loja fechada" depois de ler fuso, configuração e turnos:
    // antes disso a tela não pode piscar estado errado.
    val storeStatus = remember(zoneLoaded, storeSettingsOrNull, storeHoursOrNull, nowEpochMs, zone) {
        val settings = storeSettingsOrNull
        val hours = storeHoursOrNull
        if (!zoneLoaded || settings == null || hours == null) {
            null
        } else {
            StoreAvailability.evaluate(
                settings = settings,
                hours = hours,
                now = Instant.ofEpochMilli(nowEpochMs),
                zone = zone,
            )
        }
    }

    val board = remember(orders, nowEpochMs, zone) {
        buildOrdersBoard(
            rawOrders = orders.map { OrderWithItems(it, emptyList()) },
            nowEpochMs = nowEpochMs,
            zone = zone,
        )
    }

    val visibleOrders = remember(board.queue, board.closedToday, showClosedToday) {
        val entries = if (showClosedToday) board.queue + board.closedToday else board.queue
        entries.map { it.order }.distinctBy { it.id }
    }
    val visibleOrderIds = remember(visibleOrders) { visibleOrders.map { it.id } }
    var itemsByOrderId by remember(orderStore) { mutableStateOf<Map<String, List<OrderItem>>>(emptyMap()) }
    var otherOpenByOrderId by remember(orderStore) { mutableStateOf<Map<String, Int?>>(emptyMap()) }
    LaunchedEffect(orderStore, readRetry, visibleOrderIds) {
        val visibleSet = visibleOrderIds.toSet()
        val missingItemIds = visibleOrderIds.filter { it !in itemsByOrderId }
        val missingOtherOrders = visibleOrders.filter { it.id !in otherOpenByOrderId }
        if (missingItemIds.isNotEmpty()) {
            val loadedItems = withContext(Dispatchers.IO) {
                try {
                    orderStore.itemsForOrders(missingItemIds)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            val prunedItems = itemsByOrderId.filterKeys { it in visibleSet }
            itemsByOrderId = if (loadedItems != null) {
                prunedItems + missingItemIds.associateWith { loadedItems[it].orEmpty() }
            } else {
                prunedItems
            }
        } else if (itemsByOrderId.keys.any { it !in visibleSet }) {
            itemsByOrderId = itemsByOrderId.filterKeys { it in visibleSet }
        }
        if (missingOtherOrders.isNotEmpty()) {
            val loadedOther = withContext(Dispatchers.IO) {
                try {
                    orderStore.otherOpenOrderNumbersAtCreation(missingOtherOrders)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            val prunedOther = otherOpenByOrderId.filterKeys { it in visibleSet }
            otherOpenByOrderId = if (loadedOther != null) {
                prunedOther + missingOtherOrders.associate { it.id to loadedOther[it.id] }
            } else {
                prunedOther
            }
        } else if (otherOpenByOrderId.keys.any { it !in visibleSet }) {
            otherOpenByOrderId = otherOpenByOrderId.filterKeys { it in visibleSet }
        }
    }

    val zonedNow = remember(nowEpochMs, zone) { Instant.ofEpochMilli(nowEpochMs).atZone(zone) }
    val dateHeader = remember(zoneLoaded, zonedNow.toLocalDate()) {
        if (zoneLoaded) formatTodayDateHeader(zonedNow.toLocalDate()) else ""
    }
    val greeting = remember(zoneLoaded, zonedNow.hour) {
        if (zoneLoaded) adegaGreetingFor(zonedNow.toLocalTime()) else ""
    }

    var selectedOrderId by rememberSaveable { mutableStateOf<String?>(null) }
    val tapGuard = remember { RapidTapGuard() }
    val shareCodeTapGuard = remember { AtomicLong(-1L) }
    var rejectCandidateId by rememberSaveable { mutableStateOf<String?>(null) }
    var rejectCandidateNumber by rememberSaveable { mutableIntStateOf(0) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header", contentType = "header") {
            TabHeader(
                overline = dateHeader,
                title = greeting,
                onOpenInstalacao = { if (!isBusyNow()) host.openInstalacao() },
            )
        }

        item(key = "status-chips", contentType = "status-chips") {
            StatusChipsRow(
                robotStatus = robotStatus,
                storeStatus = storeStatus,
                busy = hostOrExecBusy,
                onRobotClick = { if (!isBusyNow()) host.navigate(Destination.RoboGuia) },
                onStoreClick = {
                    tapGuard.tap {
                        if (isBusyNow()) return@tap
                        val currentSettings = storeSettingsOrNull
                        if (currentSettings != null) {
                            val nextOpen = !currentSettings.isOpen
                            host.execute {
                                finishDespiteRotation { storeRepo.setOpen(nextOpen) }
                                // Fora do turno o toque só libera a loja para o próximo turno: dizer "Loja aberta." seria falso.
                                val opened = StoreAvailability.evaluate(
                                    settings = currentSettings.copy(isOpen = nextOpen),
                                    hours = storeHoursOrNull.orEmpty(),
                                    now = Instant.ofEpochMilli(pedidosNowEpochMs()),
                                    zone = zone,
                                ).open
                                when {
                                    !nextOpen -> "Loja fechada."
                                    opened -> "Loja aberta."
                                    else -> ""
                                }
                            }
                        }
                    }
                },
            )
        }

        // Cliente que pediu a loja e está parado esperando: antes só aparecia em Clientes.
        waitingClientsText(waiting)?.let { text ->
            item(key = "waiting-clients", contentType = "action-banner") {
                PedidosActionBanner(
                    text = text,
                    actionLabel = "Ver",
                    highlighted = true,
                    onClick = { if (!isBusyNow()) host.openClientesComVoce() },
                    enabled = !hostOrExecBusy,
                )
            }
        }

        if (zoneLoaded) {
            // As horas daqui e do texto ao entregador são as da loja: se o celular marca outra, a dona precisa saber nesta tela.
            if (hasBrazilianTimezoneMismatch(zone, ZoneId.systemDefault(), Instant.ofEpochMilli(nowEpochMs))) {
                item(key = "timezone-mismatch", contentType = "action-banner") {
                    PedidosActionBanner(
                        text = TIMEZONE_MISMATCH_TEXT,
                        actionLabel = "Conferir",
                        onClick = {
                            if (!isBusyNow()) host.navigate(Destination.InstalacaoItem(InstallItem.FUNCIONAMENTO))
                        },
                        enabled = !hostOrExecBusy,
                    )
                }
            }

            // Aparelho ainda não ativado (ou teste/plano vencido): atalho direto para Ativação ou envio do código.
            buildActivationBanner(robotStatus, data.zone)?.let { banner ->
                item(key = "activation-banner", contentType = "action-banner") {
                    PedidosActionBanner(
                        text = banner.text,
                        actionLabel = banner.actionLabel,
                        onClick = {
                            if (isBusyNow()) return@PedidosActionBanner
                            if (tryAcquireTapWindow(shareCodeTapGuard, SystemClock.elapsedRealtime())) {
                                val code = robotStatus?.deviceCode
                                // Sem aplicativo para enviar, cai na tela de Ativação, que tem o botão Copiar.
                                if (banner.sharesDeviceCode && code != null && shareDeviceCode(context, code)) Unit
                                else host.navigate(Destination.InstalacaoItem(InstallItem.ATIVACAO))
                            }
                        },
                        enabled = !hostOrExecBusy,
                    )
                }
            }

            // Teste grátis em andamento: faixa fixa com o dia em que termina (destaque faltando 2 dias ou menos).
            buildTrialBanner(robotStatus, data.zone)?.let { banner ->
                item(key = "trial-banner", contentType = "action-banner") {
                    PedidosActionBanner(
                        text = banner.text,
                        actionLabel = banner.actionLabel,
                        highlighted = banner.highlighted,
                        onClick = {
                            if (!isBusyNow()) host.navigate(Destination.InstalacaoItem(InstallItem.ATIVACAO))
                        },
                        enabled = !hostOrExecBusy,
                    )
                }
            }
        }

        // O robô responde, mas se parar a dona não fica sabendo: um toque religa os avisos (mesma frase do Funcionamento).
        buildAlertsOffLine(robotStatus)?.let { line ->
            item(key = "alerts-off", contentType = "alerts-off") {
                Column {
                    Text(
                        text = line.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = { if (!isBusyNow()) enableAlerts() },
                        enabled = !hostOrExecBusy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = line.actionLabel, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        if (availableUpdate != null) {
            item(key = "update-available", contentType = "action-banner") {
                PedidosActionBanner(
                    text = UPDATE_BANNER_TITLE,
                    actionLabel = "Ver",
                    onClick = {
                        if (!isBusyNow()) host.navigate(Destination.InstalacaoItem(InstallItem.ATUALIZACOES))
                    },
                    enabled = !hostOrExecBusy,
                )
            }
        }

        // Caixa só aparece com leitura boa: R$ 0 durante falha/carregamento pareceria dinheiro real.
        if (ordersReady) {
            item(key = "cashier", contentType = "cashier") {
                CashierDarkCard(model = board.cashier)
            }

            item(key = "queue-header", contentType = "queue-header") {
                OrdersSectionHeader(
                    newCount = board.newCount,
                    showClosedToday = showClosedToday,
                    onToggleClosedToday = { if (!isBusyNow()) showClosedToday = !showClosedToday },
                    enabled = !hostOrExecBusy,
                )
            }
        }

        if (readFailed) {
            item(key = "read-error", contentType = "read-error") {
                OrdersReadErrorCard(
                    onRetry = {
                        readFailed = false
                        readRetry += 1
                    },
                )
            }
        } else if (!ordersReady) {
            // Carregando: nada a mostrar ainda (não confundir com "nenhum pedido").
        } else if (board.queue.isEmpty()) {
            item(key = "empty-queue", contentType = "empty-queue") {
                EmptyOrdersCard()
            }
        } else {
            items(
                items = board.queue,
                key = { it.order.id },
                contentType = { it.order.status.name },
            ) { entry ->
                val order = entry.order
                OrderCardItem(
                    order = order,
                    items = itemsByOrderId[order.id].orEmpty(),
                    otherOpenOrderNumber = otherOpenByOrderId[order.id],
                    nowEpochMs = nowEpochMs,
                    zone = zone,
                    busy = hostOrExecBusy,
                    onOpenSheet = { if (!isBusyNow()) selectedOrderId = order.id },
                    onAccept = {
                        tapGuard.tap {
                            if (isBusyNow()) return@tap
                            host.execute {
                                val result = finishDespiteRotation {
                                    orderStore.moveStatus(
                                        orderId = order.id,
                                        to = OrderStatus.ACCEPTED,
                                        now = pedidosNowEpochMs(),
                                        cancelReason = null,
                                    )
                                }
                                when (result) {
                                    is StatusChangeResult.Moved ->
                                        statusMovedMessage(result.order.orderNumber, OrderStatus.ACCEPTED)
                                    is StatusChangeResult.Unchanged -> ""
                                    StatusChangeResult.NotFound,
                                    is StatusChangeResult.NotAllowed ->
                                        throw FeedbackNotice(ORDER_ALREADY_CHANGED_MESSAGE)
                                    StatusChangeResult.Maintenance ->
                                        throw FeedbackNotice(ORDER_MAINTENANCE_MESSAGE)
                                }
                            }
                        }
                    },
                    onReject = {
                        tapGuard.tap {
                            if (isBusyNow()) return@tap
                            // Evita que o segundo toque caia em "Recusar pedido" no diálogo que acabou de abrir.
                            tapGuard.screenChanged()
                            rejectCandidateId = order.id
                            rejectCandidateNumber = order.orderNumber
                        }
                    },
                    onNotifyCustomer = {
                        tapGuard.tap {
                            if (isBusyNow()) return@tap
                            host.execute {
                                val full = orderStore.order(order.id)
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
                                    else -> ""
                                }
                            }
                        }
                    },
                )
            }
        }

        if (showClosedToday && ordersReady) {
            item(key = "closed-header", contentType = "closed-header") {
                Text(
                    text = "Encerrados hoje · ${board.closedToday.size}",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .semantics { heading() },
                )
            }
            if (board.closedToday.isEmpty()) {
                item(key = "empty-closed", contentType = "empty-closed") {
                    Text(
                        text = "Nenhum pedido encerrado hoje.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(
                    items = board.closedToday,
                    key = { "closed-${it.order.id}" },
                    contentType = { it.order.status.name },
                ) { entry ->
                    val order = entry.order
                    OrderCardItem(
                        order = order,
                        items = itemsByOrderId[order.id].orEmpty(),
                        otherOpenOrderNumber = otherOpenByOrderId[order.id],
                        nowEpochMs = nowEpochMs,
                        zone = zone,
                        busy = hostOrExecBusy,
                        onOpenSheet = { if (!isBusyNow()) selectedOrderId = order.id },
                        onAccept = {},
                        onReject = {},
                        onNotifyCustomer = {},
                    )
                }
            }
        }

        if (ordersReady && lastSale != null) {
            item(key = "last-sale", contentType = "last-sale") { LastSaleText(lastSale) }
        }
    }

    if (zoneLoaded) {
        selectedOrderId?.let { orderId ->
            val liveOrder = remember(orders, orderId) { orders.find { it.id == orderId } }
            OrderDetailSheet(
                db = db,
                host = host,
                orderId = orderId,
                liveOrder = liveOrder,
                nowEpochMs = nowEpochMs,
                zone = zone,
                tapGuard = tapGuard,
                onDismiss = {
                    tapGuard.screenChanged()
                    selectedOrderId = null
                },
            )
        }
    }

    rejectCandidateId?.let { candidateId ->
        AlertDialog(
            onDismissRequest = {
                if (!isBusyNow()) {
                    tapGuard.screenChanged()
                    rejectCandidateId = null
                }
            },
            title = { Text("Recusar o pedido #$rejectCandidateNumber?") },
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
                            rejectCandidateId = null
                            host.execute {
                                val result = finishDespiteRotation {
                                    orderStore.moveStatus(
                                        orderId = candidateId,
                                        to = OrderStatus.CANCELLED,
                                        now = pedidosNowEpochMs(),
                                        cancelReason = REJECT_CANCEL_REASON,
                                    )
                                }
                                when (result) {
                                    is StatusChangeResult.Moved ->
                                        statusMovedMessage(result.order.orderNumber, OrderStatus.CANCELLED)
                                    is StatusChangeResult.Unchanged -> ""
                                    StatusChangeResult.NotFound,
                                    is StatusChangeResult.NotAllowed ->
                                        throw FeedbackNotice(ORDER_ALREADY_CHANGED_MESSAGE)
                                    StatusChangeResult.Maintenance ->
                                        throw FeedbackNotice(ORDER_MAINTENANCE_MESSAGE)
                                }
                            }
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text("Recusar pedido")
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !hostOrExecBusy,
                    onClick = {
                        if (!isBusyNow()) {
                            tapGuard.screenChanged()
                            rejectCandidateId = null
                        }
                    },
                ) {
                    Text("Voltar")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusChipsRow(
    robotStatus: RobotStatus?,
    storeStatus: StoreStatus?,
    busy: Boolean,
    onRobotClick: () -> Unit,
    onStoreClick: () -> Unit,
) {
    val robotActive = robotStatus?.isActive == true
    val robotLabel = if (robotActive) "Robô atendendo" else "Robô parado"
    val robotDotColor = if (robotActive) BarberColors.Ok else MaterialTheme.colorScheme.primary

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            onClick = onRobotClick,
            enabled = !busy,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                1.dp,
                if (!busy) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
            ),
            modifier = Modifier.heightIn(min = 44.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(robotDotColor),
                )
                Text(
                    text = robotLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (storeStatus != null) {
            val (storeLabel, storeBg, storeDot, storeTextColor) = when {
                storeStatus.open -> Quad(
                    "Loja aberta",
                    MaterialTheme.colorScheme.tertiaryContainer,
                    BarberColors.OkText,
                    BarberColors.OkText,
                )
                storeStatus.closedReason == StoreClosedReason.OUTSIDE_HOURS -> Quad(
                    "Fora do horário",
                    MaterialTheme.colorScheme.surfaceVariant,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> Quad(
                    "Loja fechada",
                    ClosedChipBg,
                    MaterialTheme.colorScheme.primary,
                    MaterialTheme.colorScheme.primary,
                )
            }

            Surface(
                onClick = onStoreClick,
                enabled = !busy,
                shape = CircleShape,
                color = storeBg,
                modifier = Modifier.heightIn(min = 44.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(storeDot),
                    )
                    Text(
                        text = storeLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color = storeTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Aviso "ative o aparelho" da tela de Pedidos: quando o Android suporta o robô mas o aparelho ainda não foi ativado. */
internal data class ActivationBannerModel(
    val text: String,
    val actionLabel: String,
    /** O toque abre o "Enviar pelo WhatsApp" do código do aparelho (teste vencido) em vez de só abrir a Ativação. */
    val sharesDeviceCode: Boolean = false,
)

/** Faixa de plano com prazo ATIVO na tela de Pedidos (teste sempre; plano pago só nos últimos 5 dias, em destaque). */
internal data class TrialBannerModel(val text: String, val actionLabel: String, val highlighted: Boolean)

internal fun buildTrialBanner(status: RobotStatus?, zone: ZoneId): TrialBannerModel? {
    if (status == null) return null
    val trialEnd = status.trialEndsAt
    if (trialEnd != null && !status.trialExpired) {
        return TrialBannerModel(
            text = trialBannerText(trialEnd, zone),
            actionLabel = "Ver",
            highlighted = status.trialEndingSoon,
        )
    }
    val paidEnd = status.paidEndsAt
    if (paidEnd != null && status.paidEndingSoon && !status.paidExpired) {
        return TrialBannerModel(
            text = paidBannerText(paidEnd, zone),
            actionLabel = "Ver",
            highlighted = true,
        )
    }
    return null
}

internal fun buildActivationBanner(
    status: RobotStatus?,
    zone: ZoneId = DEFAULT_STORE_ZONE,
    // Versão Play (app só de consumo): o banner não abre o "Enviar pelo WhatsApp"; leva à tela de Ativação.
    playDistribution: Boolean = BuildConfig.PLAY_DISTRIBUTION,
): ActivationBannerModel? =
    if (status != null && status.androidSupported && !status.licensed) {
        when {
            status.trialExpired -> {
                // Teste vencido: nada foi apagado, só o robô parou. O botão é o que já existe, de enviar o código do aparelho.
                val canShare = status.deviceCode != null && !playDistribution
                ActivationBannerModel(
                    text = TRIAL_EXPIRED_MESSAGE,
                    actionLabel = if (canShare) "Enviar meu código" else "Ativar",
                    sharesDeviceCode = canShare,
                )
            }
            status.paidExpired -> {
                // Plano pago vencido: mesma estrutura do fim do teste, com o dia em que terminou no fuso do negócio.
                val canShare = status.deviceCode != null && !playDistribution
                ActivationBannerModel(
                    text = paidExpiredMessage(status.paidEndsAt, zone),
                    actionLabel = if (canShare) "Enviar meu código" else "Ativar",
                    sharesDeviceCode = canShare,
                )
            }
            else -> ActivationBannerModel(
                text = "Ative o aparelho para o robô responder",
                actionLabel = "Ativar",
            )
        }
    } else {
        null
    }

/** Aviso de Pedidos sobre quem pediu para falar com a loja; `null` = ninguém esperando. */
internal fun waitingClientsText(waiting: List<WaitingForStore>): String? = when (waiting.size) {
    0 -> null
    1 -> "${waiting.single().name} quer falar com você"
    else -> "${waiting.size} clientes querem falar com você"
}

@Composable
internal fun PedidosActionBanner(
    text: String,
    actionLabel: String,
    onClick: () -> Unit,
    /** Em destaque (teste grátis terminando): mesma paleta de "atenção" do resto do app. */
    highlighted: Boolean = false,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(24.dp),
        color = if (highlighted) BarberColors.WaitingCard else MaterialTheme.colorScheme.primaryContainer,
        border = if (highlighted) BorderStroke(1.5.dp, BarberColors.WaitingBorder) else null,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            // Cor sozinha não basta para quem não a enxerga: o leitor de tela também diz que está em destaque.
            .semantics { if (highlighted) stateDescription = "Em destaque" },
    ) {
        // Com letra grande a ação desce para baixo do texto; ao lado, ela deixava o texto tão estreito que partia palavra.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            AoLadoOuEmbaixo(
                principal = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (highlighted) BarberColors.WaitingDot else MaterialTheme.colorScheme.primary),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = text,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (highlighted) BarberColors.WaitingTitle else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                    }
                },
                lateral = {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                        color = if (highlighted) BarberColors.WaitingTitle else MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                vao = 12.dp,
                vaoEmbaixo = 8.dp,
                // Bolinha (8) mais o vão (10): a ação que desce alinha com o texto.
                recuoEmbaixo = 18.dp,
            )
        }
    }
}

/** Linha "avisos desligados" da tela de Pedidos: só com o robô atendendo e o aviso de parada, de pedido ou de cliente pedindo a loja desligado. */
internal data class AlertsOffLine(val text: String, val actionLabel: String)

internal fun buildAlertsOffLine(status: RobotStatus?): AlertsOffLine? {
    if (status == null || !status.isActive) return null
    return when (val alerts = status.effectiveAlertsState) {
        RobotAlertsState.Enabled -> null
        RobotAlertsState.StopAlertsOff -> AlertsOffLine(ALERTS_OFF_TEXT, "Ligar avisos")
        is RobotAlertsState.ChannelsOff ->
            alerts.channelNames.filter { it != BlindWindowNotice.CHANNEL_NAME }.takeIf { it.isNotEmpty() }
                ?.let { AlertsOffLine(blockedAlertsText(it), "Ligar avisos") }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun CashierDarkCard(model: CashierCardModel) {
    val labelStyle = MaterialTheme.typography.labelSmall
    val countStyle = MaterialTheme.typography.displayMedium.copy(
        fontSize = 38.sp,
        lineHeight = 42.sp,
    )
    val totalStyle = if (model.totalText.length >= 10) {
        MaterialTheme.typography.headlineSmall
    } else {
        MaterialTheme.typography.displayMedium
    }
    val countText = model.orderCount.toString()
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val leftNeededPx = remember(countText, labelStyle, countStyle, density) {
        maxOf(
            measurer.measure("PEDIDOS", labelStyle).size.width,
            measurer.measure(countText, countStyle).size.width,
        )
    }
    val rightNeededPx = remember(model.totalText, labelStyle, totalStyle, density) {
        val totalMaxPiecePx = model.totalText.split(' ')
            .filter { it.isNotEmpty() }
            .maxOfOrNull { measurer.measure(it, totalStyle).size.width } ?: 0
        maxOf(
            measurer.measure("VENDIDO", labelStyle).size.width,
            totalMaxPiecePx,
        )
    }

    val countColumn: @Composable (Modifier) -> Unit = { columnModifier ->
        Column(
            modifier = columnModifier.semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "PEDIDOS HOJE",
                style = labelStyle,
                color = BarberColors.DarkCardLabel,
            )
            Text(
                text = countText,
                style = countStyle,
                color = Color.White,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
    val totalColumn: @Composable (Modifier, Int) -> Unit = { columnModifier, maxLines ->
        Column(
            modifier = columnModifier.semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "VENDIDO",
                style = labelStyle,
                color = BarberColors.DarkCardLabel,
            )
            Text(
                text = model.totalText,
                style = totalStyle,
                color = Color.White,
                maxLines = maxLines,
            )
        }
    }

    Surface(
        shape = RoundedCornerShape(24.dp),
        color = BarberColors.DarkCard,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 22.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val gapPx = with(density) { 29.dp.toPx() }
                val contentWidthPx = (constraints.maxWidth - gapPx).coerceAtLeast(0f)
                val totalWeight = CASHIER_COUNT_WEIGHT + CASHIER_TOTAL_WEIGHT
                val leftWidthPx = contentWidthPx * CASHIER_COUNT_WEIGHT / totalWeight
                val rightWidthPx = contentWidthPx * CASHIER_TOTAL_WEIGHT / totalWeight
                val stack = leftNeededPx > leftWidthPx || rightNeededPx > rightWidthPx
                if (stack) {
                    // Com letra grande ou valor comprido, empilha na largura toda para o total nunca perder dígito.
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        countColumn(Modifier.fillMaxWidth())
                        totalColumn(Modifier.fillMaxWidth(), Int.MAX_VALUE)
                    }
                } else {
                    // A linha entre as colunas é desenhada, e não uma caixa com a altura mínima da fileira: com letra grande o rótulo
                    // quebra em duas linhas, a altura mínima não contava a segunda e o número de pedidos saía cortado.
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                val gap = 29.dp.toPx()
                                val x = (size.width - gap) * CASHIER_COUNT_WEIGHT / (CASHIER_COUNT_WEIGHT + CASHIER_TOTAL_WEIGHT) + gap / 2f
                                val inset = 4.dp.toPx()
                                drawLine(DarkCardDivider, Offset(x, inset), Offset(x, size.height - inset), strokeWidth = 1.dp.toPx())
                            },
                        verticalAlignment = Alignment.Top,
                    ) {
                        countColumn(Modifier.weight(CASHIER_COUNT_WEIGHT))
                        Spacer(modifier = Modifier.width(29.dp))
                        totalColumn(Modifier.weight(CASHIER_TOTAL_WEIGHT), 2)
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(DarkCardDivider),
            )

            Text(
                text = model.breakdown,
                style = MaterialTheme.typography.bodySmall,
                color = BarberColors.DarkCardLabel,
            )
        }
    }
}

@Composable
private fun LastSaleText(model: LastSaleModel) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = model.dateText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = model.totalText,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = model.breakdown,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OrdersSectionHeader(
    newCount: Int,
    showClosedToday: Boolean,
    onToggleClosedToday: () -> Unit,
    enabled: Boolean = true,
) {
    val title = "Novos · $newCount"
    val toggleLabel = if (showClosedToday) "Só em andamento" else "Ver todos"
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val titleStyle = MaterialTheme.typography.titleLarge
    val toggleStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val titleWidthPx = remember(title, titleStyle, density, measurer) {
        measurer.measure(title, titleStyle).size.width
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
    ) {
        val maxWidthPx = constraints.maxWidth
        val toggleHorizontalPadPx = with(density) { 16.dp.roundToPx() }
        val fittedTitleStyle = remember(title, titleStyle, maxWidthPx, measurer) {
            estiloSemPartirPalavra(title, titleStyle, maxWidthPx, measurer)
        }
        val fittedToggleStyle = remember(toggleLabel, toggleStyle, maxWidthPx, toggleHorizontalPadPx, measurer) {
            estiloSemPartirPalavra(
                toggleLabel,
                toggleStyle,
                (maxWidthPx - toggleHorizontalPadPx).coerceAtLeast(0),
                measurer,
            )
        }
        // Quando "Novos · N" e "Ver todos"/"Só em andamento" não cabem juntos sem apertar, o botão desce.
        AoLadoOuEmbaixo(
            principal = {
                Text(
                    text = title,
                    style = fittedTitleStyle,
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.semantics { heading() },
                )
            },
            lateral = {
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .widthIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.small)
                        .clickable(enabled = enabled, role = Role.Button) {
                            if (enabled) onToggleClosedToday()
                        }
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = toggleLabel,
                        style = fittedToggleStyle,
                        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            larguraMinima = minOf(titleWidthPx, maxWidthPx),
            vao = 12.dp,
            vaoEmbaixo = 2.dp,
            recuoEmbaixo = 0.dp,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun OrdersReadErrorCard(onRetry: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = ORDERS_READ_FAILED_MESSAGE,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            OutlinedButton(
                onClick = onRetry,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Text("Tentar de novo")
            }
        }
    }
}

internal const val ORDERS_READ_FAILED_MESSAGE = "Não foi possível carregar os pedidos."

@Composable
private fun EmptyOrdersCard() {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "Nenhum pedido em andamento",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Quando chegar um pedido novo no WhatsApp, ele aparece aqui.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun OrderCardItem(
    order: Order,
    items: List<OrderItem>,
    otherOpenOrderNumber: Int?,
    nowEpochMs: Long,
    zone: ZoneId,
    busy: Boolean,
    onOpenSheet: () -> Unit,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    onNotifyCustomer: () -> Unit,
) {
    val orderWithItems = remember(order, items) { OrderWithItems(order, items) }
    val card = remember(orderWithItems, nowEpochMs, zone, otherOpenOrderNumber) {
        orderCardModel(orderWithItems, nowEpochMs, zone, otherOpenOrderNumber)
    }

    if (order.status == OrderStatus.NEW) {
        NewOrderCard(
            card = card,
            busy = busy,
            onOpenSheet = onOpenSheet,
            onAccept = onAccept,
            onReject = onReject,
        )
    } else {
        CompactOrderCard(
            order = order,
            card = card,
            busy = busy,
            onOpenSheet = onOpenSheet,
            onNotifyCustomer = onNotifyCustomer,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewOrderCard(
    card: OrderCardModel,
    busy: Boolean,
    onOpenSheet: () -> Unit,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    val isNewCustomer = OrderBadge.NEW_CUSTOMER in card.badges
    val detailBadges = card.badges.filter { it != OrderBadge.NEW_CUSTOMER }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Área clicável separada dos botões para não aninhar alvos de toque/semântica.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !busy, role = Role.Button) {
                        if (!busy) onOpenSheet()
                    }
                    .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val density = LocalDensity.current
                    val measurer = rememberTextMeasurer()
                    val headerStyle = MaterialTheme.typography.bodySmall
                    val headerWidthPx = remember(card.header, headerStyle, density) {
                        measurer.measure(card.header, headerStyle).size.width
                    }
                    // Se o cabeçalho inteiro não couber ao lado de "CLIENTE NOVO", a etiqueta desce em vez de cortar o horário.
                    AoLadoOuEmbaixo(
                        principal = {
                            Text(
                                text = card.header,
                                style = headerStyle,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        lateral = {
                            if (isNewCustomer) {
                                SmallPillChip(
                                    text = OrderBadge.NEW_CUSTOMER.text,
                                    containerColor = SoftPinkBg,
                                    contentColor = MaterialTheme.colorScheme.primary,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        larguraMinima = minOf(headerWidthPx, constraints.maxWidth),
                        vao = 8.dp,
                        vaoEmbaixo = 6.dp,
                    )
                }

                Text(
                    text = card.customerName,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )

                if (card.itemLines.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        card.itemLines.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                if (card.addressLine.isNotBlank()) {
                    Text(
                        text = card.addressLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    detailBadges.forEach { badge ->
                        val (bg, fg) = when (badge) {
                            OrderBadge.CHECK_ID,
                            OrderBadge.BOTTLE_EXCHANGE,
                            OrderBadge.OTHER_OPEN_ORDER,
                            OrderBadge.PIX_CHECK -> SoftWarningBg to SoftWarningText
                            OrderBadge.LOCATION -> PaymentChipBg to MaterialTheme.colorScheme.onSurfaceVariant
                            OrderBadge.NEW_CUSTOMER -> SoftPinkBg to MaterialTheme.colorScheme.primary
                        }
                        SmallPillChip(text = card.badgeText(badge), containerColor = bg, contentColor = fg)
                    }
                    if (card.paymentChip.isNotBlank()) {
                        SmallPillChip(
                            text = card.paymentChip,
                            containerColor = PaymentChipBg,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val rejectStyle = MaterialTheme.typography.labelLarge
                val acceptStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                val rejectNeeded = with(density) { measurer.measure("Recusar", rejectStyle).size.width.toDp() } + 30.dp
                val acceptNeeded = with(density) { measurer.measure("Aceitar", acceptStyle).size.width.toDp() } + 34.dp
                val totalNeeded =
                    with(density) { measurer.measure(card.totalText, MaterialTheme.typography.titleLarge).size.width.toDp() }
                val fitsOneLine = totalNeeded + rejectNeeded + acceptNeeded + 16.dp <= maxWidth - 32.dp
                if (density.fontScale >= 1.3f || !fitsOneLine) {
                    // Letra grande, ou total comprido demais para dividir a linha com os botões: total em cima e botões abaixo;
                    // empilha se não couberem em meia largura.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = card.totalText,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                            val halfWidth = (maxWidth - 8.dp) / 2
                            if (rejectNeeded > halfWidth || acceptNeeded > halfWidth) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OrderAcceptButton(enabled = !busy, onClick = onAccept, modifier = Modifier.fillMaxWidth())
                                    OrderRejectButton(enabled = !busy, onClick = onReject, modifier = Modifier.fillMaxWidth())
                                }
                            } else {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OrderRejectButton(enabled = !busy, onClick = onReject, modifier = Modifier.weight(1f))
                                    OrderAcceptButton(enabled = !busy, onClick = onAccept, modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = card.totalText,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Spacer(Modifier.width(8.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OrderRejectButton(enabled = !busy, onClick = onReject)
                            OrderAcceptButton(enabled = !busy, onClick = onAccept)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OrderRejectButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(
            1.dp,
            if (enabled) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = 44.dp),
    ) {
        Text(
            text = "Recusar",
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun OrderAcceptButton(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = 44.dp),
    ) {
        Text(
            text = "Aceitar",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun CompactOrderCard(
    order: Order,
    card: OrderCardModel,
    busy: Boolean,
    onOpenSheet: () -> Unit,
    onNotifyCustomer: () -> Unit,
) {
    val showNotifyButton = OrderAction.NOTIFY_CUSTOMER in card.actions
    val headerColor = when (order.status) {
        OrderStatus.ACCEPTED -> MaterialTheme.colorScheme.primary
        OrderStatus.OUT_FOR_DELIVERY -> BarberColors.OkText
        OrderStatus.DELIVERED -> BarberColors.OkText
        OrderStatus.CANCELLED -> MaterialTheme.colorScheme.onSurfaceVariant
        OrderStatus.NEW -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val statusHeader = "${card.header.substringBefore(" · há ")} · ${card.statusLabel}"
    val compactSummary = remember(card.itemLines, order.needsBottleExchange, card.paymentChip) {
        buildList {
            addAll(card.itemLines)
            if (order.needsBottleExchange) add("troca casco")
            if (card.paymentChip.isNotBlank()) add(card.paymentChip)
        }.joinToString(" · ")
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !busy, role = Role.Button) {
                        if (!busy) onOpenSheet()
                    }
                    .padding(
                        start = 16.dp,
                        end = 16.dp,
                        top = 16.dp,
                        bottom = if (showNotifyButton) 12.dp else 16.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = statusHeader,
                    style = MaterialTheme.typography.labelMedium.copy(
                        letterSpacing = 0.4.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = headerColor,
                )
                AoLadoOuEmbaixo(
                    principal = {
                        Text(
                            text = card.customerName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            // Permite quebrar o nome do cliente em 2 linhas em tela estreita ou letra grande.
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    lateral = {
                        Text(
                            text = card.totalText,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                    vao = 8.dp,
                    vaoEmbaixo = 2.dp,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (compactSummary.isNotBlank()) {
                    // Em 320 dp com letra grande o resumo do pedido pode precisar de mais de duas linhas para não cortar o pagamento.
                    Text(
                        text = compactSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (showNotifyButton) {
                Button(
                    onClick = onNotifyCustomer,
                    enabled = !busy,
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = SoftPinkBg,
                        contentColor = MaterialTheme.colorScheme.primary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                        .heightIn(min = 46.dp),
                ) {
                    Text(
                        text = "Avisar cliente no WhatsApp",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun SmallPillChip(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                letterSpacing = 0.4.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = contentColor,
            // Etiquetas compridas ("PIX — CONFERIR NO BANCO", "CONFERIR DOCUMENTO") precisam de 2 linhas em 2x.
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
