package com.barberflow.app.messaging

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.AppStartup
import com.barberflow.app.BuildConfig
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.update.ManifestReading
import com.barberflow.app.update.SharedPrefsUpdateCheckStore
import com.barberflow.app.update.UpdateBackgroundCheck
import com.barberflow.app.update.UpdateCheckReceiver
import com.barberflow.app.update.UpdateConfiguration
import com.barberflow.app.update.UpdateRuntime
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class ReconexaoRelogio0451Test {
    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val chatAna = "wa:" + "a".repeat(64)
    private val chatBia = "wa:" + "b".repeat(64)
    private val minute = 60_000L
    private val baseClock = 1_700_000_000_000L

    private lateinit var db: AppDatabase
    private lateinit var testConfig: UpdateConfiguration

    private fun newPendingResult(): BroadcastReceiver.PendingResult {
        val ctor = BroadcastReceiver.PendingResult::class.java.getDeclaredConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            Bundle::class.java,
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            IBinder::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        ctor.isAccessible = true
        return ctor.newInstance(0, null, null, 0, false, false, null, 0, 0)
    }

    private fun attachPendingResult(receiver: BroadcastReceiver, pending: BroadcastReceiver.PendingResult) {
        val setter = BroadcastReceiver::class.java.getDeclaredMethod(
            "setPendingResult",
            BroadcastReceiver.PendingResult::class.java,
        )
        setter.isAccessible = true
        setter.invoke(receiver, pending)
    }

    private fun isPendingFinished(pending: BroadcastReceiver.PendingResult): Boolean {
        val shadow = shadowOf(pending)
        val future = shadow.javaClass.getMethod("getFuture").invoke(shadow) as Future<*>
        return future.isDone
    }

    @Before
    fun setUp() {
        val keyPair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        testConfig = UpdateConfiguration(
            manifestUrl = "https://updates.example.test/manifest.json",
            publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded),
        )
        AppStartup.resetForTest()
        ReturnToRobotReceiver.resetForTest()
        UpdateRuntime.resetForTest()
        UpdateBackgroundCheck.resetForTest()
        ShadowLog.clear()

        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        ReturnToRobotReceiver.databaseProvider = { db }

        app.getSharedPreferences(SharedPrefsUpdateCheckStore.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()

        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { testConfig }
        UpdateRuntime.clockMillis = { baseClock }
        UpdateRuntime.installedVersionCodeProvider = { BuildConfig.VERSION_CODE }
    }

    @After
    fun tearDown() {
        AppStartup.resetForTest()
        ReturnToRobotReceiver.resetForTest()
        UpdateRuntime.resetForTest()
        UpdateBackgroundCheck.resetForTest()
        Settings.Secure.putString(app.contentResolver, "enabled_notification_listeners", "")
        db.close()
    }

    // ---------- AppStartup cooldown ----------

    @Test(timeout = 30_000)
    fun `AppStartup coalesces ON_RESUME rebinds within 2s and allows immediate retry after exception`() {
        Settings.Secure.putString(
            app.contentResolver,
            "enabled_notification_listeners",
            "${app.packageName}/.messaging.WhatsAppNotificationService",
        )
        MessagingSettings(app).setListenerConnected(false)

        var elapsed = 10_000L
        val calls = AtomicInteger(0)
        var shouldThrow = false
        AppStartup.elapsedClock = { elapsed }
        AppStartup.listenerRebinder = {
            calls.incrementAndGet()
            if (shouldThrow) throw IllegalStateException("falha transitória")
        }

        // 1ª chamada sempre executa.
        assertTrue(AppStartup.rebindListenerIfDisconnected(app))
        assertEquals(1, calls.get())

        // Dentro de 2 s: coalescido.
        elapsed = 10_000L + AppStartup.RESUME_REBIND_COOLDOWN_MS - 1L
        assertFalse(AppStartup.rebindListenerIfDisconnected(app))
        assertEquals(1, calls.get())

        // recover() não sofre cooldown.
        AppStartup.recover(app)
        assertEquals(2, calls.get())

        // No limite exato de 2 s: libera novamente, mas falha não grava carimbo.
        elapsed = 10_000L + AppStartup.RESUME_REBIND_COOLDOWN_MS
        shouldThrow = true
        val thrown = try {
            AppStartup.rebindListenerIfDisconnected(app)
            false
        } catch (_: IllegalStateException) {
            true
        }
        assertTrue("exceção do rebinder deve propagar", thrown)
        assertEquals(3, calls.get())

        // Retry imediato após exceção não fica preso no cooldown.
        shouldThrow = false
        assertTrue(AppStartup.rebindListenerIfDisconnected(app))
        assertEquals(4, calls.get())

        // Relógio monotônico retrocedido não bloqueia.
        elapsed = 500L
        assertTrue(AppStartup.rebindListenerIfDisconnected(app))
        assertEquals(5, calls.get())

        // requestRebindRequester é usado por performRebindListener.
        val requesterCalls = AtomicInteger(0)
        AppStartup.playDistribution = { true }
        AppStartup.requestRebindRequester = { requesterCalls.incrementAndGet() }
        AppStartup.performRebindListener(app)
        assertEquals(1, requesterCalls.get())

        AppStartup.resetForTest()
    }

    // ---------- ReturnToRobotReceiver goAsync ----------

    @Test(timeout = 30_000)
    fun `ReturnToRobotReceiver skips db when queue wait exhausts 8s budget and finishes once`() {
        var elapsedNow = 10_000L
        val dbOpened = AtomicBoolean(false)
        val queued = mutableListOf<Runnable>()
        ReturnToRobotReceiver.elapsedClock = { elapsedNow }
        ReturnToRobotReceiver.databaseProvider = {
            dbOpened.set(true)
            db
        }
        ReturnToRobotReceiver.background = { task -> queued += task }

        val receiverExact = ReturnToRobotReceiver()
        val pendingExact = newPendingResult()
        attachPendingResult(receiverExact, pendingExact)
        receiverExact.onReceive(app, ReturnToRobotReceiver.intentFor(app, chatAna))
        assertTrue(shadowOf(receiverExact).wentAsync())
        assertEquals(1, queued.size)
        assertFalse(isPendingFinished(pendingExact))

        elapsedNow = 18_000L
        queued.removeAt(0).run()

        assertFalse("não deve abrir banco quando espera na fila atingiu 8000ms", dbOpened.get())
        assertTrue("PendingResult deve ser finalizado", isPendingFinished(pendingExact))
        val warnings = ShadowLog.getLogsForTag("ReturnToRobotReceiver")
            .filter { it.type == Log.WARN }
            .mapNotNull { it.msg }
        assertTrue(warnings.contains("devolução ao robô demorou demais"))

        elapsedNow = 30_000L
        val receiverOver = ReturnToRobotReceiver()
        val pendingOver = newPendingResult()
        attachPendingResult(receiverOver, pendingOver)
        receiverOver.onReceive(app, ReturnToRobotReceiver.intentFor(app, chatBia))
        elapsedNow = 42_000L
        queued.removeAt(0).run()

        assertFalse(dbOpened.get())
        assertTrue(isPendingFinished(pendingOver))
    }

    @Test(timeout = 30_000)
    fun `ReturnToRobotReceiver cancels within remaining 150ms budget and finishes PendingResult`() = runBlocking {
        var elapsedNow = 10_000L
        val dbOpened = AtomicBoolean(false)
        val queued = mutableListOf<Runnable>()
        ReturnToRobotReceiver.elapsedClock = { elapsedNow }
        ReturnToRobotReceiver.databaseProvider = {
            dbOpened.set(true)
            db
        }
        ReturnToRobotReceiver.background = { task -> queued += task }

        val receiver = ReturnToRobotReceiver()
        val pending = newPendingResult()
        attachPendingResult(receiver, pending)
        receiver.onReceive(app, ReturnToRobotReceiver.intentFor(app, chatAna))
        assertEquals(1, queued.size)

        elapsedNow = 17_850L
        val lockOwner = Any()
        withTimeout(5_000L) { DataMaintenanceLock.processingMutex.lock(lockOwner) }
        try {
            val startNanos = System.nanoTime()
            queued.removeAt(0).run()
            val wallMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

            assertTrue("com 150ms restantes ainda deve tentar abrir o banco", dbOpened.get())
            assertTrue("withTimeout deve cancelar usando o saldo restante (wallMs=$wallMs)", wallMs < 3_000L)
            assertTrue(isPendingFinished(pending))
        } finally {
            DataMaintenanceLock.processingMutex.unlock(lockOwner)
        }
    }

    @Test(timeout = 30_000)
    fun `ReturnToRobotReceiver finishes PendingResult once when background throws synchronously`() {
        ReturnToRobotReceiver.background = { task ->
            task.run()
            throw IllegalStateException("falha apos executar")
        }
        ReturnToRobotReceiver.elapsedClock = { 10_000L }

        val receiver = ReturnToRobotReceiver()
        val pending = newPendingResult()
        attachPendingResult(receiver, pending)
        val thrown = try {
            receiver.onReceive(app, ReturnToRobotReceiver.intentFor(app, chatAna))
            false
        } catch (_: IllegalStateException) {
            true
        }
        assertTrue(thrown)
        assertTrue(isPendingFinished(pending))
    }

    // ---------- UpdateCheckReceiver goAsync ----------

    @Test(timeout = 30_000)
    fun `UpdateCheckReceiver skips fetch and false diagnostic when queue wait exhausts safe budget`() {
        var elapsedNow = 50_000L
        val fetchCalls = AtomicInteger(0)
        val queued = mutableListOf<Runnable>()
        UpdateBackgroundCheck.elapsedClock = { elapsedNow }
        UpdateBackgroundCheck.manifestReader = { _, _, _ ->
            fetchCalls.incrementAndGet()
            ManifestReading(null, baseClock)
        }
        UpdateBackgroundCheck.alarmBackground = { task -> queued += task }

        val receiver = UpdateCheckReceiver()
        val pending = newPendingResult()
        attachPendingResult(receiver, pending)
        receiver.onReceive(app, Intent(UpdateBackgroundCheck.ACTION_CHECK))
        assertTrue(shadowOf(receiver).wentAsync())
        assertEquals(1, queued.size)

        elapsedNow = 50_000L + UpdateBackgroundCheck.SAFE_RECEIVER_BUDGET_MS
        queued.removeAt(0).run()

        assertEquals(0, fetchCalls.get())
        assertNull(
            "sem saldo não deve gravar diagnóstico falso",
            SharedPrefsUpdateCheckStore(app).readLastBackgroundDiagnostic(),
        )
        assertTrue(isPendingFinished(pending))

        // Controle direto em runIfDue: maxWaitMs <= 0L não faz fetch; saldo positivo executa.
        assertFalse(UpdateBackgroundCheck.runIfDue(app, maxWaitMs = 0L))
        assertEquals(0, fetchCalls.get())
        assertFalse(UpdateBackgroundCheck.runIfDue(app, maxWaitMs = -50L))
        assertEquals(0, fetchCalls.get())
        UpdateBackgroundCheck.runIfDue(app, maxWaitMs = 1_200L)
        assertEquals(1, fetchCalls.get())
    }

    // ---------- OperationalEventAge e RobotWatchState (recuo <= 10 min) ----------

    @Test(timeout = 30_000)
    fun `blindWindowActive and bornInBlindWindow tolerate clock rollback up to 10m and preserve H5`() {
        val from = baseClock
        val until = baseClock + 30 * minute
        val rolledBackExact = until - FUTURE_GENERATION_TOLERANCE_MS
        val rolledBackTooFar = until - FUTURE_GENERATION_TOLERANCE_MS - 1L

        assertTrue(OperationalEventAge.blindWindowActive(from, until, rolledBackExact))
        assertFalse(OperationalEventAge.blindWindowActive(from, until, rolledBackTooFar))
        assertFalse(OperationalEventAge.blindWindowActive(from, until, 0L))
        assertFalse(OperationalEventAge.blindWindowActive(from, until, until, extraMs = -1L))

        val sentDuringBlind = from + 5 * minute
        // Sob recuo <= 10 min (now < blindUntil), leitura recuada na janela é aceita.
        assertTrue(
            OperationalEventAge.bornInBlindWindow(
                timestamp = sentDuringBlind,
                receivedAt = rolledBackExact,
                now = rolledBackExact,
                blindFrom = from,
                blindUntil = until,
            ),
        )
        // Fora da tolerância de 10 min: recusada.
        assertFalse(
            OperationalEventAge.bornInBlindWindow(
                timestamp = sentDuringBlind,
                receivedAt = rolledBackTooFar,
                now = rolledBackTooFar,
                blindFrom = from,
                blindUntil = until,
            ),
        )
        // Contrato H5 preservado quando now >= blindUntil: vista antes de blindUntil não nasceu no escuro.
        assertFalse(
            OperationalEventAge.bornInBlindWindow(
                timestamp = sentDuringBlind,
                receivedAt = until - 1_000L,
                now = until,
                blindFrom = from,
                blindUntil = until,
            ),
        )
        // Respeita blindFrom quando a janela é menor que 10 min.
        val shortFrom = until - 2 * minute
        assertFalse(
            OperationalEventAge.bornInBlindWindow(
                timestamp = shortFrom + 1_000L,
                receivedAt = shortFrom - 1_000L,
                now = until - minute,
                blindFrom = shortFrom,
                blindUntil = until,
            ),
        )
    }

    @Test(timeout = 30_000)
    fun `connectHeartbeat keeps max blindUntil under small rollback and activeBlindResumeAt clears stale window`() {
        val state = RobotWatchState(app, now = { baseClock })

        // Primeira queda: [t0, t1].
        val t0 = baseClock
        val t1 = t0 + 20 * minute
        state.recordAlive(t0, force = true)
        assertTrue(state.connectHeartbeat(at = t1, openWindow = true).opened)
        assertEquals(t0, state.blindFrom)
        assertEquals(t1, state.blindUntil)
        assertEquals(t1, state.blindResumeAt)

        // Recuo de 3 min (<= 10 min) e nova reconexão: junta e preserva maxOf(existingUntil, at) = t1.
        val t1RolledBack = t1 - 3 * minute
        state.recordAlive(t1 - 5 * minute, force = true)
        assertTrue(state.connectHeartbeat(at = t1RolledBack, openWindow = true).opened)
        assertEquals(t0, state.blindFrom)
        assertEquals("não deve encurtar blindUntil no recuo", t1, state.blindUntil)
        assertEquals(t1, state.activeBlindResumeAt(t1RolledBack))

        // Barreira de pausa após t1 impede junção mesmo sob recuo pequeno.
        state.markPauseReleased(t1 + 1_000L)
        val tAfterPause = t1 + 2 * minute
        state.recordAlive(t1 - 2 * minute, force = true)
        // Recuo que deixa t1 > at: como há barreira > t1, não junta com a janela anterior.
        assertTrue(state.connectHeartbeat(at = t1 - minute, openWindow = true).opened)
        assertEquals(t1 - 2 * minute, state.blindFrom)
        assertEquals(t1 - minute, state.blindUntil)

        // Janela além da tolerância futura (10 min + 1 ms) é limpa em disco por activeBlindResumeAt.
        state.blindFrom = tAfterPause
        state.blindUntil = tAfterPause + FUTURE_GENERATION_TOLERANCE_MS + 1L
        state.blindResumeAt = state.blindUntil
        assertEquals(0L, state.activeBlindResumeAt(tAfterPause))
        assertEquals(0L, state.blindFrom)
        assertEquals(0L, state.blindUntil)
        assertEquals(0L, state.blindResumeAt)
    }

    // ---------- RobotStatus cache + DataMaintenanceLock + contrato rememberRobotStatusSamples ----------

    @Test(timeout = 30_000)
    fun `DataMaintenanceLock notifyMaintenanceReset invalidates status counts cache and contract types match`() = runBlocking {
        val t0 = baseClock
        val fetches = AtomicInteger(0)
        db.dao().saveClient(ClientEntity("c1", "Ana", ""))
        db.dao().saveMessagingBinding(
            MessagingBindingEntity("wa:1", "Ana", "c1", paused = true, lastSeenAt = t0, pausedAt = t0),
        )
        suspend fun query(mono: Long): ConversationStatusCounts = withTimeout(5_000L) {
            readConversationStatusCounts(db, t0, mono) {
                fetches.incrementAndGet()
                evaluateStatusCountsWindow(db.dao().allMessagingBindings(), db.dao().allConversations(), t0)
            }
        }

        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), query(100L))
        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), query(200L))
        assertEquals("cache hit esperado", 1, fetches.get())

        DataMaintenanceLock.notifyMaintenanceReset()
        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), query(250L))
        assertEquals("notifyMaintenanceReset deve invalidar cache imediatamente", 2, fetches.get())

        invalidateStatusCountsCache()
        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), query(300L))
        assertEquals("invalidateStatusCountsCache deve invalidar cache", 3, fetches.get())

        // Confirma o contrato exato consumido pela Frente 6 (InstalacaoScreen.kt).
        val defaultSample = RobotStatusSample()
        assertEquals(0L, defaultSample.pollTick)
        assertNull(defaultSample.status)
        val seq = AtomicLong(4L)
        val sampleState = mutableStateOf(defaultSample)
        val pollState = RobotStatusPollState(sample = sampleState, startedSeq = seq)
        assertEquals(4L, pollState.currentStartedSeq())
        val updated = RobotStatusSample(pollTick = 5L, status = null)
        sampleState.value = updated
        assertEquals(5L, pollState.sample.value.pollTick)
    }
}
