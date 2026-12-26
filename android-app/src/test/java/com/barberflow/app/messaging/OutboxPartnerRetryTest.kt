package com.barberflow.app.messaging

import com.barberflow.app.conversation.HumanWaiting
import com.barberflow.app.conversation.OutboxDispatcher
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OutboxPartnerRetryTest : OwnerNoticeHarness() {
    private lateinit var settings: MessagingSettings
    private var t: Long = clock
    private var expected: ConversationBinding? = null

    private val handoffBody =
        "Certo! Já avisei a *Adega do Zé*. Alguém vai te responder por aqui em breve. " +
            "Se quiser voltar ao atendimento automático, é só mandar o número 0. 👋"

    @Before
    fun setupRetryTests() {
        settings = MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        t = clock
        expected = null
    }

    @After
    fun teardownRetryTests() {
        settings.setListenerConnected(false)
    }

    private fun gatedAdapter(sendEffect: (String, String) -> SendResult): MessagingAdapter =
        object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult = deliverOperationalReply(
                bindings = bindings,
                settings = settings,
                expected = expected,
                conversationId = conversationId,
                now = { t },
                extraPermitted = { true },
                effect = { sendEffect(conversationId, body) },
            )
        }

    private fun processorWith(
        adapter: MessagingAdapter,
        pacing: ReplyPacing = ReplyPacing.None,
        snapshotCurrent: suspend () -> Boolean = { true },
    ) = OperationalMessageProcessor(
        db = db,
        adapter = adapter,
        enabled = { !settings.paused },
        now = { t },
        onDispatch = { expected = it },
        settings = settings,
        replyPacing = pacing,
        snapshotCurrent = snapshotCurrent,
        conversationEngine = orderEngine(),
        onOwnerNotice = { notice -> OwnerNoticeDelivery.deliver(context, db, notice) },
    )

    private suspend fun askStoreAndSeed(
        noticeAttempts: Int,
        vararg partners: Triple<String, String, Int>,
    ) {
        processorWith(gatedAdapter { id, body ->
            fake.sent += id to body
            SendResult.Sent
        }).process(batch(chat, event("ask", "atendente", t)))
        fake.sent.clear()
        for ((id, body, attempts) in partners) {
            db.dao().enqueue(
                OutboxEntity(id, chat, body, "confirm:$id|o:$id", attempts = attempts),
            )
        }
        db.dao().enqueue(
            OutboxEntity(
                "reply:n",
                chat,
                handoffBody,
                HumanWaiting.handoffKey(chat, t, "n"),
                attempts = noticeAttempts,
            ),
        )
    }

    @Test
    fun `exhausted partner fails without killing main handoff notice on its first attempt`() = runBlocking {
        askStoreAndSeed(
            noticeAttempts = 0,
            Triple("reply:p", "Pedido #14 confirmado", 2),
        )
        val sentBodies = mutableListOf<String>()
        var call = 0
        val flaky = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult {
                call++
                if (call == 1) return SendResult.Unavailable("sem notificação")
                sentBodies += body
                return SendResult.Sent
            }
        }
        val dispatcher = { OutboxDispatcher(db, flaky, pauseGate = { false }, retryUnavailable = true, now = { t }) }

        assertTrue(dispatcher().dispatch("reply:n", listOf("reply:p")) is SendResult.Unavailable)

        val noticeAfterFail = requireNotNull(db.dao().outboxMessage("reply:n"))
        assertEquals("PENDING", noticeAfterFail.state)
        assertEquals(1, noticeAfterFail.attempts)
        assertEquals(t + 1_000L, noticeAfterFail.nextAttemptAt)
        assertEquals(handoffBody, noticeAfterFail.body)

        val partnerAfterFail = requireNotNull(db.dao().outboxMessage("reply:p"))
        assertEquals("FAILED", partnerAfterFail.state)
        assertEquals(3, partnerAfterFail.attempts)

        t += 1_000L
        assertEquals(SendResult.Sent, dispatcher().dispatch("reply:n", listOf("reply:p")))
        assertEquals("parceira esgotada não é reenviada", listOf(handoffBody), sentBodies)
        assertEquals("SENT", db.dao().outboxMessage("reply:n")?.state)
        assertEquals(2, db.dao().outboxMessage("reply:n")?.attempts)
        assertEquals("FAILED", db.dao().outboxMessage("reply:p")?.state)
        assertEquals(3, db.dao().outboxMessage("reply:p")?.attempts)
    }

    @Test
    fun `exhausted main notice fails while fresh partner returns to pending`() = runBlocking {
        askStoreAndSeed(
            noticeAttempts = 2,
            Triple("reply:p", "Pedido #14 confirmado", 0),
        )
        val unavailable = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult =
                SendResult.Unavailable("sem notificação")
        }

        val result = OutboxDispatcher(db, unavailable, pauseGate = { false }, retryUnavailable = true, now = { t })
            .dispatch("reply:n", listOf("reply:p"))
        assertTrue(result is SendResult.Unavailable)

        val noticeRow = requireNotNull(db.dao().outboxMessage("reply:n"))
        assertEquals("FAILED", noticeRow.state)
        assertEquals(3, noticeRow.attempts)
        assertEquals(handoffBody, noticeRow.body)

        val partnerRow = requireNotNull(db.dao().outboxMessage("reply:p"))
        assertEquals("PENDING", partnerRow.state)
        assertEquals(1, partnerRow.attempts)
        assertEquals(t + 1_000L, partnerRow.nextAttemptAt)
    }

    @Test
    fun `mixed partner attempts fail only exhausted one and share backoff delay among surviving rows`() = runBlocking {
        askStoreAndSeed(
            noticeAttempts = 0,
            Triple("reply:p1", "Pedido #14 confirmado", 1),
            Triple("reply:p2", "Pedido #15 confirmado", 2),
        )
        val sentBodies = mutableListOf<String>()
        var call = 0
        val flaky = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult {
                call++
                if (call == 1) return SendResult.Unavailable("sem notificação")
                sentBodies += body
                return SendResult.Sent
            }
        }
        val dispatcher = { OutboxDispatcher(db, flaky, pauseGate = { false }, retryUnavailable = true, now = { t }) }

        assertTrue(dispatcher().dispatch("reply:n", listOf("reply:p1", "reply:p2")) is SendResult.Unavailable)

        val noticeRow = requireNotNull(db.dao().outboxMessage("reply:n"))
        val p1Row = requireNotNull(db.dao().outboxMessage("reply:p1"))
        val p2Row = requireNotNull(db.dao().outboxMessage("reply:p2"))
        assertEquals("PENDING", noticeRow.state)
        assertEquals(1, noticeRow.attempts)
        assertEquals(t + 5_000L, noticeRow.nextAttemptAt)
        assertEquals(handoffBody, noticeRow.body)
        assertEquals("PENDING", p1Row.state)
        assertEquals(2, p1Row.attempts)
        assertEquals(t + 5_000L, p1Row.nextAttemptAt)
        assertEquals("FAILED", p2Row.state)
        assertEquals(3, p2Row.attempts)

        t += 5_000L
        assertEquals(SendResult.Sent, dispatcher().dispatch("reply:n", listOf("reply:p1", "reply:p2")))
        assertEquals(listOf("Pedido #14 confirmado\n\n$handoffBody"), sentBodies)
        assertEquals("SENT", db.dao().outboxMessage("reply:n")?.state)
        assertEquals("SENT", db.dao().outboxMessage("reply:p1")?.state)
        assertEquals("FAILED", db.dao().outboxMessage("reply:p2")?.state)
    }

    @Test
    fun `when both main and partner are exhausted or cancelOnUnavailable is set neither retries`() = runBlocking {
        askStoreAndSeed(
            noticeAttempts = 2,
            Triple("reply:p", "Pedido #14 confirmado", 2),
        )
        val unavailable = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult =
                SendResult.Unavailable("sem notificação")
        }

        assertTrue(
            OutboxDispatcher(db, unavailable, pauseGate = { false }, retryUnavailable = true, now = { t })
                .dispatch("reply:n", listOf("reply:p")) is SendResult.Unavailable,
        )
        assertEquals("FAILED", db.dao().outboxMessage("reply:n")?.state)
        assertEquals("FAILED", db.dao().outboxMessage("reply:p")?.state)
        assertEquals(handoffBody, db.dao().outboxMessage("reply:n")?.body)

        db.dao().enqueue(OutboxEntity("reply:cp", chat, "Pedido #16 confirmado", "confirm:cp|o:cp", attempts = 0))
        db.dao().enqueue(OutboxEntity("reply:cn", chat, handoffBody, HumanWaiting.handoffKey(chat, t + 1, "cn"), attempts = 0))
        assertTrue(
            OutboxDispatcher(
                db,
                unavailable,
                pauseGate = { false },
                retryUnavailable = true,
                cancelOnUnavailable = true,
                now = { t },
            ).dispatch("reply:cn", listOf("reply:cp")) is SendResult.Unavailable,
        )
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:cn")?.state)
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:cp")?.state)
    }

    @Test
    fun `processor warns owner when exhausted partner fails while handoff notice returns to pending`() = runBlocking {
        say(chat, *untilReview)
        fake.sent.clear()
        t = clock + 60_000L

        var valid = true
        processorWith(
            adapter = gatedAdapter { id, body ->
                fake.sent += id to body
                SendResult.Sent
            },
            pacing = ReplyPacing { valid = false },
            snapshotCurrent = { valid },
        ).process(batch(chat, event("c1", "1", t)))
        assertEquals("PENDING", db.dao().outboxMessage("reply:c1")?.state)
        assertEquals(1, allOrders().size)

        // Simula a confirmação já na última tentativa antes de combinar com o aviso de atendente.
        db.openHelper.writableDatabase.execSQL(
            "UPDATE outbox SET attempts = 2 WHERE id = ?",
            arrayOf<Any>("reply:c1"),
        )

        t += 2_000L
        var attempt = 0
        val result = processorWith(
            adapter = gatedAdapter { id, body ->
                attempt++
                if (attempt == 1) {
                    SendResult.Unavailable("sem notificação")
                } else {
                    fake.sent += id to body
                    SendResult.Sent
                }
            },
        ).process(batch(chat, event("c1", "1", t - 2_000L), event("c2", "atendente", t)))

        assertTrue(result is SendResult.Unavailable)
        assertEquals("FAILED", db.dao().outboxMessage("reply:c1")?.state)
        assertEquals(3, db.dao().outboxMessage("reply:c1")?.attempts)
        assertEquals("PENDING", db.dao().outboxMessage("reply:c2")?.state)
        assertEquals(1, db.dao().outboxMessage("reply:c2")?.attempts)
        assertEquals(handoffBody, db.dao().outboxMessage("reply:c2")?.body)
        assertTrue(
            "loja deve ser avisada imediatamente que a confirmação falhou",
            settings.dismissedConfirmationWarnings.any { it.message.contains("não foi enviada") },
        )
        assertNull(db.dao().outboxMessage("reply:missing"))
    }
}
