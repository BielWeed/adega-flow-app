package com.barberflow.app.messaging

import android.app.Notification
import android.app.Person
import android.os.Process
import android.service.notification.StatusBarNotification
import com.barberflow.app.data.DataMaintenanceLock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Condições reais de aparelho no serviço de notificações (r6): reconexão rápida com destruição da instância
 * anterior (J4) e limpeza do estado em memória do dispatcher ao restaurar/apagar dados (I1).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class RealPhoneServiceR6Test {
    private val context get() = RuntimeEnvironment.getApplication()

    // ---------- J4: reconexão rápida entre duas instâncias do serviço ----------

    @Test(timeout = 30_000)
    fun `J4 - instance A connects, instance B connects, A is destroyed keeps listenerConnected true`() {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controllerA = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val controllerB = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        var destroyedA = false
        var destroyedB = false
        try {
            val serviceA = controllerA.get().apply { activeNotificationsProvider = { emptyArray() } }
            val serviceB = controllerB.get().apply { activeNotificationsProvider = { emptyArray() } }

            serviceA.onListenerConnected()
            assertTrue(settings.listenerConnected)

            serviceB.onListenerConnected()
            assertTrue(settings.listenerConnected)

            destroyedA = true
            controllerA.destroy()
            assertTrue(
                "onDestroy da instância anterior não pode derrubar listenerConnected da instância atual",
                settings.listenerConnected,
            )

            destroyedB = true
            controllerB.destroy()
            assertFalse(
                "onDestroy da instância atual deve marcar listenerConnected como false",
                settings.listenerConnected,
            )
        } finally {
            if (!destroyedA) controllerA.destroy()
            if (!destroyedB) controllerB.destroy()
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test(timeout = 30_000)
    fun `J4 - stale onListenerDisconnected on old instance does not clear listenerConnected or request rebind`() {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controllerA = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val controllerB = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        var destroyedA = false
        var destroyedB = false
        try {
            val serviceA = controllerA.get().apply { activeNotificationsProvider = { emptyArray() } }
            val serviceB = controllerB.get().apply { activeNotificationsProvider = { emptyArray() } }
            var rebinds = 0
            serviceA.rebindRequester = { rebinds++ }
            serviceA.listenerAccessReader = { true }

            serviceA.onListenerConnected()
            serviceB.onListenerConnected()
            settings.diagnostic("Conectado")

            serviceA.onListenerDisconnected()

            assertTrue(settings.listenerConnected)
            assertEquals(0, rebinds)
            assertEquals("Conectado", settings.lastDiagnostic)
        } finally {
            if (!destroyedA) {
                destroyedA = true
                controllerA.destroy()
            }
            if (!destroyedB) {
                destroyedB = true
                controllerB.destroy()
            }
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test(timeout = 30_000)
    fun `J4 - destroying an instance that never connected while another is connected keeps listenerConnected true`() {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val active = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val never = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        var activeDestroyed = false
        try {
            active.get().apply { activeNotificationsProvider = { emptyArray() } }.onListenerConnected()
            assertTrue(settings.listenerConnected)

            never.destroy()
            assertTrue("instância que nunca conectou não derruba a marca da ativa", settings.listenerConnected)

            activeDestroyed = true
            active.destroy()
            assertFalse(settings.listenerConnected)
        } finally {
            if (!activeDestroyed) active.destroy()
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test(timeout = 30_000)
    fun `J4 - after the only active instance is destroyed a new instance connecting turns listenerConnected back on`() {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val first = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val second = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        var firstDestroyed = false
        var secondDestroyed = false
        try {
            first.get().apply { activeNotificationsProvider = { emptyArray() } }.onListenerConnected()
            firstDestroyed = true
            first.destroy()
            assertFalse(settings.listenerConnected)

            second.get().apply { activeNotificationsProvider = { emptyArray() } }.onListenerConnected()
            assertTrue("a instância nova liga o robô de novo", settings.listenerConnected)
            secondDestroyed = true
            second.destroy()
            assertFalse(settings.listenerConnected)
        } finally {
            if (!firstDestroyed) first.destroy()
            if (!secondDestroyed) second.destroy()
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    // ---------- I1: limpeza da memória do dispatcher ao restaurar/apagar dados ----------

    @Test(timeout = 30_000)
    fun `I1 - dispatcher resetState forgets own events in memory and clears waiting receipts and retries`() = runBlocking {
        val fakeClock = AtomicLong(5_000_000L)
        val chatA = "wa:" + "1".repeat(64)
        val chatB = "wa:" + "2".repeat(64)
        val taken = Channel<QueuedOperationalWork>(Channel.UNLIMITED)
        val retryScheduled = CompletableDeferred<Unit>()
        val retried = AtomicBoolean(false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dispatcher = OperationalEventDispatcher(
            scope = scope,
            now = { fakeClock.get() },
            processAttempt = { work ->
                taken.send(work)
                if (work.batch.identityHash == chatB && work.attempt == 0) {
                    retryScheduled.complete(Unit)
                    RetryDirective(fakeClock.get() + 400L)
                } else {
                    if (work.batch.identityHash == chatB && work.attempt > 0) retried.set(true)
                    null
                }
            },
        )
        try {
            val m1 = OperationalEvent("i1-m1", "oi", fakeClock.get(), own = false)
            val echo = OperationalEvent("i1-echo", "Olá! Como posso ajudar?", fakeClock.get() + 5, own = true)
            dispatcher.enqueue(
                OperationalBatch(chatA, OperationalIdentitySource.SHORTCUT, "Cliente", listOf(m1, echo)),
                "k-a1",
            )
            withTimeout(10_000) { taken.receive() }

            dispatcher.enqueue(
                OperationalBatch(
                    chatB,
                    OperationalIdentitySource.SHORTCUT,
                    "Outro",
                    listOf(OperationalEvent("i1-b1", "oi", fakeClock.get(), own = false)),
                ),
                "k-b1",
            )
            withTimeout(10_000) { taken.receive() }
            withTimeout(10_000) { retryScheduled.await() }
            delay(50)
            assertTrue(dispatcher.trackedReceipts > 0)

            dispatcher.resetState()

            assertEquals(0, dispatcher.pendingConversations)
            assertEquals(0, dispatcher.trackedReceipts)

            delay(500)
            assertFalse("retry pendente de antes do reset não pode voltar para a fila", retried.get())

            fakeClock.addAndGet(60_000L)
            val m2 = OperationalEvent("i1-m2", "quero pedir", fakeClock.get(), own = false)
            assertTrue(
                dispatcher.enqueue(
                    OperationalBatch(chatA, OperationalIdentitySource.SHORTCUT, "Cliente", listOf(m2)),
                    "k-a2",
                ),
            )
            val nextWork = withTimeout(10_000) { taken.receive() }
            assertEquals(chatA, nextWork.batch.identityHash)
            assertEquals(listOf(m2), nextWork.batch.events)
            assertTrue(
                "novo lote após reset não pode carregar evento próprio antigo: ${nextWork.carriedOwnEvents}",
                nextWork.carriedOwnEvents.isEmpty(),
            )
        } finally {
            dispatcher.stopAndJoin()
            scope.cancel()
        }
    }

    @Test(timeout = 30_000)
    fun `I1 - DataMaintenanceLock withMaintenance resets live service dispatcher ownMemory`() = runBlocking {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            val handled = Channel<QueuedOperationalWork>(Channel.UNLIMITED)
            service.operationalAttemptHandler = { work ->
                handled.send(work)
                null
            }
            service.onListenerConnected()

            val now = System.currentTimeMillis()
            val self = Person.Builder().setName("Loja").setKey("self").build()
            val peer = Person.Builder().setName("Cliente").setKey("peer-1").build()
            val sbnWithOwn = StatusBarNotification(
                "com.whatsapp.w4b",
                "com.whatsapp.w4b",
                1,
                null,
                0,
                0,
                0,
                Notification.Builder(context, "test")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setShortcutId("chat-restore-1")
                    .setStyle(
                        Notification.MessagingStyle(self)
                            .setGroupConversation(false)
                            .addMessage(Notification.MessagingStyle.Message("oi", now - 2_000L, peer))
                            .addMessage(Notification.MessagingStyle.Message("Resposta do robô", now - 1_000L, self)),
                    )
                    .build(),
                Process.myUserHandle(),
                now - 1_000L,
            )
            service.onNotificationPosted(sbnWithOwn)
            val first = withTimeout(10_000) { handled.receive() }
            assertTrue(first.batch.events.any { it.own })
            delay(50)

            DataMaintenanceLock.withMaintenance { }

            val sbnAfterRestore = StatusBarNotification(
                "com.whatsapp.w4b",
                "com.whatsapp.w4b",
                1,
                null,
                0,
                0,
                0,
                Notification.Builder(context, "test")
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setShortcutId("chat-restore-1")
                    .setStyle(
                        Notification.MessagingStyle(self)
                            .setGroupConversation(false)
                            .addMessage(Notification.MessagingStyle.Message("quero pedir", now, peer)),
                    )
                    .build(),
                Process.myUserHandle(),
                now,
            )
            service.onNotificationPosted(sbnAfterRestore)
            val second = withTimeout(10_000) { handled.receive() }
            assertEquals(first.batch.identityHash, second.batch.identityHash)
            assertTrue(
                "manutenção de dados deve limpar ownMemory do serviço vivo: ${second.carriedOwnEvents}",
                second.carriedOwnEvents.isEmpty(),
            )
        } finally {
            controller.destroy()
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test(timeout = 30_000)
    fun `I1 - stopping the robot extras after erase or restore notifies the maintenance hooks once more`() {
        var resets = 0
        val hook: () -> Unit = { resets++ }
        DataMaintenanceLock.addMaintenanceHook(hook)
        try {
            stopRobotExtras(context)
            assertEquals("depois de limpar as preferências, o robô esquece a memória outra vez", 1, resets)
        } finally {
            DataMaintenanceLock.removeMaintenanceHook(hook)
        }
        stopRobotExtras(context)
        assertEquals("gancho removido não é chamado", 1, resets)
    }
}
