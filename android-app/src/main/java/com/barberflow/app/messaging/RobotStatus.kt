package com.barberflow.app.messaging

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * O robô do WhatsApp está respondendo ou não? UMA resposta só, lida por Hoje e por Instalação, para as duas
 * telas nunca discordarem. O robô só está ativo quando TODOS os sinais estão a favor; basta um falhar para
 * a tela dizer "desligado".
 *
 * `paused` é o de [MessagingSettings] (o que o WhatsAppNotificationService obedece). O `paused` da tabela
 * `bot_settings` só vale para o simulador e não entra aqui.
 */
data class RobotStatus(
    /** Ativação válida neste aparelho (`ActivationView.automationAllowed`). */
    val licensed: Boolean,
    val notificationPermission: Boolean,
    val listenerConnected: Boolean,
    /** `MessagingSettings.operationalEnabled`: o consentimento do dono. */
    val operationalConsent: Boolean,
    val paused: Boolean,
    /** Conversas vistas no WhatsApp que ainda não foram ligadas a um cliente. */
    val awaitingLink: Int = 0,
    /** Conversas ligadas a um cliente que estão paradas (atendimento humano). */
    val pausedConversations: Int = 0,
) {
    val isActive: Boolean get() = !paused && operationalConsent && notificationPermission && listenerConnected && licensed
    val needsAttention: Boolean get() = awaitingLink > 0 || pausedConversations > 0
}

/** Mesma conta que a tela de Conversas faz hoje: sem cliente = aguardando vínculo; pausada ou HUMAN = parada. */
fun conversationAttention(bindings: List<MessagingBindingEntity>, sessions: List<ConversationSessionEntity>): Pair<Int, Int> {
    val awaiting = bindings.count { it.clientId == null }
    // Conjunto antes do laço: esta conta roda a cada 1,5 s com a tela Hoje aberta o dia inteiro.
    val human = sessions.asSequence().filter { it.step == "HUMAN" }.map { it.conversationId }.toHashSet()
    val stopped = bindings.count { binding -> binding.clientId != null && (binding.paused || binding.conversationId in human) }
    return awaiting to stopped
}

/** Lê o estado de fora da thread principal (arquivo de ativação, preferências, permissão e banco). */
suspend fun readRobotStatus(context: Context, db: AppDatabase): RobotStatus = withContext(Dispatchers.IO) {
    val settings = MessagingSettings(context)
    val activation = ActivationRuntime.get(context).also { it.initialize() }
    val (awaiting, stopped) = conversationAttention(db.dao().messagingBindings().first(), db.dao().conversations().first())
    RobotStatus(
        licensed = activation.view().automationAllowed,
        notificationPermission = NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName),
        listenerConnected = settings.listenerConnected,
        operationalConsent = settings.operationalEnabled,
        paused = settings.paused,
        awaitingLink = awaiting,
        pausedConversations = stopped,
    )
}

/**
 * Estado do robô para a tela: relido assim que a tela volta ao primeiro plano (o dono pode ter mexido nas
 * permissões do Android) e a cada 1,5 s enquanto ela está aberta. `null` = ainda não sei ou não consegui ler;
 * nunca tratar `null` como "ligado".
 */
@Composable
fun rememberRobotStatus(db: AppDatabase): State<RobotStatus?> {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val status = remember(db) { mutableStateOf<RobotStatus?>(null) }
    LaunchedEffect(db, owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                status.value = try { readRobotStatus(context, db) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                delay(1500)
            }
        }
    }
    return status
}
