package com.barberflow.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.barbearia.formatPhone
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.instalacao.NotificationAccessProblem
import com.barberflow.app.instalacao.notificationAccessProblem
import com.barberflow.app.instalacao.notificationAccessSteps
import com.barberflow.app.instalacao.notificationAccessTitle
import com.barberflow.app.messaging.ConversationBindings
import com.barberflow.app.messaging.ConversationDisplayState
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.conversationDisplayState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CONVERSAS_UI_PREFS = "conversas_ui"
private const val KEY_EVERYONE_BANNER_DISMISSED = "everyone_banner_dismissed"
private const val SETUP_REQUIRED_MESSAGE = "Termine o passo a passo “Ligar o robô” na Instalação."

@Composable
fun OperationalConversationsPanel(db: AppDatabase) {
    val context = LocalContext.current
    val settings = remember { MessagingSettings(context) }
    val uiPrefs = remember { context.applicationContext.getSharedPreferences(CONVERSAS_UI_PREFS, Context.MODE_PRIVATE) }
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
    var bannerDismissed by remember { mutableStateOf(uiPrefs.getBoolean(KEY_EVERYONE_BANNER_DISMISSED, false)) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<String?>(null) }
    var chosenClient by remember { mutableStateOf<String?>(null) }
    val execute: (suspend () -> String) -> Unit = { block ->
        scope.launch {
            busy = true
            try {
                feedback = withContext(Dispatchers.IO) { block() }
                consent = settings.operationalEnabled
                paused = settings.paused
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback = "Operação não concluída. Tente novamente."
            } finally {
                busy = false
            }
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

    val prerequisitesMet = consent && permission && licensed
    val robotOn = !paused && prerequisitesMet
    val sessionsByConversation = remember(sessions) { sessions.associateBy { it.conversationId } }
    val clientsById = remember(clients) { clients.associateBy { it.id } }
    val activeConversations = remember(conversations) { conversations.filterNot { it.blocked } }
    val blockedConversations = remember(conversations) { conversations.filter { it.blocked } }

    Text("Conversas do WhatsApp Business", style = MaterialTheme.typography.titleLarge)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Robô respondendo todo mundo", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = when {
                        !prerequisitesMet -> SETUP_REQUIRED_MESSAGE
                        robotOn && serviceBound -> "Respondendo qualquer contato que não estiver bloqueado."
                        robotOn -> "Serviço de notificações desconectado."
                        else -> "Pausado. Ligue a chave para voltar a responder."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = robotOn,
                enabled = !busy && (!paused || prerequisitesMet),
                onCheckedChange = { turnOn ->
                    execute {
                        if (!turnOn || !settings.paused) {
                            settings.paused = true
                            "Robô pausado."
                        } else {
                            val activation = ActivationRuntime.get(context).also { it.initialize() }
                            val hasPermission = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
                            if (!settings.operationalEnabled || !hasPermission || !activation.view().automationAllowed) {
                                SETUP_REQUIRED_MESSAGE
                            } else {
                                settings.paused = false
                                "Robô ligado para todo mundo."
                            }
                        }
                    }
                },
            )
        }
    }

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

    if (!bannerDismissed) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Agora o robô responde todo mundo. Bloqueie aqui quem não é cliente.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = {
                    uiPrefs.edit().putBoolean(KEY_EVERYONE_BANNER_DISMISSED, true).apply()
                    bannerDismissed = true
                }) { Text("Entendi") }
            }
        }
    }

    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (feedback.isNotBlank()) Text(feedback, style = MaterialTheme.typography.bodySmall)

    if (conversations.isEmpty()) {
        Text(
            text = "Nenhuma conversa ainda. Assim que alguém mandar mensagem no WhatsApp Business, ela aparece aqui.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    activeConversations.forEach { conversation ->
        val client = conversation.clientId?.let { clientsById[it] }
        val state = conversationDisplayState(conversation, sessionsByConversation[conversation.conversationId])
        ConversationRowCard(
            name = conversationDisplayName(conversation, client),
            state = state,
            busy = busy,
            canChangeClient = clients.isNotEmpty(),
            onPrimaryAction = {
                execute {
                    if (state == ConversationDisplayState.ROBOT_ACTIVE) {
                        if (bindings.block(conversation.conversationId)) "Conversa bloqueada."
                        else "Conversa não encontrada."
                    } else {
                        if (bindings.resume(conversation.conversationId)) "Conversa devolvida ao robô."
                        else "Não foi possível devolver ao robô."
                    }
                }
            },
            onSecondaryBlock = if (state != ConversationDisplayState.ROBOT_ACTIVE) {
                {
                    execute {
                        if (bindings.block(conversation.conversationId)) "Conversa bloqueada."
                        else "Conversa não encontrada."
                    }
                }
            } else null,
            onChangeClient = {
                selected = conversation.conversationId
                chosenClient = conversation.clientId
            },
        )
    }

    if (blockedConversations.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text("Bloqueados", style = MaterialTheme.typography.titleMedium)
        blockedConversations.forEach { conversation ->
            val client = conversation.clientId?.let { clientsById[it] }
            ConversationRowCard(
                name = conversationDisplayName(conversation, client),
                state = ConversationDisplayState.BLOCKED,
                busy = busy,
                canChangeClient = false,
                onPrimaryAction = {
                    execute {
                        if (bindings.unblock(conversation.conversationId)) "Conversa desbloqueada."
                        else "Conversa não encontrada."
                    }
                },
                onSecondaryBlock = null,
                onChangeClient = null,
            )
        }
    }

    if (selected != null) AlertDialog(
        onDismissRequest = { selected = null },
        title = { Text("Trocar cliente") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                Text("Escolha qual cliente cadastrado corresponde a esta conversa.")
                Spacer(Modifier.height(8.dp))
                clients.forEach { client ->
                    val formattedPhone = formatPhone(client.phone)
                    val label = buildString {
                        if (chosenClient == client.id) append("✓ ")
                        append(client.name)
                        if (formattedPhone.isNotEmpty()) append(" · ").append(formattedPhone)
                    }
                    TextButton(onClick = { chosenClient = client.id }) { Text(label) }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = chosenClient != null,
                onClick = {
                    val id = selected!!
                    val clientId = chosenClient!!
                    selected = null
                    execute {
                        if (bindings.relink(id, clientId)) "Cliente da conversa atualizado."
                        else "Não foi possível trocar o cliente."
                    }
                },
            ) { Text("Confirmar") }
        },
        dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancelar") } },
    )
}

internal fun conversationDisplayName(conversation: MessagingBindingEntity, client: ClientEntity?): String = when {
    client != null && client.nameConfirmed -> client.name
    conversation.displayLabel.isNotBlank() -> conversation.displayLabel
    client != null -> client.name
    else -> "Contato"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConversationRowCard(
    name: String,
    state: ConversationDisplayState,
    busy: Boolean,
    canChangeClient: Boolean,
    onPrimaryAction: () -> Unit,
    onSecondaryBlock: (() -> Unit)?,
    onChangeClient: (() -> Unit)?,
) {
    val badgeText = when (state) {
        ConversationDisplayState.ROBOT_ACTIVE -> "Robô atendendo"
        ConversationDisplayState.OWNER_TOOK_OVER -> "Você assumiu"
        ConversationDisplayState.NEEDS_YOU -> "Precisa de você"
        ConversationDisplayState.BLOCKED -> "Bloqueado"
    }
    val badgeContainer = when (state) {
        ConversationDisplayState.ROBOT_ACTIVE -> MaterialTheme.colorScheme.tertiaryContainer
        ConversationDisplayState.OWNER_TOOK_OVER -> MaterialTheme.colorScheme.surfaceVariant
        ConversationDisplayState.NEEDS_YOU -> MaterialTheme.colorScheme.primaryContainer
        ConversationDisplayState.BLOCKED -> MaterialTheme.colorScheme.errorContainer
    }
    val badgeContent = when (state) {
        ConversationDisplayState.ROBOT_ACTIVE -> MaterialTheme.colorScheme.onTertiaryContainer
        ConversationDisplayState.OWNER_TOOK_OVER -> MaterialTheme.colorScheme.onSurfaceVariant
        ConversationDisplayState.NEEDS_YOU -> MaterialTheme.colorScheme.onPrimaryContainer
        ConversationDisplayState.BLOCKED -> MaterialTheme.colorScheme.onErrorContainer
    }
    val primaryLabel = when (state) {
        ConversationDisplayState.ROBOT_ACTIVE -> "Bloquear"
        ConversationDisplayState.OWNER_TOOK_OVER, ConversationDisplayState.NEEDS_YOU -> "Devolver ao robô"
        ConversationDisplayState.BLOCKED -> "Desbloquear"
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(shape = CircleShape, color = badgeContainer) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeContent,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(enabled = !busy, onClick = onPrimaryAction) {
                    Text(primaryLabel)
                }
                if (onChangeClient != null && canChangeClient) {
                    TextButton(enabled = !busy, onClick = onChangeClient) {
                        Text("Trocar cliente")
                    }
                }
                if (onSecondaryBlock != null) {
                    TextButton(enabled = !busy, onClick = onSecondaryBlock) {
                        Text("Bloquear")
                    }
                }
            }
        }
    }
}
