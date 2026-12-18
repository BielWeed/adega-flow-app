package com.barberflow.app.messaging

import com.barberflow.app.adega.data.StoreSettingsEntity
import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.data.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class OperationalMessageProcessorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings
    private val chat = "wa:" + "a".repeat(64)
    private val clock = Instant.parse("2026-09-16T12:00:00Z").toEpochMilli()
    private val fake = FakeMessagingAdapter()
    private fun event(id: String, body: String = "oi", own: Boolean = false, time: Long = clock) = OperationalEvent(id, body, time, own)
    private fun batch(vararg events: OperationalEvent) = OperationalBatch(chat, OperationalIdentitySource.SHORTCUT, "Cliente", events.toList())
    private fun processor(gate: suspend () -> Boolean = { true }) = OperationalMessageProcessor(db, fake, gate, now = { clock })
    private fun hasInboundEvent(eventKey: String): Boolean =
        db.openHelper.writableDatabase.query(
            SimpleSQLiteQuery("SELECT 1 FROM inbound_events WHERE eventKey = ? LIMIT 1", arrayOf<Any>(eventKey)),
        ).use { cursor -> cursor.moveToFirst() }
    private fun open() = Room.databaseBuilder(context, AppDatabase::class.java, "op-proc.db").build()

    @Before fun setup() = runBlocking {
        context.deleteDatabase("op-proc.db")
        db = open()
        bindings = ConversationBindings(db)
        db.dao().saveSettings(BotSettingsEntity(paused = true)) // Simulator consent must not authorize or block real mode.
        // Loja cadastrada: sem ela o robô fica calado (regra da Fase 5).
        db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste"))
        db.dao().saveClient(ClientEntity("client", "Cliente", ""))
        bindings.observe(chat, "Cliente", clock)
        assertTrue(bindings.link(chat, "client"))
        assertTrue(bindings.resume(chat, 0))
    }
    @After fun teardown() { db.close(); context.deleteDatabase("op-proc.db") }

    @Test fun `pending unavailable reply survives restart without replaying booking transition`() = runBlocking {
        var time = clock
        val unavailable = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String) = SendResult.Unavailable("No current action")
        }
        val snapshot = batch(event("retry-start"))
        assertTrue(OperationalMessageProcessor(db, unavailable, { true }, { time }).process(snapshot) is SendResult.Unavailable)
        assertEquals("PENDING", db.dao().outboxMessage("reply:retry-start")!!.state)
        val session = db.dao().conversation(chat)!!
        db.close()
        db = open()
        bindings = ConversationBindings(db)
        assertNull(OperationalMessageProcessor(db, fake, { true }, { time }).process(snapshot))
        time += 1000
        assertEquals(SendResult.Sent, OperationalMessageProcessor(db, fake, { true }, { time }).process(snapshot))
        assertEquals(session, db.dao().conversation(chat))
        assertEquals(1, db.dao().outboxMessages().size)
        assertEquals(2, db.dao().outboxMessage("reply:retry-start")!!.attempts)
        assertEquals(1, fake.sent.size)
    }

    private fun clientCount(): Int =
        db.openHelper.writableDatabase.query(SimpleSQLiteQuery("SELECT COUNT(*) FROM clients")).use { c ->
            c.moveToFirst(); c.getInt(0)
        }

    @Test fun `store not registered keeps robot silent without creating a provisional client`() = runBlocking {
        val newChat = "wa:" + "e".repeat(64)
        bindings.observe(newChat, "Maria", clock - 2_000)
        db.store().upsertSettings(StoreSettingsEntity(storeName = "  "))
        val before = clientCount()
        val first = batch(event("novo-oi", time = clock - 1_000)).copy(identityHash = newChat, displayLabel = "Maria")

        processor().process(first)

        assertEquals("nenhum cliente provisório pode nascer com a loja sem cadastro", before, clientCount())
        assertNull("a conversa continua sem cliente ligado", bindings.get(newChat)?.clientId)
        assertTrue("o evento fica reivindicado", hasInboundEvent("novo-oi"))
        assertNull(db.dao().conversation(newChat))
        assertTrue(db.dao().outboxMessages().isEmpty())
        assertTrue(fake.sent.isEmpty())

        // Cadastrar a loja depois não faz o robô responder atrasado a mesma mensagem.
        db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste"))
        processor().process(first)
        assertTrue("mensagem antiga não ganha resposta atrasada", fake.sent.isEmpty())

        // Controle positivo: mensagem nova com a loja cadastrada é atendida normalmente.
        val second = batch(event("novo-oi-2", time = clock)).copy(identityHash = newChat, displayLabel = "Maria")
        assertEquals(SendResult.Sent, processor().process(second))
        assertEquals(before + 1, clientCount())
    }

    @Test fun `consent disabled paused unlinked and blocked never create session or send`() = runBlocking {
        val blockedChat = "wa:" + "b".repeat(64)
        bindings.observe(blockedChat, "Spam", clock - 10)
        assertTrue(bindings.block(blockedChat))
        processor { false }.process(batch(event("disabled")))
        bindings.pause(chat)
        processor().process(batch(event("paused")))
        bindings.unlink(chat)
        processor().process(batch(event("unlinked")))
        processor().process(batch(event("blocked-msg")).copy(identityHash = blockedChat))
        assertNull(db.dao().conversation(chat))
        assertNull(db.dao().conversation(blockedChat))
        assertNull(bindings.get(blockedChat)?.clientId)
        assertTrue(db.dao().outboxMessages().isEmpty())
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `stale and future events cannot transition or send`() = runBlocking {
        processor().process(batch(event("old", time = clock - 300001)))
        processor().process(batch(event("future", time = clock + 1)))
        assertNull(db.dao().conversation(chat))
        assertTrue(fake.sent.isEmpty())
        assertEquals(SendResult.Sent, processor().process(batch(event("boundary", time = clock - 300000))))
    }

    @Test fun `duplicate delivery across concurrent instances never duplicates reply`() = runBlocking {
        coroutineScope {
            val one = async { processor().process(batch(event("once"))) }
            val two = async { processor().process(batch(event("once"))) }
            one.await(); two.await()
        }
        assertEquals(1, fake.sent.size)
        assertEquals(1, db.dao().outboxMessages().size)
    }

    @Test fun `relink before dispatch never sends old customer reply`() = runBlocking {
        db.dao().saveClient(ClientEntity("other", "Outro", ""))
        var changed = false
        val gate: suspend () -> Boolean = {
            if (!changed && !db.inTransaction() && db.dao().outboxMessages().isNotEmpty()) {
                changed = true
                bindings.unlink(chat)
                bindings.link(chat, "other")
                bindings.resume(chat, 0)
            }
            true
        }
        processor(gate).process(batch(event("old-customer")))
        assertEquals("other", bindings.get(chat)?.clientId)
        assertTrue(fake.sent.isEmpty())
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:old-customer")?.state)
    }

    @Test fun `own event while disabled persists human pause`() = runBlocking {
        processor { false }.process(batch(event("disabled-own", "resposta manual", own = true)))
        assertTrue(bindings.get(chat)!!.paused)
        processor().process(batch(event("later")))
        assertTrue(fake.sent.isEmpty())
        assertNull(db.dao().conversation(chat))
    }

    @Test fun `newly revealed own event pauses even when older than inbound watermark`() = runBlocking {
        processor().process(batch(event("newer-inbound", time = clock)))
        assertEquals(1, fake.sent.size)
        processor().process(batch(event("late-own", "manual", own = true, time = clock - 1), event("newer-inbound", time = clock)))
        assertTrue(bindings.get(chat)!!.paused)
        assertEquals(1, fake.sent.size)
    }

    @Test fun `blocked conversation ignores messages and unblock resumes on next message`() = runBlocking {
        val blockedChat = "wa:" + "d".repeat(64)
        var t = clock
        fun proc() = OperationalMessageProcessor(db, fake, { true }, now = { t })
        fun send(id: String, body: String, at: Long = t) =
            OperationalBatch(blockedChat, OperationalIdentitySource.SHORTCUT, "Contato", listOf(OperationalEvent(id, body, at, false)))

        bindings.observe(blockedChat, "Contato", t - 10)
        assertTrue(bindings.block(blockedChat))
        assertNull(proc().process(send("b1", "Oi")))
        assertNull(bindings.get(blockedChat)!!.clientId)
        assertTrue(fake.sent.isEmpty())

        t += 5_000L
        assertTrue(bindings.unblock(blockedChat, t))
        // Mensagem de antes do desbloqueio continua ignorada.
        assertNull(proc().process(send("b-old", "Oi antigo", at = t - 1)))
        assertTrue(fake.sent.isEmpty())

        t += 1_000L
        assertEquals(SendResult.Sent, proc().process(send("b2", "Oi agora")))
        assertNotNull(bindings.get(blockedChat)!!.clientId)
        assertEquals(1, fake.sent.size)
        assertTrue(fake.sent.single().second.contains("nome", ignoreCase = true))
    }

    @Test fun `resume after correcting ahead clock unblocks operational quota and replies to next message`() = runBlocking {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        try {
            val ahead = clock + 86_400_000L
            assertTrue(bindings.resume(chat, ahead - 10_000L))
            val aheadGen = requireNotNull(bindings.get(chat)).automationSince
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chat, ahead, aheadGen),
            )
            assertEquals(
                SendResult.Sent,
                OperationalMessageProcessor(db, fake, { true }, now = { ahead }, settings = settings)
                    .process(batch(event("ahead-hi", "oi", time = ahead))),
            )
            assertEquals(1, fake.sent.size)

            assertTrue(bindings.resume(chat, clock))
            val afterFix = clock + 5_000L
            assertEquals(
                SendResult.Sent,
                OperationalMessageProcessor(db, fake, { true }, now = { afterFix }, settings = settings)
                    .process(batch(event("after-clock-fix", "oi", time = afterFix))),
            )
            assertEquals(2, fake.sent.size)
        } finally {
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test fun `reprocessing event seen while disabled never creates provisional ghost client after enabling`() = runBlocking {
        val newChat = "wa:" + "5".repeat(64)
        bindings.observe(newChat, "Visitante", clock - 10_000L)
        val clientsBefore = db.dao().clients().first().size

        val pausedEvent = event("seen-while-paused", "oi", time = clock - 1_000L)
        val pausedBatch = OperationalBatch(newChat, OperationalIdentitySource.SHORTCUT, "Visitante", listOf(pausedEvent))
        assertNull(processor { false }.process(pausedBatch))
        assertTrue(hasInboundEvent("seen-while-paused"))
        assertNull(bindings.get(newChat)!!.clientId)
        assertEquals(0L, bindings.get(newChat)!!.lastProcessedAt)

        assertNull(processor { true }.process(pausedBatch))
        assertNull("Evento já visto durante pausa não pode criar cliente provisório fantasma", bindings.get(newChat)!!.clientId)
        assertEquals(clientsBefore, db.dao().clients().first().size)
        assertTrue(fake.sent.isEmpty())

        val freshEvent = event("fresh-after-enable", "oi de novo", time = clock)
        val freshBatch = OperationalBatch(newChat, OperationalIdentitySource.SHORTCUT, "Visitante", listOf(pausedEvent, freshEvent))
        assertEquals(SendResult.Sent, processor { true }.process(freshBatch))
        assertNotNull(bindings.get(newChat)!!.clientId)
        assertEquals(1, fake.sent.size)
    }

    @Test fun `own message different from outbox pauses`() = runBlocking {
        assertEquals(SendResult.Sent, processor().process(batch(event("m1", "oi", time = clock - 2))))
        assertEquals("SENT", db.dao().outboxMessage("reply:m1")?.state)
        val repliesBefore = fake.sent.size

        val result = processor().process(
            batch(
                event("owner-msg", "Pode deixar que eu te atendo por aqui", own = true, time = clock - 1),
                event("m2", "1", time = clock),
            ),
        )

        assertNull(result)
        assertTrue(bindings.get(chat)!!.paused)
        assertTrue(hasInboundEvent("owner-msg"))
        assertEquals(repliesBefore, fake.sent.size)
    }

    @Test fun `cancelled or pending outbox is not echo`() = runBlocking {
        assertNotEquals(-1L, db.dao().enqueue(OutboxEntity("cancelled-1", chat, "Texto cancelado", "cancelled-1", state = "CANCELLED")))
        assertNull(
            processor().process(
                batch(
                    event("own-cancelled", "Texto cancelado", own = true, time = clock - 1),
                    event("after-cancelled", "oi", time = clock),
                ),
            ),
        )
        assertTrue("Linha CANCELLED não pode contar como eco", bindings.get(chat)!!.paused)
        assertTrue(fake.sent.isEmpty())

        assertTrue(bindings.resume(chat, 0))
        assertNotEquals(-1L, db.dao().enqueue(OutboxEntity("pending-1", chat, "Texto pendente", "pending-1", state = "PENDING")))
        assertNull(
            processor().process(
                batch(
                    event("own-pending", "Texto pendente", own = true, time = clock - 1),
                    event("after-pending", "oi", time = clock),
                ),
            ),
        )
        assertTrue("Linha PENDING não pode contar como eco", bindings.get(chat)!!.paused)
        assertEquals("CANCELLED", db.dao().outboxMessage("pending-1")?.state)
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `robot echo while disabled does not pause`() = runBlocking {
        assertNotEquals(-1L, db.dao().enqueue(OutboxEntity("sent-before-disable", chat, "Olá! Como posso ajudar?", "sent-before-disable", state = "SENT", attempts = 1)))

        assertNull(
            processor { false }.process(
                batch(event("disabled-echo", "Olá! Como posso ajudar?", own = true, time = clock)),
            ),
        )

        assertFalse(bindings.get(chat)!!.paused)
        assertTrue(hasInboundEvent("disabled-echo"))
        assertTrue(fake.sent.isEmpty())
    }

    @Test fun `owner pause records diagnostic reason`() = runBlocking {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        try {
            val proc = OperationalMessageProcessor(db, fake, { true }, now = { clock }, settings = settings)
            assertEquals(SendResult.Sent, proc.process(batch(event("m1", "oi", time = clock - 2))))
            assertNull(
                proc.process(
                    batch(
                        event("owner-1", "Fala amigo, já te atendo", own = true, time = clock - 1),
                        event("m2", "1", time = clock),
                    ),
                ),
            )
            assertTrue(bindings.get(chat)!!.paused)
            assertEquals(
                "Você respondeu nesta conversa; o robô parou de responder nela (Cliente)",
                settings.lastDiagnostic,
            )
        } finally {
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test fun `silence reasons recorded without noise`() = runBlocking {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        try {
            fun proc(gate: suspend () -> Boolean = { true }) =
                OperationalMessageProcessor(db, fake, gate, now = { clock }, settings = settings)

            // Relógio adiantado
            assertNull(proc().process(batch(event("ahead", "oi", time = clock + 1_000L))))
            assertTrue(settings.lastDiagnostic.contains("adiantado", ignoreCase = true))
            assertTrue(settings.lastDiagnostic.endsWith("(Cliente)"))

            // Fora da janela de 5 minutos
            assertNull(proc().process(batch(event("old", "oi", time = clock - 300_001L))))
            assertTrue(settings.lastDiagnostic.contains("5 minutos"))
            assertTrue(settings.lastDiagnostic.endsWith("(Cliente)"))

            // Robô desligado
            assertNull(proc { false }.process(batch(event("off-1", "oi", time = clock - 10))))
            assertTrue(settings.lastDiagnostic.contains("Robô desligado"))
            assertTrue(settings.lastDiagnostic.endsWith("(Cliente)"))

            // Conversa pausada
            assertTrue(bindings.pause(chat))
            val pausedEvent = event("paused-1", "oi", time = clock - 5)
            assertNull(proc().process(batch(pausedEvent)))
            assertEquals(
                "Conversa com o dono; o robô não responde até você devolver (Cliente)",
                settings.lastDiagnostic,
            )

            // Evento repetido já visto não deve sobrescrever o diagnóstico (sem ruído).
            settings.diagnostic("Estado anterior")
            assertNull(proc().process(batch(pausedEvent)))
            assertEquals("Estado anterior", settings.lastDiagnostic)

            // Evento repetido já visto em conversa ativa também não grava ruído.
            assertTrue(bindings.resume(chat, 0))
            val activeEvent = event("active-1", "oi", time = clock)
            assertEquals(SendResult.Sent, proc().process(batch(activeEvent)))
            settings.diagnostic("Estado ativo")
            assertNull(proc().process(batch(activeEvent)))
            assertEquals("Estado ativo", settings.lastDiagnostic)
        } finally {
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test fun `old own event before resume does not repause conversation when robot is globally disabled`() = runBlocking {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        try {
            val ownAt1000 = Instant.parse("2026-09-16T13:00:00Z").toEpochMilli() // 10:00 America/Sao_Paulo
            val resumedAt1001 = Instant.parse("2026-09-16T13:01:00Z").toEpochMilli() // 10:01 America/Sao_Paulo
            val clientAt1002 = Instant.parse("2026-09-16T13:02:00Z").toEpochMilli() // 10:02 America/Sao_Paulo

            assertTrue(bindings.pause(chat))
            assertTrue(bindings.resume(chat, resumedAt1001))
            assertFalse(bindings.get(chat)!!.paused)
            assertEquals(resumedAt1001, bindings.get(chat)!!.automationSince)

            val disabledProcessor = OperationalMessageProcessor(
                db = db,
                adapter = fake,
                enabled = { false },
                now = { clientAt1002 },
                settings = settings,
            )
            val result = disabledProcessor.process(
                batch(
                    event("own-1000", "Já te respondi por aqui", own = true, time = ownAt1000),
                    event("client-1002", "oi", own = false, time = clientAt1002),
                ),
            )

            assertNull(result)
            assertFalse(
                "Mensagem própria anterior ao resume com robô global desligado não pode re-pausar a conversa",
                bindings.get(chat)!!.paused,
            )
            assertTrue("Mensagem própria antiga continua registrada em inbound_events", hasInboundEvent("own-1000"))
            assertTrue(hasInboundEvent("client-1002"))
            assertTrue(fake.sent.isEmpty())
            assertEquals("Robô desligado; não respondeu (Cliente)", settings.lastDiagnostic)

            // Ao religar o robô global, a conversa segue ativa e responde à próxima mensagem do cliente.
            val clientAt1003 = clientAt1002 + 60_000L
            val enabledProcessor = OperationalMessageProcessor(
                db = db,
                adapter = fake,
                enabled = { true },
                now = { clientAt1003 },
                settings = settings,
            )
            assertEquals(
                SendResult.Sent,
                enabledProcessor.process(batch(event("client-1003", "oi", own = false, time = clientAt1003))),
            )
            assertFalse(bindings.get(chat)!!.paused)
            assertEquals(1, fake.sent.size)
        } finally {
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test
    @Config(sdk = [26])
    fun `android 8 does not create client session or outbox and records silence reason`() = runBlocking {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        try {
            val newChat = "wa:" + "6".repeat(64)
            val clientsBefore = db.dao().clients().first().size
            val incoming = OperationalBatch(
                newChat,
                OperationalIdentitySource.SHORTCUT,
                "Visitante",
                listOf(event("api26-hi", "oi")),
            )

            assertNull(
                OperationalMessageProcessor(db, fake, { true }, now = { clock }, settings = settings)
                    .process(incoming),
            )
            assertNull(bindings.get(newChat))
            assertEquals(clientsBefore, db.dao().clients().first().size)
            assertNull(db.dao().conversation(newChat))
            assertTrue(db.dao().outboxMessages().isEmpty())
            assertTrue(fake.sent.isEmpty())
            assertEquals("$UNSUPPORTED_ANDROID_ROBOT_MESSAGE (Visitante)", settings.lastDiagnostic)

            // API 27 (Android 8.1) também recusa sem criar dados.
            settings.diagnostic("Nenhum evento")
            assertNull(
                OperationalMessageProcessor(db, fake, { true }, now = { clock }, settings = settings, sdkInt = 27)
                    .process(incoming),
            )
            assertNull(bindings.get(newChat))
            assertEquals(clientsBefore, db.dao().clients().first().size)
            assertTrue(db.dao().outboxMessages().isEmpty())
            assertEquals("$UNSUPPORTED_ANDROID_ROBOT_MESSAGE (Visitante)", settings.lastDiagnostic)
        } finally {
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test fun `cancelled confirmation without send attempt or from another chat is not robot echo`() = runBlocking {
        assertNotEquals(
            -1L,
            db.dao().enqueue(
                OutboxEntity(
                    id = "never-sent-confirm",
                    conversationId = chat,
                    body = "✅ Horário confirmado",
                    deduplicationKey = "confirm:never-sent|a:a1",
                    state = "CANCELLED",
                    attempts = 0,
                ),
            ),
        )
        assertNull(
            processor().process(
                batch(
                    event("own-never-sent", "✅ Horário confirmado", own = true, time = clock - 1),
                    event("after-never-sent", "oi", time = clock),
                ),
            ),
        )
        assertTrue("Confirmação cancelada antes de qualquer tentativa de envio não conta como eco", bindings.get(chat)!!.paused)
        assertTrue(fake.sent.isEmpty())

        assertTrue(bindings.resume(chat, 0))
        val otherChat = "wa:" + "b".repeat(64)
        assertNotEquals(
            -1L,
            db.dao().enqueue(
                OutboxEntity(
                    id = "other-chat-confirm",
                    conversationId = otherChat,
                    body = "✅ Horário em outra conversa",
                    deduplicationKey = "confirm:other|a:a2",
                    state = "CANCELLED",
                    attempts = 1,
                ),
            ),
        )
        assertNull(
            processor().process(
                batch(
                    event("own-other-chat", "✅ Horário em outra conversa", own = true, time = clock - 1),
                    event("after-other-chat", "oi", time = clock),
                ),
            ),
        )
        assertTrue("Confirmação cancelada de outra conversa não pode contar como eco", bindings.get(chat)!!.paused)
        assertTrue(fake.sent.isEmpty())
    }
}
