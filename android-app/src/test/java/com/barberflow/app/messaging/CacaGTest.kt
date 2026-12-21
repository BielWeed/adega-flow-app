package com.barberflow.app.messaging

import androidx.sqlite.db.SimpleSQLiteQuery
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

/**
 * Caça G (20/12/2026), vinda do Barber Flow: achados da segunda leitura do Gemini na revisão do Salão 0.5.29, conferidos
 * no BF e portados para a Adega. G2: o teto de 25 falas pegava as MAIS ANTIGAS.
 * Cada teste de defeito falha no código anterior à correção; os "control" travam o que já valia. Relógio `t`; só nomes
 * inventados. Banco, motor da adega e processador são os de verdade.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CacaGTest : OwnerNoticeHarness() {
    private lateinit var settings: MessagingSettings
    private var t: Long = clock
    private var expected: ConversationBinding? = null
    private val minute = 60_000L

    /** O mesmo caminho do aparelho: o envio só sai se `deliverIfCurrent` deixar (vínculo, pausa, sessão). */
    private val gated = object : MessagingAdapter {
        override suspend fun send(conversationId: String, body: String): SendResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expected,
            conversationId = conversationId,
            now = { t },
            extraPermitted = { true },
            effect = {
                fake.sent += conversationId to body
                SendResult.Sent
            },
        )
    }

    private fun proc(snapshotCurrent: suspend () -> Boolean = { true }) = OperationalMessageProcessor(
        db = db,
        adapter = gated,
        enabled = { !settings.paused },
        now = { t },
        onDispatch = { expected = it },
        settings = settings,
        snapshotCurrent = snapshotCurrent,
        conversationEngine = orderEngine(),
        onOwnerNotice = { notice -> OwnerNoticeDelivery.deliver(context, db, notice) },
    )

    /** O processador do serviço com o ouvinte caído: `authorized()` é falso (ver WhatsAppNotificationService). */
    private fun processorWithListenerDown(snapshotCurrent: suspend () -> Boolean = { true }) = OperationalMessageProcessor(
        db = db,
        adapter = gated,
        enabled = { false },
        now = { t },
        settings = settings,
        snapshotCurrent = snapshotCurrent,
        conversationEngine = orderEngine(),
    )

    private fun eventSeen(key: String): Boolean =
        db.openHelper.writableDatabase.query(
            SimpleSQLiteQuery("SELECT 1 FROM inbound_events WHERE eventKey = ? LIMIT 1", arrayOf<Any>(key)),
        ).use { it.moveToFirst() }

    private suspend fun binding(id: String = chat) = requireNotNull(db.dao().messagingBinding(id))

    /** `n` respostas do robô já enviadas (linhas SENT na fila) e o eco de cada uma como fala "própria" da notificação. */
    private suspend fun robotEchoes(n: Int, firstAt: Long, stepMs: Long, chatId: String = chat): List<OperationalEvent> =
        (0 until n).map { i ->
            val body = "Seu pedido está confirmado, número $i"
            db.dao().enqueue(OutboxEntity("echo-$chatId-$i", chatId, body, "echo-$chatId-$i", state = "SENT", attempts = 1))
            OperationalEvent("g-echo-$i", body, firstAt + i * stepMs, own = true)
        }

    @Before fun setupCacaG() {
        settings = MessagingSettings(context).apply { operationalEnabled = true; paused = false; setListenerConnected(true) }
        t = clock
        expected = null
    }

    @After fun teardownCacaG() {
        settings.setListenerConnected(false)
    }

    // ---------- G2: o teto de 25 falas guarda as MAIS RECENTES ----------

    @Test fun `caca G2 - process - more than 25 carried events - the latest owner speech still keeps the robot silent`() = runBlocking {
        t = clock
        val echoes = robotEchoes(30, firstAt = clock - 50 * minute, stepMs = 10_000L)
        val speech = event("g2a-own", "Pode deixar que eu atendo", own = true, time = clock - 20 * minute)
        assertNull(proc().process(batch(chat, event("g2a-m1", "oi", clock - 1_000L)), emptyMap(), echoes + speech))
        assertTrue("o robô não pode responder por cima da dona: ${fake.sent}", fake.sent.isEmpty())
        assertTrue(binding().paused)
        assertEquals("a pausa conta da última fala da dona", speech.timestamp, binding().pausedAt)
    }

    @Test fun `caca G2 - process - more than 25 carried owner speeches - the pause counts from the newest`() = runBlocking {
        t = clock
        val speeches = (0 until 30).map { i ->
            event("g2b-own$i", "Falei de novo $i", own = true, time = clock - 50 * minute + i * minute)
        }
        assertNull(proc().process(batch(chat, event("g2b-m1", "oi", clock - 1_000L)), emptyMap(), speeches))
        assertTrue(fake.sent.isEmpty())
        assertEquals(speeches.last().timestamp, binding().pausedAt)
    }

    @Test fun `caca G2 - dismissed notification - more than 25 carried events - the latest owner speech still pauses the chat`() = runBlocking {
        t = clock
        val echoes = robotEchoes(30, firstAt = clock - 50 * minute, stepMs = 10_000L)
        val speech = event("g2c-own", "Pode deixar que eu atendo", own = true, time = clock - 20 * minute)
        proc().recordOwnerSpeechOfStaleBatch(batch(chat, speech), echoes)
        assertTrue("a fala mais recente da dona tem que pausar a conversa", binding().paused)
        assertEquals(speech.timestamp, binding().pausedAt)
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `caca G2 - control - up to 25 carried events behave as before`() = runBlocking {
        t = clock
        val echoes = robotEchoes(24, firstAt = clock - 50 * minute, stepMs = 10_000L)
        val speech = event("g2d-own", "Pode deixar que eu atendo", own = true, time = clock - 20 * minute)
        assertNull(proc().process(batch(chat, event("g2d-m1", "oi", clock - 1_000L)), emptyMap(), echoes + speech))
        assertTrue(fake.sent.isEmpty())
        assertEquals(speech.timestamp, binding().pausedAt)
    }
}
