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
        set(value) { check(preferences.edit().putBoolean("test_replies", value).commit()) }
    val listenerConnected: Boolean get() = connected
    val lastDiagnostic: String get() = preferences.getString("diagnostic", "Nenhum evento") ?: "Nenhum evento"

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

    companion object { @Volatile private var connected = false }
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
