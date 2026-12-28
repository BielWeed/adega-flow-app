package com.barberflow.app.messaging

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.os.Process
import android.service.notification.StatusBarNotification
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.conversation.OutboxDispatcher
import com.barberflow.app.conversation.OutboxSend
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.OutboxEntity
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 0.4.50 (porte do Salão 0.5.100/0.5.102): o claim feito pelo despachante (UNCERTAIN) não pode ficar preso para sempre
 * quando um cancelamento ou erro acontece ANTES de o efeito externo (o envio ao WhatsApp) começar, e nunca pode ser
 * desfeito depois que ele começou (reenviar = duplicar mensagem ao cliente).
 *
 * Fonte da verdade do envio: `OutboxSend.sendStarted` (ligado dentro do `deliver` do adaptador, logo antes do
 * `PendingIntent.send()`) e `OutboxSend.tracksSendStart` (o adaptador declara que mantém essa marca).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [OperationalPendingIntentShadow::class])
class OutboxCancelGuards0450Test {
    private lateinit var db: AppDatabase
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val appContext get() = RuntimeEnvironment.getApplication()
    private val self get() = Person.Builder().setName("Loja").setKey("self").build()
    private val peer get() = Person.Builder().setName("Cliente").setKey("peer").build()
    private val dbName = "outbox-cancel-guards-0450.db"

    @Before fun setUp() = runBlocking {
        context.deleteDatabase(dbName)
        db = Room.databaseBuilder(context, AppDatabase::class.java, dbName).build()
        db.dao().saveSettings(BotSettingsEntity(paused = false))
    }

    @After fun tearDown() {
        db.close()
        context.deleteDatabase(dbName)
    }

    /** Linha principal + uma confirmação de pedido gravado (`confirm:...|o:...`) que sai junto no mesmo texto. */
    private suspend fun seedGroup(mainAttempts: Int = 0, partnerAttempts: Int = 0) {
        db.dao().enqueue(OutboxEntity("main", "chat", "Resposta", "reply:main", attempts = mainAttempts))
        db.dao().enqueue(OutboxEntity("conf", "chat", "Pedido #1", "confirm:k1|o:o1", attempts = partnerAttempts))
    }

    private fun installFailUnclaimTrigger() {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_unclaim_0450 BEFORE UPDATE OF state ON outbox " +
                "WHEN NEW.state = 'PENDING' AND OLD.state = 'UNCERTAIN' " +
                "BEGIN SELECT RAISE(ABORT, 'unclaim boom'); END",
        )
    }

    private fun recording(onSend: suspend (String) -> SendResult = { SendResult.Sent }): Pair<MessagingAdapter, MutableList<String>> {
        val bodies = mutableListOf<String>()
        val adapter = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult {
                bodies += body
                return onSend(body)
            }
        }
        return adapter to bodies
    }

    private fun notification(body: String = "oi", at: Long = 1000): StatusBarNotification {
        val pending = PendingIntent.getBroadcast(appContext, 0, Intent("local.test.reply"), PendingIntent.FLAG_UPDATE_CURRENT)
        shadowOf(pending).setCreatorPackage("com.whatsapp.w4b")
        val action = Notification.Action.Builder(null, "Responder", pending)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .addRemoteInput(RemoteInput.Builder("reply").build())
            .build()
        val style = Notification.MessagingStyle(self).setGroupConversation(false)
        style.addMessage(Notification.MessagingStyle.Message(body, at, peer))
        val notification = Notification.Builder(appContext, "test").setShortcutId("chat").setStyle(style).addAction(action).build()
        return StatusBarNotification("com.whatsapp.w4b", "com.whatsapp.w4b", 1, null, 0, 0, 0, notification, Process.myUserHandle(), at)
    }

    private fun adapterFor(
        current: StatusBarNotification,
        authorized: suspend () -> Boolean = { true },
        deliver: suspend (() -> SendResult) -> SendResult = { effect -> effect() },
    ): Pair<OperationalAndroidAdapter, OperationalBatch> {
        val batch = OperationalNotificationParser.parse(current.packageName, 7, current.notification)!!
        return OperationalAndroidAdapter(appContext, batch, current.key, { current }, { 7 }, authorized, deliver, { 2000 }) to batch
    }

    private suspend fun assertGroupPending(mainAttempts: Int, partnerAttempts: Int, mainBody: String = "Resposta") {
        val main = requireNotNull(db.dao().outboxMessage("main"))
        val conf = requireNotNull(db.dao().outboxMessage("conf"))
        assertEquals("PENDING", main.state)
        assertEquals("PENDING", conf.state)
        assertEquals(mainAttempts, main.attempts)
        assertEquals(partnerAttempts, conf.attempts)
        assertEquals(mainBody, main.body)
        assertEquals("Pedido #1", conf.body)
    }

    private fun Throwable.suppressedAnywhere(): List<Throwable> =
        generateSequence(this) { it.cause }.flatMap { it.suppressed.asSequence() }.toList()

    @Test fun `cancellation in a post-claim guard returns the whole group to PENDING and is rethrown, then the group still goes out`() = runBlocking {
        seedGroup(mainAttempts = 1)
        val (adapter, bodies) = recording()
        var pauseCalls = 0
        val dispatcher = OutboxDispatcher(
            db, adapter,
            pauseGate = { if (++pauseCalls == 2) throw CancellationException("cancelado no guarda pos-claim"); false },
            now = { 5_000L },
        )

        val caught = runCatching { dispatcher.dispatch("main", withConfirmations = listOf("conf")) }.exceptionOrNull()

        assertTrue("o cancelamento precisa voltar ao chamador: $caught", caught is CancellationException)
        assertTrue("nada pode ter sido enviado", bodies.isEmpty())
        assertGroupPending(mainAttempts = 1, partnerAttempts = 0)

        // A mensagem não se perdeu: uma nova passada envia o grupo combinado e marca SENT.
        val retry = OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L })
        assertEquals(SendResult.Sent, retry.dispatch("main", withConfirmations = listOf("conf")))
        assertEquals(listOf("Pedido #1\n\nResposta"), bodies)
        assertEquals("SENT", db.dao().outboxMessage("main")?.state)
        assertEquals("SENT", db.dao().outboxMessage("conf")?.state)
    }

    @Test fun `real job cancellation observed after the claim leaves no row stuck in UNCERTAIN and adds no suppressed cancel`() = runBlocking {
        seedGroup()
        val (adapter, bodies) = recording()
        val caught = AtomicReference<Throwable?>(null)
        lateinit var dispatchJob: Job
        var deferCalls = 0
        dispatchJob = launch(start = CoroutineStart.LAZY) {
            try {
                OutboxDispatcher(
                    db, adapter,
                    pauseGate = { false },
                    deferGate = { if (++deferCalls == 2) dispatchJob.cancel(); false },
                    now = { 5_000L },
                ).dispatch("main", withConfirmations = listOf("conf"))
            } catch (error: Throwable) {
                caught.set(error)
                throw error
            }
        }
        dispatchJob.start()
        dispatchJob.join()

        assertTrue(dispatchJob.isCancelled)
        assertEquals(2, deferCalls)
        val thrown = requireNotNull(caught.get())
        assertTrue("$thrown", thrown is CancellationException)
        assertTrue("clone de cancelamento na saida de NonCancellable nao pode virar suppressed: ${thrown.suppressedAnywhere()}", thrown.suppressedAnywhere().isEmpty())
        assertTrue("o adaptador nunca pode rodar com o job cancelado", bodies.isEmpty())
        assertGroupPending(mainAttempts = 0, partnerAttempts = 0)
    }

    @Test fun `plain error in a post-claim guard unclaims the group, restores attempts and rethrows the same error`() = runBlocking {
        seedGroup(mainAttempts = 1, partnerAttempts = 1)
        val (adapter, bodies) = recording()
        val primary = IllegalStateException("deferGate boom")
        var deferCalls = 0
        val dispatcher = OutboxDispatcher(
            db, adapter,
            pauseGate = { false },
            deferGate = { if (++deferCalls == 2) throw primary; false },
            now = { 5_000L },
        )

        val caught = runCatching { dispatcher.dispatch("main", withConfirmations = listOf("conf")) }.exceptionOrNull()

        assertSame(primary, caught)
        assertTrue(caught!!.suppressedAnywhere().isEmpty())
        assertTrue(bodies.isEmpty())
        assertGroupPending(mainAttempts = 1, partnerAttempts = 1)
    }

    @Test fun `error while saving the combined body unclaims the group and keeps the original text`() = runBlocking {
        seedGroup()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_body_update_0450 BEFORE UPDATE OF body ON outbox " +
                "WHEN NEW.body != OLD.body " +
                "BEGIN SELECT RAISE(ABORT, 'body update boom'); END",
        )
        val (adapter, bodies) = recording()
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L })

        val caught = runCatching { dispatcher.dispatch("main", withConfirmations = listOf("conf")) }.exceptionOrNull()

        assertTrue("$caught", caught is SQLiteException && caught.message?.contains("body update boom") == true)
        assertTrue(caught!!.suppressedAnywhere().isEmpty())
        assertTrue(bodies.isEmpty())
        assertGroupPending(mainAttempts = 0, partnerAttempts = 0)
    }

    @Test fun `pre-adapter outboxMessage error after dropped table keeps primary SQLiteException with cleanup suppressed`() = runBlocking {
        seedGroup()
        var deferCalls = 0
        val (adapter, bodies) = recording()
        val dispatcher = OutboxDispatcher(
            db, adapter,
            pauseGate = { false },
            deferGate = {
                if (++deferCalls == 2) {
                    db.openHelper.writableDatabase.execSQL("DROP TABLE outbox")
                }
                false
            },
            now = { 5_000L },
        )

        val caught = runCatching { dispatcher.dispatch("main", withConfirmations = listOf("conf")) }.exceptionOrNull()

        assertTrue("$caught", caught is SQLiteException && caught.message?.contains("outbox") == true)
        val suppressed = caught!!.suppressedAnywhere()
        assertEquals(1, suppressed.size)
        assertTrue("${suppressed[0]}", suppressed[0] is SQLiteException && suppressed[0].message?.contains("outbox") == true)
        assertTrue(bodies.isEmpty())
    }

    @Test fun `failure while unclaiming is attached as suppressed and never masks the primary error`() = runBlocking {
        seedGroup()
        installFailUnclaimTrigger()
        val (adapter, bodies) = recording()
        var pauseCalls = 0
        val dispatcher = OutboxDispatcher(
            db, adapter,
            pauseGate = { if (++pauseCalls == 2) throw IllegalStateException("primary boom"); false },
            now = { 5_000L },
        )

        val caught = runCatching { dispatcher.dispatch("main", withConfirmations = listOf("conf")) }.exceptionOrNull()

        assertTrue("o erro principal é o que sobe: $caught", caught is IllegalStateException && caught.message == "primary boom")
        val suppressed = caught!!.suppressedAnywhere()
        assertEquals(1, suppressed.size)
        assertTrue("a falha do desfazer vira suppressed: $suppressed", suppressed[0] is SQLiteException && suppressed[0].message?.contains("unclaim boom") == true)
        assertTrue(bodies.isEmpty())
        // O desfazer falhou de verdade: a linha continua reivindicada (e é isso que o painel mostra como incerta).
        assertEquals("UNCERTAIN", db.dao().outboxMessage("main")?.state)
    }

    @Test fun `real job cancellation before adapter with dropped table keeps cancel and attaches only SQLiteException`() = runBlocking {
        seedGroup()
        val (adapter, bodies) = recording()
        val cancelCause = CancellationException("cancelled with dropped outbox")
        val caught = AtomicReference<Throwable?>(null)
        var deferCalls = 0
        lateinit var dispatchJob: Job
        val dispatcher = OutboxDispatcher(
            db, adapter,
            pauseGate = { false },
            deferGate = {
                if (++deferCalls == 2) {
                    db.openHelper.writableDatabase.execSQL("DROP TABLE outbox")
                    dispatchJob.cancel(cancelCause)
                    throw cancelCause
                }
                false
            },
            now = { 5_000L },
        )
        dispatchJob = launch(start = CoroutineStart.LAZY) {
            try {
                dispatcher.dispatch("main", withConfirmations = listOf("conf"))
            } catch (error: Throwable) {
                caught.set(error)
                throw error
            }
        }
        dispatchJob.start()
        dispatchJob.join()

        assertTrue(dispatchJob.isCancelled)
        val thrown = requireNotNull(caught.get())
        assertTrue("erro SQLite no unclaim nunca pode mascarar o cancelamento: $thrown", thrown is CancellationException)
        val suppressed = thrown.suppressedAnywhere()
        assertEquals("apenas o erro SQLite do unclaim vai para suppressed (nunca clone de cancelamento): $suppressed", 1, suppressed.size)
        assertTrue("${suppressed[0]}", suppressed[0] is SQLiteException && suppressed[0].message?.contains("outbox") == true)
        assertTrue(bodies.isEmpty())
    }

    @Test fun `real job cancellation in adapter before sendStarted with failing unclaim keeps cancel and attaches SQLiteException`() = runBlocking {
        seedGroup()
        val cancelCause = CancellationException("cancelled before sendStarted")
        val caught = AtomicReference<Throwable?>(null)
        lateinit var dispatchJob: Job
        val (adapter, bodies) = recording {
            requireNotNull(currentCoroutineContext()[OutboxSend]).tracksSendStart.set(true)
            installFailUnclaimTrigger()
            dispatchJob.cancel(cancelCause)
            throw cancelCause
        }
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L })
        dispatchJob = launch(start = CoroutineStart.LAZY) {
            try {
                dispatcher.dispatch("main", withConfirmations = listOf("conf"))
            } catch (error: Throwable) {
                caught.set(error)
                throw error
            }
        }
        dispatchJob.start()
        dispatchJob.join()

        assertTrue(dispatchJob.isCancelled)
        val thrown = requireNotNull(caught.get())
        assertTrue("$thrown", thrown is CancellationException)
        val suppressed = thrown.suppressedAnywhere()
        assertEquals("apenas o SQLiteException do unclaim vai para suppressed: $suppressed", 1, suppressed.size)
        assertTrue("${suppressed[0]}", suppressed[0] is SQLiteException && suppressed[0].message?.contains("unclaim boom") == true)
        assertEquals(1, bodies.size)
        assertEquals("UNCERTAIN", db.dao().outboxMessage("main")?.state)
        assertEquals(1, db.dao().outboxMessage("main")?.attempts)
        assertEquals("UNCERTAIN", db.dao().outboxMessage("conf")?.state)
        assertEquals(1, db.dao().outboxMessage("conf")?.attempts)
    }

    @Test fun `real job cancellation in adapter before sendStarted unclaims cleanly with empty suppressed`() = runBlocking {
        seedGroup()
        val cancelCause = CancellationException("cancelled before sendStarted ok")
        val caught = AtomicReference<Throwable?>(null)
        lateinit var dispatchJob: Job
        val (adapter, bodies) = recording {
            requireNotNull(currentCoroutineContext()[OutboxSend]).tracksSendStart.set(true)
            dispatchJob.cancel(cancelCause)
            throw cancelCause
        }
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L })
        dispatchJob = launch(start = CoroutineStart.LAZY) {
            try {
                dispatcher.dispatch("main", withConfirmations = listOf("conf"))
            } catch (error: Throwable) {
                caught.set(error)
                throw error
            }
        }
        dispatchJob.start()
        dispatchJob.join()

        assertTrue(dispatchJob.isCancelled)
        val thrown = requireNotNull(caught.get())
        assertTrue("$thrown", thrown is CancellationException)
        assertTrue("sem suppressed quando unclaim sucede sob job cancelado: ${thrown.suppressedAnywhere()}", thrown.suppressedAnywhere().isEmpty())
        assertEquals(1, bodies.size)
        assertEquals("Pedido #1\n\nResposta", bodies.single())
        assertGroupPending(mainAttempts = 0, partnerAttempts = 0)
    }

    @Test fun `real job cancellation after sendStarted skips unclaim even with failing unclaim trigger`() = runBlocking {
        seedGroup()
        val cancelCause = CancellationException("cancelled after sendStarted")
        val caught = AtomicReference<Throwable?>(null)
        lateinit var dispatchJob: Job
        val (adapter, bodies) = recording {
            val outboxSend = requireNotNull(currentCoroutineContext()[OutboxSend])
            outboxSend.tracksSendStart.set(true)
            outboxSend.sendStarted.set(true)
            installFailUnclaimTrigger()
            dispatchJob.cancel(cancelCause)
            throw cancelCause
        }
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L })
        dispatchJob = launch(start = CoroutineStart.LAZY) {
            try {
                dispatcher.dispatch("main", withConfirmations = listOf("conf"))
            } catch (error: Throwable) {
                caught.set(error)
                throw error
            }
        }
        dispatchJob.start()
        dispatchJob.join()

        assertTrue(dispatchJob.isCancelled)
        val thrown = requireNotNull(caught.get())
        assertTrue("$thrown", thrown is CancellationException)
        assertTrue("unclaimGroup nao deve rodar apos sendStarted: ${thrown.suppressedAnywhere()}", thrown.suppressedAnywhere().isEmpty())
        assertEquals(1, bodies.size)
        val main = requireNotNull(db.dao().outboxMessage("main"))
        val conf = requireNotNull(db.dao().outboxMessage("conf"))
        assertEquals("UNCERTAIN", main.state)
        assertEquals("UNCERTAIN", conf.state)
        assertEquals(1, main.attempts)
        assertEquals("Pedido #1\n\nResposta", main.body)
        // E uma nova passada não reenvia nada.
        assertEquals(null, OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L }).dispatch("main", listOf("conf")))
        assertEquals(1, bodies.size)
    }

    @Test fun `real job cancellation after Sent with tracksSendStart and sendStarted still records SENT`() = runBlocking {
        seedGroup()
        lateinit var dispatchJob: Job
        val (adapter, bodies) = recording {
            val outboxSend = requireNotNull(currentCoroutineContext()[OutboxSend])
            outboxSend.tracksSendStart.set(true)
            outboxSend.sendStarted.set(true)
            dispatchJob.cancel()
            SendResult.Sent
        }
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L })
        dispatchJob = launch(start = CoroutineStart.LAZY) {
            dispatcher.dispatch("main", withConfirmations = listOf("conf"))
        }
        dispatchJob.start()
        dispatchJob.join()

        assertTrue(dispatchJob.isCancelled)
        assertEquals(1, bodies.size)
        assertEquals("SENT", db.dao().outboxMessage("main")?.state)
        assertEquals("SENT", db.dao().outboxMessage("conf")?.state)
    }

    @Test fun `failure while recording a cancel decision does not turn the group back into PENDING`() = runBlocking {
        seedGroup()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_cancel_0450 BEFORE UPDATE OF state ON outbox " +
                "WHEN NEW.state = 'CANCELLED' " +
                "BEGIN SELECT RAISE(ABORT, 'cancel boom'); END",
        )
        val (adapter, bodies) = recording()
        var pauseCalls = 0
        // A pausa foi decidida (2ª checagem = true): a decisão é "não enviar", nunca "tentar de novo".
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { ++pauseCalls > 1 }, now = { 5_000L })

        val caught = runCatching { dispatcher.dispatch("main", withConfirmations = listOf("conf")) }.exceptionOrNull()

        assertTrue("$caught", caught is SQLiteException && caught.message?.contains("cancel boom") == true)
        assertTrue(caught!!.suppressedAnywhere().isEmpty())
        assertTrue(bodies.isEmpty())
        assertEquals("UNCERTAIN", db.dao().outboxMessage("main")?.state)
        assertEquals("UNCERTAIN", db.dao().outboxMessage("conf")?.state)
    }

    @Test fun `adapter that does not track send start keeps UNCERTAIN on cancellation as before`() = runBlocking {
        seedGroup()
        val (adapter, bodies) = recording { throw CancellationException("adaptador sem marca de envio") }
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L })

        val caught = runCatching { dispatcher.dispatch("main", withConfirmations = listOf("conf")) }.exceptionOrNull()

        assertTrue("$caught", caught is CancellationException)
        assertEquals(1, bodies.size)
        assertEquals("UNCERTAIN", db.dao().outboxMessage("main")?.state)
        assertEquals("UNCERTAIN", db.dao().outboxMessage("conf")?.state)
    }

    @Test fun `error thrown by the adapter after entering it is uncertain Failed and never unclaimed`() = runBlocking {
        seedGroup()
        val (adapter, bodies) = recording { throw IllegalStateException("adapter boom") }
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 5_000L })

        val result = dispatcher.dispatch("main", withConfirmations = listOf("conf"))

        assertEquals(SendResult.Failed("Resultado incerto; verifique a conversa antes de qualquer novo envio."), result)
        assertEquals(1, bodies.size)
        assertEquals("UNCERTAIN", db.dao().outboxMessage("main")?.state)
        assertEquals("UNCERTAIN", db.dao().outboxMessage("conf")?.state)
        assertEquals(1, db.dao().outboxMessage("main")?.attempts)
    }

    @Test fun `tray unreadable after the send started is not handed back for retry`() = runBlocking {
        seedGroup(mainAttempts = 2, partnerAttempts = 2)
        val (adapter, _) = recording {
            val send = currentCoroutineContext()[OutboxSend]!!
            send.tracksSendStart.set(true)
            send.sendStarted.set(true)
            send.trayUnreadable = true
            SendResult.Unavailable("Notificação indisponível")
        }
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, retryUnavailable = true, now = { 5_000L })

        dispatcher.dispatch("main", withConfirmations = listOf("conf"))

        // Com a marca de envio ligada o caminho de "bandeja ilegível" não vale: sem tentativa sobrando, encerra como FAILED.
        assertEquals("FAILED", db.dao().outboxMessage("main")?.state)
        assertEquals("FAILED", db.dao().outboxMessage("conf")?.state)
        assertFalse(db.dao().outboxMessage("main")?.state == "PENDING")
    }

    @Test fun `tray unreadable before the send started still returns the group to PENDING plus one second`() = runBlocking {
        seedGroup(mainAttempts = 2, partnerAttempts = 2)
        val (adapter, _) = recording {
            val send = currentCoroutineContext()[OutboxSend]!!
            send.tracksSendStart.set(true)
            send.trayUnreadable = true
            SendResult.Unavailable("Notificação indisponível")
        }
        val dispatcher = OutboxDispatcher(db, adapter, pauseGate = { false }, retryUnavailable = true, now = { 5_000L })

        dispatcher.dispatch("main", withConfirmations = listOf("conf"))

        val main = requireNotNull(db.dao().outboxMessage("main"))
        val conf = requireNotNull(db.dao().outboxMessage("conf"))
        assertEquals("PENDING", main.state)
        assertEquals("PENDING", conf.state)
        assertEquals(2, main.attempts)
        assertEquals(2, conf.attempts)
        assertEquals(6_000L, main.nextAttemptAt)
        assertEquals(6_000L, conf.nextAttemptAt)
        assertEquals("Resposta", main.body)
    }

    @Test fun `dispatcher plus real adapter cancelled before effect returns row to PENDING and sends once on retry`() = runBlocking {
        val current = notification()
        var authorizedCalls = 0
        val (adapter, batch) = adapterFor(current, authorized = {
            if (++authorizedCalls == 1) throw CancellationException("cancelado antes de qualquer efeito")
            true
        })
        db.dao().enqueue(OutboxEntity("reply:real-1", batch.identityHash, "Resposta local", "reply:real-1"))

        val caught = runCatching {
            OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 2_000L }).dispatch("reply:real-1")
        }.exceptionOrNull()

        assertTrue("$caught", caught is CancellationException)
        assertTrue("nada saiu", shadowOf(appContext).broadcastIntents.isEmpty())
        val row = requireNotNull(db.dao().outboxMessage("reply:real-1"))
        assertEquals("PENDING", row.state)
        assertEquals(0, row.attempts)

        // Segunda passada (o serviço religou): a resposta sai normalmente, uma única vez.
        assertEquals(SendResult.Sent, OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 2_000L }).dispatch("reply:real-1"))
        assertEquals(1, shadowOf(appContext).broadcastIntents.size)
        assertEquals("SENT", db.dao().outboxMessage("reply:real-1")?.state)
    }

    @Test fun `dispatcher plus real adapter cancelled after effect keeps UNCERTAIN and never resends`() = runBlocking {
        val current = notification()
        val (adapter, batch) = adapterFor(current, deliver = { effect ->
            effect()
            throw CancellationException("cancelado depois do PendingIntent.send()")
        })
        db.dao().enqueue(OutboxEntity("reply:real-2", batch.identityHash, "Resposta local", "reply:real-2"))

        val caught = runCatching {
            OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 2_000L }).dispatch("reply:real-2")
        }.exceptionOrNull()

        assertTrue("$caught", caught is CancellationException)
        assertEquals("o efeito externo rodou uma vez", 1, shadowOf(appContext).broadcastIntents.size)
        val row = requireNotNull(db.dao().outboxMessage("reply:real-2"))
        assertEquals("UNCERTAIN", row.state)
        assertEquals(1, row.attempts)

        assertEquals(null, OutboxDispatcher(db, adapter, pauseGate = { false }, now = { 2_000L }).dispatch("reply:real-2"))
        assertEquals(1, shadowOf(appContext).broadcastIntents.size)
    }
}
