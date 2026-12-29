package com.barberflow.app

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.withContextExactVm
import com.barberflow.app.diagnostics.*
import com.barberflow.app.instalacao.formatRobotDiagnosticTime
import com.barberflow.app.instalacao.settingsActivityLauncher
import com.barberflow.app.instalacao.startSettingsActivitySafely
import com.barberflow.app.messaging.DismissedConfirmationWarning
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotDiary
import com.barberflow.app.messaging.RobotWatchState
import com.barberflow.app.messaging.UNSUPPORTED_ANDROID_ROBOT_MESSAGE
import com.barberflow.app.ui.estiloSemPartirPalavra
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.rememberFilePickerGuard
import com.barberflow.app.ui.tryAcquireTapWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

internal const val DIAGNOSTIC_PICKER_UNAVAILABLE_MESSAGE =
    "Não foi possível abrir o seletor de arquivos neste celular para salvar o diagnóstico."
internal const val EXPORT_PICKER_UNAVAILABLE_MESSAGE =
    "Não foi possível abrir o seletor de arquivos neste celular para salvar a cópia."
internal const val PICK_BACKUP_UNAVAILABLE_MESSAGE =
    "Não foi possível abrir o seletor de arquivos neste celular para escolher a cópia."
internal const val RESTORE_PICKER_UNAVAILABLE_MESSAGE = PICK_BACKUP_UNAVAILABLE_MESSAGE

internal fun launchDocumentPickerSafely(
    onUnavailable: () -> Unit,
    launch: () -> Unit,
): Boolean = try {
    launch()
    true
} catch (_: ActivityNotFoundException) {
    onUnavailable()
    false
} catch (_: SecurityException) {
    onUnavailable()
    false
}

internal data class HealthAcknowledgeResult(
    val updated: Int,
    val clearedDismissed: Int,
    val remainingDismissed: List<DismissedConfirmationWarning>,
)

internal fun formatHealthAcknowledgeFeedback(result: HealthAcknowledgeResult?): Pair<String, Boolean> {
    if (result == null) {
        return "Não foi possível marcar como conferido agora. Tente novamente." to true
    }
    val message = when {
        result.updated > 0 && result.clearedDismissed > 0 ->
            "Respostas incertas e avisos de confirmação marcados como conferidos. Nada foi reenviado."
        result.updated > 0 ->
            "Respostas incertas marcadas como conferidas. Nada foi reenviado."
        result.clearedDismissed > 0 ->
            "Avisos de confirmação marcados como conferidos. Nada foi reenviado."
        else ->
            "Nenhuma resposta incerta pendente."
    }
    return message to false
}

internal suspend fun acknowledgeHealthWarnings(
    context: Context,
    db: AppDatabase,
    shownWarnings: List<DismissedConfirmationWarning>,
): HealthAcknowledgeResult? {
    val appContext = context.applicationContext ?: context
    return finishDespiteRotation {
        withContext(Dispatchers.IO) {
            // Sob a mesma trava do envio: não marca como falha uma mensagem no meio
            // do adapter.send nem limpa avisos durante restauração ou exclusão.
            // Remove apenas os avisos efetivamente exibidos para preservar avisos novos.
            DataMaintenanceLock.withProcessingIfIdle {
                val settings = MessagingSettings(appContext)
                val updated = db.dao().acknowledgeUncertainOutbox()
                val cleared = settings.clearDismissedConfirmationWarnings(shownWarnings)
                HealthAcknowledgeResult(
                    updated = updated,
                    clearedDismissed = cleared,
                    remainingDismissed = settings.dismissedConfirmationWarnings,
                )
            }
        }
    }
}

internal suspend fun writeDiagnosticReportToUri(
    context: Context,
    uri: Uri,
    capture: suspend () -> DiagnosticSnapshot,
    openOutputStream: (ContentResolver, Uri) -> OutputStream? = { resolver, target ->
        resolver.openOutputStream(target, "wt")
    },
    deleteDocument: (ContentResolver, Uri) -> Boolean = { resolver, target ->
        DocumentsContract.deleteDocument(resolver, target)
    },
): DiagnosticSnapshot {
    val appContext = context.applicationContext ?: context
    val resolver = appContext.contentResolver
    return finishDespiteRotation {
        withContextExactVm(Dispatchers.IO) {
            // Captura e serializa o JSON completo antes de abrir o destino em "wt":
            // se a captura falhar, nenhum arquivo anterior é truncado; se a escrita falhar,
            // o arquivo parcial é removido.
            val report = capture()
            val bytes = report.toJson().toByteArray(Charsets.UTF_8)
            var opened = false
            try {
                val stream = openOutputStream(resolver, uri) ?: error("Destination unavailable")
                opened = true
                stream.use { output ->
                    output.write(bytes)
                    output.flush()
                }
                report
            } catch (error: OutOfMemoryError) {
                if (opened) runCatching { deleteDocument(resolver, uri) }
                throw error
            } catch (error: Exception) {
                if (opened) runCatching { deleteDocument(resolver, uri) }
                throw error
            }
        }
    }
}

internal data class HealthPanelActionResult(
    val ownerId: String,
    val feedback: String,
    val isError: Boolean,
    val acknowledged: Boolean,
    val reload: Boolean,
    val snapshot: DiagnosticSnapshot? = null,
)

internal class HealthPanelActionState {
    var inFlight: Boolean by mutableStateOf(false)
        private set
    var resultSeq: Int by mutableIntStateOf(0)
        private set
    private val lock = Any()
    private var attachedOwnerId: String? = null
    private var inFlightOwnerId: String? = null
    private var inFlightDiscarded: Boolean = false
    private var pending: HealthPanelActionResult? = null

    fun attachPanel(ownerId: String) {
        synchronized(lock) {
            attachedOwnerId = ownerId
            val currentPending = pending
            if (currentPending != null && currentPending.ownerId != ownerId) {
                pending = null
            }
        }
    }

    fun currentOwnerId(): String? = synchronized(lock) { attachedOwnerId }

    fun tryStart(ownerId: String): Boolean = synchronized(lock) {
        if (inFlight) return false
        inFlight = true
        inFlightOwnerId = ownerId
        inFlightDiscarded = false
        true
    }

    fun finish(
        ownerId: String,
        feedback: String,
        isError: Boolean,
        acknowledged: Boolean,
        reload: Boolean,
        snapshot: DiagnosticSnapshot? = null,
    ) {
        synchronized(lock) {
            if (inFlightOwnerId != ownerId) return
            val shouldDiscard = inFlightDiscarded
            inFlight = false
            inFlightOwnerId = null
            inFlightDiscarded = false
            if (!shouldDiscard) {
                pending = HealthPanelActionResult(
                    ownerId = ownerId,
                    feedback = feedback,
                    isError = isError,
                    acknowledged = acknowledged,
                    reload = reload,
                    snapshot = snapshot,
                )
                resultSeq += 1
            }
        }
    }

    fun releaseIfStillRunning(ownerId: String) {
        synchronized(lock) {
            if (inFlightOwnerId == ownerId) {
                inFlight = false
                inFlightOwnerId = null
                inFlightDiscarded = false
            }
        }
    }

    fun discardFor(ownerId: String) {
        synchronized(lock) {
            if (attachedOwnerId == ownerId) {
                attachedOwnerId = null
            }
            if (pending?.ownerId == ownerId) {
                pending = null
            }
            if (inFlight && inFlightOwnerId == ownerId) {
                inFlightDiscarded = true
            }
        }
    }

    fun consumeResult(ownerId: String): HealthPanelActionResult? = synchronized(lock) {
        val current = pending ?: return null
        if (current.ownerId != ownerId) {
            pending = null
            return null
        }
        pending = null
        current
    }
}

internal class HealthPanelActionViewModel : ViewModel() {
    val state: HealthPanelActionState = HealthPanelActionState()
}

private val healthPanelActionViewModelFactory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass == HealthPanelActionViewModel::class.java) {
            return HealthPanelActionViewModel() as T
        }
        throw IllegalArgumentException("Unknown ViewModel class: $modelClass")
    }
}

private fun Context.findHealthActivity(): ComponentActivity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is ComponentActivity) return current
        val base = current.baseContext
        if (base === current) break
        current = base
    }
    return current as? ComponentActivity
}

@Composable
private fun rememberHealthPanelActionState(activity: ComponentActivity?): HealthPanelActionState =
    remember(activity) {
        if (activity != null) {
            ViewModelProvider(activity, healthPanelActionViewModelFactory)[HealthPanelActionViewModel::class.java].state
        } else {
            HealthPanelActionState()
        }
    }

@Composable
fun HealthPanel(
    db: AppDatabase,
    zone: ZoneId = ZoneId.of("America/Sao_Paulo"),
    externalRefreshKey: Int = 0,
    onAcknowledged: () -> Unit = {},
    hostBusy: Boolean = false,
) {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext ?: context }
    val activity = remember(context) { context.findHealthActivity() }
    val scope = rememberCoroutineScope()
    val actionState = rememberHealthPanelActionState(activity)
    // Identifica a abertura lógica do painel: sobrevive à rotação (rememberSaveable),
    // mas muda quando o usuário fecha "Ferramentas de suporte" ou troca de aba.
    val panelInstanceId = rememberSaveable { UUID.randomUUID().toString() }
    var snapshot by remember { mutableStateOf<DiagnosticSnapshot?>(null) }
    var dismissedWarnings by remember { mutableStateOf<List<DismissedConfirmationWarning>>(emptyList()) }
    var diagnosticNowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var loading by remember { mutableStateOf(false) }
    var feedback by rememberSaveable { mutableStateOf("") }
    var feedbackIsError by rememberSaveable { mutableStateOf(false) }
    var preserveFeedbackOnLoad by rememberSaveable { mutableStateOf(false) }
    fun clearFeedback() {
        feedback = ""
        feedbackIsError = false
        preserveFeedbackOnLoad = false
    }
    var manualRefresh by rememberSaveable { mutableIntStateOf(0) }
    var lastExternalRefreshSeen by rememberSaveable { mutableIntStateOf(externalRefreshKey) }
    var postActionReload by remember { mutableIntStateOf(0) }
    var unrestrictedBattery by remember { mutableStateOf<Boolean?>(null) }
    var diaryLines by remember { mutableStateOf<List<String>>(emptyList()) }
    val batteryTapGuard = remember { AtomicLong(-1L) }
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val loadingNow by rememberUpdatedState(loading)
    val hostBusyNow by rememberUpdatedState(hostBusy)
    val actionInFlightNow by rememberUpdatedState(actionState.inFlight)
    val isBusy = loading || actionState.inFlight || hostBusy || executionState?.busy == true
    fun isBusyNow(): Boolean =
        loadingNow ||
            actionInFlightNow ||
            hostBusyNow ||
            currentExecutionState?.busy == true ||
            currentExecutionState?.inFlight?.get() == true
    val currentOnAcknowledged by rememberUpdatedState(onAcknowledged)

    DisposableEffect(actionState, panelInstanceId, activity) {
        actionState.attachPanel(panelInstanceId)
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                actionState.discardFor(panelInstanceId)
            }
        }
    }

    suspend fun captureFor(targetContext: Context): DiagnosticSnapshot = withContext(Dispatchers.IO) {
        val settings = MessagingSettings(targetContext)
        val activation = ActivationRuntime.get(targetContext).also { it.initialize() }
        DiagnosticReport.capture(db, DiagnosticSafetySnapshot(settings.paused, settings.operationalEnabled,
            settings.testRepliesEnabled, settings.listenerConnected,
            NotificationManagerCompat.getEnabledListenerPackages(targetContext).contains(targetContext.packageName),
            activation.view().automationAllowed, Build.VERSION.SDK_INT, BuildConfig.VERSION_CODE))
    }

    LaunchedEffect(actionState.resultSeq, panelInstanceId) {
        val result = actionState.consumeResult(panelInstanceId) ?: return@LaunchedEffect
        result.snapshot?.let { snapshot = it }
        feedback = result.feedback
        feedbackIsError = result.isError
        preserveFeedbackOnLoad = true
        if (result.acknowledged) {
            currentOnAcknowledged()
        }
        if (result.reload) {
            postActionReload++
        }
    }

    LaunchedEffect(manualRefresh, externalRefreshKey, postActionReload) {
        if (externalRefreshKey != lastExternalRefreshSeen) {
            lastExternalRefreshSeen = externalRefreshKey
            preserveFeedbackOnLoad = false
        }
        loading = true
        try {
            snapshot = captureFor(appContext)
            dismissedWarnings = withContext(Dispatchers.IO) {
                MessagingSettings(appContext).dismissedConfirmationWarnings
            }
            diagnosticNowMs = System.currentTimeMillis()
            unrestrictedBattery = readIgnoringBatteryOptimizations(appContext)
            diaryLines = withContext(Dispatchers.IO) { RobotDiary(appContext).report(RobotWatchState(appContext)) }
            if (!preserveFeedbackOnLoad) {
                feedback = "Estado atualizado localmente."
                feedbackIsError = false
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            snapshot = null
            feedback = "Não foi possível consultar o diagnóstico. Tente atualizar."
            feedbackIsError = true
            preserveFeedbackOnLoad = false
        }
        finally { loading = false }
    }
    val filePickerGuard = rememberFilePickerGuard()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        try {
            if (uri != null && !isBusyNow() && actionState.tryStart(panelInstanceId)) {
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    var finished = false
                    var report: DiagnosticSnapshot? = null
                    var message = ""
                    var isError = false
                    try {
                        report = writeDiagnosticReportToUri(
                            context = appContext,
                            uri = uri,
                            capture = { captureFor(appContext) },
                        )
                        message = "Diagnóstico salvo no destino escolhido. Nenhum arquivo foi enviado ao suporte."
                        isError = false
                        finished = true
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: OutOfMemoryError) {
                        message = "Arquivo não concluído. Escolha outro destino e tente novamente."
                        isError = true
                        finished = true
                    } catch (_: Exception) {
                        message = "Arquivo não concluído. Escolha outro destino e tente novamente."
                        isError = true
                        finished = true
                    } finally {
                        withContext(NonCancellable + Dispatchers.Main.immediate) {
                            if (finished) {
                                actionState.finish(
                                    ownerId = panelInstanceId,
                                    feedback = message,
                                    isError = isError,
                                    acknowledged = false,
                                    reload = false,
                                    snapshot = report,
                                )
                            } else {
                                actionState.releaseIfStillRunning(panelInstanceId)
                            }
                        }
                    }
                }
            }
        } finally {
            filePickerGuard.release()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Saúde do sistema", style = MaterialTheme.typography.titleLarge)
        Text("Consulta local, sem enviar informações ao servidor. Atualize após alterar permissões ou voltar do WhatsApp.")
        if (isBusy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            text = feedback,
            modifier = if (feedback.isNotBlank()) {
                Modifier.semantics {
                    liveRegion = if (feedbackIsError) LiveRegionMode.Assertive else LiveRegionMode.Polite
                }
            } else {
                Modifier
            },
        )
        snapshot?.let { report ->
            val state = report.safety
            Text("Automação: ${if (state.paused) "pausada" else "ativada"}")
            Text("Consentimento operacional: ${if (state.operationalConsent) "registrado" else "não concedido"}; teste técnico: ${if (state.testConsent) "autorizado" else "desativado"}")
            Text("Notificações: ${if (state.notificationPermission) "permissão concedida" else "permissão pendente"}; serviço ${if (state.listenerConnected) "conectado" else "desconectado"}")
            Text("Licença: ${if (state.licenseAllowed) "válida para automação" else "automação não autorizada pelo cache local"}")
            Text("Bateria: ${when (unrestrictedBattery) { true -> "sem otimização para o aplicativo"; false -> "otimização ativa; teste a operação em segundo plano"; null -> "estado não consultado" }}")
            Text("Respostas: ${report.outbox.pending} pendentes, ${report.outbox.failed} falhas, ${report.outbox.uncertain} incertas, ${report.outbox.sent} marcadas como enviadas (inclui simulador), ${report.outbox.cancelled} canceladas.")
            if (diaryLines.isNotEmpty()) {
                Text("Diário do robô", style = MaterialTheme.typography.titleMedium)
                diaryLines.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            if (report.outbox.uncertain > 0 || dismissedWarnings.isNotEmpty()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (report.outbox.uncertain > 0) {
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                val text = "Confira as conversas com resultado incerto. Elas não serão repetidas automaticamente."
                                val density = LocalDensity.current
                                val measurer = rememberTextMeasurer()
                                val baseStyle = MaterialTheme.typography.bodyMedium
                                val availablePx = constraints.maxWidth
                                val textStyle = remember(text, baseStyle, availablePx, density, measurer) {
                                    estiloSemPartirPalavra(text, baseStyle, availablePx, measurer)
                                }
                                Text(
                                    text = text,
                                    style = textStyle,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                        dismissedWarnings.forEach { warning ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = warning.message,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                val warningTime = formatRobotDiagnosticTime(
                                    nowEpochMs = diagnosticNowMs,
                                    atEpochMs = warning.recordedAt,
                                    zone = zone,
                                )
                                if (warningTime != null) {
                                    Text(
                                        text = warningTime,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                            }
                        }
                        OutlinedButton(
                            enabled = !isBusy,
                            modifier = Modifier.heightIn(min = 48.dp),
                            onClick = {
                                if (isBusyNow()) return@OutlinedButton
                                val shownWarnings = dismissedWarnings
                                if (actionState.tryStart(panelInstanceId)) {
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        var finished = false
                                        var message = ""
                                        var isError = false
                                        var wasAcknowledged = false
                                        try {
                                            val acknowledged = acknowledgeHealthWarnings(
                                                context = appContext,
                                                db = db,
                                                shownWarnings = shownWarnings,
                                            )
                                            val formatted = formatHealthAcknowledgeFeedback(acknowledged)
                                            message = formatted.first
                                            isError = formatted.second
                                            wasAcknowledged = acknowledged != null
                                            finished = true
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            message = "Não foi possível atualizar o aviso agora. Tente novamente."
                                            isError = true
                                            wasAcknowledged = false
                                            finished = true
                                        } finally {
                                            withContext(NonCancellable + Dispatchers.Main.immediate) {
                                                if (finished) {
                                                    actionState.finish(
                                                        ownerId = panelInstanceId,
                                                        feedback = message,
                                                        isError = isError,
                                                        acknowledged = wasAcknowledged,
                                                        reload = wasAcknowledged,
                                                    )
                                                } else {
                                                    actionState.releaseIfStillRunning(panelInstanceId)
                                                }
                                            }
                                        }
                                    }
                                }
                            },
                        ) {
                            Text("Já conferi")
                        }
                    }
                }
            }
            if (report.outbox.unknown > 0) Text("Há ${report.outbox.unknown} registros com estado não reconhecido; procure suporte com o diagnóstico.")
            Text("Banco v${report.schemaVersion} • Android API ${state.androidApi} • versão ${state.appVersionCode}")
            if (state.androidApi < Build.VERSION_CODES.P) Text(UNSUPPORTED_ANDROID_ROBOT_MESSAGE)
            Text("Aceite pelo Android não confirma entrega. Reinício precisa de nova notificação compatível; validação física permanece pendente.")
        }
        OutlinedButton(enabled = !isBusy, onClick = {
            if (isBusyNow()) return@OutlinedButton
            preserveFeedbackOnLoad = false
            manualRefresh++
        }) { Text("Atualizar diagnóstico") }
        OutlinedButton(
            enabled = !isBusy,
            onClick = {
                if (!isBusyNow() && tryAcquireTapWindow(batteryTapGuard, SystemClock.elapsedRealtime())) {
                    if (openBatterySettingsFromHealth(context)) {
                        clearFeedback()
                    } else {
                        feedback = "Não foi possível abrir as configurações de bateria. Abra Configurações › Apps › Adega Flow."
                        feedbackIsError = true
                        preserveFeedbackOnLoad = true
                    }
                }
            },
        ) { Text("Conferir configurações de bateria") }
        Text("O arquivo de suporte contém versões, permissões e contagens. Não contém nomes, telefones, mensagens, identificadores ou tokens. Ele é diferente da exportação completa de dados, em Instalação › Cópia de segurança.")
        Button(
            enabled = !isBusy,
            onClick = {
                if (!isBusyNow()) {
                    filePickerGuard.launch(
                        onFailure = {
                            feedback = DIAGNOSTIC_PICKER_UNAVAILABLE_MESSAGE
                            feedbackIsError = true
                            preserveFeedbackOnLoad = true
                        },
                    ) {
                        val abriu = launchDocumentPickerSafely(
                            onUnavailable = {
                                feedback = DIAGNOSTIC_PICKER_UNAVAILABLE_MESSAGE
                                feedbackIsError = true
                                preserveFeedbackOnLoad = true
                            },
                        ) {
                            export.launch("adega-flow-diagnostico.json")
                        }
                        if (!abriu) filePickerGuard.release()
                    }
                }
            },
        ) { Text("Salvar diagnóstico sem dados pessoais") }
    }
}

internal suspend fun readIgnoringBatteryOptimizations(context: Context): Boolean? =
    withContext(Dispatchers.IO) {
        context.getSystemService(PowerManager::class.java)
            ?.isIgnoringBatteryOptimizations(context.packageName)
    }

internal fun openBatterySettingsFromHealth(
    context: Context,
    launcher: (Context, Intent) -> Unit = settingsActivityLauncher,
): Boolean {
    val intents = listOf(
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ),
    )
    return intents.any { startSettingsActivitySafely(context, it, launcher) }
}
