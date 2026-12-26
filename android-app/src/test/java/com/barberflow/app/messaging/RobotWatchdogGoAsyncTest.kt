package com.barberflow.app.messaging

import android.app.AlarmManager
import android.content.Context
import android.os.SystemClock
import com.barberflow.app.update.UpdateBackgroundCheck
import com.barberflow.app.update.UpdateConfiguration
import com.barberflow.app.update.UpdateRuntime
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RobotWatchdogGoAsyncTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val originalBackground = RobotWatchdog.background
    private val originalBudget = RobotWatchdog.goAsyncBudgetMs
    private val originalLicense = robotLicenseProvider
    private val originalKeepAliveEnabled = KeepAlive.enabled

    @Before
    fun setUp() {
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        MessagingSettings(context).apply {
            setListenerConnected(true)
            operationalEnabled = true
            paused = false
        }
        robotLicenseProvider = { true }
        KeepAlive.enabled = { false }
        UpdateRuntime.resetForTest()
        UpdateBackgroundCheck.resetForTest()
    }

    @After
    fun tearDown() {
        RobotWatchdog.background = originalBackground
        RobotWatchdog.goAsyncBudgetMs = originalBudget
        robotLicenseProvider = originalLicense
        KeepAlive.enabled = originalKeepAliveEnabled
        UpdateRuntime.resetForTest()
        UpdateBackgroundCheck.resetForTest()
    }

    @Test(timeout = 30_000)
    fun `dispatchReceiverWork calls finish once even when background throws RejectedExecutionException`() {
        RobotWatchdog.background = { throw RejectedExecutionException("executor lotado") }
        val finishes = AtomicInteger(0)
        val ran = AtomicInteger(0)

        RobotWatchdog.dispatchReceiverWork(
            work = { ran.incrementAndGet() },
            finish = { finishes.incrementAndGet() },
        )

        assertEquals(0, ran.get())
        assertEquals("finish deve ser chamado exatamente 1 vez mesmo em exceção", 1, finishes.get())
    }

    @Test(timeout = 30_000)
    fun `dispatchReceiverWork finishes before goAsync budget even if worker stalls`() {
        RobotWatchdog.goAsyncBudgetMs = 80L
        val releaseWork = CountDownLatch(1)
        val workFinished = CountDownLatch(1)
        val finishedByTimer = CountDownLatch(1)
        val finishes = AtomicInteger(0)

        RobotWatchdog.background = { task ->
            Thread {
                task.run()
                workFinished.countDown()
            }.start()
        }

        RobotWatchdog.dispatchReceiverWork(
            work = { releaseWork.await(5, TimeUnit.SECONDS) },
            finish = {
                finishes.incrementAndGet()
                finishedByTimer.countDown()
            },
        )

        assertTrue("finish deve disparar dentro do teto de goAsync", finishedByTimer.await(2, TimeUnit.SECONDS))
        assertEquals(1, finishes.get())

        releaseWork.countDown()
        assertTrue(workFinished.await(5, TimeUnit.SECONDS))
        assertEquals("finish não pode ser chamado duas vezes", 1, finishes.get())
    }

    @Test(timeout = 30_000)
    fun `dispatchReceiverWork calls work and finish once on normal completion`() {
        RobotWatchdog.background = { it.run() }
        val ran = AtomicInteger(0)
        val finishes = AtomicInteger(0)

        RobotWatchdog.dispatchReceiverWork(
            work = { ran.incrementAndGet() },
            finish = { finishes.incrementAndGet() },
        )

        assertEquals(1, ran.get())
        assertEquals(1, finishes.get())
    }

    @Test(timeout = 30_000)
    fun `run skips UpdateBackgroundCheck when remaining goAsync budget is below minimum`() {
        val keyPair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        val config = UpdateConfiguration(
            manifestUrl = "https://updates.example.test/manifest.json",
            publicKey = Base64.getEncoder().encodeToString(keyPair.public.encoded),
        )
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateRuntime.configProvider = { config }
        val fetchCalled = AtomicInteger(0)
        UpdateBackgroundCheck.manifestReader = { _, _, _ ->
            fetchCalled.incrementAndGet()
            error("não deveria chamar rede com orçamento insuficiente")
        }

        val tightDeadline = SystemClock.elapsedRealtime() + 500L
        RobotWatchdog.run(context, deadlineElapsedMs = tightDeadline)

        assertFalse("checagem de atualização deve ser pulada sem orçamento", fetchCalled.get() > 0)
        assertEquals(
            "o alarme do vigia continua rearmado",
            1,
            shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms.size,
        )
    }
}
