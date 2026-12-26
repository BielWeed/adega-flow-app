package com.barberflow.app.messaging

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlindWindowNoticeLifecycleTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE)
    private val now = 1_800_000_000_000L

    private fun flushNotice() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
    }

    @Before
    fun setUp() {
        BlindWindowNotice(context).clear()
        prefs.edit().clear().commit()
        shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        BlindWindowNotice(context).clear()
        prefs.edit().clear().commit()
    }

    @Test(timeout = 30_000)
    fun `retryPending drops windowFrom far in the future and keeps one within tolerance`() {
        val futureBeyondTolerance = now + FUTURE_GENERATION_TOLERANCE_MS + 1L
        assertTrue(BlindWindowNotice(context).record(futureBeyondTolerance, "wa:1", "Ana"))
        // Simula morte do processo preservando post_pending = true.
        val saved = HashMap(prefs.all)
        BlindWindowNotice(context).clear()
        val editor = prefs.edit().clear()
        saved.forEach { (k, v) ->
            when (v) {
                is Boolean -> editor.putBoolean(k, v)
                is Long -> editor.putLong(k, v)
                is String -> editor.putString(k, v)
            }
        }
        assertTrue(editor.commit())

        assertFalse(BlindWindowNotice(context).retryPending(now))
        assertFalse("post_pending deve ser limpo para carimbo futuro", prefs.getBoolean("post_pending", true))

        // Dentro da tolerância: ainda agenda.
        val futureWithinTolerance = now + FUTURE_GENERATION_TOLERANCE_MS
        assertTrue(
            prefs.edit()
                .putLong("window_from", futureWithinTolerance)
                .putString("entries", """[{"id":"wa:2","name":"João"}]""")
                .putBoolean("post_pending", true)
                .commit(),
        )
        assertTrue(BlindWindowNotice(context).retryPending(now))
    }

    @Test(timeout = 30_000)
    fun `postPending delivers outside LOCK so concurrent record is not blocked or cleared`() {
        val deliverEntered = CountDownLatch(1)
        val releaseDeliver = CountDownLatch(1)
        val secondRecorded = AtomicBoolean(false)
        val posted = mutableListOf<Notification>()

        val notice = BlindWindowNotice(context) { _, notification ->
            posted += notification
            if (posted.size == 1) {
                deliverEntered.countDown()
                assertTrue(releaseDeliver.await(5, TimeUnit.SECONDS))
            }
        }

        assertTrue(notice.record(now, "wa:1", "Ana"))

        // Dispara o postPending numa thread separada? O Handler é no MainLooper: rodamos a verificação de não-bloqueio
        // via thread auxiliar acionada assim que o notifier entrar em deliver().
        val recorderThread = Thread {
            if (deliverEntered.await(5, TimeUnit.SECONDS)) {
                // Se LOCK estivesse segurado durante deliver(), record() bloquearia aqui e releaseDeliver nunca dispararia!
                secondRecorded.set(notice.record(now, "wa:2", "João"))
                releaseDeliver.countDown()
            }
        }.apply { start() }

        flushNotice()
        recorderThread.join(5_000L)

        assertTrue("record concorrente não pode bloquear em LOCK durante deliver()", secondRecorded.get())
        assertTrue("pendência do segundo cliente deve permanecer ativa", prefs.getBoolean("post_pending", false))

        flushNotice()
        assertEquals("segundo aviso consolidado deve sair com ambos os clientes", 2, posted.size)
        assertEquals("2 clientes ficaram sem resposta", posted.last().extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertFalse(prefs.getBoolean("post_pending", true))
    }

    @Test(timeout = 30_000)
    fun `clear concurrent between check and deliver cancels resurrected notification`() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val delivered = AtomicBoolean(false)
        val noticeRef = AtomicReference<BlindWindowNotice>()

        val notice = BlindWindowNotice(context) { id, notification ->
            // Simula clear() (LGPD/restauração) entrando logo antes do notify() efetivo chegar ao sistema:
            // o cancelNotification() de clear() roda com a bandeja ainda vazia e depois notify() posta.
            noticeRef.get().clear()
            manager.notify(id, notification)
            delivered.set(true)
        }
        noticeRef.set(notice)

        assertTrue(notice.record(now, "wa:lgpd", "Cliente Apagado"))
        flushNotice()

        assertTrue("deliver() chegou a executar", delivered.get())
        assertNull(
            "Fase 3 deve cancelar imediatamente a notificação postada após clear()",
            shadowOf(manager).getNotification(BlindWindowNotice.NOTIFICATION_ID),
        )
    }
}
