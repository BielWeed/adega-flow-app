package com.barberflow.app.messaging

import androidx.room.Room
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 31/12/2026 (portado do Barber Flow): o serviço cancelado (`onDestroy`) no meio de uma transação. O Room devolve o cancelamento
 * na hora e a transação grava depois, sozinha. A pausa de 300 ms dentro do bloco garante essa ordem, que no CI só acontecia de
 * vez em quando.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CanceladoDuranteAGravacaoTest : OwnerNoticeHarness() {
    private val events = CopyOnWriteArrayList<String>()
    private lateinit var settings: MessagingSettings
    private var t: Long = clock

    /** Chamado no fio do banco, logo antes de cada comando SQL. */
    @Volatile private var onSql: (String) -> Unit = {}

    @Before
    fun setupSettings() {
        settings = MessagingSettings(context).apply { operationalEnabled = true; paused = false; setListenerConnected(true) }
        // O mesmo banco já preenchido, reaberto com a escuta dos comandos.
        val name = db.openHelper.databaseName
        db.close()
        db = Room.databaseBuilder(context, AppDatabase::class.java, name).setQueryCallback({ sql, _ -> onSql(sql) }, { it.run() }).build()
        bindings = ConversationBindings(db)
    }

    @After
    fun disconnect() {
        settings.setListenerConnected(false)
    }

    /** Cancela o escopo de fora e segura o fio da transação, para o cancelamento chegar ao chamador antes do COMMIT. */
    private fun CoroutineScope.cancelAndHold() {
        cancel()
        Thread.sleep(300)
    }

    private fun attempt(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val service = CoroutineScope(Job() + Dispatchers.IO)
        service.launch {
            try {
                db.runCommittedTransaction<Unit>({ true }, { events += "pós-commit" }) {
                    try {
                        block(service)
                    } finally {
                        events += "fim do bloco"
                    }
                }
                events += "seguiu"
            } catch (_: CancellationException) {
                events += "cancelado"
            } catch (error: Exception) {
                events += error.javaClass.simpleName
            }
        }.join()
    }

    private fun proc(
        pacing: ReplyPacing = ReplyPacing.None,
        adapter: MessagingAdapter = fake,
        notificationDismissed: suspend () -> Boolean = { false },
        snapshotCurrent: suspend () -> Boolean = { true },
    ) = OperationalMessageProcessor(
        db = db,
        adapter = adapter,
        notificationDismissed = notificationDismissed,
        enabled = { true },
        now = { t },
        settings = settings,
        replyPacing = pacing,
        snapshotCurrent = snapshotCurrent,
        conversationEngine = orderEngine(),
        onOwnerNotice = { notice -> OwnerNoticeDelivery.deliver(context, db, notice) },
    )

    /** Espera a transação solta (sem o conserto ela termina depois): esta entra na fila do banco atrás dela. */
    private suspend fun waitLooseTransaction() = db.runCommittedTransaction<Unit>({ false }, {}) { }

    @Test(timeout = 30_000)
    fun `cancelado no meio do bloco grava e roda o pos-commit antes de voltar`() {
        attempt { service ->
            service.cancelAndHold()
            db.dao().saveClient(ClientEntity("gravado", "Gravado", ""))
        }
        assertEquals(listOf("fim do bloco", "pós-commit", "cancelado"), events.toList())
        assertNotNull(runBlocking { db.dao().client("gravado") })
    }

    @Test(timeout = 30_000)
    fun `cancelado e desfeito nao roda o pos-commit`() {
        attempt { service ->
            db.dao().saveClient(ClientEntity("desfeito", "Desfeito", ""))
            service.cancelAndHold()
            awaitCancellation()
        }
        assertEquals(listOf("fim do bloco", "cancelado"), events.toList())
        assertNull(runBlocking { db.dao().client("desfeito") })
    }

    /** Com a conferência adiada, a chave estrangeira só falha no COMMIT, depois de o bloco terminar bem. */
    private fun orphan() {
        db.openHelper.writableDatabase.execSQL("PRAGMA defer_foreign_keys = ON")
        db.openHelper.writableDatabase.execSQL("UPDATE products SET categoryId = 'nao-existe'")
    }

    // Um teste por COMMIT que falha: depois dele a conexão fica com a transação aberta e o próximo BEGIN é recusado.
    @Test(timeout = 30_000)
    fun `commit que falha sem cancelamento chega ao chamador e nao roda o pos-commit`() {
        attempt { orphan() }
        assertEquals(listOf("fim do bloco", "SQLiteConstraintException"), events.toList())
    }

    @Test(timeout = 30_000)
    fun `commit que falha com cancelamento nao roda o pos-commit`() {
        attempt { service ->
            orphan()
            service.cancelAndHold()
        }
        assertEquals(listOf("fim do bloco", "cancelado"), events.toList())
    }

    @Test(timeout = 30_000)
    fun `cliente que pede a loja avisa o dono mesmo com o servico encerrado no meio da gravacao`() {
        runBlocking {
            proc().process(batch(chat, event("oi", "oi", t)))
            assertNull(storeRequestPosted())
            t += 60_000L
            val service = CoroutineScope(Job() + Dispatchers.IO)
            var held = false
            val processor = proc(snapshotCurrent = {
                // Só depois de gravado o pedido: antes disso a transação interna do coordenador vê o cancelamento e desfaz tudo.
                if (!held && db.inTransaction() && db.dao().conversation(chat)?.step == "HANDOFF") {
                    held = true
                    service.cancelAndHold()
                }
                true
            })
            service.launch { processor.process(batch(chat, event("pedido", "atendente", t))) }.join()
            assertTrue("o cancelamento precisa cair dentro da transação, depois do pedido", held)
            waitLooseTransaction()
            assertEquals("o pedido foi gravado", "HANDOFF", db.dao().conversation(chat)?.step)
            assertNotNull("e o dono precisa do aviso", storeRequestPosted())
        }
    }

    /** Pedido gravado, com a confirmação ainda na fila: a notificação sumiu durante a espera do envio. */
    private suspend fun confirmationStaysQueued(): OperationalBatch {
        say(chat, *untilReview)
        t = clock + 60_000L
        var valid = true
        val confirm = batch(chat, event("conf", "1", t))
        proc(pacing = ReplyPacing { valid = false }, snapshotCurrent = { valid }).process(confirm)
        assertEquals(1, allOrders().size)
        assertEquals("PENDING", db.dao().outboxMessage("reply:conf")?.state)
        assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
        return confirm
    }

    /** Encerra o serviço no instante em que a confirmação é cancelada no banco. */
    private suspend fun stopWhileCancelling(action: suspend () -> Unit) =
        stopWhileWriting("UPDATE outbox SET state='CANCELLED'", "CANCELLED", action)

    /** Encerra o serviço no instante do comando [command], que deixa a confirmação em [finalState]. */
    private suspend fun stopWhileWriting(command: String, finalState: String, action: suspend () -> Unit) {
        val service = CoroutineScope(Job() + Dispatchers.IO)
        var held = false
        onSql = { sql ->
            if (!held && sql.startsWith(command) && db.inTransaction()) {
                held = true
                service.cancelAndHold()
            }
        }
        service.launch { action() }.join()
        onSql = {}
        assertTrue("o cancelamento precisa cair dentro da gravação", held)
        waitLooseTransaction()
        assertEquals(finalState, db.dao().outboxMessage("reply:conf")?.state)
        assertEquals("o dono precisa saber que a confirmação não saiu", 1, settings.dismissedConfirmationWarnings.size)
    }

    @Test(timeout = 30_000)
    fun `confirmacao que nao saiu avisa o dono mesmo com o servico encerrado no meio`() {
        runBlocking {
            confirmationStaysQueued()
            stopWhileCancelling { proc().closeUnsentConfirmations(chat) }
        }
    }

    @Test(timeout = 30_000)
    fun `confirmacao vencida avisa o dono mesmo com o servico encerrado no meio`() {
        runBlocking {
            val confirm = confirmationStaysQueued()
            t += 2 * 60 * 60_000L
            stopWhileCancelling { proc().process(confirm) }
        }
    }

    private fun unavailable(reason: String, onSend: () -> Unit = {}) = object : MessagingAdapter {
        override suspend fun send(conversationId: String, body: String): SendResult {
            onSend()
            return SendResult.Unavailable(reason)
        }
    }

    /** A próxima tentativa de enviar a confirmação é a última. */
    private fun onlyOneAttemptLeft() =
        db.openHelper.writableDatabase.execSQL("UPDATE outbox SET attempts = 2 WHERE id = 'reply:conf'")

    @Test(timeout = 30_000)
    fun `confirmacao que falhou na ultima tentativa avisa o dono mesmo com o servico encerrado`() {
        runBlocking {
            val confirm = confirmationStaysQueued()
            onlyOneAttemptLeft()
            stopWhileWriting("UPDATE outbox SET state=?", "FAILED") {
                proc(adapter = unavailable("sem notificação")).process(confirm)
            }
        }
    }

    @Test(timeout = 30_000)
    fun `confirmacao recusada pelo limite de envio avisa o dono mesmo com o servico encerrado`() {
        runBlocking {
            val confirm = confirmationStaysQueued()
            stopWhileWriting("UPDATE outbox SET state=?", "CANCELLED") {
                proc(adapter = unavailable(MessagingSettings.RATE_LIMIT_UNAVAILABLE_REASON)).process(confirm)
            }
        }
    }

    @Test(timeout = 30_000)
    fun `confirmacao cancelada com a conversa pausada avisa o dono mesmo com o servico encerrado`() {
        runBlocking {
            val confirm = confirmationStaysQueued()
            stopWhileCancelling {
                proc(pacing = ReplyPacing {
                    db.openHelper.writableDatabase.execSQL("UPDATE messaging_bindings SET paused = 1")
                }).process(confirm)
            }
        }
    }

    @Test(timeout = 30_000)
    fun `confirmacao que falhou avisa o dono se o servico parar enquanto confere a notificacao`() {
        runBlocking {
            val confirm = confirmationStaysQueued()
            onlyOneAttemptLeft()
            var valid = true
            val service = CoroutineScope(Job() + Dispatchers.IO)
            var checked = false
            val processor = proc(
                adapter = unavailable("sem notificação") { valid = false },
                notificationDismissed = {
                    checked = true
                    service.cancel()
                    awaitCancellation()
                },
                snapshotCurrent = { valid },
            )
            service.launch { processor.process(confirm) }.join()
            assertTrue("o serviço precisa parar durante a conferência", checked)
            assertEquals("FAILED", db.dao().outboxMessage("reply:conf")?.state)
            assertEquals("o dono precisa saber que a confirmação não saiu", 1, settings.dismissedConfirmationWarnings.size)
        }
    }

    @Test(timeout = 30_000)
    fun `servico encerrado com a confirmacao ainda na fila nao avisa a toa`() {
        runBlocking {
            val confirm = confirmationStaysQueued()
            val service = CoroutineScope(Job() + Dispatchers.IO)
            service.launch {
                proc(pacing = ReplyPacing {
                    service.cancel()
                    awaitCancellation()
                }).process(confirm)
            }.join()
            assertEquals("PENDING", db.dao().outboxMessage("reply:conf")?.state)
            assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
        }
    }

    /** A confirmação vence na fila com o pedido já em [status]: sai da fila sem incomodar o dono. */
    private fun expiredWithoutWarning(status: String) = runBlocking {
        val confirm = confirmationStaysQueued()
        db.openHelper.writableDatabase.execSQL("UPDATE orders SET status = '$status'")
        t += 2 * 60 * 60_000L
        proc().process(confirm)
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:conf")?.state)
        assertTrue("pedido encerrado não pede aviso", settings.dismissedConfirmationWarnings.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `confirmacao vencida de pedido ja entregue nao avisa a toa`() = expiredWithoutWarning("DELIVERED")

    @Test(timeout = 30_000)
    fun `confirmacao vencida de pedido ja cancelado nao avisa a toa`() = expiredWithoutWarning("CANCELLED")
}
