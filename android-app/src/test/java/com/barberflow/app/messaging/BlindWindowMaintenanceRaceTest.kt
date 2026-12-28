package com.barberflow.app.messaging

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.AppStartup
import com.barberflow.app.data.DataMaintenanceLock
import kotlinx.coroutines.runBlocking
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
import java.time.Duration
import java.time.Instant

/**
 * Corrida entre eventos do ouvinte do WhatsApp (`onListenerConnected` / `onNotificationPosted`) e uma
 * manutenção (`DataMaintenanceLock.withMaintenance` + `MaintenancePause`):
 * - Durante manutenção ativa, a janela de cegueira (`blindFrom`, `blindUntil`, `blindResumeAt`) não pode
 *   ser apagada e `lastAliveAt` não pode avançar.
 * - Se a manutenção falhar antes de gravar (`markDatabaseUntouched` + `undo`), a janela anterior segue intacta.
 * - Se a manutenção concluir com sucesso, o gancho continua limpando janela e aviso como antes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [OperationalPendingIntentShadow::class])
class BlindWindowMaintenanceRaceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val app: Application get() = context as Application
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val minute = 60_000L
    private val baseClock = Instant.parse("2026-12-26T14:00:00Z").toEpochMilli()
    private var clock = baseClock

    private val originalWatchdogClock = RobotWatchdog.clock
    private val originalWatchdogBackground = RobotWatchdog.background
    private val originalLicense = robotLicenseProvider
    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter
    private val originalBlindWindowBackground = BlindWindowNotice.background
    private val originalRebinder = AppStartup.listenerRebinder

    private fun watchState() = RobotWatchState(context, now = { clock })
    private fun settings() = MessagingSettings(context, now = { clock })

    private fun flushNotice() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
    }

    private fun otherAppSbn(id: Int = 42, postTime: Long = clock): StatusBarNotification {
        val notification = Notification.Builder(context, "other")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Outro app")
            .build()
        return StatusBarNotification(
            "com.example.other",
            "com.example.other",
            id,
            null,
            0,
            0,
            0,
            notification,
            Process.myUserHandle(),
            postTime,
        )
    }

    @Before
    fun setUp() {
        clock = baseClock
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_diary", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        BlindWindowNotice(context).clear()
        BlindWindowNotice.background = { it.run() }
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { false }
        KeepAlive.starter = { _, _ -> }
        robotLicenseProvider = { true }
        RobotWatchdog.background = { it.run() }
        RobotWatchdog.clock = { clock }
        AppStartup.listenerRebinder = { }
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        settings().apply {
            setListenerConnected(false)
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
    }

    @After
    fun tearDown() {
        RobotWatchdog.clock = originalWatchdogClock
        RobotWatchdog.background = originalWatchdogBackground
        robotLicenseProvider = originalLicense
        KeepAlive.enabled = originalKeepAliveEnabled
        KeepAlive.starter = originalKeepAliveStarter
        AppStartup.listenerRebinder = originalRebinder
        MessagingSettings(context).setListenerConnected(false)
        BlindWindowNotice(context).clear()
        BlindWindowNotice.background = originalBlindWindowBackground
        manager.deleteNotificationChannel(BlindWindowNotice.CHANNEL_ID)
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_diary", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `listener connect and notification posted during failed maintenance keep blind window and alive stamp intact`() = runBlocking {
        val t0 = baseClock
        val resumeAt = t0 + 10 * minute
        val mergedUntil = t0 + 20 * minute
        watchState().apply {
            blindFrom = t0
            blindUntil = mergedUntil
            blindResumeAt = resumeAt
            lastAliveAt = mergedUntil
        }

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { clock }
            service.activeNotificationsProvider = { emptyArray() }

            val robo = settings()
            var undoPause: (() -> Unit)? = null
            clock = mergedUntil + 5 * minute
            DataMaintenanceLock.withMaintenance {
                assertTrue(DataMaintenanceLock.isMaintenanceActive)
                undoPause = robo.pauseForMaintenance()
                assertTrue(robo.paused)

                // Chamada direta a recordListenerConnected não apaga a janela nem avança lastAliveAt.
                val heartbeat = recordListenerConnected(robo, watchState())
                assertFalse(heartbeat.opened)
                assertEquals(0L, heartbeat.at)
                assertEquals(t0, watchState().blindFrom)
                assertEquals(mergedUntil, watchState().blindUntil)
                assertEquals(resumeAt, watchState().blindResumeAt)
                assertEquals(mergedUntil, watchState().lastAliveAt)

                // Eventos reais do serviço durante manutenção também preservam tudo.
                service.onListenerConnected()
                service.onNotificationPosted(otherAppSbn(postTime = clock))
                assertEquals(t0, watchState().blindFrom)
                assertEquals(mergedUntil, watchState().blindUntil)
                assertEquals(resumeAt, watchState().blindResumeAt)
                assertEquals(mergedUntil, watchState().lastAliveAt)

                // Simula falha antes de gravar no banco.
                DataMaintenanceLock.markDatabaseUntouched()
                undoPause?.invoke()
            }

            assertFalse(DataMaintenanceLock.isMaintenanceActive)
            assertFalse(robo.paused)
            assertEquals("janela de cegueira segue intacta após falha", t0, watchState().blindFrom)
            assertEquals("blindUntil segue intacto após falha", mergedUntil, watchState().blindUntil)
            assertEquals("blindResumeAt segue intacto após falha", resumeAt, watchState().blindResumeAt)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `notification posted during maintenance never clears an expired blind window or advances zero lastAliveAt`() = runBlocking {
        val t0 = baseClock
        val until = t0 + 5 * minute
        watchState().apply {
            blindFrom = t0
            blindUntil = until
            blindResumeAt = until
            lastAliveAt = 0L
        }

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { clock }
            service.activeNotificationsProvider = { emptyArray() }

            // Relógio bem depois de expirar a janela (90 min): fora da manutenção limparia e gravaria lastAliveAt.
            clock = until + 90 * minute
            DataMaintenanceLock.withMaintenance {
                service.onNotificationPosted(otherAppSbn(postTime = clock))
                service.onListenerConnected()
                assertEquals(t0, watchState().blindFrom)
                assertEquals(until, watchState().blindUntil)
                assertEquals(until, watchState().blindResumeAt)
                assertEquals("lastAliveAt zerado não pode avançar durante manutenção", 0L, watchState().lastAliveAt)
                DataMaintenanceLock.markDatabaseUntouched()
            }

            assertEquals(t0, watchState().blindFrom)
            assertEquals(until, watchState().blindUntil)
            assertEquals(0L, watchState().lastAliveAt)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `successful maintenance still clears blind window and notice and subsequent reconnect works normally`() = runBlocking {
        val t0 = baseClock
        val until = t0 + 10 * minute
        val chatAna = "wa:" + "a".repeat(64)
        watchState().apply {
            blindFrom = t0
            blindUntil = until
            blindResumeAt = until
            lastAliveAt = until
        }
        assertTrue(BlindWindowNotice(context).record(t0, chatAna, "Ana"))
        flushNotice()
        assertNotNull(shadowOf(manager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { clock }
            service.activeNotificationsProvider = { emptyArray() }

            clock = until + 5 * minute
            DataMaintenanceLock.withMaintenance {
                // Mesmo se o ouvinte reconectar no meio, a manutenção que conclui zera tudo ao sair.
                service.onListenerConnected()
                assertEquals(t0, watchState().blindFrom)
                assertEquals(until, watchState().blindUntil)
                // Sem markDatabaseUntouched() -> saída bem-sucedida dispara maintenanceResetHook.
            }

            flushNotice()
            assertEquals(0L, watchState().blindFrom)
            assertEquals(0L, watchState().blindUntil)
            assertEquals(0L, watchState().blindResumeAt)
            assertNull(shadowOf(manager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

            // Depois que a manutenção termina, reconexão volta a gravar sinal de vida normalmente.
            val afterMaintenance = until + 15 * minute
            clock = afterMaintenance
            service.onListenerConnected()
            assertEquals(afterMaintenance, watchState().lastAliveAt)
            assertEquals("nova queda após saída reabre janela normalmente", until, watchState().blindFrom)
            assertEquals(afterMaintenance, watchState().blindUntil)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `watchdog run during maintenance never advances lastAliveAt or clears expired blind window`() = runBlocking {
        val t0 = baseClock
        val until = t0 + 5 * minute
        watchState().apply {
            blindFrom = t0
            blindUntil = until
            blindResumeAt = until
            lastAliveAt = 0L
        }

        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.clock = { clock }
            service.activeNotificationsProvider = { emptyArray() }
            clock = until + 90 * minute
            RobotWatchdog.clock = { clock }

            DataMaintenanceLock.withMaintenance {
                service.onListenerConnected()
                assertTrue(WhatsAppNotificationService.isLiveListenerConnected())
                RobotWatchdog.run(
                    context = context,
                    countsAsRound = false,
                    deadlineElapsedMs = SystemClock.elapsedRealtime() - 1L,
                )
                assertEquals(t0, watchState().blindFrom)
                assertEquals(until, watchState().blindUntil)
                assertEquals(until, watchState().blindResumeAt)
                assertEquals("watchdog não pode gravar sinal de vida durante manutenção", 0L, watchState().lastAliveAt)
                DataMaintenanceLock.markDatabaseUntouched()
            }

            assertEquals(t0, watchState().blindFrom)
            assertEquals(until, watchState().blindUntil)
            assertEquals(until, watchState().blindResumeAt)
            assertEquals(0L, watchState().lastAliveAt)
        } finally {
            controller.destroy()
            RobotWatchdog.cancel(context)
        }
    }
}
