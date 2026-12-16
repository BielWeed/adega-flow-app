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
import android.os.UserManager
import android.os.UserHandle
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.activation.ActivationRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

class WhatsAppNotificationService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<Pair<IncomingMessage, Notification>>(32)
    private val settings by lazy { MessagingSettings(this) }
    private val operationalEvents = Channel<Pair<OperationalBatch, String>>(32)
    private val db by lazy { AppDatabase.open(this) }
    private fun serial(user: UserHandle): Long = try {
        getSystemService(UserManager::class.java).getSerialNumberForUser(user)
    } catch (_: RuntimeException) { -1 }
    private suspend fun authorized(): Boolean {
        if (settings.paused || !settings.operationalEnabled || !settings.listenerConnected) return false
        val activation = ActivationRuntime.get(this)
        activation.initialize()
        return activation.view().automationAllowed
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            for ((batch, notificationKey) in operationalEvents) {
                try {
                    if (!settings.operationalEnabled) continue
                    val bindings = ConversationBindings(db)
                    bindings.observe(batch.identityHash, batch.displayLabel, System.currentTimeMillis())
                    var expectedBinding = bindings.get(batch.identityHash)
                    fun currentNotification() = activeNotifications?.firstOrNull { it.key == notificationKey }
                    fun currentMatches(): Boolean {
                        val current = currentNotification() ?: return false
                        val parsed = OperationalNotificationParser.parse(current.packageName, serial(current.user), current.notification)
                        return parsed?.identityHash == batch.identityHash && parsed.events == batch.events
                    }
                    val allowed: suspend () -> Boolean = { authorized() && currentMatches() }
                    val adapter = OperationalAndroidAdapter(applicationContext, batch, notificationKey,
                        currentNotification = ::currentNotification,
                        profileSerial = ::serial, authorized = allowed, deliver = { effect ->
                            val expected = expectedBinding
                            if (expected == null) SendResult.Unavailable("Conversa não vinculada")
                            else bindings.deliverIfCurrent(expected, permitted = {
                                settings.operationalEnabled && !settings.paused && settings.listenerConnected &&
                                    ActivationRuntime.get(this@WhatsAppNotificationService).view().automationAllowed && currentMatches() &&
                                    settings.claimOperationalReply(batch.identityHash, System.currentTimeMillis()) &&
                                    settings.operationalEnabled && !settings.paused && settings.listenerConnected &&
                                    ActivationRuntime.get(this@WhatsAppNotificationService).view().automationAllowed && currentMatches()
                            }, effect = effect)
                        })
                    val processor = OperationalMessageProcessor(db, adapter, allowed, onDispatch = { expectedBinding = it })
                    for (attempt in 0 until 3) {
                        val result = processor.process(batch)
                        if (result != null) settings.recordOperationalResult(result)
                        val latest = batch.events.lastOrNull { !it.own }
                        val pending = latest?.let { db.dao().outboxMessage("reply:${it.eventKey}") }
                        if (pending == null || pending.state != "PENDING" || pending.attempts >= 3 || !allowed() || attempt == 2) break
                        val wait = (pending.nextAttemptAt - System.currentTimeMillis()).coerceIn(1L, 5_000L)
                        delay(wait)
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    Log.e("BarberFlow", "Falha operacional; automação interrompida sem repetição de envio.")
                    try { settings.paused = true; settings.diagnostic("Automação pausada após falha. Confira a conversa antes de retomar.") }
                    catch (_: RuntimeException) { Log.e("BarberFlow", "Não foi possível persistir a pausa; serviço interrompido.") }
                    operationalEvents.close()
                    break
                }
            }
        }
        scope.launch {
            for ((message, notification) in events) {
                try {
                    val adapter = AndroidMessagingAdapter(applicationContext) { conversation ->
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
        if (value.packageName != "com.whatsapp.w4b") return
        if (settings.operationalEnabled) {
            val batch = try { OperationalNotificationParser.parse(value.packageName, serial(value.user), value.notification) }
            catch (_: RuntimeException) { null }
            if (batch == null) {
                if (value.packageName == "com.whatsapp.w4b") settings.diagnostic("Notificação sem metadados seguros; nenhum agendamento processado.")
                return
            }
            if (operationalEvents.trySend(batch to value.key).isFailure) {
                settings.paused = true
                settings.diagnostic("Pausado: fila operacional indisponível ou cheia.")
            }
            return
        }
        val parsed = try {
            NotificationParser.parse(value.packageName, value.key, value.notification, value.postTime)
        } catch (_: RuntimeException) {
            settings.diagnostic("Notificação inválida; conteúdo ignorado.")
            null
        }
        if (value.notification.flags and Notification.FLAG_GROUP_SUMMARY == 0) {
            settings.recordNotificationObservation(NotificationParser.observation(value.notification, parsed))
        }
        if (parsed == null) return
        if (events.trySend(parsed to value.notification).isFailure) {
            settings.paused = true
            settings.diagnostic("Pausado: fila de eventos indisponível ou cheia.")
        }
    }

    override fun onDestroy() {
        settings.setListenerConnected(false)
        events.close()
        operationalEvents.close()
        scope.cancel()
        super.onDestroy()
    }
}
