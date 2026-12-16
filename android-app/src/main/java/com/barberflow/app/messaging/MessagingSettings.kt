package com.barberflow.app.messaging

import android.content.Context
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

class MessagingSettings(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    var paused: Boolean
        get() = preferences.getBoolean("paused", true)
        set(value) { check(preferences.edit().putBoolean("paused", value).commit()) }
    var testRepliesEnabled: Boolean
        get() = preferences.getBoolean("test_replies", false)
        set(value) {
            val editor = preferences.edit().putBoolean("test_replies", value)
            if (value) {
                if (operationalEnabled) editor.putBoolean("paused", true)
                editor.putBoolean("operational", false)
            }
            check(editor.commit())
        }
    var operationalEnabled: Boolean
        get() = preferences.getBoolean("operational", false)
        set(value) {
            val editor = preferences.edit().putBoolean("operational", value).putBoolean("paused", true)
            if (value) editor.putBoolean("test_replies", false)
            check(editor.commit())
        }
    val listenerConnected: Boolean get() = connected
    val lastDiagnostic: String get() = preferences.getString("diagnostic", "Nenhum evento") ?: "Nenhum evento"
    val lastNotificationObservation: String get() = preferences.getString("notification_observation", "Nenhuma notificação individual observada nesta versão.") ?: ""
    val lastNotificationObservedAt: Long get() = preferences.getLong("notification_observed_at", 0)

    internal fun recordNotificationObservation(value: String) {
        check(preferences.edit().putString("notification_observation", value)
            .putLong("notification_observed_at", System.currentTimeMillis()).commit())
    }

    internal fun setListenerConnected(value: Boolean) { connected = value }
    internal fun diagnostic(value: String) { check(preferences.edit().putString("diagnostic", value).commit()) }

    /** Claim before dispatch. An uncertain send is never retried: RemoteInput has no delivery receipt. */
    internal fun claim(message: IncomingMessage, now: Long): Boolean {
        val eventKey = "event_${NotificationParser.digest(message.eventKey)}"
        if (preferences.contains(eventKey)) return false
        val chatKey = "chat_${NotificationParser.digest(message.conversationId)}"
        val previous = preferences.getLong(chatKey, Long.MIN_VALUE)
        if (previous != Long.MIN_VALUE && now - previous < 60_000) return false
        val entries = preferences.all.filterKeys { it.startsWith("event_") || it.startsWith("chat_") }
        val retained = entries.filterValues { it is Long && now - it <= 600_000 }
        if (retained.size >= 2048) return false
        val editor = preferences.edit()
        (entries.keys - retained.keys).forEach { editor.remove(it) }
        return editor.putLong(eventKey, now).putLong(chatKey, now).commit()
    }

    internal fun recordResult(result: SendResult) {
        val failures = if (result == SendResult.Sent) 0 else preferences.getInt("failures", 0) + 1
        val editor = preferences.edit().putInt("failures", failures)
        if (failures >= 3) editor.putBoolean("paused", true)
        check(editor.commit())
        diagnostic(when {
            failures >= 3 -> "Pausado após três falhas; confira permissões e notificações."
            result == SendResult.Sent -> "Resposta de teste entregue à ação Android; recebimento não confirmado."
            result is SendResult.Unavailable -> "Evento sem ação de resposta disponível."
            else -> "Falha ao acionar resposta; não será repetida automaticamente."
        })
    }

    fun clearLocalData() { check(preferences.edit().clear().commit()) }

    internal fun claimOperationalReply(conversationId: String, now: Long): Boolean = synchronized(operationalLock) {
        if (now < 0) return@synchronized false
        val hourStart = preferences.getLong(KEY_HOUR_WINDOW, -1L)
        if (hourStart >= 0 && now < hourStart) return@synchronized false
        val inHourWindow = hourStart >= 0 && now - hourStart < HOUR_WINDOW_MS
        val hourCount = if (inHourWindow) preferences.getInt(KEY_HOUR_COUNT, 0) else 0
        if (hourCount >= MAX_HOURLY_REPLIES) {
            check(preferences.edit().putBoolean("paused", true).putString("diagnostic", HOURLY_LIMIT_DIAGNOSTIC).commit())
            return@synchronized false
        }
        val key = "op_window_${NotificationParser.digest(conversationId)}"
        val countKey = "op_count_${NotificationParser.digest(conversationId)}"
        val start = preferences.getLong(key, -1)
        if (start >= 0 && now < start) return@synchronized false
        val inWindow = start >= 0 && now - start < 60_000
        val count = if (inWindow) preferences.getInt(countKey, 0) else 0
        if (count >= 12) return@synchronized false
        val editor = preferences.edit()
        val windows = preferences.all.filterKeys { it.startsWith("op_window_") }
        val expired = windows.filterValues { it is Long && now >= it && now - it >= 600_000 }.keys
        expired.forEach { editor.remove(it).remove(it.replace("op_window_", "op_count_")) }
        if (!preferences.contains(key) && windows.size - expired.size >= 2048) return@synchronized false
        check(
            editor.putLong(key, if (inWindow) start else now)
                .putInt(countKey, count + 1)
                .putLong(KEY_HOUR_WINDOW, if (inHourWindow) hourStart else now)
                .putInt(KEY_HOUR_COUNT, hourCount + 1)
                .commit(),
        )
        true
    }

    internal fun recordOperationalResult(result: SendResult) = synchronized(operationalLock) {
        if (result is SendResult.Unavailable &&
            preferences.getBoolean("paused", false) &&
            preferences.getString("diagnostic", null) == HOURLY_LIMIT_DIAGNOSTIC
        ) {
            return@synchronized
        }
        val failures = if (result == SendResult.Sent) 0 else (preferences.getInt("op_failures", 0) + 1).coerceAtMost(3)
        val editor = preferences.edit().putInt("op_failures", failures)
        if (failures >= 3) editor.putBoolean("paused", true)
        check(editor.putString("diagnostic", when {
            failures >= 3 -> "Automação pausada após três falhas. Confira notificações e conversas."
            result == SendResult.Sent -> "Resposta encaminhada à ação Android; entrega não confirmada."
            else -> "Resposta não concluída; confira a conversa. Nenhum reenvio incerto será feito."
        }).commit())
    }

    companion object {
        @Volatile private var connected = false
        private val operationalLock = Any()
        private const val KEY_HOUR_WINDOW = "op_hour_window"
        private const val KEY_HOUR_COUNT = "op_hour_count"
        internal const val MAX_HOURLY_REPLIES = 60
        internal const val HOUR_WINDOW_MS = 3_600_000L
        internal const val HOURLY_LIMIT_DIAGNOSTIC = "Muitas respostas em pouco tempo; robô pausado por segurança."
    }
}

class TestReplyProcessor(
    private val settings: MessagingSettings,
    private val adapter: MessagingAdapter,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun process(message: IncomingMessage) = processing.withLock {
        if (settings.paused || !settings.testRepliesEnabled) {
            settings.diagnostic("Evento observado; respostas de teste desativadas.")
            return@withLock
        }
        val currentTime = now()
        if (currentTime < message.timestamp || currentTime - message.timestamp > 300_000) {
            settings.diagnostic("Evento antigo ou data inválida; resposta ignorada.")
            return@withLock
        }
        if (message.body.trim().lowercase(Locale.ROOT) != "teste barber flow") {
            settings.diagnostic("Evento observado; não é o comando de teste.")
            return@withLock
        }
        if (!settings.claim(message, currentTime)) {
            settings.diagnostic("Evento duplicado ou limitado; nenhuma resposta enviada.")
            return@withLock
        }
        if (settings.paused || !settings.testRepliesEnabled) return@withLock
        settings.recordResult(adapter.send(message.conversationId, REPLY))
    }
    companion object {
        private val processing = Mutex()
        const val REPLY = "Barber Flow: resposta de teste recebida. Nenhum agendamento foi criado."
    }
}
