package com.barberflow.app.messaging

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import java.time.ZoneId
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Onda 4 (0.4.50), portado do Salão 0.5.100/0.5.101 (`5eb0fdf7d`, `c0057f8ed`):
 * 1) `alertStillApplies(FALHAS)` lê [MessagingSettings.stoppedForSafety] e não a pausa crua: pausa da dona depois das
 *    3 falhas (ou de uma parada fatal) não pode mais tocar o aviso de falhas;
 * 2) `claim()` roda sob `operationalLock` e respeita a folga de recuo do relógio (`CLOCK_BACK_SLACK_MS` = 10 min).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AlertFalhasSafety0450Test {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val prefs get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val watchPrefs get() = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)
    private val zone = ZoneId.of("America/Sao_Paulo")
    private var clock = 1_700_000_000_000L

    private fun settings() = MessagingSettings(context, now = { clock })
    private fun alerts() = RobotAlerts(context, now = { clock }, zone = { zone })
    private fun posted(): Notification? = shadowOf(manager).getNotification(RobotAlerts.NOTIFICATION_ID)
    private fun Notification.bigText(): String = extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
    private fun digest(value: String): String = NotificationParser.digest(value)

    @Before fun reset() {
        prefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        RobotAlerts.resetBootAlertClearedForTest()
        settings().apply {
            setListenerConnected(true)
            operationalEnabled = true
            paused = false
        }
        shadowOf(manager).setNotificationsEnabled(true)
    }

    @After fun cleanup() {
        RobotAlerts(context).clear()
        RobotAlerts.resetBootAlertClearedForTest()
        settings().setListenerConnected(false)
        prefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
    }

    // ---------- FALHAS lê stoppedForSafety() ----------

    @Test(timeout = 30_000) fun `owner pause after three failures stops the FALHAS alert`() {
        val settings = settings()
        repeat(3) { settings.recordOperationalResult(SendResult.Failed("erro")) }
        assertTrue(settings.stoppedForSafety())
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))
        val pending = requireNotNull(settings.takeAlertSignal())
        assertEquals(AlertSignal.Failures, pending)

        settings.setPausedByOwner(context, true) // a dona pausou ANTES do aviso sair

        assertFalse(settings.stoppedForSafety())
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))
        alerts().deliverSignal(settings, pending)
        assertFalse(alerts().raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        assertNull(posted())
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test(timeout = 30_000) fun `plain paused setter after three failures also stops the FALHAS alert`() {
        val settings = settings()
        repeat(3) { settings.recordOperationalResult(SendResult.Failed("erro")) }
        assertTrue(settings.stoppedForSafety())
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))

        settings.paused = true

        assertFalse(settings.stoppedForSafety())
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))
        assertFalse(alerts().raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        assertNull(posted())
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test(timeout = 30_000) fun `owner pause after a fatal safety stop stops the FALHAS alert`() {
        val settings = settings()
        assertTrue(settings.pauseForSafety())
        assertTrue(settings.stoppedForSafety())
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))

        settings.setPausedByOwner(context, true)

        assertFalse(settings.stoppedForSafety())
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))
        assertFalse(alerts().raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        assertNull(posted())
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test(timeout = 30_000) fun `plain paused setter after a fatal safety stop also stops the FALHAS alert`() {
        val settings = settings()
        assertTrue(settings.pauseForSafety())
        assertTrue(settings.stoppedForSafety())
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))

        settings.paused = true

        assertFalse(settings.stoppedForSafety())
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))
        assertFalse(alerts().raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        assertNull(posted())
        assertNull(RobotWatchState(context).activeAlertKind)
    }

    @Test(timeout = 30_000) fun `default pause and owner pause never raise FALHAS`() {
        val settings = settings()
        settings.operationalEnabled = true // volta ao estado pausado por padrão (sem parada de segurança)
        assertTrue("a leitura crua de paused seria true aqui", prefs.getBoolean("paused", false))
        assertFalse(settings.stoppedForSafety())
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))
        assertFalse(alerts().raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        assertNull(posted())

        settings.paused = false
        settings.paused = true // pausa pura da dona, sem falha nem parada de segurança
        assertFalse(settings.stoppedForSafety())
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))
        assertFalse(alerts().raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        assertNull(posted())
    }

    @Test(timeout = 30_000) fun `hourly limit pause is not a safety stop and does not validate FALHAS`() {
        val settings = settings()
        settings.pauseForGlobalHourlyLimit()

        assertTrue(settings.pausedOnlyForHourlyLimit())
        assertFalse(settings.stoppedForSafety())
        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))
        assertFalse(alerts().raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        assertNull(posted())
    }

    @Test(timeout = 30_000) fun `operational disabled never validates FALHAS even when stopped for safety`() {
        val settings = settings()
        repeat(3) { settings.recordOperationalResult(SendResult.Failed("erro")) }
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))

        check(prefs.edit().putBoolean("operational", false).commit())

        assertFalse(settings.alertStillApplies(RobotAlertKind.FALHAS))
    }

    @Test(timeout = 30_000) fun `three failures keep FALHAS valid and the alert is raised with the approved text`() {
        val settings = settings()
        repeat(3) { settings.recordOperationalResult(SendResult.Failed("erro")) }

        assertTrue(settings.stoppedForSafety())
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))
        alerts().drain(settings)
        assertEquals(RobotAlerts.TEXT_FALHAS, requireNotNull(posted()).bigText())
        assertEquals(RobotAlertKind.FALHAS.name, RobotWatchState(context).activeAlertKind)
    }

    @Test(timeout = 30_000) fun `pauseForSafety keeps FALHAS valid and the alert is raised`() {
        val settings = settings()
        assertTrue(settings.pauseForSafety())

        assertTrue(settings.stoppedForSafety())
        assertTrue(settings.alertStillApplies(RobotAlertKind.FALHAS))
        assertTrue(alerts().raise(RobotAlertKind.FALHAS) { settings.alertStillApplies(RobotAlertKind.FALHAS) })
        val raised = posted()
        assertNotNull(raised)
        assertEquals(RobotAlerts.TEXT_FALHAS, raised?.bigText())
        assertEquals(RobotAlertKind.FALHAS.name, RobotWatchState(context).activeAlertKind)
    }

    // ---------- claim(): folga de recuo do relógio ----------

    @Test(timeout = 30_000) fun `claim recovers and prunes future entries when the clock goes back beyond the slack`() {
        val settings = settings()
        val now = 10_000L
        val ahead = now + 1_000_000L // > CLOCK_BACK_SLACK_MS (10 min)
        val futureEvent = IncomingMessage("ev-future", "chat-1", "Cliente", "teste", ahead)
        assertTrue(settings.claim(futureEvent, ahead))
        val futureEventKey = "event_${digest("ev-future")}"
        val chatKey = "chat_${digest("chat-1")}"
        assertTrue(prefs.contains(futureEventKey))
        assertEquals(ahead, prefs.getLong(chatKey, -1L))

        // Antes da poda por um evento novo, o mesmo eventKey segue barrado.
        assertFalse(settings.claim(futureEvent.copy(timestamp = now), now))

        // Recuo maior que a folga: o evento novo destrava o cooldown e poda as chaves do futuro.
        assertTrue(settings.claim(IncomingMessage("ev-now", "chat-1", "Cliente", "teste", now), now))
        assertFalse("chave do futuro deve ser podada após recuo grande do relógio", prefs.contains(futureEventKey))
        assertEquals(now, prefs.getLong("event_${digest("ev-now")}", -1L))
        assertEquals(now, prefs.getLong(chatKey, -1L))

        // O cooldown normal de 60 s volta a valer depois do ajuste.
        assertFalse(settings.claim(IncomingMessage("ev-cooldown", "chat-1", "Cliente", "teste", now + 1_000L), now + 1_000L))
        assertTrue(settings.claim(IncomingMessage("ev-after", "chat-1", "Cliente", "teste", now + 60_000L), now + 60_000L))
    }

    @Test(timeout = 30_000) fun `claim keeps dedup and the 60s cooldown on a small 1s NTP clock skew`() {
        val settings = settings()
        val t0 = 100_000L
        val first = IncomingMessage("ev-1", "chat-1", "Cliente", "teste", t0)
        assertTrue(settings.claim(first, t0))

        val skewed = t0 - 1_000L
        assertFalse(settings.claim(first.copy(timestamp = skewed), skewed))
        assertFalse(
            "cooldown de 60 s deve continuar ativo em recuo pequeno de 1 s",
            settings.claim(IncomingMessage("ev-2", "chat-1", "Cliente", "teste", skewed), skewed),
        )
        // Outra conversa durante o recuo de 1 s NÃO pode podar as chaves recém-gravadas de ev-1/chat-1.
        assertTrue(settings.claim(IncomingMessage("ev-other", "chat-other", "Cliente", "teste", skewed), skewed))
        assertTrue("chave dentro da folga de 10 min deve continuar retida", prefs.contains("event_${digest("ev-1")}"))
        assertEquals(t0, prefs.getLong("chat_${digest("chat-1")}", -1L))

        // Após 60 s de t0, o cooldown de chat-1 vence para novo evento, mantendo dedup de ev-1.
        assertFalse(settings.claim(first.copy(timestamp = t0 + 60_000L), t0 + 60_000L))
        assertTrue(settings.claim(IncomingMessage("ev-2", "chat-1", "Cliente", "teste", t0 + 60_000L), t0 + 60_000L))
    }

    @Test(timeout = 30_000) fun `claim at exactly the slack boundary still blocks and retains, one ms beyond prunes`() {
        val settings = settings()
        val slack = 10 * 60_000L
        val base = 5_000_000L
        val firstEventKey = "event_${digest("ev-a")}"
        assertTrue(settings.claim(IncomingMessage("ev-a", "chat-edge", "Cliente", "teste", base), base))

        // previous - now == slack: ainda dentro da folga -> bloqueia cooldown e retém chave ao reivindicar outra conversa.
        val atBoundary = base - slack
        assertFalse(settings.claim(IncomingMessage("ev-b", "chat-edge", "Cliente", "teste", atBoundary), atBoundary))
        assertTrue(settings.claim(IncomingMessage("ev-other-at", "chat-other", "Cliente", "teste", atBoundary), atBoundary))
        assertTrue("no limite exato da folga a chave ainda é retida", prefs.contains(firstEventKey))

        // previous - now == slack + 1: recuo real -> destrava cooldown e poda a chave futura.
        val beyond = base - slack - 1
        assertTrue(settings.claim(IncomingMessage("ev-c", "chat-edge", "Cliente", "teste", beyond), beyond))
        assertFalse("1 ms além da folga a chave futura deve ser podada", prefs.contains(firstEventKey))
    }

    @Test(timeout = 30_000) fun `concurrent claims of the same event let exactly one through`() {
        val settings = settings()
        val threads = 8
        repeat(10) { round ->
            val start = CountDownLatch(1)
            val done = CountDownLatch(threads)
            val winners = AtomicInteger(0)
            val message = IncomingMessage("ev-race-$round", "chat-race-$round", "Cliente", "teste", 1_000L + round)
            repeat(threads) {
                Thread {
                    try {
                        start.await()
                        if (settings.claim(message, 1_000L + round)) winners.incrementAndGet()
                    } finally {
                        done.countDown()
                    }
                }.apply { isDaemon = true }.start()
            }
            start.countDown()
            assertTrue("threads não terminaram", done.await(10, TimeUnit.SECONDS))
            assertEquals("round $round: só um claim pode ganhar", 1, winners.get())
        }
    }
}
