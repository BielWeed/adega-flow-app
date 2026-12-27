package com.barberflow.app.messaging

import android.app.ForegroundServiceStartNotAllowedException
import android.content.Context
import android.content.Intent
import com.barberflow.app.update.UpdateBackgroundCheck
import com.barberflow.app.update.UpdateCheckReceiver
import com.barberflow.app.update.UpdateRuntime
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.RejectedExecutionException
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeepAliveAndUpdateReceiverHardeningTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val originalEnabled = KeepAlive.enabled
    private val originalStarter = KeepAlive.starter
    private val originalClock = KeepAlive.clock
    private val originalLicense = robotLicenseProvider

    @Before
    fun setUp() {
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { true }
        KeepAlive.clock = { 10_000L }
        robotLicenseProvider = { true }
        MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
        }
        UpdateRuntime.resetForTest()
        UpdateBackgroundCheck.resetForTest()
    }

    @After
    fun tearDown() {
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = originalEnabled
        KeepAlive.starter = originalStarter
        KeepAlive.clock = originalClock
        robotLicenseProvider = originalLicense
        UpdateRuntime.resetForTest()
        UpdateBackgroundCheck.resetForTest()
    }

    @Test(timeout = 30_000)
    fun `synchronous KeepAlive failure records refusal and failure and later accepted start clears both`() {
        val state = RobotWatchState(context)
        KeepAlive.starter = { _, _ -> throw ForegroundServiceStartNotAllowedException("segundo plano") }

        assertFalse(KeepAlive.start(context))
        assertTrue(state.keepAliveStartRefused)
        assertTrue(state.keepAliveFailure.orEmpty().contains("ForegroundServiceStartNotAllowedException"))

        KeepAlive.starter = { _, _ -> throw RuntimeException("falha generica") }
        assertFalse(KeepAlive.start(context))
        assertTrue(state.keepAliveStartRefused)
        assertTrue(state.keepAliveFailure.orEmpty().contains("RuntimeException"))

        KeepAlive.starter = { _, _ -> }
        assertTrue(KeepAlive.start(context))
        assertFalse("aceite mais novo deve limpar keepAliveStartRefused", state.keepAliveStartRefused)
        assertNull("aceite mais novo deve limpar keepAliveFailure", state.keepAliveFailure)
    }

    @Test(timeout = 30_000)
    fun `concurrent KeepAlive start calls keep refusal and failure matching final sequence order`() {
        val state = RobotWatchState(context)
        repeat(100) { round ->
            KeepAlive.resetPendingForTest()
            state.clearKeepAliveFailure()
            state.keepAliveStartRefused = false

            val order = Collections.synchronizedList(mutableListOf<String>())
            val barrier = CyclicBarrier(2)
            KeepAlive.starter = { _, _ ->
                if (Thread.currentThread().name == "ka-fail") {
                    order.add("fail")
                    throw ForegroundServiceStartNotAllowedException("segundo plano $round")
                } else {
                    order.add("ok")
                }
            }

            val okThread = Thread(
                {
                    barrier.await(5, TimeUnit.SECONDS)
                    KeepAlive.start(context)
                },
                "ka-ok",
            )
            val failThread = Thread(
                {
                    barrier.await(5, TimeUnit.SECONDS)
                    KeepAlive.start(context)
                },
                "ka-fail",
            )
            okThread.start()
            failThread.start()
            okThread.join(5_000L)
            failThread.join(5_000L)

            assertFalse("ka-ok deve ter terminado na rodada $round", okThread.isAlive)
            assertFalse("ka-fail deve ter terminado na rodada $round", failThread.isAlive)
            assertEquals(2, order.size)
            if (order.last() == "fail") {
                assertTrue("rodada $round: recusa mais nova não pode ser apagada", state.keepAliveStartRefused)
                assertNotNull("rodada $round: falha mais nova não pode ser apagada", state.keepAliveFailure)
            } else {
                assertFalse("rodada $round: aceite mais novo deve limpar recusa", state.keepAliveStartRefused)
                assertNull("rodada $round: aceite mais novo deve limpar falha", state.keepAliveFailure)
            }
        }
    }

    @Test(timeout = 30_000)
    fun `UpdateBackgroundCheck dispatchReceiverWork finishes once on RejectedExecutionException`() {
        UpdateBackgroundCheck.alarmBackground = { throw RejectedExecutionException("executor lotado") }
        val finishes = AtomicInteger(0)
        val ran = AtomicInteger(0)

        UpdateBackgroundCheck.dispatchReceiverWork(
            work = { ran.incrementAndGet() },
            finish = { finishes.incrementAndGet() },
        )

        assertEquals(0, ran.get())
        assertEquals("finish deve ser chamado exatamente 1 vez em exceção síncrona", 1, finishes.get())
    }

    @Test(timeout = 30_000)
    fun `UpdateBackgroundCheck dispatchReceiverWork finishes before goAsync budget even if worker stalls`() {
        UpdateBackgroundCheck.goAsyncBudgetMs = 80L
        val releaseWork = CountDownLatch(1)
        val workFinished = CountDownLatch(1)
        val finishedByTimer = CountDownLatch(1)
        val finishes = AtomicInteger(0)

        UpdateBackgroundCheck.alarmBackground = { task ->
            Thread {
                task.run()
                workFinished.countDown()
            }.start()
        }

        UpdateBackgroundCheck.dispatchReceiverWork(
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
    fun `UpdateBackgroundCheck dispatchReceiverWork tolerates finish throwing and resetForTest restores budget`() {
        UpdateBackgroundCheck.alarmBackground = { it.run() }
        val ran = AtomicInteger(0)
        val finishes = AtomicInteger(0)

        UpdateBackgroundCheck.dispatchReceiverWork(
            work = { ran.incrementAndGet() },
            finish = {
                finishes.incrementAndGet()
                error("finish falhou")
            },
        )
        assertEquals(1, ran.get())
        assertEquals(1, finishes.get())

        UpdateBackgroundCheck.goAsyncBudgetMs = 10L
        UpdateBackgroundCheck.resetForTest()
        assertEquals(UpdateBackgroundCheck.GO_ASYNC_BUDGET_MS, UpdateBackgroundCheck.goAsyncBudgetMs)
    }

    @Test(timeout = 30_000)
    fun `UpdateCheckReceiver dispatches ACTION_CHECK, ignores unknown action, and absorbs rejected execution`() {
        UpdateRuntime.selfUpdateEnabled = { true }
        UpdateBackgroundCheck.manifestFetcher = { _, _, _ -> null }
        val dispatched = AtomicInteger(0)
        UpdateBackgroundCheck.alarmBackground = { task ->
            dispatched.incrementAndGet()
            task.run()
        }

        UpdateCheckReceiver().onReceive(context, Intent(UpdateBackgroundCheck.ACTION_CHECK))
        assertEquals(1, dispatched.get())

        UpdateCheckReceiver().onReceive(context, Intent("com.example.UNKNOWN"))
        assertEquals(1, dispatched.get())

        UpdateBackgroundCheck.alarmBackground = { throw RejectedExecutionException("lotado") }
        UpdateCheckReceiver().onReceive(context, Intent(UpdateBackgroundCheck.ACTION_CHECK))
    }
}
