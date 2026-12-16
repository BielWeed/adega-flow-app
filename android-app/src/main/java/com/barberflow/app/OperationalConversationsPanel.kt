package com.barberflow.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.instalacao.NotificationAccessProblem
import com.barberflow.app.instalacao.notificationAccessProblem
import com.barberflow.app.instalacao.notificationAccessSteps
import com.barberflow.app.instalacao.notificationAccessTitle
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.MessagingSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun OperationalConversationsPanel(db: AppDatabase) {
    val context = LocalContext.current
    val settings = remember { MessagingSettings(context) }
    val bindings = remember { ConversationBindings(db) }
    val conversations by db.dao().messagingBindings().collectAsState(emptyList())
    val clients by db.dao().clients().collectAsState(emptyList())
    val sessions by db.dao().conversations().collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    var consent by remember { mutableStateOf(settings.operationalEnabled) }
    var paused by remember { mutableStateOf(settings.paused) }
    var licensed by remember { mutableStateOf(false) }
    // Começa no estado real: com `false` o guia "Como liberar as notificações" piscaria até a primeira leitura.
    var permission by remember { mutableStateOf(NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)) }
    var serviceBound by remember { mutableStateOf(settings.listenerConnected) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    var chosenClient by remember { mutableStateOf<String?>(null) }
    var unlink by remember { mutableStateOf<String?>(null) }
    val execute: (suspend () -> String) -> Unit = { block ->
        scope.launch {
            busy = true
            try { feedback = withContext(Dispatchers.IO) { block() } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { feedback = "Operação não concluída. Confira o estado antes de tentar novamente." }
            finally { busy = false }
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            consent = settings.operationalEnabled
            paused = settings.paused
            permission = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
            serviceBound = settings.listenerConnected
            licensed = withContext(Dispatchers.IO) {
                try { ActivationRuntime.get(context).also { it.initialize() }.view().automationAllowed }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { false }
            }
            delay(1500)
        }
    }
    val problem = notificationAccessProblem(permission, serviceBound)
    val openSettings: (Intent) -> Unit = { intent ->
        try { context.startActivity(intent) }
        catch (_: ActivityNotFoundException) { feedback = "Abra as Configurações do celular e procure “Acesso a notificações”." }
    }
    LaunchedEffect(problem) {
        if (problem == NotificationAccessProblem.DISCONNECTED) AppStartup.rebindListener(context)
    }
    Text("Conversas do WhatsApp Business", style = MaterialTheme.typography.titleLarge)
    Text("Autorize a observação e confira a conversa original antes de vinculá-la a um cliente. O nome mostrado pela notificação não comprova a identidade da pessoa.")
    Row {
        Checkbox(checked = consent, enabled = !busy, onCheckedChange = { value -> execute {
            settings.operationalEnabled = value
            "Consentimento atualizado. Automação pausada."
        } })
        Text("Autorizo observar conversas e automatizar agendamentos nas conversas que eu vincular e retomar.", Modifier.weight(1f))
    }
    Text("${if (paused) "Automação pausada" else "Automação ativada"} • ${if (licensed) "Licença válida" else "Ativação pendente (Instalação › Ativar o aparelho)"} • serviço de notificações ${if (serviceBound) "conectado" else "desconectado"}")
    if (problem != NotificationAccessProblem.NONE) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(notificationAccessTitle(problem), style = MaterialTheme.typography.titleMedium)
                notificationAccessSteps(problem, Build.VERSION.SDK_INT).forEachIndexed { i, passo ->
                    Text("${i + 1}. $passo")
                }
                Button(onClick = { openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                    Text("Abrir acesso a notificações")
                }
                if (problem == NotificationAccessProblem.PERMISSION_MISSING && Build.VERSION.SDK_INT >= 33) {
                    OutlinedButton(onClick = {
                        openSettings(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null),
                            ),
                        )
                    }) { Text("Abrir informações do app") }
                }
            }
        }
    }
    Button(enabled = !busy && (!paused || consent && permission && licensed), onClick = { execute {
        if (!settings.paused) {
            settings.paused = true
            "Automação pausada."
        } else {
            val activation = ActivationRuntime.get(context).also { it.initialize() }
            if (!settings.operationalEnabled || !activation.view().automationAllowed) "Confira consentimento e licença."
            else { settings.paused = false; "Automação ativada apenas para conversas vinculadas e retomadas." }
        }
    } }) { Text(if (paused) "Ativar automação" else "Pausar todas as respostas") }
    if (problem == NotificationAccessProblem.NONE) {
        OutlinedButton(onClick = { openSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
            Text("Configurar acesso às notificações")
        }
    }
    Text("Validação física pendente. Android 9 ou superior e metadados compatíveis são necessários para este modo. Uma resposta própria detectada pausa a conversa para conferência do atendente.")
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (feedback.isNotBlank()) Text(feedback)
    if (conversations.isEmpty()) Text("Nenhuma conversa identificável observada. Após autorizar, receba uma mensagem no WhatsApp Business. Notificações incompletas não serão vinculadas automaticamente.")
    conversations.forEach { conversation ->
        val client = clients.firstOrNull { it.id == conversation.clientId }
        val human = sessions.any { it.conversationId == conversation.conversationId && it.step == "HUMAN" }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${conversation.displayLabel} • ${conversation.conversationId.takeLast(8)}")
                Text(client?.let { "Cliente vinculado: ${it.name}" } ?: "Sem vínculo com cliente")
                Text(if (conversation.paused || human) "Atendimento humano / pausada" else "Disponível para automação")
                if (client == null) OutlinedButton(enabled = !busy && clients.isNotEmpty(), onClick = {
                    selected = conversation.conversationId; chosenClient = null
                }) { Text("Conferir e vincular cliente") }
                else {
                    OutlinedButton(enabled = !busy, onClick = { execute {
                        val success = if (conversation.paused || human) bindings.resume(conversation.conversationId) else bindings.pause(conversation.conversationId)
                        if (success) "Conversa atualizada. Uma nova mensagem inicia o fluxo retomado." else "Vínculo não está mais disponível."
                    } }) { Text(if (conversation.paused || human) "Retomar conversa do início" else "Assumir atendimento") }
                    TextButton(enabled = !busy, onClick = { unlink = conversation.conversationId }) { Text("Desvincular cliente") }
                }
            }
        }
    }
    if (selected != null) AlertDialog(onDismissRequest = { selected = null }, title = { Text("Confirmar cliente da conversa") }, text = {
        Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
            Text("Confira no WhatsApp Business quem enviou a mensagem. Vincular permite consultar, cancelar e reagendar reservas deste cliente. A conversa ficará pausada até você retomá-la.")
            clients.forEach { client -> TextButton(onClick = { chosenClient = client.id }) { Text("${if (chosenClient == client.id) "✓ " else ""}${client.name} • ${client.phone.ifBlank { client.id.takeLast(8) }}") } }
        }
    }, confirmButton = { TextButton(enabled = chosenClient != null, onClick = {
        val id = selected!!; val clientId = chosenClient!!; selected = null
        execute { if (bindings.link(id, clientId)) "Cliente vinculado. Confira e retome quando estiver pronto." else "Vínculo recusado; confira cliente e conversa." }
    }) { Text("Conferi a identidade e confirmo") } }, dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancelar") } })
    if (unlink != null) AlertDialog(onDismissRequest = { unlink = null }, title = { Text("Desvincular cliente?") }, text = { Text("A conversa será pausada e suas respostas pendentes canceladas. Os agendamentos serão preservados.") }, confirmButton = {
        TextButton(onClick = { val id = unlink!!; unlink = null; execute { if (bindings.unlink(id)) "Conversa desvinculada." else "Conversa não encontrada." } }) { Text("Desvincular") }
    }, dismissButton = { TextButton(onClick = { unlink = null }) { Text("Cancelar") } })
}
