package com.barberflow.app.messaging

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.AppStartup
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Testes focados da Frente 29 M5 e Onda 3 (#3, #4 e #6):
 * - StoreRequestAlerts: re-alerta apos aviso mudo/canal silenciado sem suprimir som nem queimar throttle em falha de cancel;
 * - RobotAlerts.forgetAfterRebootOnce + RobotWatchdog.onBootOrUpdate (distinção boot vs update, regra da Adega em pausa);
 * - OperationalMessageProcessor.pendingBackoffRetryAt + DispatchGate.Defer(retryAt) + scheduleRetry com recuo > 50 ms;
 * - WhatsAppNotificationService.deliverPendingAlert resolvendo PAUSA_HORA com resolveStoreTimeZone(db) e fallback;
 * - RobotWatchdog.run reiniciando KeepAlive quando morto (sem laço em erro permanente e respeitando pausa da dona na Adega).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Wave3WaWatchdog049Test {
    private val app: Application get() = ApplicationProvider.getApplicationContext()
    private val context: Context get() = app
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val alarmManager: AlarmManager get() = context.getSystemService(AlarmManager::class.java)
    private val listener = "${app.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService"

    private val originalRebinder = AppStartup.listenerRebinder
    private val originalLicense = robotLicenseProvider
    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter
    private val originalWatchdogBackground = RobotWatchdog.background
    private val originalWatchdogClock = RobotWatchdog.clock
    private val originalBootCount = StoppedWithoutWarning.bootCountProvider
    private val originalRealertCanceller = StoreRequestAlerts.realertCanceller

    private val chat = "wa:" + "7".repeat(64)
    private val baseClock = Instant.parse("2026-10-15T15:00:00Z").toEpochMilli()
    private val minute = 60_000L

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_diary", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("store_request_throttle", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(BatteryReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        KeepAlive.resetPendingForTest()
        RobotAlerts.resetBootAlertClearedForTest()
        StoreRequestAlerts.realertCanceller = originalRealertCanceller
        manager.cancelAll()
        manager.deleteNotificationChannel(StoreRequestAlerts.CHANNEL_ID)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", listener)
        robotLicenseProvider = { true }
        RobotWatchdog.background = { it.run() }
        RobotWatchdog.clock = { baseClock }
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, _ -> }
        AppStartup.listenerRebinder = { }
        MessagingSettings(context).apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
        }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        runBlocking {
            db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = "America/Sao_Paulo"))
            db.store().upsertSettings(StoreSettingsEntity(singleton = 1, storeName = "Adega Teste", isOpen = true))
        }
    }

    @After
    fun tearDown() {
        db.close()
        AppStartup.listenerRebinder = originalRebinder
        robotLicenseProvider = originalLicense
        KeepAlive.enabled = originalKeepAliveEnabled
        KeepAlive.starter = originalKeepAliveStarter
        RobotWatchdog.background = originalWatchdogBackground
        RobotWatchdog.clock = originalWatchdogClock
        StoppedWithoutWarning.bootCountProvider = originalBootCount
        StoreRequestAlerts.realertCanceller = originalRealertCanceller
        KeepAlive.resetPendingForTest()
        RobotAlerts.resetBootAlertClearedForTest()
        RobotWatchdog.cancel(context)
        MessagingSettings(context).setListenerConnected(false)
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
        manager.cancelAll()
        manager.deleteNotificationChannel(StoreRequestAlerts.CHANNEL_ID)
    }

    private fun setStoreChannelImportance(importance: Int) {
        val existing = manager.getNotificationChannel(StoreRequestAlerts.CHANNEL_ID)
        if (existing != null) {
            existing.importance = importance
        } else {
            manager.createNotificationChannel(
                NotificationChannel(StoreRequestAlerts.CHANNEL_ID, StoreRequestAlerts.CHANNEL_NAME, importance),
            )
            manager.getNotificationChannel(StoreRequestAlerts.CHANNEL_ID)?.importance = importance
        }
        assertEquals(importance, manager.getNotificationChannel(StoreRequestAlerts.CHANNEL_ID)?.importance)
    }

    private suspend fun seedWaitingStoreChat(clientId: String = "c-m5", name: String = "Lucas Teste") {
        db.dao().saveClient(ClientEntity(id = clientId, name = name, phone = "", nameConfirmed = true))
        val bindings = ConversationBindings(db)
        bindings.observe(chat, name, baseClock - minute)
        assertTrue(bindings.link(chat, clientId))
        assertTrue(bindings.resume(chat, 0L))
        db.dao().saveMessagingBinding(
            requireNotNull(bindings.get(chat)).copy(
                attentionReason = AttentionReason.HUMAN.name,
                attentionAt = baseClock - 1_000L,
            ),
        )
        db.dao().saveConversation(ConversationSessionEntity(chat, clientId, "HANDOFF", baseClock - 1_000L, "ord-m5"))
    }

    // ---------- 1) Frente 29 M5: StoreRequestAlerts ----------

    @Test(timeout = 30_000)
    fun `M5 - silent active store request is replaced with audible notification after 30 min without suppressing sound`() = runBlocking {
        seedWaitingStoreChat()
        setStoreChannelImportance(NotificationManager.IMPORTANCE_HIGH)
        val throttle = StoreRequestThrottle(context)
        val cancels = AtomicInteger(0)
        StoreRequestAlerts.realertCanceller = { notificationManager, tag, id ->
            cancels.incrementAndGet()
            notificationManager.cancel(tag, id)
        }

        // 1) Aviso silencioso inicial fica ativo na bandeja com FLAG_ONLY_ALERT_ONCE.
        assertTrue(StoreRequestAlerts(context).raise(chat, "Lucas Teste", silent = true))
        val first = requireNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        assertTrue("aviso mudo mantem FLAG_ONLY_ALERT_ONCE", first.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(0, cancels.get())

        // 2) Chega novo pedido de ajuda após a janela (throttle permite): cancela ativa, repõe audível e grava throttle.
        OwnerNoticeDelivery.deliver(context, db, OwnerNotice.StoreRequested(chat, at = baseClock))
        assertEquals("aviso ativo deve ser cancelado antes de repor com som", 1, cancels.get())
        val realerted = requireNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        assertEquals("aviso audivel nao pode manter FLAG_ONLY_ALERT_ONCE", 0, realerted.flags and Notification.FLAG_ONLY_ALERT_ONCE)
        @Suppress("DEPRECATION")
        assertEquals(Notification.PRIORITY_HIGH, realerted.priority)
        assertFalse("agora que tocou de verdade, throttle de 30 min deve ser gravado", throttle.allows(chat, baseClock + minute))
    }

    @Test(timeout = 30_000)
    fun `M5 - failure to cancel active notification still posts update without burning 30 min throttle`() = runBlocking {
        seedWaitingStoreChat()
        setStoreChannelImportance(NotificationManager.IMPORTANCE_HIGH)
        val throttle = StoreRequestThrottle(context)

        // Aviso mudo já está na bandeja.
        assertTrue(StoreRequestAlerts(context).raise(chat, "Lucas Teste", silent = true))
        assertNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))

        StoreRequestAlerts.realertCanceller = { _, _, _ -> throw SecurityException("falha ao cancelar") }
        OwnerNoticeDelivery.deliver(context, db, OwnerNotice.StoreRequested(chat, at = baseClock))

        // Atualização visual sai na bandeja, mas throttle NÃO é queimado.
        assertNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        assertTrue("falha ao cancelar aviso ativo nao pode queimar o throttle", throttle.allows(chat, baseClock + minute))
    }

    // ---------- 2) Onda 3 #3: forgetAfterRebootOnce ----------

    @Test(timeout = 30_000)
    fun `forgetAfterRebootOnce ignores duplicate BOOT_COMPLETED and live tray alert while MY_PACKAGE_REPLACED clears`() {
        val state = RobotWatchState(context)

        // 1) Primeiro BOOT_COMPLETED limpa estado de antes do boot; segundo no mesmo processo não apaga alerta novo.
        state.activeAlertKind = RobotAlertKind.DESCONECTADO.name
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(state.activeAlertKind)

        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO))
        manager.cancelAll()
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("BOOT_COMPLETED repetido nao pode apagar aviso ja tratado no processo", RobotAlertKind.DESCONECTADO.name, state.activeAlertKind)

        // 2) MY_PACKAGE_REPLACED sempre esquece (mesmo após BOOT_COMPLETED no mesmo processo).
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull("MY_PACKAGE_REPLACED deve sempre esquecer", state.activeAlertKind)

        // 3) Processo novo com alerta vivo na bandeja: BOOT_COMPLETED tardio não apaga activeAlertKind.
        RobotAlerts.resetBootAlertClearedForTest()
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.FALHAS))
        assertNotNull(shadowOf(manager).getNotification(RobotAlerts.NOTIFICATION_ID))
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("aviso vivo na bandeja nao pode ser esquecido por BOOT_COMPLETED tardio", RobotAlertKind.FALHAS.name, state.activeAlertKind)

        // 3b) Mesmo após o aviso vivo sair da bandeja, outro BOOT_COMPLETED no mesmo processo não apaga aviso novo.
        manager.cancelAll()
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO))
        manager.cancelAll()
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(
            "BOOT_COMPLETED repetido apos alerta vivo na bandeja nao pode limpar aviso novo",
            RobotAlertKind.DESCONECTADO.name,
            state.activeAlertKind,
        )

        // 4) StoppedWithoutWarning já executou forgetAfterReboot no boot/update: BOOT_COMPLETED tardio não apaga aviso novo.
        manager.cancelAll()
        RobotAlerts.resetBootAlertClearedForTest()
        StoppedWithoutWarning.bootCountProvider = { 10 }
        StoppedWithoutWarning.onAppCreate(context, 1)
        assertTrue(RobotAlerts(context).raise(RobotAlertKind.DESCONECTADO))
        manager.cancelAll()
        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("BOOT_COMPLETED apos StoppedWithoutWarning nao pode duplicar alerta", RobotAlertKind.DESCONECTADO.name, state.activeAlertKind)
    }

    @Test(timeout = 30_000)
    fun `adega rule preserved - BOOT_COMPLETED still starts KeepAlive when robot is paused by owner`() {
        val starts = mutableListOf<Intent>()
        KeepAlive.starter = { _, intent -> starts += intent }
        MessagingSettings(context).paused = true

        RobotWatchdogReceiver().onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertEquals("na Adega KeepAlive segue subindo no boot mesmo pausado", 1, starts.size)
        assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)
    }

    // ---------- 3) Onda 3 #4: pendingBackoffRetryAt, recuo > 50 ms e PAUSA_HORA fuso da adega ----------

    @Test(timeout = 30_000)
    fun `pendingBackoffRetryAt propagates from DispatchGate Defer and preserves send attempt budget`() = runBlocking {
        var clock = baseClock
        val dao = db.dao()
        dao.saveClient(ClientEntity(id = "c-backoff", name = "Caio Teste", phone = "", nameConfirmed = true))
        val bindings = ConversationBindings(db)
        bindings.observe(chat, "Caio Teste", baseClock - minute)
        assertTrue(bindings.link(chat, "c-backoff"))
        assertTrue(bindings.resume(chat, 0L))

        val event = OperationalEvent("ev-backoff", "oi", baseClock - 1_000L, own = false)
        val batch = OperationalBatch(chat, OperationalIdentitySource.SHORTCUT, "Caio Teste", listOf(event))
        dao.insertEvent(InboundEventEntity(event.eventKey, baseClock))
        dao.enqueue(
            OutboxEntity(
                id = "reply:${event.eventKey}",
                conversationId = chat,
                body = "Resposta pronta",
                deduplicationKey = "reply:${event.eventKey}",
                state = "PENDING",
                attempts = 0,
                nextAttemptAt = baseClock,
            ),
        )

        val settings = MessagingSettings(context, now = { clock }).apply {
            setListenerConnected(true)
            operationalEnabled = true
            paused = false
        }
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = FakeMessagingAdapter(),
            enabled = { true },
            now = { clock },
            settings = settings,
            // Simula NTP recuando 1,5 s durante a espera antes do envio.
            replyPacing = ReplyPacing { clock = baseClock - 1_500L },
        )

        val result = processor.process(batch)
        assertNull(result)
        assertEquals("pendingBackoffRetryAt deve propagar nextAttemptAt da linha", baseClock, processor.pendingBackoffRetryAt)

        val work = QueuedOperationalWork(batch, "k-backoff", attempt = 0, skewAttempt = 0)
        val directive = finalizeOperationalAttempt(
            result = null,
            work = work,
            settings = settings,
            canRetry = { true },
            findPendingRetryAt = { null },
            backoffRetryAt = processor.pendingBackoffRetryAt,
        )
        assertEquals(RetryDirective(baseClock, preserveAttempt = true), directive)

        val exhausted = finalizeOperationalAttempt(
            result = null,
            work = work.copy(skewAttempt = OperationalEventDispatcher.MAX_SKEW_RETRIES),
            settings = settings,
            canRetry = { true },
            findPendingRetryAt = { null },
            backoffRetryAt = processor.pendingBackoffRetryAt,
        )
        assertNull("limite MAX_SKEW_RETRIES encerra retry sem queimar attempt", exhausted)
    }

    @Test(timeout = 30_000)
    fun `scheduleRetry waits out clock step-back greater than 50 ms before requeueing`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val startWall = System.currentTimeMillis()
            val retryAt = startWall + 120L
            val calls = AtomicInteger(0)
            val stepBackDone = AtomicInteger(0)
            val completed = CompletableDeferred<Long>()
            val secondWork = java.util.concurrent.atomic.AtomicReference<QueuedOperationalWork?>(null)
            val dispatcherClock: () -> Long = {
                val now = System.currentTimeMillis()
                // Na primeira checagem pós-espera, simula recuo de relógio de 180 ms (> 50 ms).
                if (now >= retryAt && stepBackDone.compareAndSet(0, 1)) {
                    now - 180L
                } else {
                    now
                }
            }
            val dispatcher = OperationalEventDispatcher(
                scope = scope,
                now = dispatcherClock,
                processAttempt = { work ->
                    if (calls.incrementAndGet() == 1) {
                        RetryDirective(retryAt, preserveAttempt = true)
                    } else {
                        secondWork.set(work)
                        completed.complete(System.currentTimeMillis())
                        null
                    }
                },
            )
            try {
                val batch = OperationalBatch(
                    chat,
                    OperationalIdentitySource.SHORTCUT,
                    "Caio Teste",
                    listOf(OperationalEvent("ev-stepback", "oi", startWall, own = false)),
                )
                assertTrue(dispatcher.enqueue(batch, "k-stepback"))
                val secondAttemptAt = withTimeout(10_000L) { completed.await() }
                val retried = requireNotNull(secondWork.get())
                assertEquals("preserveAttempt nao pode gastar work.attempt", 0, retried.attempt)
                assertEquals(1, retried.skewAttempt)
                assertTrue("deve ter repetido apos recuo > 50 ms", stepBackDone.get() == 1)
                assertTrue("nova passada nao pode rodar antes de retryAt", secondAttemptAt >= retryAt)
            } finally {
                dispatcher.stopAndJoin()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 30_000)
    fun `deliverPendingAlert uses store timezone from database for PAUSA_HORA`() = runBlocking {
        val manaus = ZoneId.of("America/Manaus")
        val nowMs = System.currentTimeMillis()
        db.dao().saveSettings(BotSettingsEntity(paused = true, timezone = manaus.id))
        val settings = MessagingSettings(context, now = { nowMs })
        settings.pauseForGlobalHourlyLimit()
        val expectedResumeAt = nowMs + MessagingSettings.HOUR_WINDOW_MS
        val expectedClock = DateTimeFormatter.ofPattern("HH:mm").withZone(manaus).format(Instant.ofEpochMilli(expectedResumeAt))

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.databaseProvider = { db }
            service.activeNotificationsProvider = { emptyArray() }
            service.onListenerConnected()

            val deadline = System.currentTimeMillis() + 5_000L
            while (shadowOf(manager).getNotification(RobotAlerts.NOTIFICATION_ID) == null && System.currentTimeMillis() < deadline) {
                delay(25L)
            }
            val notification = requireNotNull(shadowOf(manager).getNotification(RobotAlerts.NOTIFICATION_ID))
            val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
            assertEquals("Robô em pausa até $expectedClock", title)
        } finally {
            controller.destroy()
        }
    }

    // ---------- 4) Onda 3 #6: RobotWatchdog.run restart automatico de KeepAlive ----------

    @Test(timeout = 30_000)
    fun `watchdog run restarts dead KeepAlive while licensed including paused, skips running or pending and permanent failure`() {
        val starts = mutableListOf<Intent>()
        KeepAlive.starter = { _, intent -> starts += intent }

        // 1) Serviço morto (isRunning == false, isStartPending == false, sem falha permanente): reinicia.
        RobotWatchdog.run(context)
        assertEquals("watchdog deve reiniciar KeepAlive quando morto", 1, starts.size)
        assertTrue(KeepAlive.isStartPending())

        // 2) Com início pendente: não duplica.
        RobotWatchdog.run(context)
        assertEquals("nao deve duplicar enquanto start esta pendente", 1, starts.size)

        // 3) Com serviço rodando: não chama start de novo.
        KeepAlive.startHandled(starts.last().getLongExtra(KeepAlive.EXTRA_START_TOKEN, 0L))
        RoboLigadoService.setRunningForTest(true)
        RobotWatchdog.run(context)
        assertEquals("nao deve reiniciar enquanto KeepAlive esta rodando", 1, starts.size)

        // 4) Regra da Adega: com robô pausado pela dona e serviço morto, ainda reinicia.
        RoboLigadoService.setRunningForTest(false)
        MessagingSettings(context).paused = true
        RobotWatchdog.run(context)
        assertEquals("na Adega KeepAlive segue reiniciando mesmo com robo pausado", 2, starts.size)

        // 5) Erro permanente (keepAliveFailure != null e !keepAliveStartRefused): não entra em laço infinito.
        KeepAlive.startHandled(starts.last().getLongExtra(KeepAlive.EXTRA_START_TOKEN, 0L))
        RobotWatchState(context).apply {
            keepAliveStartRefused = false
            recordKeepAliveFailure("SecurityException: negado")
        }
        RobotWatchdog.run(context)
        assertEquals("erro permanente nao pode entrar em laco de restart", 2, starts.size)
    }
}
