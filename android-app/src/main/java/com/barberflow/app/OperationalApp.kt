package com.barberflow.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.barberflow.app.data.*
import com.barberflow.app.agenda.NovoAgendamentoScreen
import com.barberflow.app.agenda.RemarcarSheet
import com.barberflow.app.instalacao.BateriaScreen
import com.barberflow.app.screens.AgendaScreen
import com.barberflow.app.screens.BarbeariaScreen
import com.barberflow.app.screens.ClientesScreen
import com.barberflow.app.screens.AppData
import com.barberflow.app.screens.CopiaActions
import com.barberflow.app.screens.HojeScreen
import com.barberflow.app.screens.InstalacaoItemScreen
import com.barberflow.app.screens.InstalacaoScreen
import com.barberflow.app.screens.ScreenHost
import com.barberflow.app.ui.shell.AppNavigationState
import com.barberflow.app.ui.shell.AppShell
import com.barberflow.app.ui.shell.Destination
import com.barberflow.app.ui.shell.InstallItem
import com.barberflow.app.ui.shell.MainTab
import com.barberflow.app.ui.shell.ScreenColumn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.*

private const val FEEDBACK_SUCCESS_DURATION_MS = 4_000L
private const val FEEDBACK_ERROR_DURATION_MS = 8_000L

/**
 * Dono do banco e das ações que gravam (exportar, restaurar, apagar, `execute`, aviso de resultado).
 * Onde o usuário está vem de [AppNavigationState] (sobrevive à rotação); cada tela recebe o banco, os dados já
 * lidos ([AppData]) e as ações do host ([ScreenHost]). O host não rola: cada tela rola por conta própria.
 * Mensagens do WhatsApp continuam exigindo consentimento explícito até a validação física.
 */
@Composable
fun OperationalApp(db: AppDatabase, initialState: AppNavigationState? = null) {
    val context = LocalContext.current
    val dao = db.dao()
    val scope = rememberCoroutineScope()
    val services by dao.services().collectAsState(emptyList())
    val professionals by dao.professionals().collectAsState(emptyList())
    val clients by dao.clients().collectAsState(emptyList())
    val appointments by dao.appointments().collectAsState(emptyList())
    val workingHours by dao.workingHours().collectAsState(emptyList())
    val timeBlocks by dao.timeBlocks().collectAsState(emptyList())
    val messagingBindings by dao.messagingBindings().collectAsState(emptyList())
    val botSettings by dao.settings().collectAsState(null)
    val zone = remember(botSettings?.timezone) { runCatching { ZoneId.of(botSettings?.timezone ?: "America/Sao_Paulo") }.getOrDefault(ZoneId.of("America/Sao_Paulo")) }
    val onboardingPreferences = remember { context.getSharedPreferences("onboarding", android.content.Context.MODE_PRIVATE) }
    var nav by rememberSaveable(stateSaver = AppNavigationState.Saver) {
        mutableStateOf(initialState ?: AppNavigationState(showOnboarding = !onboardingPreferences.getBoolean("completed", false)))
    }
    var feedback by rememberSaveable { mutableStateOf("") }
    var feedbackIsError by rememberSaveable { mutableStateOf(false) }
    var feedbackSeq by rememberSaveable { mutableIntStateOf(0) }
    val showFeedback: (String, Boolean) -> Unit = { message, isError ->
        feedback = message
        feedbackIsError = isError && message.isNotEmpty()
        if (message.isNotEmpty()) feedbackSeq += 1
    }
    val clearFeedback = {
        feedback = ""
        feedbackIsError = false
    }
    LaunchedEffect(feedback, feedbackSeq) {
        if (feedback.isNotEmpty()) {
            delay(if (feedbackIsError) FEEDBACK_ERROR_DURATION_MS else FEEDBACK_SUCCESS_DURATION_MS)
            clearFeedback()
        }
    }
    var busy by remember { mutableStateOf(false) }
    // Em texto (e não Uri) para sobreviver à rotação enquanto o diálogo de restaurar está aberto.
    var restoreUriText by rememberSaveable { mutableStateOf<String?>(null) }
    var appointmentActionsId by rememberSaveable { mutableStateOf<String?>(null) }
    val pickBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoreUriText = uri?.toString() }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                val supportsRestore = withContext(Dispatchers.IO) {
                    val report = LocalDataTransfer(db).exportReport()
                    val stream = context.contentResolver.openOutputStream(uri, "wt") ?: error("Destination unavailable")
                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(report.json) }
                    report.supportsRestore
                }
                showFeedback(
                    if (supportsRestore) "Dados exportados no arquivo escolhido."
                    else "Todos os dados foram exportados. Este arquivo excede 5 MB ou 10 mil registros e não pode ser restaurado nesta versão. Guarde-o para consulta ou migração assistida.",
                    false,
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { showFeedback("Exportação não concluída. Seus dados locais permanecem disponíveis.", true) }
            finally { busy = false }
        }
    }
    val execute: (suspend () -> String) -> Unit = { block ->
        scope.launch {
            busy = true
            try { showFeedback(withContext(Dispatchers.IO) { block() }, false) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: ScheduleInputException) { showFeedback(failure.message ?: "Confira os horários selecionados.", true) }
            catch (_: IllegalArgumentException) { showFeedback("Confira os campos: valores ou intervalo inválidos.", true) }
            catch (_: Exception) { showFeedback("Não foi possível salvar. Seus dados anteriores foram preservados.", true) }
            finally { busy = false }
        }
    }
    // Trocar de lugar limpa o aviso da tela anterior (como a troca de aba sempre fez); a orientação inicial fecha dentro do estado.
    val go: (AppNavigationState) -> Unit = { nav = it; clearFeedback() }
    val navigate: (Destination) -> Unit = { go(nav.navigate(it)) }
    val finishOnboarding = {
        if (onboardingPreferences.edit().putBoolean("completed", true).commit()) nav = nav.navigate(Destination.Tab(MainTab.HOJE))
        else showFeedback("Não foi possível salvar a conclusão. Você pode continuar usando as abas.", true)
    }
    val data = AppData(services, professionals, clients, appointments, workingHours, timeBlocks, messagingBindings, botSettings, zone)
    val host = ScreenHost(busy = busy, execute = execute, navigate = navigate, onOpenAppointment = { appointmentActionsId = it })
    val copia = CopiaActions(
        restoreUri = restoreUriText?.let { android.net.Uri.parse(it) },
        onDemo = { execute { if (DemoData.create(db)) "Dados fictícios de DEMONSTRAÇÃO adicionados. Use Instalação › Testar o robô para agendar." else "Catálogo de demonstração já existe; seus dados foram mantidos." } },
        onExport = { export.launch("barber-flow-dados.json") },
        onPickBackup = { pickBackup.launch(arrayOf("application/json", "text/plain")) },
        onRestoreDismiss = { restoreUriText = null },
        onRestoreConfirm = { uri ->
            restoreUriText = null
            execute {
                val messaging = com.barberflow.app.messaging.MessagingSettings(context)
                messaging.paused = true
                val json = readBackup(context, uri)
                when (restoreThenClearPreferences(
                    restore = { LocalDataTransfer(db).restoreJson(json) },
                    clearPreferences = { messaging.clearLocalData() }
                )) {
                    RestoreCompletion.COMPLETE -> "Catálogo e agenda restaurados. Automação pausada; respostas antigas não serão reenviadas."
                    RestoreCompletion.PREFERENCES_CLEANUP_PENDING -> "Catálogo e agenda restaurados. O teste de mensagens permanece pausado, mas não foi possível limpar suas preferências. Confira o consentimento em Instalação › Funcionamento antes de reativar."
                }
            }
        },
        onEraseConfirmed = {
            execute {
                com.barberflow.app.messaging.MessagingSettings(context).clearLocalData()
                LocalDataTransfer(db).erase()
                "Dados excluídos. Teste de mensagens pausado e consentimento removido."
            }
        },
    )
    val destination = nav.destination
    // Exportar, restaurar ou apagar em andamento: o voltar do Android não tira o usuário da Cópia de segurança no meio.
    val backBlocked = busy && destination == Destination.InstalacaoItem(InstallItem.COPIA)
    AppShell(state = nav, onStateChange = go, backBlocked = backBlocked) {
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (nav.showOnboarding) ScreenColumn {
                OnboardingPanel(db, onNavigate = navigate, onOpenBarbearia = { go(nav.openBarbearia(it)) }, onFinish = finishOnboarding)
            } else when (destination) {
                is Destination.Tab -> when (destination.tab) {
                    MainTab.HOJE -> HojeScreen(db, data, host)
                    MainTab.AGENDA -> AgendaScreen(db, data, host)
                    MainTab.CLIENTES -> ClientesScreen(db, data, host)
                    MainTab.BARBEARIA -> BarbeariaScreen(db, data, host, nav.barbeariaSection)
                }
                is Destination.NovoAgendamento -> NovoAgendamentoScreen(db, data, host, destination, onBack = { nav.onBack()?.let(go) })
                Destination.Bateria -> BateriaScreen(onBack = { nav.onBack()?.let(go) })
                Destination.Instalacao -> InstalacaoScreen(db, data, host, onBack = { nav.onBack()?.let(go) }, onOpen = { navigate(Destination.InstalacaoItem(it)) })
                is Destination.InstalacaoItem -> InstalacaoItemScreen(
                    item = destination.item, db = db, data = data, host = host, copia = copia, onBack = { nav.onBack()?.let(go) },
                    onboardingNavigate = navigate, onOpenBarbearia = { go(nav.openBarbearia(it)) }, onboardingFinish = finishOnboarding,
                )
            }
            if (feedback.isNotEmpty()) {
                FeedbackBanner(
                    message = feedback,
                    onDismiss = clearFeedback,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
                )
            }
        }
    }
    appointmentActionsId?.let { id -> RemarcarSheet(db, data, host, id, onDismiss = { appointmentActionsId = null }) }
}

@Composable
private fun FeedbackBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onDismiss,
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
            color = MaterialTheme.colorScheme.inverseOnSurface,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

private fun readBackup(context: android.content.Context, uri: android.net.Uri): String {
    val input = context.contentResolver.openInputStream(uri) ?: error("Arquivo indisponível")
    return input.use { stream ->
        val bytes = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count == -1) break
            require(bytes.size() + count <= LocalDataTransfer.MAX_RESTORE_BYTES) { "Arquivo maior que o limite" }
            bytes.write(buffer, 0, count)
        }
        bytes.toString("UTF-8")
    }
}
