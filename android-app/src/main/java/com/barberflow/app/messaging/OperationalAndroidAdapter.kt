package com.barberflow.app.messaging

import android.os.UserHandle
import android.content.Context
import android.service.notification.StatusBarNotification

/** Never retains a PendingIntent. Every effect resolves and validates the live notification again. */
class OperationalAndroidAdapter(
    context: Context,
    private val expected: OperationalBatch,
    private val notificationKey: String,
    private val currentNotification: () -> StatusBarNotification?,
    private val profileSerial: (UserHandle) -> Long,
    private val authorized: suspend () -> Boolean,
    private val deliver: suspend (() -> SendResult) -> SendResult,
    private val now: () -> Long = System::currentTimeMillis,
) : MessagingAdapter {
    private val applicationContext = context.applicationContext
    override suspend fun send(conversationId: String, body: String): SendResult {
        if (conversationId != expected.identityHash || !authorized()) return SendResult.Unavailable("Automação pausada")
        val latest = expected.events.lastOrNull() ?: return SendResult.Unavailable("Evento indisponível")
        val instant = now()
        if (latest.own || latest.timestamp > instant || instant - latest.timestamp > 300_000) return SendResult.Unavailable("Evento fora do prazo")
        val current = currentNotification() ?: return SendResult.Unavailable("Notificação indisponível")
        if (current.key != notificationKey) return SendResult.Unavailable("Notificação substituída")
        val serial = profileSerial(current.user)
        val batch = OperationalNotificationParser.parse(current.packageName, serial, current.notification)
            ?: return SendResult.Unavailable("Notificação sem identidade verificável")
        if (batch.identityHash != expected.identityHash || batch.events != expected.events) return SendResult.Unavailable("Notificação atualizada")
        val action = OperationalNotificationParser.replyAction(current.packageName, serial, current.notification, profileSerial)
            ?: return SendResult.Unavailable("Sem ação de resposta compatível")
        if (!authorized()) return SendResult.Unavailable("Automação pausada")
        return deliver { NotificationParser.reply(applicationContext, action.first, action.second, body) }
    }
}
