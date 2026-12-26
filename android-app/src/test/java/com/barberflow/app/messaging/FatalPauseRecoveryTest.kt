package com.barberflow.app.messaging

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Person
import android.content.Context
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FatalPauseRecoveryTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private lateinit var disk: BrokenDisk

    private fun posted(): Notification? = shadowOf(notifications).getNotification(RobotAlerts.NOTIFICATION_ID)

    private fun awaitUntil(timeoutMs: Long = 5_000L, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        return condition()
    }

    private fun sbn(id: Int, body: String, at: Long = System.currentTimeMillis()): StatusBarNotification {
        val self = Person.Builder().setName("Loja").setKey("self").build()
        val peer = Person.Builder().setName("Cliente $id").setKey("peer-$id").build()
        val style = Notification.MessagingStyle(self)
            .setGroupConversation(false)
            .addMessage(Notification.MessagingStyle.Message(body, at, peer))
        val notification = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId("chat-fatal-$id")
            .setStyle(style)
            .build()
        return StatusBarNotification(
            WHATSAPP_BUSINESS_PACKAGE,
            WHATSAPP_BUSINESS_PACKAGE,
            id,
            null,
            0,
            0,
            0,
            notification,
            Process.myUserHandle(),
            at,
        )
    }

    @Before
    fun setUp() {
        disk = BrokenDisk(prefs)
        disk.heal()
        prefs.edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        notifications.cancelAll()
        shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MessagingSettings(context).apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
        }
    }

    @After
    fun tearDown() {
        disk.heal()
        MessagingSettings(context).setListenerConnected(false)
        prefs.edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        notifications.cancelAll()
    }

    @Test(timeout = 30_000)
    fun `fatal pause commit failure raises alert best-effort, never crashes handlePosted, and recovers on reconnect`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            val handledAfterRecovery = CountDownLatch(1)
            val attempts = AtomicInteger(0)
            service.operationalAttemptHandler = { _ ->
                if (attempts.incrementAndGet() == 1) {
                    throw IllegalStateException("erro fatal simulado")
                }
                handledAfterRecovery.countDown()
                null
            }
            service.onListenerConnected()

            // Quebra o disco antes da falha fatal: commit() de pauseForSafety() vai falhar.
            disk.breakIt()
            service.onNotificationPosted(sbn(1, "primeira"))

            val alertDeadline = System.currentTimeMillis() + 5_000L
            while (posted() == null && System.currentTimeMillis() < alertDeadline) {
                Thread.sleep(10)
            }
            assertNotNull("alerta best-effort deve sair mesmo quando commit() falha", posted())
            assertEquals(RobotAlerts.TEXT_FALHAS, posted()!!.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())

            // Notificações subsequentes com o disco quebrado não podem derrubar a Main Thread.
            service.onNotificationPosted(sbn(2, "segunda"))
            service.onNotificationPosted(sbn(3, "terceira"))
            assertEquals("dispatcher travado não processa enquanto pausa não persistiu", 1, attempts.get())

            // Disco ainda quebrado: reconexão não aceita religar sem persistir a pausa.
            service.onListenerConnected()
            assertFalse(MessagingSettings(context).listenerConnected)

            // Disco volta: reconexão persiste a pausa no disco e libera fatalPauseFailed.
            disk.heal()
            service.onListenerConnected()
            val persistedDisk = sharedPrefsDiskText(prefs)
            assertEquals(true, diskBoolean(persistedDisk, "paused"))
            assertEquals(true, diskBoolean(persistedDisk, "op_safety_stopped"))
            assertTrue("reconexão concluída após gravar a pausa", MessagingSettings(context).listenerConnected)

            // Enquanto a dona não religar, o robô segue pausado.
            assertTrue(MessagingSettings(context).paused)

            // Aguarda o dispatcher encerrar o tratamento fatal (fatalHandled = true) antes de simular a dona religando.
            val fatalDeadline = System.currentTimeMillis() + 5_000L
            while (!service.operationalDispatcherFatalHandled && System.currentTimeMillis() < fatalDeadline) {
                Thread.sleep(10)
            }
            assertTrue(service.operationalDispatcherFatalHandled)

            // Ao religar, o dispatcher é recriado (não ficou preso em fatalPauseFailed para sempre).
            MessagingSettings(context).paused = false
            service.onNotificationPosted(sbn(4, "apos religar"))
            assertTrue("dispatcher deve voltar a processar após religar", handledAfterRecovery.await(5, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
        } finally {
            disk.heal()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `queue unavailable with failing commit does not crash Main Thread in a loop and persists once disk heals`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            service.closeOperationalDispatcherForTest()

            disk.breakIt()
            // Nenhuma dessas chamadas pode lançar IllegalStateException na Main Thread.
            service.onNotificationPosted(sbn(10, "msg 1"))
            service.onNotificationPosted(sbn(11, "msg 2"))

            assertNotNull("alerta best-effort deve ser levantado", posted())
            assertFalse("listener desconectado ao falhar persistência", MessagingSettings(context).listenerConnected)
            assertFalse("pausa ainda não chegou ao disco", diskBoolean(disk.diskText(), "paused") == true)

            disk.heal()
            service.onListenerConnected()
            val persistedDisk = sharedPrefsDiskText(prefs)
            assertEquals(true, diskBoolean(persistedDisk, "paused"))
            assertEquals(true, diskBoolean(persistedDisk, "op_safety_stopped"))
        } finally {
            disk.heal()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `fatal pause recovery via notification restores listenerConnected and activeInstance when service is live`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            val handledAfterRecovery = CountDownLatch(1)
            val attempts = AtomicInteger(0)
            service.operationalAttemptHandler = { _ ->
                if (attempts.incrementAndGet() == 1) {
                    throw IllegalStateException("erro fatal simulado")
                }
                handledAfterRecovery.countDown()
                null
            }
            service.onListenerConnected()

            disk.breakIt()
            service.onNotificationPosted(sbn(101, "falha"))
            assertTrue("dispatcher deve concluir tratamento fatal", awaitUntil { service.operationalDispatcherFatalHandled })
            assertFalse(MessagingSettings(context).listenerConnected)
            assertNull(WhatsAppNotificationService.activeInstance)
            assertFalse(WhatsAppNotificationService.isLiveListenerConnected())
            assertFalse(RobotWatchState(context).lastKnownConnected)

            // Disco volta e uma nova notificação chega sem rebind do SO (sem novo onListenerConnected).
            disk.heal()
            service.onNotificationPosted(sbn(102, "recupera"))
            assertTrue(
                "recuperação deve persistir pausa e concluir",
                awaitUntil { diskBoolean(sharedPrefsDiskText(prefs), "paused") == true && !service.isFatalPauseRecoveryInFlight },
            )
            val persistedDisk = sharedPrefsDiskText(prefs)
            assertEquals(true, diskBoolean(persistedDisk, "paused"))
            assertEquals(true, diskBoolean(persistedDisk, "op_safety_stopped"))
            assertTrue("pausa de segurança deve seguir ativa até a dona retomar", MessagingSettings(context).paused)
            assertTrue("serviço vivo e vinculado deve restaurar listenerConnected", MessagingSettings(context).listenerConnected)
            assertTrue("activeInstance deve voltar para o serviço vivo", WhatsAppNotificationService.activeInstance === service)
            assertTrue(WhatsAppNotificationService.isLiveListenerConnected())
            assertTrue(RobotWatchState(context).lastKnownConnected)

            // Ao despausar, o robô volta a processar sem precisar de rebind do SO.
            MessagingSettings(context).paused = false
            service.onNotificationPosted(sbn(103, "apos despausar"))
            assertTrue("dispatcher deve voltar a processar após recuperação e retomada", handledAfterRecovery.await(5, TimeUnit.SECONDS))
            assertEquals(2, attempts.get())
        } finally {
            disk.heal()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `fatal pause recovery does not restore listenerConnected or activeInstance after onListenerDisconnected`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            service.listenerAccessReader = { true }
            service.rebindRequester = {}
            service.operationalAttemptHandler = { throw IllegalStateException("erro fatal simulado") }
            service.onListenerConnected()

            disk.breakIt()
            service.onNotificationPosted(sbn(201, "falha"))
            assertTrue("dispatcher deve concluir tratamento fatal", awaitUntil { service.operationalDispatcherFatalHandled })

            val disconnectedMidRecovery = CountDownLatch(1)
            service.beforeRecoveryReconnect = {
                service.onListenerDisconnected()
                disconnectedMidRecovery.countDown()
            }
            disk.heal()
            service.onNotificationPosted(sbn(202, "recupera"))
            assertTrue("onListenerDisconnected deve ocorrer antes da restauração", disconnectedMidRecovery.await(5, TimeUnit.SECONDS))
            assertTrue("recuperação deve terminar", awaitUntil { !service.isFatalPauseRecoveryInFlight })

            val persistedDisk = sharedPrefsDiskText(prefs)
            assertEquals(true, diskBoolean(persistedDisk, "paused"))
            assertEquals(true, diskBoolean(persistedDisk, "op_safety_stopped"))
            assertFalse("não deve restaurar listenerConnected após onListenerDisconnected", MessagingSettings(context).listenerConnected)
            assertNull("não deve ressuscitar activeInstance após onListenerDisconnected", WhatsAppNotificationService.activeInstance)
            assertFalse(WhatsAppNotificationService.isLiveListenerConnected())
            assertFalse(RobotWatchState(context).lastKnownConnected)
        } finally {
            disk.heal()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `fatal pause recovery does not restore listenerConnected or activeInstance after onDestroy`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        var destroyed = false
        val release = CountDownLatch(1)
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            service.operationalAttemptHandler = { throw IllegalStateException("erro fatal simulado") }
            service.onListenerConnected()

            disk.breakIt()
            service.onNotificationPosted(sbn(301, "falha"))
            assertTrue("dispatcher deve concluir tratamento fatal", awaitUntil { service.operationalDispatcherFatalHandled })

            val entered = CountDownLatch(1)
            service.beforeRecoveryReconnect = {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            disk.heal()
            service.onNotificationPosted(sbn(302, "recupera"))
            assertTrue("recuperação deve pausar antes de restaurar conexão", entered.await(5, TimeUnit.SECONDS))

            controller.destroy()
            destroyed = true
            release.countDown()
            assertTrue("recuperação deve terminar após onDestroy", awaitUntil { !service.isFatalPauseRecoveryInFlight })

            val persistedDisk = sharedPrefsDiskText(prefs)
            assertEquals(true, diskBoolean(persistedDisk, "paused"))
            assertEquals(true, diskBoolean(persistedDisk, "op_safety_stopped"))
            assertFalse("não deve restaurar listenerConnected após onDestroy", MessagingSettings(context).listenerConnected)
            assertNull("não deve ressuscitar activeInstance após onDestroy", WhatsAppNotificationService.activeInstance)
            assertFalse(WhatsAppNotificationService.isLiveListenerConnected())
            assertFalse(RobotWatchState(context).lastKnownConnected)
        } finally {
            release.countDown()
            disk.heal()
            if (!destroyed) controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `rebind while disk is broken marks listener bound so notification recovery restores connection`() {
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            service.listenerAccessReader = { true }
            service.rebindRequester = {}
            service.operationalAttemptHandler = { throw IllegalStateException("erro fatal simulado") }
            service.onListenerConnected()

            disk.breakIt()
            service.onNotificationPosted(sbn(401, "falha"))
            assertTrue("dispatcher deve concluir tratamento fatal", awaitUntil { service.operationalDispatcherFatalHandled })
            assertFalse(MessagingSettings(context).listenerConnected)
            assertNull(WhatsAppNotificationService.activeInstance)

            // Desconecta (listenerBound = false) e reconecta com o disco ainda quebrado (tryRecoverFatalPause falha e retorna cedo).
            service.onListenerDisconnected()
            assertFalse(MessagingSettings(context).listenerConnected)
            assertNull(WhatsAppNotificationService.activeInstance)

            service.onListenerConnected()
            assertFalse("não deve marcar conectado enquanto pausa não persistiu no disco", MessagingSettings(context).listenerConnected)
            assertNull("não deve expor activeInstance enquanto pausa não persistiu", WhatsAppNotificationService.activeInstance)
            assertFalse(WhatsAppNotificationService.isLiveListenerConnected())
            assertFalse("pausa ainda não chegou ao disco", diskBoolean(disk.diskText(), "paused") == true)

            // Disco volta e uma notificação chega sem novo rebind do SO: deve persistir pausa e restaurar a conexão.
            disk.heal()
            service.onNotificationPosted(sbn(402, "recupera"))
            assertTrue(
                "recuperação deve persistir pausa e concluir",
                awaitUntil { diskBoolean(sharedPrefsDiskText(prefs), "paused") == true && !service.isFatalPauseRecoveryInFlight },
            )
            val persistedDisk = sharedPrefsDiskText(prefs)
            assertEquals(true, diskBoolean(persistedDisk, "paused"))
            assertEquals(true, diskBoolean(persistedDisk, "op_safety_stopped"))
            assertTrue("pausa de segurança deve seguir ativa até a dona retomar", MessagingSettings(context).paused)
            assertTrue("rebind anterior deve permitir restaurar listenerConnected", MessagingSettings(context).listenerConnected)
            assertTrue("activeInstance deve voltar para o serviço vinculado", WhatsAppNotificationService.activeInstance === service)
            assertTrue(WhatsAppNotificationService.isLiveListenerConnected())
            assertTrue(RobotWatchState(context).lastKnownConnected)
        } finally {
            disk.heal()
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `notification observation uses apply and remains immediately visible in memory`() {
        MessagingSettings(context).operationalEnabled = false
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.onNotificationPosted(sbn(20, "observacao"))
            assertTrue(
                MessagingSettings(context).lastNotificationObservation.contains("Comando reconhecido: não"),
            )
        } finally {
            controller.destroy()
        }
    }
}
