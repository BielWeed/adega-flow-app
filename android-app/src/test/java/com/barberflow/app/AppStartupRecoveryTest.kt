package com.barberflow.app

import android.content.ComponentName
import android.content.Context
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.messaging.KeepAlive
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.RobotWatchdog
import com.barberflow.app.messaging.WhatsAppNotificationService
import com.barberflow.app.messaging.robotLicenseProvider
import com.barberflow.app.ui.FreshSandboxRunner
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class AppStartupRecoveryTest {

    private fun idleMain() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        }
    }

    @Test
    fun `recover skips healthy listener and rebindListenerIfDisconnected requires disconnected with permission`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = MessagingSettings(context)
        val previousRebinder = AppStartup.listenerRebinder
        val calls = AtomicInteger(0)
        try {
            AppStartup.listenerRebinder = { calls.incrementAndGet() }

            // Ouvinte saudável: recover nunca alterna nem chama rebindListener.
            settings.setListenerConnected(true)
            AppStartup.recover(context)
            assertEquals(0, calls.get())

            // Ouvinte desconectado: recover aciona rebindListener.
            settings.setListenerConnected(false)
            AppStartup.recover(context)
            assertEquals(1, calls.get())

            // ON_RESUME helper: só religa quando !listenerConnected && permissão concedida.
            Settings.Secure.putString(
                context.contentResolver,
                "enabled_notification_listeners",
                "${context.packageName}/.messaging.WhatsAppNotificationService",
            )
            assertTrue(AppStartup.rebindListenerIfDisconnected(context))
            assertEquals(2, calls.get())

            settings.setListenerConnected(true)
            assertFalse(AppStartup.rebindListenerIfDisconnected(context))
            assertEquals(2, calls.get())

            settings.setListenerConnected(false)
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
            assertFalse(AppStartup.rebindListenerIfDisconnected(context))
            assertEquals(2, calls.get())
        } finally {
            AppStartup.listenerRebinder = previousRebinder
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
            settings.setListenerConnected(false)
        }
    }

    @Test
    fun `performRebindListener does not toggle the secure setting when the listener connected in the meantime`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = MessagingSettings(context)
        shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        val component = "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService"
        val before = "$component:outro.pacote/outro.Classe"
        try {
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", before)
            settings.setListenerConnected(true) // o Android religou entre a conferência e o religamento
            AppStartup.performRebindListener(context)
            assertEquals("ouvinte saudável: a configuração não pode ser mexida", before, Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners"))

            settings.setListenerConnected(false)
            AppStartup.performRebindListener(context)
            assertEquals("desconectado: a alternância acontece (o próprio sai e volta no fim)", "outro.pacote/outro.Classe:$component", Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners"))
        } finally {
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
            settings.setListenerConnected(false)
        }
    }

    @Test
    fun `performRebindListener skips WRITE_SECURE_SETTINGS toggle in play distribution`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = MessagingSettings(context)
        val previousPlay = AppStartup.playDistribution
        shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        val component = "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService"
        val before = "$component:outro.pacote/outro.Classe"
        try {
            AppStartup.playDistribution = { true }
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", before)
            settings.setListenerConnected(false)

            AppStartup.performRebindListener(context)

            assertEquals(
                "na distribuição Play não tenta alternar WRITE_SECURE_SETTINGS",
                before,
                Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners"),
            )
        } finally {
            AppStartup.playDistribution = previousPlay
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
            settings.setListenerConnected(false)
        }
    }

    @Test
    fun `returning to the foreground re-arms the watchdog and asks for the keep-alive again`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = MessagingSettings(context)
        val previousRebinder = AppStartup.listenerRebinder
        val previousEnabled = KeepAlive.enabled
        val previousStarter = KeepAlive.starter
        val previousLicense = robotLicenseProvider
        val starts = java.util.concurrent.CopyOnWriteArrayList<android.content.Intent>()
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        try {
            AppStartup.listenerRebinder = { }
            KeepAlive.enabled = { true }
            KeepAlive.starter = { _, intent -> starts += intent }
            robotLicenseProvider = { true }
            settings.operationalEnabled = true
            settings.paused = false
            Settings.Secure.putString(
                context.contentResolver,
                "enabled_notification_listeners",
                "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
            )
            settings.setListenerConnected(true)
            controller.setup()
            idleMain()
            Thread.sleep(200)
            idleMain()

            // Uma abertura anterior já tinha feito tudo isto; aqui o Android matou o serviço e o alarme sumiu.
            RobotWatchdog.cancel(context)
            KeepAlive.resetPendingForTest()
            starts.clear()
            controller.pause()
            idleMain()
            controller.resume()
            idleMain()

            fun alarms() = shadowOf(context.getSystemService(android.app.AlarmManager::class.java)).scheduledAlarms
            val deadline = System.currentTimeMillis() + 5_000L
            while ((alarms().isEmpty() || starts.isEmpty()) && System.currentTimeMillis() < deadline) {
                Thread.sleep(25)
                idleMain()
            }
            assertEquals("voltar ao app arma o vigia de novo", 1, alarms().size)
            assertTrue("e pede o modo robô ligado de novo", starts.isNotEmpty())
        } finally {
            runCatching { controller.pause().stop().destroy() }
            AppStartup.listenerRebinder = previousRebinder
            KeepAlive.enabled = previousEnabled
            KeepAlive.starter = previousStarter
            robotLicenseProvider = previousLicense
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
            settings.setListenerConnected(false)
        }
    }

    @Test
    fun `MainActivity rotation keeps healthy listener untouched and ON_RESUME rebinds only when disconnected with permission`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = MessagingSettings(context)
        val previousRebinder = AppStartup.listenerRebinder
        val calls = AtomicInteger(0)
        val latch = AtomicReference<CountDownLatch?>(null)
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        try {
            AppStartup.listenerRebinder = {
                calls.incrementAndGet()
                latch.get()?.countDown()
            }
            Settings.Secure.putString(
                context.contentResolver,
                "enabled_notification_listeners",
                "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
            )
            settings.setListenerConnected(true)

            controller.setup()
            idleMain()
            Thread.sleep(100)
            idleMain()
            assertEquals("abertura com ouvinte saudável não deve chamar rebindListener", 0, calls.get())

            // Girar a tela com o robô saudável não pode derrubar nem alternar o ouvinte.
            controller.recreate()
            idleMain()
            Thread.sleep(100)
            idleMain()
            assertEquals("rotação com ouvinte saudável não deve chamar rebindListener", 0, calls.get())

            // Voltar ao primeiro plano com o ouvinte ainda conectado não chama rebindListener.
            controller.pause()
            idleMain()
            controller.resume()
            idleMain()
            Thread.sleep(100)
            idleMain()
            assertEquals(0, calls.get())

            // Voltar ao primeiro plano com !listenerConnected e permissão concedida chama rebindListener.
            controller.pause()
            idleMain()
            settings.setListenerConnected(false)
            val resumeLatch = CountDownLatch(1)
            latch.set(resumeLatch)
            controller.resume()
            idleMain()
            assertTrue(
                "voltar ao primeiro plano com ouvinte desconectado e permissão concedida deve chamar rebindListener",
                resumeLatch.await(5, TimeUnit.SECONDS),
            )
            assertEquals(1, calls.get())

            // Sem permissão concedida, voltar ao primeiro plano não chama rebindListener.
            latch.set(null)
            controller.pause()
            idleMain()
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
            controller.resume()
            idleMain()
            Thread.sleep(100)
            idleMain()
            assertEquals(1, calls.get())
        } finally {
            runCatching { controller.pause().stop().destroy() }
            AppStartup.listenerRebinder = previousRebinder
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
            settings.setListenerConnected(false)
        }
    }

    @Test(timeout = 30_000)
    fun `performRebindListener rolls back secure setting when re-add fails and skips re-add when removal returns false`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val settings = MessagingSettings(context)
        val previousRequester = AppStartup.requestRebindRequester
        val previousPlay = AppStartup.playDistribution
        val previousWriter = AppStartup.secureSettingWriter
        shadowOf(context as android.app.Application).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS)
        val component = ComponentName(context, WhatsAppNotificationService::class.java).flattenToString()
        val before = "$component:outro.pacote/outro.Classe"
        val without = "outro.pacote/outro.Classe"
        val withSelf = "outro.pacote/outro.Classe:$component"
        val writes = mutableListOf<String>()
        try {
            AppStartup.playDistribution = { false }
            AppStartup.requestRebindRequester = { }
            settings.setListenerConnected(false)
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", before)

            // 1) 1º putString(without) retorna true, 2º putString(withSelf) lança IllegalStateException -> rollback regrava current.
            writes.clear()
            ShadowLog.clear()
            AppStartup.secureSettingWriter = { _, _, value ->
                writes += value
                if (writes.size == 2) throw IllegalStateException("secret-readd-pii")
                true
            }
            AppStartup.performRebindListener(context)
            assertEquals(listOf(without, withSelf, before), writes)
            val readdWarnings = ShadowLog.getLogsForTag("AppStartup")
                .filter { it.type == Log.WARN }
                .mapNotNull { it.msg }
            assertTrue("esperava aviso de re-adição; logs=$readdWarnings", readdWarnings.contains("re-adição do listener falhou: IllegalStateException"))
            assertTrue("log não pode vazar PII", readdWarnings.none { it.contains("secret-readd-pii") })

            // 2) 1º putString(without) retorna true, 2º putString(withSelf) retorna false -> rollback regrava current.
            writes.clear()
            AppStartup.secureSettingWriter = { _, _, value ->
                writes += value
                writes.size != 2
            }
            AppStartup.performRebindListener(context)
            assertEquals(listOf(without, withSelf, before), writes)

            // 3) 1º putString(without) retorna false -> 2º putString não é chamado.
            writes.clear()
            AppStartup.secureSettingWriter = { _, _, value ->
                writes += value
                false
            }
            AppStartup.performRebindListener(context)
            assertEquals(listOf(without), writes)

            // 4) Falha no rollback registra apenas simpleName sem PII e não derruba.
            writes.clear()
            ShadowLog.clear()
            AppStartup.secureSettingWriter = { _, _, value ->
                writes += value
                when (writes.size) {
                    2 -> throw IllegalStateException("secret-readd-pii")
                    3 -> throw IllegalStateException("secret-rollback-pii")
                    else -> true
                }
            }
            AppStartup.performRebindListener(context)
            assertEquals(listOf(without, withSelf, before), writes)
            val rollbackWarnings = ShadowLog.getLogsForTag("AppStartup")
                .filter { it.type == Log.WARN }
                .mapNotNull { it.msg }
            assertTrue(
                "esperava aviso de rollback; logs=$rollbackWarnings",
                rollbackWarnings.contains("rollback do listener falhou: IllegalStateException"),
            )
            assertTrue("log não pode vazar PII", rollbackWarnings.none { it.contains("secret-rollback-pii") })

            // 5) CancellationException na re-adição tenta rollback e relança a exceção original.
            writes.clear()
            AppStartup.secureSettingWriter = { _, _, value ->
                writes += value
                if (writes.size == 2) throw CancellationException("cancel-readd")
                true
            }
            val readdCancel = runCatching { AppStartup.performRebindListener(context) }.exceptionOrNull()
            assertTrue("CancellationException na re-adição deve ser relançada; veio $readdCancel", readdCancel is CancellationException)
            assertEquals(listOf(without, withSelf, before), writes)

            // 6) CancellationException no rollback quando re-adição já cancelou preserva a primeira como principal e a do rollback como suppressed.
            writes.clear()
            val firstCancel = CancellationException("cancel-readd-first")
            val rollbackCancel = CancellationException("cancel-rollback-second")
            AppStartup.secureSettingWriter = { _, _, value ->
                writes += value
                when (writes.size) {
                    2 -> throw firstCancel
                    3 -> throw rollbackCancel
                    else -> true
                }
            }
            val bothCancel = runCatching { AppStartup.performRebindListener(context) }.exceptionOrNull()
            assertTrue("esperava primeira CancellationException; veio $bothCancel", bothCancel === firstCancel)
            assertTrue(
                "CancellationException do rollback deve ir para suppressed",
                bothCancel?.suppressed?.contains(rollbackCancel) == true,
            )

            // 7) CancellationException na remoção é relançada imediatamente sem re-adição.
            writes.clear()
            AppStartup.secureSettingWriter = { _, _, value ->
                writes += value
                throw CancellationException("cancel-remove")
            }
            val removeCancel = runCatching { AppStartup.performRebindListener(context) }.exceptionOrNull()
            assertTrue("CancellationException na remoção deve ser relançada; veio $removeCancel", removeCancel is CancellationException)
            assertEquals(listOf(without), writes)
        } finally {
            ShadowLog.clear()
            AppStartup.secureSettingWriter = previousWriter
            AppStartup.requestRebindRequester = previousRequester
            AppStartup.playDistribution = previousPlay
            Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", "")
            settings.setListenerConnected(false)
        }
    }
}
