package com.barberflow.app.screens

import android.net.Uri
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.barberflow.app.BuildConfig
import com.barberflow.app.ConversationPanel
import com.barberflow.app.HealthPanel
import com.barberflow.app.MessagingPanel
import com.barberflow.app.OnboardingPanel
import com.barberflow.app.OperationalConversationsPanel
import com.barberflow.app.OperationsHistoryPanel
import com.barberflow.app.SettingsPanel
import com.barberflow.app.activation.ActivationPanel
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.instalacao.CHECKLIST_BATTERY_ID
import com.barberflow.app.instalacao.CHECKLIST_CONSENT_ID
import com.barberflow.app.instalacao.CHECKLIST_LISTENER_ID
import com.barberflow.app.instalacao.CHECKLIST_NOTIFICATIONS_ID
import com.barberflow.app.instalacao.ChecklistItemRow
import com.barberflow.app.instalacao.EtapaInstalacao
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
import com.barberflow.app.instalacao.formatConversationCounts
import com.barberflow.app.instalacao.funcionamentoStatusLabel
import com.barberflow.app.instalacao.readInstallationHealth
import com.barberflow.app.instalacao.rotuloBotao
import com.barberflow.app.instalacao.shouldShowSummaryCard
import com.barberflow.app.instalacao.summarizeConversations
import com.barberflow.app.instalacao.summarizeInstallation
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotStatus
import com.barberflow.app.messaging.readRobotStatus
import com.barberflow.app.messaging.rememberRobotStatus
import com.barberflow.app.ui.FeedbackNotice
import com.barberflow.app.ui.shell.BarbeariaSection
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.ScreenColumn
import com.barberflow.app.ui.shell.SubHeader
import com.barberflow.app.ui.theme.BarberColors
import com.barberflow.app.update.UpdatePanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.ZoneId

/**
 * O que a Cópia de segurança precisa do dono do banco (OperationalApp): ele guarda os seletores de arquivo
 * e a lógica de exportar, restaurar e apagar; aqui só ficam os botões e as confirmações de cada um.
 */
internal class CopiaActions(
    val restoreUri: Uri?,
    val onDemo: () -> Unit,
    val onExport: () -> Unit,
    val onPickBackup: () -> Unit,
    val onRestoreDismiss: () -> Unit,
    val onRestoreConfirm: (Uri) -> Unit,
    val onEraseConfirmed: () -> Unit,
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

    val polledRobot by rememberRobotStatus(db)
    var toggledRobot by remember(db) { mutableStateOf<RobotStatus?>(null) }
    LaunchedEffect(polledRobot) {
        if (polledRobot != null) toggledRobot = null
    }
    val robot = toggledRobot ?: polledRobot

    val sessions by remember(db) { db.dao().conversations() }.collectAsState(emptyList())
    var health by remember(db) { mutableStateOf(InstallationHealth()) }
    var healthRefresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(db, owner, healthRefresh) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                health = try {
                    readInstallationHealth(context, db)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    InstallationHealth(outbox = null, batteryRestricted = null, failed = true)
                }
                delay(3_000L)
            }
        }
    }

    val summary = remember(robot, health) {
        summarizeInstallation(
            robot = robot,
            outbox = health.outbox,
            batteryRestricted = health.batteryRestricted,
            diagnosticFailed = health.failed,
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
                roboPronto = robot.operationalConsent && robot.notificationPermission && robot.listenerConnected,
                bateriaLivre = health.batteryRestricted?.not(),
            )
        }
    }
    val switchState = remember(robot) { evaluateRobotSwitch(robot) }
    val conversationCounts = remember(data.messagingBindings, sessions) {
        summarizeConversations(data.messagingBindings, sessions)
    }
    val conversationSubtitle = remember(conversationCounts) {
        formatConversationCounts(conversationCounts)
    }
    val funcionamentoStatusColor = when (summary.status) {
        InstallStatus.OK -> BarberColors.OkText
        InstallStatus.ATTENTION -> MaterialTheme.colorScheme.onPrimaryContainer
        InstallStatus.CHECKING -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    // Mesma escrita que OperationalConversationsPanel usa em Dispatchers.IO (via host.execute).
    // Nunca altera operationalEnabled (aceite no passo a passo ou Conversas) nem bot_settings.paused.
    val toggleRobot: (Boolean) -> Unit = { turnOn ->
        host.execute {
            val settings = MessagingSettings(context)
            var notice: String? = null
            val feedback = if (!turnOn) {
                settings.paused = true
                "Automação pausada."
            } else {
                val activation = ActivationRuntime.get(context).also { it.initialize() }
                val permission = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                if (!settings.operationalEnabled || !permission || !activation.view().automationAllowed) {
                    notice = "Termine o passo a passo “Ligar o robô” aqui na Instalação."
                    ""
                } else {
                    settings.paused = false
                    "Robô ligado."
                }
            }
            val refreshed = try {
                readRobotStatus(context, db)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                toggledRobot = refreshed
                healthRefresh++
            }
            notice?.let { throw FeedbackNotice(it) }
            feedback
        }
    }

    Column(Modifier.fillMaxSize()) {
        SubHeader("Instalação", onBack) {
            OutlinedButton(
                onClick = { onOpen(InstallItem.AJUDA) },
                modifier = Modifier.heightIn(min = 48.dp),
                shape = CircleShape,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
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
                        label = rotuloBotao(pendentes),
                        onClick = {
                            when (pendentes.first()) {
                                EtapaInstalacao.ATIVACAO -> onOpen(InstallItem.ATIVACAO)
                                EtapaInstalacao.ROBO -> host.navigate(Destination.RoboGuia)
                                EtapaInstalacao.BATERIA -> host.navigate(Destination.Bateria)
                            }
                        },
                    )
                    Text(
                        text = "3 passos simples: ativar, ligar o robô e liberar a bateria.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (shouldShowSummaryCard(summary)) {
                InstalacaoSummaryCard(
                    summary = summary,
                    onAction = onOpen,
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
                        // Bateria abre o passo a passo da bateria; notificações, serviço e termo abrem o passo a passo do robô.
                        onClick = {
                            when (item.id) {
                                CHECKLIST_BATTERY_ID -> host.navigate(Destination.Bateria)
                                CHECKLIST_NOTIFICATIONS_ID, CHECKLIST_LISTENER_ID, CHECKLIST_CONSENT_ID ->
                                    host.navigate(Destination.RoboGuia)
                                else -> onOpen(item.target)
                            }
                        },
                    )
                }
                Spacer(Modifier.height(4.dp))
            }

            InstalacaoSectionHeader("Robô do WhatsApp")
            InstalacaoCard {
                RobotToggleRow(
                    state = switchState,
                    busy = host.busy,
                    onToggle = toggleRobot,
                    onFix = onOpen,
                    onForcePause = { toggleRobot(false) },
                )
                InstalacaoDivider()
                InstalacaoActionRow(
                    icon = Icons.Outlined.Forum,
                    title = InstallItem.CONVERSAS.label,
                    subtitle = conversationSubtitle,
                    onClick = { onOpen(InstallItem.CONVERSAS) },
                )
                InstalacaoDivider()
                InstalacaoActionRow(
                    icon = Icons.Outlined.Edit,
                    title = InstallItem.MENSAGENS.label,
                    subtitle = "Textos, tempo de resposta e métricas",
                    onClick = { onOpen(InstallItem.MENSAGENS) },
                )
                InstalacaoDivider()
                InstalacaoActionRow(
                    icon = Icons.Outlined.PlayCircleOutline,
                    title = InstallItem.SIMULADOR.label,
                    subtitle = "Simule um atendimento sem enviar mensagens reais",
                    onClick = { onOpen(InstallItem.SIMULADOR) },
                )
                InstalacaoDivider()
                InstalacaoActionRow(
                    icon = Icons.Outlined.History,
                    title = InstallItem.HISTORICO.label,
                    subtitle = "Lembretes locais e registro da agenda",
                    onClick = { onOpen(InstallItem.HISTORICO) },
                )
            }

            InstalacaoSectionHeader("Este aparelho")
            InstalacaoCard {
                InstalacaoActionRow(
                    icon = Icons.Outlined.HealthAndSafety,
                    title = InstallItem.FUNCIONAMENTO.label,
                    subtitle = "Diagnóstico, fuso horário e teste técnico",
                    trailingLabel = funcionamentoStatusLabel(summary),
                    trailingColor = funcionamentoStatusColor,
                    onClick = { onOpen(InstallItem.FUNCIONAMENTO) },
                )
                InstalacaoDivider()
                InstalacaoActionRow(
                    icon = Icons.Outlined.Archive,
                    title = InstallItem.COPIA.label,
                    subtitle = "Exportar, restaurar ou apagar dados locais",
                    onClick = { onOpen(InstallItem.COPIA) },
                )
                InstalacaoDivider()
                InstalacaoActionRow(
                    icon = Icons.Outlined.SystemUpdate,
                    title = InstallItem.ATUALIZACOES.label,
                    subtitle = "Versão ${BuildConfig.VERSION_NAME} instalada",
                    onClick = { onOpen(InstallItem.ATUALIZACOES) },
                )
            }

            Spacer(Modifier.height(16.dp))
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
    onboardingNavigate: (Destination) -> Unit,
    onOpenBarbearia: (BarbeariaSection) -> Unit,
    onboardingFinish: () -> Unit,
    etapasPendentes: List<EtapaInstalacao> = emptyList(),
    onProximoEtapa: ((EtapaInstalacao) -> Unit)? = null,
) {
    Column(Modifier.fillMaxSize()) {
        SubHeader(item.label, onBack)
        ScreenColumn {
            when (item) {
                InstallItem.ATIVACAO -> ActivationPanel(
                    etapasPendentes = etapasPendentes,
                    onProximo = onProximoEtapa,
                    onVoltar = onBack,
                )
                InstallItem.CONVERSAS -> OperationalConversationsPanel(db)
                InstallItem.MENSAGENS -> SettingsPanel(db)
                InstallItem.SIMULADOR -> ConversationPanel(db)
                InstallItem.FUNCIONAMENTO -> FuncionamentoPanel(db, data.zone, host.busy, host.execute)
                InstallItem.ATUALIZACOES -> UpdatePanel()
                InstallItem.COPIA -> CopiaPanel(host.busy, copia)
                InstallItem.HISTORICO -> OperationsHistoryPanel(db)
                InstallItem.AJUDA -> OnboardingPanel(
                    db,
                    onNavigate = onboardingNavigate,
                    onOpenBarbearia = onOpenBarbearia,
                    onFinish = onboardingFinish,
                )
            }
        }
    }
}

/**
 * Diagnóstico (antiga Saúde), fuso da agenda e, recolhido, o teste técnico de mensagens (antigo Painel).
 * O teste fica recolhido porque marcá-lo desliga o atendimento real (MessagingSettings.testRepliesEnabled).
 */
@Composable
private fun FuncionamentoPanel(db: AppDatabase, zone: ZoneId, busy: Boolean, execute: Execute) {
    Text(
        text = "Consulte a ativação no primeiro item da lista da Instalação. O teste técnico de mensagens precisa de validação em aparelho físico.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    InstalacaoCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HealthPanel(db)
        }
    }
    InstalacaoCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Fuso horário da agenda: ${zone.id}", style = MaterialTheme.typography.titleMedium)
            var timezone by rememberSaveable(zone.id) { mutableStateOf(zone.id) }
            Field("Fuso horário (ex.: America/Sao_Paulo)", timezone) { timezone = it }
            OutlinedButton(
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp),
                onClick = {
                    execute {
                        val validZone = ZoneId.of(timezone.trim())
                        val dao = db.dao()
                        dao.saveSettings((dao.settingsValue() ?: BotSettingsEntity()).copy(timezone = validZone.id))
                        "Fuso horário salvo. Instantes dos agendamentos foram preservados."
                    }
                },
            ) { Text("Salvar fuso horário") }
        }
    }
    var technicalTest by rememberSaveable { mutableStateOf(false) }
    InstalacaoCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(role = Role.Button) { technicalTest = !technicalTest }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Teste técnico (pausa o atendimento real)",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (technicalTest) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (technicalTest) "Recolher" else "Expandir",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (technicalTest) {
                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    MessagingPanel()
                }
            }
        }
    }
}

/** Dados de demonstração, exportar, restaurar e excluir (antigo Painel). Mesmas confirmações de antes. */
@Composable
private fun CopiaPanel(busy: Boolean, actions: CopiaActions) {
    InstalacaoCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                onClick = actions.onDemo,
            ) { Text("Adicionar dados de demonstração") }
            Text(
                text = "A exportação contém dados dos clientes e respostas locais. Escolha um local privado.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                onClick = actions.onExport,
            ) { Text("Exportar dados locais") }
            OutlinedButton(
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                onClick = actions.onPickBackup,
            ) { Text("Restaurar catálogo e agenda") }
        }
    }

    val restoreUri = actions.restoreUri
    if (restoreUri != null) {
        AlertDialog(
            onDismissRequest = actions.onRestoreDismiss,
            title = { Text("Substituir dados pelo backup?") },
            text = {
                Text(
                    text = "Substitui catálogo e agenda locais. Apaga os lembretes, histórico de operações, métricas, vínculos, conversas e respostas atuais; esses registros não serão importados do arquivo. Mensagens e timeout voltam aos padrões, e consentimentos de automação e métricas ficam desligados. O arquivo deve ser uma exportação Barber Flow de até 5 MB. Exporte os dados atuais antes de continuar se precisar preservá-los.",
                    modifier = Modifier
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = { actions.onRestoreConfirm(restoreUri) }) {
                    Text("Validar e restaurar")
                }
            },
            dismissButton = {
                TextButton(onClick = actions.onRestoreDismiss) {
                    Text("Manter dados atuais")
                }
            },
        )
    }

    var eraseDialog by rememberSaveable { mutableStateOf(false) }
    InstalacaoCard {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = "A exclusão apaga clientes, serviços, equipe, expediente e agendamentos deste aparelho.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TextButton(
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = { eraseDialog = true },
            ) { Text("Excluir todos os dados locais") }
        }
    }

    if (eraseDialog) {
        AlertDialog(
            onDismissRequest = { eraseDialog = false },
            title = { Text("Excluir todos os dados?") },
            text = {
                Text("Clientes, serviços, equipe, expediente e agendamentos serão apagados deste aparelho. Exporte antes se precisar guardá-los.")
            },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        eraseDialog = false
                        actions.onEraseConfirmed()
                    },
                ) { Text("Excluir definitivamente") }
            },
            dismissButton = {
                TextButton(onClick = { eraseDialog = false }) {
                    Text("Manter dados")
                }
            },
        )
    }
}
