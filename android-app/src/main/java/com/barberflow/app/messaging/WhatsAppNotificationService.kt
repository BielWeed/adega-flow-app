package com.barberflow.app.messaging

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import android.app.Notification
import android.util.Log

class WhatsAppNotificationService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<Pair<IncomingMessage, Notification>>(32)
    private val settings by lazy { MessagingSettings(this) }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            for ((message, notification) in events) {
                try {
                    val adapter = AndroidMessagingAdapter { conversation ->
                        if (conversation == message.conversationId) notification else null
                    }
                    TestReplyProcessor(settings, adapter).process(message)
                } catch (_: IllegalStateException) {
                    // Persistence failure: stop consuming before any additional external effect.
                    Log.e("BarberFlow", "Armazenamento de segurança indisponível; processamento interrompido.")
                    settings.setListenerConnected(false)
                    events.close()
                    break
                }
            }
        }
    }

    override fun onListenerConnected() { settings.setListenerConnected(true) }
    override fun onListenerDisconnected() { settings.setListenerConnected(false) }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val value = sbn ?: return
        val parsed = try {
            NotificationParser.parse(value.packageName, value.key, value.notification, value.postTime)
        } catch (_: RuntimeException) {
            settings.diagnostic("Notificação inválida; conteúdo ignorado.")
            null
        } ?: return
        if (events.trySend(parsed to value.notification).isFailure) {
            settings.paused = true
            settings.diagnostic("Pausado: fila de eventos indisponível ou cheia.")
        }
    }

    override fun onDestroy() {
        settings.setListenerConnected(false)
        events.close()
        scope.cancel()
        super.onDestroy()
    }
}
