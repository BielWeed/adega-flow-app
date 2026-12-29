package com.barberflow.app.screens

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.barberflow.app.BuildConfig
import com.barberflow.app.CopiaLimpezaPendente
import com.barberflow.app.LocalOperationalExecutionState
import com.barberflow.app.activation.ActivationPanel
import com.barberflow.app.activation.ActivationUiAttemptState
import com.barberflow.app.adega.ui.AdegaOnboarding
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.instalacao.ChecklistItemRow
import com.barberflow.app.instalacao.CopiaPanel
import com.barberflow.app.instalacao.EtapaInstalacao
import com.barberflow.app.instalacao.FuncionamentoPanel
import com.barberflow.app.instalacao.GuiaPrimaryStepButton
import com.barberflow.app.instalacao.InstallStatus
import com.barberflow.app.instalacao.InstalacaoActionRow
import com.barberflow.app.instalacao.InstalacaoCard
import com.barberflow.app.instalacao.InstalacaoDivider
import com.barberflow.app.instalacao.InstalacaoSectionHeader
import com.barberflow.app.instalacao.InstalacaoSummaryCard
import com.barberflow.app.instalacao.InstallationHealth
import com.barberflow.app.instalacao.RobotToggleRow
import com.barberflow.app.instalacao.buildChecklistItems
import com.barberflow.app.instalacao.etapasPendentes
import com.barberflow.app.instalacao.evaluateRobotSwitch
import com.barberflow.app.instalacao.funcionamentoRowPresentation
import com.barberflow.app.instalacao.hasBrazilianTimezoneMismatch
import com.barberflow.app.instalacao.readInstallationHealth
import com.barberflow.app.instalacao.rotuloBotao
import com.barberflow.app.instalacao.shouldShowSummaryCard
import com.barberflow.app.instalacao.startSettingsActivitySafely
import com.barberflow.app.instalacao.summarizeInstallation
import com.barberflow.app.messaging.RobotStatus
import com.barberflow.app.messaging.desligarRobo
import com.barberflow.app.messaging.ligarRobo
import com.barberflow.app.messaging.readRobotStatus
import com.barberflow.app.messaging.rememberRobotStatusSamples
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.finishDespiteRotation
import com.barberflow.app.ui.updateScreenAfterSave
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.SubHeader
import com.barberflow.app.ui.theme.BarberColors
import com.barberflow.app.update.UpdatePanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId

internal const val PRIVACY_POLICY_URL = "https://bielweed.github.io/privacidade/"
private const val PRIVACY_POLICY_FALLBACK_MESSAGE = "Abra no navegador: bielweed.github.io/privacidade"

private data class ToggledRobotOverride(
    val clearAfterPollSeq: Long,
    val status: RobotStatus,
)

/**
 * O que a Cópia de segurança precisa do dono do banco (OperationalApp): ele guarda os seletores de arquivo
 * e a lógica de exportar, restaurar e apagar; aqui só ficam os botões e as confirmações de cada um.
 */
internal class CopiaActions(
    val restoreUri: Uri?,
    val onExport: () -> Unit,
    val onPickBackup: () -> Unit,
    val onRestoreDismiss: () -> Unit,
    val onRestoreConfirm: (Uri) -> Unit,
    val onEraseConfirmed: () -> Unit,
    val isFilePickerInFlight: () -> Boolean = { false },
)

/**
 * Instalação (desenho 07 aprovado): resumo geral, checklist real "Para o robô funcionar",
 * seção "Robô do WhatsApp" com chave liga/desliga segura e seção "Este aparelho".
 * Assinatura congelada.
 */
@Composable
internal fun InstalacaoScreen(
    db: AppDatabase,
    data: AppData,
    host: ScreenHost,
    onBack: () -> Unit,
    onOpen: (InstallItem) -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val busyNow by rememberUpdatedState(host.busy)
    val hostOrExecBusy = host.busy || executionState?.busy == true
    fun isBusyNow(): Boolean =
        busyNow ||
            currentExecutionState?.busy == true ||
            currentExecutionState?.inFlight?.get() == true

    val robotPoll = rememberRobotStatusSamples(db)
    val polledSample by robotPoll.sample
    val polledRobot = polledSample.status
    var toggledRobot by remember(db) { mutableStateOf<ToggledRobotOverride?>(null) }
    LaunchedEffect(polledSample, toggledRobot) {
        val currentToggle = toggledRobot ?: return@LaunchedEffect
        if (polledRobot != null && polledSample.pollTick > currentToggle.clearAfterPollSeq) {
            toggledRobot = null
        }
    }
    val robot = toggledRobot?.status ?: polledRobot

    var health by remember(db) { mutableStateOf(InstallationHealth()) }
    var healthRefresh by remember { mutableIntStateOf(0) }
    var deviceZone by remember { mutableStateOf(ZoneId.systemDefault()) }
    var timezoneCheckAt by remember { mutableStateOf(Instant.now()) }

    LaunchedEffect(db, owner, healthRefresh) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                deviceZone = ZoneId.systemDefault()
                timezoneCheckAt = Instant.now()
                health = try {
                    readInstallationHealth(context, db)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    InstallationHealth(outbox = null, batteryRestricted = null, failed = true)
                }
                withContext(Dispatchers.Main.immediate) { delay(3_000L) }
            }
        }
    }

    val summary = remember(robot, health) {
        summarizeInstallation(
            robot = robot,
            outbox = health.outbox,
            batteryRestricted = health.batteryRestricted,
            diagnosticFailed = health.failed,
            dismissedConfirmations = health.dismissedConfirmations,
        )
    }
    val checklist = remember(robot, health.batteryRestricted, health.failed) {
        buildChecklistItems(
            robot = robot,
            batteryRestricted = health.batteryRestricted,
            diagnosticFailed = health.failed,
        )
    }
    val pendentes = remember(robot, health) {
        if (robot == null || (health.outbox == null && !health.failed)) {
            emptyList()
        } else {
            etapasPendentes(
                licensed = robot.licensed,
                roboPronto = robot.operationalConsent &&
                    robot.notificationPermission &&
                    robot.listenerConnected &&
                    robot.whatsappBusinessInstalled,
                bateriaLivre = health.batteryRestricted?.not(),
                androidSuportado = robot.androidSupported,
            )
        }
    }
    val androidSuportado = robot?.androidSupported != false
    val totalEtapas = if (androidSuportado) 3 else 2
    val switchState = remember(robot) { evaluateRobotSwitch(robot) }
    val timezoneMismatch = remember(data.botSettingsLoaded, data.zone, deviceZone, timezoneCheckAt) {
        data.botSettingsLoaded && hasBrazilianTimezoneMismatch(
            savedZone = data.zone,
            deviceZone = deviceZone,
            now = timezoneCheckAt,
        )
    }
    val funcionamentoRow = remember(summary, timezoneMismatch) {
        funcionamentoRowPresentation(summary, timezoneMismatch)
    }
    val funcionamentoStatusColor = when (funcionamentoRow.status) {
        InstallStatus.OK -> BarberColors.OkText
        InstallStatus.ATTENTION -> MaterialTheme.colorScheme.onPrimaryContainer
        InstallStatus.CHECKING -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    // A mesma porta de Clientes: messaging/RobotToggle.kt (em Dispatchers.IO, via host.execute).
    // Nunca altera operationalEnabled (aceite no passo a passo) nem bot_settings.paused.
    val toggleRobot: (Boolean) -> Unit = { turnOn ->
        if (!isBusyNow()) {
            val appContext = context.applicationContext ?: context
            host.execute {
                val resultado = finishDespiteRotation {
                    val res = if (turnOn) ligarRobo(appContext, db) else desligarRobo(appContext)
                    if (turnOn && (!res.aviso || res.mensagem.startsWith("Serviço de notificações desconectado."))) {
                        CopiaLimpezaPendente.dispensarPendenciaRobo(db)
                    }
                    res
                }
                if (currentCoroutineContext().isActive) {
                    val refreshed = try {
                        readRobotStatus(appContext, db)
                    } catch (_: CancellationException) {
                        null
                    } catch (_: Exception) {
                        null
                    }
                    updateScreenAfterSave {
                        toggledRobot = refreshed?.let {
                            ToggledRobotOverride(
                                clearAfterPollSeq = robotPoll.currentStartedSeq(),
                                status = it,
                            )
                        }
                        healthRefresh++
                    }
                }
                if (resultado.aviso) throw FeedbackNotice(resultado.mensagem)
                resultado.mensagem
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        SubHeader("Instalação", { if (!isBusyNow()) onBack() }, backEnabled = !hostOrExecBusy) {
            OutlinedButton(
                onClick = { if (!isBusyNow()) onOpen(InstallItem.AJUDA) },
                enabled = !hostOrExecBusy,
                modifier = Modifier.heightIn(min = 48.dp),
                shape = CircleShape,
                border = BorderStroke(
                    1.dp,
                    if (!hostOrExecBusy) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.outlineVariant,
                ),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
            ) {
                Text(
                    text = InstallItem.AJUDA.label,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        ScreenColumn {
            Text(
                text = "O que é técnico fica aqui. É feito uma vez só.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (pendentes.isNotEmpty()) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GuiaPrimaryStepButton(
                        label = rotuloBotao(pendentes, total = totalEtapas),
                        enabled = !hostOrExecBusy,
                        onClick = {
                            if (!isBusyNow()) {
                                when (pendentes.first()) {
                                    EtapaInstalacao.ATIVACAO -> onOpen(InstallItem.ATIVACAO)
                                    EtapaInstalacao.ROBO -> host.navigate(Destination.RoboGuia)
                                    EtapaInstalacao.BATERIA -> host.navigate(Destination.Bateria)
                                }
                            }
                        },
                    )
                    Text(
                        text = if (androidSuportado) {
                            "3 passos simples: ativar, ligar o robô e liberar a bateria."
                        } else {
                            "2 passos simples: ativar e liberar a bateria."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (shouldShowSummaryCard(summary)) {
                InstalacaoSummaryCard(
                    summary = summary,
                    onAction = { dest -> if (!isBusyNow()) host.navigate(dest) },
                )
            }

            InstalacaoCard {
                Text(
                    text = "Para o robô funcionar",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)
                        .semantics { heading() },
                )
                checklist.forEachIndexed { index, item ->
                    if (index > 0) InstalacaoDivider()
                    ChecklistItemRow(
                        item = item,
                        onClick = { if (!isBusyNow()) host.navigate(item.target) },
                        enabled = !hostOrExecBusy,
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            InstalacaoSectionHeader("Robô do WhatsApp")
            InstalacaoCard {
                RobotToggleRow(
                    state = switchState,
                    busy = hostOrExecBusy,
                    onToggle = toggleRobot,
                    onFix = { dest -> if (!isBusyNow()) host.navigate(dest) },
                    onForcePause = { toggleRobot(false) },
                )
            }

            ConversasEmClientesCard(
                onClick = { if (!isBusyNow()) host.navigate(Destination.Tab(MainTab.CLIENTES)) },
                enabled = !hostOrExecBusy,
            )

            InstalacaoSectionHeader("Este aparelho")
            InstalacaoCard {
                InstalacaoActionRow(
                    icon = Icons.Outlined.HealthAndSafety,
                    title = InstallItem.FUNCIONAMENTO.label,
                    subtitle = funcionamentoRow.subtitle,
                    trailingLabel = funcionamentoRow.trailingLabel,
                    trailingColor = funcionamentoStatusColor,
                    onClick = { if (!isBusyNow()) onOpen(InstallItem.FUNCIONAMENTO) },
                    enabled = !hostOrExecBusy,
                )
                InstalacaoDivider()
                InstalacaoActionRow(
                    icon = Icons.Outlined.Archive,
                    title = InstallItem.COPIA.label,
                    subtitle = "Exportar, restaurar ou apagar dados locais",
                    onClick = { if (!isBusyNow()) onOpen(InstallItem.COPIA) },
                    enabled = !hostOrExecBusy,
                )
                InstalacaoDivider()
                InstalacaoActionRow(
                    icon = Icons.Outlined.SystemUpdate,
                    title = InstallItem.ATUALIZACOES.label,
                    subtitle = "Versão ${BuildConfig.VERSION_NAME} instalada",
                    onClick = { if (!isBusyNow()) onOpen(InstallItem.ATUALIZACOES) },
                    enabled = !hostOrExecBusy,
                )
            }

            TextButton(
                onClick = {
                    if (!isBusyNow()) {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(PRIVACY_POLICY_URL))
                        if (!startSettingsActivitySafely(context, intent)) {
                            Toast.makeText(context, PRIVACY_POLICY_FALLBACK_MESSAGE, Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                enabled = !hostOrExecBusy,
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .heightIn(min = 48.dp),
            ) {
                Text("Política de privacidade")
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * O aviso de que as conversas mudaram de lugar (desenho 11): um cartão branco simples, sem número nem estado, que leva a Clientes.
 * O toque abre a aba Clientes sem pedir filtro: quem chega daqui veio olhar a lista toda, não "Com você".
 */
@Composable
private fun ConversasEmClientesCard(onClick: () -> Unit, enabled: Boolean = true) {
    InstalacaoCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Person,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Conversas agora ficam em Clientes.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "Abrir Clientes",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Um item da Instalação aberto: cabeçalho com a seta de voltar e o painel existente por baixo. */
@Composable
internal fun InstalacaoItemScreen(
    item: InstallItem,
    db: AppDatabase,
    data: AppData,
    host: ScreenHost,
    copia: CopiaActions,
    onBack: () -> Unit,
    etapasPendentes: List<EtapaInstalacao>? = emptyList(),
    onProximoEtapa: ((EtapaInstalacao) -> Unit)? = null,
    backBlocked: Boolean = false,
) {
    val executionState = LocalOperationalExecutionState.current
    val currentExecutionState by rememberUpdatedState(executionState)
    val busyNow by rememberUpdatedState(host.busy)
    val hostOrExecBusy = host.busy || executionState?.busy == true
    val blocksBackOnHostBusy = item == InstallItem.COPIA ||
        item == InstallItem.FUNCIONAMENTO
    val effectiveBackBlocked = backBlocked ||
        (item == InstallItem.COPIA && copia.isFilePickerInFlight()) ||
        (item == InstallItem.ATIVACAO && ActivationUiAttemptState.isInFlight) ||
        (blocksBackOnHostBusy && hostOrExecBusy)
    val isBlockedNow: () -> Boolean = {
        effectiveBackBlocked ||
            (item == InstallItem.COPIA && copia.isFilePickerInFlight()) ||
            (item == InstallItem.ATIVACAO && ActivationUiAttemptState.isInFlight) ||
            (blocksBackOnHostBusy && (
                busyNow ||
                    currentExecutionState?.busy == true ||
                    currentExecutionState?.inFlight?.get() == true
                ))
    }
    val safeOnBack: () -> Unit = { if (!isBlockedNow()) onBack() }
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val onHeaderBack: () -> Unit = {
        if (!isBlockedNow()) {
            if (backDispatcher?.hasEnabledCallbacks() == true) {
                backDispatcher.onBackPressed()
            } else {
                onBack()
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        SubHeader(item.label, onHeaderBack, backEnabled = !effectiveBackBlocked)
        key(item) {
            ScreenColumn {
                when (item) {
                    InstallItem.ATIVACAO -> ActivationPanel(
                        etapasPendentes = etapasPendentes,
                        onProximo = onProximoEtapa,
                        onVoltar = safeOnBack,
                        zone = data.zone,
                    )
                    InstallItem.FUNCIONAMENTO -> FuncionamentoPanel(
                        db = db,
                        zone = data.zone,
                        busy = hostOrExecBusy,
                        execute = host.execute,
                        zoneLoaded = data.botSettingsLoaded,
                    )
                    InstallItem.ATUALIZACOES -> UpdatePanel()
                    InstallItem.COPIA -> CopiaPanel(hostOrExecBusy, copia)
                    InstallItem.AJUDA -> AdegaOnboarding(
                        db = db,
                        onNavigate = host.navigate,
                    )
                }
            }
        }
    }
}
