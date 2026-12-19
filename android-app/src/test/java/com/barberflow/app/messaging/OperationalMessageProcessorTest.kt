package com.barberflow.app.messaging

import com.barberflow.app.adega.data.OrderStore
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

    @Test fun `100 reaction-only contacts do not consume unknown binding cap, reaction stays silent, and owner speech still pauses`() = runBlocking {
        repeat(100) { n ->
            val mediaChat = "wa:" + (n + 1).toString(16).padStart(64, '0')
            val mediaBatch = OperationalBatch(
                identityHash = mediaChat,
                identitySource = OperationalIdentitySource.SHORTCUT,
                displayLabel = "Mídia $n",
                events = listOf(
                    OperationalEvent(
                        "n6-media-$n",
                        "Reagiu com 👍 a: \"Oi\"",
                        clock,
                        own = false,
                        media = true,
                        mediaKind = MediaKind.REACTION,
                        mediaFromBodyOnly = true,
                    ),
                ),
            )
            assertNull(processor().process(mediaBatch))
            assertNull("Contato novo que só reagiu não pode ocupar vínculo desconhecido", bindings.get(mediaChat))
        }
        assertEquals(0, db.dao().unknownBindingCount())

        // 101º contato novo manda texto e precisa ser atendido normalmente.
        val freshTextChat = "wa:" + "9".repeat(64)
        val textBatch = OperationalBatch(
            identityHash = freshTextChat,
            identitySource = OperationalIdentitySource.SHORTCUT,
            displayLabel = "Cliente Novo",
            events = listOf(event("n6-text-101", "Oi", time = clock)),
        )
        assertEquals(SendResult.Sent, processor().process(textBatch))
        assertNotNull(bindings.get(freshTextChat)?.clientId)

        // Fala do dono em conversa que ainda não existe precisa criar vínculo já pausado e calar o robô.
        val ownerFirstChat = "wa:" + "8".repeat(64)
        val ownerBatch = OperationalBatch(
            identityHash = ownerFirstChat,
            identitySource = OperationalIdentitySource.SHORTCUT,
            displayLabel = "Contato Manual",
            events = listOf(event("n6-own-first", "Fala amigo, já te atendo", own = true, time = clock - 1_000L)),
        )
        assertNull(processor().process(ownerBatch))
        val pausedBinding = requireNotNull(bindings.get(ownerFirstChat))
        assertTrue("Fala do dono em conversa nova precisa pausar", pausedBinding.paused)

        val repliesBefore = fake.sent.size
        assertNull(
            processor().process(
                OperationalBatch(
                    identityHash = ownerFirstChat,
                    identitySource = OperationalIdentitySource.SHORTCUT,
                    displayLabel = "Contato Manual",
                    events = listOf(event("n6-after-own", "Oi", own = false, time = clock)),
                ),
            ),
        )
        assertEquals(repliesBefore, fake.sent.size)

        // Reação em conversa já existente é ignorada em silêncio (não responde nem dispara fluxo de mídia),
        // e ainda atualiza nome e lastSeenAt.
        val later = clock + 5_000L
        assertNull(
            OperationalMessageProcessor(db, fake, { true }, now = { later }).process(
                OperationalBatch(
                    identityHash = chat,
                    identitySource = OperationalIdentitySource.SHORTCUT,
                    displayLabel = "Cliente Renomeado",
                    events = listOf(
                        OperationalEvent(
                            "n1-existing-reaction",
                            "Reagiu com 👍 a: \"Oi\"",
                            later,
                            own = false,
                            media = true,
                            mediaKind = MediaKind.REACTION,
                            mediaFromBodyOnly = true,
                        ),
                    ),
                ),
            ),
        )
        assertEquals("Reação nunca deve gerar resposta do robô", repliesBefore, fake.sent.size)
        assertEquals("Cliente Renomeado", bindings.get(chat)!!.displayLabel)
        assertEquals(later, bindings.get(chat)!!.lastSeenAt)
    }

    @Test fun `failed order confirmation records unsent warning once while uncertain relies on uncertain outbox alert`() = runBlocking {
        seedAdegaCatalog(db)
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        fun untilReview(customerName: String): List<String> = listOf(
            // 18+, menu, categoria, produto, temperatura, quantidade (CART), fechar, bairro. Aqui o cliente chega com o
            // nome conhecido: o 2º texto cai na pergunta de 18+ como resposta inválida, como sempre caiu.
            "Oi, boa noite", customerName, "1", "1", "1", "1", "1", "1", "1", "1",
            "Rua das Flores, 120, portão azul", "4", "100",
        )
        suspend fun advanceToReview(targetChat: String, label: String, customerName: String, prefix: String) {
            untilReview(customerName).forEachIndexed { i, text ->
                val t = clock - 30_000L + i * 1_000L
                val res = OperationalMessageProcessor(
                    db = db,
                    adapter = fake,
                    enabled = { true },
                    now = { t },
                    conversationEngine = adegaRoomEngine(),
                ).process(
                    OperationalBatch(
                        targetChat,
                        OperationalIdentitySource.SHORTCUT,
                        label,
                        listOf(event("$prefix-$i", text, time = t)),
                    ),
                )
                assertEquals("Passo $i ($text) deve responder", SendResult.Sent, res)
            }
            assertEquals("REVIEW", db.dao().conversation(targetChat)?.step)
        }
        try {
            // Parte A: confirmação de pedido falha imediatamente com SendResult.Failed -> grava aviso 1 vez e cancela secundária.
            advanceToReview(chat, "Ana", "Ana", "n5-a-setup")

            val failingAdapter = object : MessagingAdapter {
                override suspend fun send(conversationId: String, body: String) =
                    SendResult.Failed("A ação de resposta expirou")
            }
            val failedBatch = batch(
                event("n5-fail-confirm", "1", time = clock - 1),
                event("n5-fail-extra", "obrigado", time = clock),
            )
            val failedResult = OperationalMessageProcessor(
                db = db,
                adapter = failingAdapter,
                enabled = { true },
                now = { clock },
                settings = settings,
                conversationEngine = adegaRoomEngine(),
            ).process(failedBatch)
            assertTrue(failedResult is SendResult.Failed)
            assertEquals(1, OrderStore(db).ordersBetween(0L, Long.MAX_VALUE).size)
            val confirmRowA = requireNotNull(db.dao().outboxMessage("reply:n5-fail-confirm"))
            assertEquals("FAILED", confirmRowA.state)
            assertTrue(confirmRowA.deduplicationKey.startsWith(CONFIRMATION_DEDUP_PREFIX))
            assertEquals("CANCELLED", db.dao().outboxMessage("reply:n5-fail-extra")?.state)
            val expectedWarningA =
                "A resposta do pedido de Cliente já foi gravada, mas não foi enviada. Confira a conversa no WhatsApp."
            assertEquals(
                listOf(DismissedConfirmationWarning(expectedWarningA, clock)),
                settings.dismissedConfirmationWarnings,
            )
            assertEquals(expectedWarningA, settings.lastDiagnostic)

            // Reprocessar o mesmo lote não gera segundo aviso.
            assertNull(
                OperationalMessageProcessor(
                    db = db,
                    adapter = fake,
                    enabled = { true },
                    now = { clock + 1_000L },
                    settings = settings,
                    conversationEngine = adegaRoomEngine(),
                ).process(failedBatch),
            )
            assertEquals(
                listOf(DismissedConfirmationWarning(expectedWarningA, clock)),
                settings.dismissedConfirmationWarnings,
            )

            // Parte B: confirmação esgotando 3 tentativas Unavailable -> só avisa na 3ª (quando vira FAILED).
            settings.clearDismissedConfirmationWarnings()
            val chatB = "wa:" + "b".repeat(64)
            db.dao().saveClient(ClientEntity("client-n5-b", "Lucas", ""))
            bindings.observe(chatB, "Lucas", clock - 60_000L)
            assertTrue(bindings.link(chatB, "client-n5-b"))
            assertTrue(bindings.resume(chatB, 0))
            advanceToReview(chatB, "Lucas", "Lucas", "n5-b-setup")

            val unavailableAdapter = object : MessagingAdapter {
                override suspend fun send(conversationId: String, body: String) =
                    SendResult.Unavailable("Sem ação de resposta compatível")
            }
            fun procBAt(at: Long) = OperationalMessageProcessor(
                db = db,
                adapter = unavailableAdapter,
                enabled = { true },
                now = { at },
                settings = settings,
                conversationEngine = adegaRoomEngine(),
            )
            val unavailBatch = OperationalBatch(
                chatB,
                OperationalIdentitySource.SHORTCUT,
                "Lucas",
                listOf(
                    event("n5-unavail-confirm", "1", time = clock - 1),
                    event("n5-unavail-extra", "obrigado", time = clock),
                ),
            )
            assertTrue(procBAt(clock).process(unavailBatch) is SendResult.Unavailable)
            assertEquals("PENDING", db.dao().outboxMessage("reply:n5-unavail-confirm")?.state)
            assertTrue("1ª tentativa ainda vai tentar de novo: não deve avisar", settings.dismissedConfirmationWarnings.isEmpty())

            assertTrue(procBAt(clock + 1_000L).process(unavailBatch) is SendResult.Unavailable)
            assertEquals("PENDING", db.dao().outboxMessage("reply:n5-unavail-confirm")?.state)
            assertTrue("2ª tentativa ainda vai tentar de novo: não deve avisar", settings.dismissedConfirmationWarnings.isEmpty())

            assertTrue(procBAt(clock + 6_000L).process(unavailBatch) is SendResult.Unavailable)
            assertEquals("FAILED", db.dao().outboxMessage("reply:n5-unavail-confirm")?.state)
            assertEquals("CANCELLED", db.dao().outboxMessage("reply:n5-unavail-extra")?.state)
            val expectedWarningB =
                "A resposta do pedido de Lucas já foi gravada, mas não foi enviada. Confira a conversa no WhatsApp."
            assertEquals(
                listOf(DismissedConfirmationWarning(expectedWarningB, clock + 6_000L)),
                settings.dismissedConfirmationWarnings,
            )

            // Parte C: confirmação que estoura em voo fica UNCERTAIN -> cancela secundária, mas não grava aviso de "não foi enviada"
            // (o envio pode ter saído e outbox.uncertain já acende o alerta dedicado de conferência).
            settings.clearDismissedConfirmationWarnings()
            val chatC = "wa:" + "c".repeat(64)
            db.dao().saveClient(ClientEntity("client-n5-c", "Marcos", ""))
            bindings.observe(chatC, "Marcos", clock - 60_000L)
            assertTrue(bindings.link(chatC, "client-n5-c"))
            assertTrue(bindings.resume(chatC, 0))
            advanceToReview(chatC, "Marcos", "Marcos", "n5-c-setup")

            val throwingAdapter = object : MessagingAdapter {
                override suspend fun send(conversationId: String, body: String): SendResult =
                    throw IllegalStateException("falha em voo")
            }
            val uncertainBatch = OperationalBatch(
                chatC,
                OperationalIdentitySource.SHORTCUT,
                "Marcos",
                listOf(
                    event("n5-unc-confirm", "1", time = clock - 1),
                    event("n5-unc-extra", "obrigado", time = clock),
                ),
            )
            val uncResult = OperationalMessageProcessor(
                db = db,
                adapter = throwingAdapter,
                enabled = { true },
                now = { clock },
                settings = settings,
                conversationEngine = adegaRoomEngine(),
            ).process(uncertainBatch)
            assertTrue(uncResult is SendResult.Failed)
            assertEquals("UNCERTAIN", db.dao().outboxMessage("reply:n5-unc-confirm")?.state)
            assertEquals("CANCELLED", db.dao().outboxMessage("reply:n5-unc-extra")?.state)
            assertTrue(
                "UNCERTAIN pode ter saído e já tem alerta próprio em outbox.uncertain",
                settings.dismissedConfirmationWarnings.isEmpty(),
            )
        } finally {
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test fun `a failed confirmation after the dismissed-notification warning for the same client keeps a single warning entry`() = runBlocking {
        seedAdegaCatalog(db)
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        try {
            val script = listOf(
                "Oi, boa noite", "Ana", "1", "1", "1", "1", "1", "1", "1", "1",
                "Rua das Flores, 120, portão azul", "4", "100",
            )
            script.forEachIndexed { i, text ->
                val t = clock - 30_000L + i * 1_000L
                val res = OperationalMessageProcessor(
                    db = db,
                    adapter = fake,
                    enabled = { true },
                    now = { t },
                    conversationEngine = adegaRoomEngine(),
                ).process(batch(event("d5-setup-$i", text, time = t)))
                assertEquals("Passo $i ($text) deve responder", SendResult.Sent, res)
            }
            assertEquals("REVIEW", db.dao().conversation(chat)?.step)

            // O aviso do caminho "notificação dispensada" já foi gravado para este cliente (mesma frase).
            val warning =
                "A resposta do pedido de Cliente já foi gravada, mas não foi enviada. Confira a conversa no WhatsApp."
            settings.recordDismissedConfirmationWarning(warning, clock - 5_000L)
            assertEquals(1, settings.dismissedConfirmationWarnings.size)

            val failing = object : MessagingAdapter {
                override suspend fun send(conversationId: String, body: String) = SendResult.Failed("A ação de resposta expirou")
            }
            val result = OperationalMessageProcessor(
                db = db,
                adapter = failing,
                enabled = { true },
                now = { clock },
                settings = settings,
                conversationEngine = adegaRoomEngine(),
            ).process(batch(event("d5-confirm", "1", time = clock)))
            assertTrue(result is SendResult.Failed)
            assertEquals("FAILED", db.dao().outboxMessage("reply:d5-confirm")?.state)

            // O dono não é avisado duas vezes pela mesma confirmação: continua UMA entrada (a mais recente).
            assertEquals(
                listOf(DismissedConfirmationWarning(warning, clock)),
                settings.dismissedConfirmationWarnings,
            )
        } finally {
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test fun `chatty burst after name question was sent does not trip loop breaker and keeps real name`() = runBlocking {
        val newChat = "wa:" + "8".repeat(64)
        var t = clock
        var snapshotValid = true
        fun deferDuringPacingProc() = OperationalMessageProcessor(
            db = db,
            adapter = fake,
            enabled = { true },
            now = { t },
            replyPacing = ReplyPacing { snapshotValid = false },
            snapshotCurrent = { snapshotValid },
        )
        fun normalProc() = OperationalMessageProcessor(db, fake, { true }, now = { t })
        fun newBatch(vararg evs: OperationalEvent) =
            OperationalBatch(newChat, OperationalIdentitySource.SHORTCUT, "Contato Novo", evs.toList())

        val e1 = OperationalEvent("chatty-name-1", "Oi", t, own = false)
        assertEquals(SendResult.Sent, normalProc().process(newBatch(e1)))
        assertEquals("SENT", db.dao().outboxMessage("reply:chatty-name-1")?.state)
        assertEquals("ASK_NAME", db.dao().conversation(newChat)?.step)

        t += 2_000L
        val e2 = OperationalEvent("chatty-name-2", "Bom dia", t, own = false)
        snapshotValid = true
        assertNull(deferDuringPacingProc().process(newBatch(e1, e2)))
        assertEquals("PENDING", db.dao().outboxMessage("reply:chatty-name-2")?.state)
        assertEquals(1, bindings.get(newChat)!!.invalidStreak)
        assertFalse(bindings.get(newChat)!!.paused)

        t += 500L
        val e3 = OperationalEvent("chatty-name-3", "Tudo bem?", t, own = false)
        snapshotValid = true
        assertNull(deferDuringPacingProc().process(newBatch(e1, e2, e3)))
        assertEquals("PENDING", db.dao().outboxMessage("reply:chatty-name-2")?.state)
        assertNull(db.dao().outboxMessage("reply:chatty-name-3"))
        assertEquals(1, bindings.get(newChat)!!.invalidStreak)
        assertFalse(bindings.get(newChat)!!.paused)

        t += 500L
        val e4 = OperationalEvent("chatty-name-4", "Quero pedir cerveja", t, own = false)
        snapshotValid = true
        assertNull(deferDuringPacingProc().process(newBatch(e1, e2, e3, e4)))
        assertEquals("PENDING", db.dao().outboxMessage("reply:chatty-name-2")?.state)
        assertNull(db.dao().outboxMessage("reply:chatty-name-4"))
        assertEquals(1, bindings.get(newChat)!!.invalidStreak)
        assertFalse(bindings.get(newChat)!!.paused)

        t += 500L
        val e5 = OperationalEvent("chatty-name-5", "Gabriel", t, own = false)
        assertEquals(SendResult.Sent, normalProc().process(newBatch(e1, e2, e3, e4, e5)))
        val binding = requireNotNull(bindings.get(newChat))
        assertFalse("Rajada tagarela não pode pausar a conversa", binding.paused)
        assertEquals(0, binding.invalidStreak)
        val client = requireNotNull(db.dao().client(requireNotNull(binding.clientId)))
        assertTrue(client.nameConfirmed)
        assertEquals("Gabriel", client.name)
        assertEquals("ASK_AGE_18", db.dao().conversation(newChat)?.step)
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:chatty-name-2")?.state)
        assertTrue(fake.sent.last().second.contains("Prazer, *Gabriel*!"))
    }

    @Test fun `unavailable confirmation after dismissal between gate and send records warning`() = runBlocking {
        seedAdegaCatalog(db)
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        try {
            val setup = listOf(
                "Oi, boa noite", "1", "1", "1", "1", "1", "1", "1", "1",
                "Rua das Flores, 120, portão azul", "4", "100",
            )
            setup.forEachIndexed { i, text ->
                val t = clock - 30_000L + i * 1_000L
                val res = OperationalMessageProcessor(
                    db = db,
                    adapter = fake,
                    enabled = { true },
                    now = { t },
                    conversationEngine = adegaRoomEngine(),
                ).process(batch(event("b1-setup-$i", text, time = t)))
                assertEquals("Passo $i ($text) deve responder", SendResult.Sent, res)
            }
            assertEquals("REVIEW", db.dao().conversation(chat)?.step)

            var snapshotValid = true
            var dismissed = false
            val dismissedBetweenGateAndSend = object : MessagingAdapter {
                override suspend fun send(conversationId: String, body: String): SendResult {
                    // A notificação some exatamente entre o gate (OutboxDispatcher) e a entrega.
                    snapshotValid = false
                    dismissed = true
                    return SendResult.Unavailable("Notificação indisponível")
                }
            }
            val result = OperationalMessageProcessor(
                db = db,
                adapter = dismissedBetweenGateAndSend,
                enabled = { true },
                now = { clock },
                settings = settings,
                snapshotCurrent = { snapshotValid },
                notificationDismissed = { dismissed },
                conversationEngine = adegaRoomEngine(),
            ).process(batch(event("b1-confirm", "1", time = clock)))

            assertEquals(SendResult.Unavailable("Notificação indisponível"), result)
            assertEquals(1, OrderStore(db).ordersBetween(0L, Long.MAX_VALUE).size)
            val row = requireNotNull(db.dao().outboxMessage("reply:b1-confirm"))
            assertEquals("regra de nova tentativa preservada: linha volta a PENDING", "PENDING", row.state)
            assertEquals(1, row.attempts)
            assertEquals(clock + 1_000L, row.nextAttemptAt)
            val expectedWarning =
                "A resposta do pedido de Cliente já foi gravada, mas não foi enviada. Confira a conversa no WhatsApp."
            assertEquals(
                listOf(DismissedConfirmationWarning(expectedWarning, clock)),
                settings.dismissedConfirmationWarnings,
            )
            assertEquals(expectedWarning, settings.lastDiagnostic)
        } finally {
            settings.setListenerConnected(false)
            settings.clearLocalData()
        }
    }

    @Test fun `echo of reply acknowledged with Ja conferi does not pause conversation`() = runBlocking {
        seedAdegaCatalog(db)
        val throwingAdapter = object : MessagingAdapter {
            override suspend fun send(conversationId: String, body: String): SendResult =
                throw IllegalStateException("falha em voo")
        }
        val first = OperationalMessageProcessor(db, throwingAdapter, { true }, now = { clock - 2 })
            .process(batch(event("b4-hi", "oi", time = clock - 2)))
        assertTrue(first is SendResult.Failed)
        val uncertainRow = requireNotNull(db.dao().outboxMessage("reply:b4-hi"))
        assertEquals("UNCERTAIN", uncertainRow.state)
        assertEquals(1, uncertainRow.attempts)

        // Dono toca "Já conferi": a linha UNCERTAIN vira FAILED mantendo attempts > 0.
        assertEquals(1, db.dao().acknowledgeUncertainOutbox())
        val failedRow = requireNotNull(db.dao().outboxMessage("reply:b4-hi"))
        assertEquals("FAILED", failedRow.state)
        assertEquals(1, failedRow.attempts)

        // Eco da própria resposta chega depois: não pode pausar a conversa como fala humana.
        val afterEcho = processor().process(
            batch(
                event("b4-echo", failedRow.body, own = true, time = clock - 1),
                event("b4-next", "1", time = clock),
            ),
        )
        assertEquals(SendResult.Sent, afterEcho)
        assertFalse("eco de resposta marcada com Já conferi não pode pausar a conversa", bindings.get(chat)!!.paused)
        assertTrue(hasInboundEvent("b4-echo"))
        assertEquals(1, fake.sent.size)
        assertEquals("MAIN_MENU", db.dao().conversation(chat)?.step)

        // Controle: linha FAILED sem nenhuma tentativa de envio (attempts == 0) não conta como eco.
        assertNotEquals(
            -1L,
            db.dao().enqueue(
                OutboxEntity("failed-never-tried", chat, "Texto nunca tentado", "failed-never-tried", state = "FAILED", attempts = 0),
            ),
        )
        assertNull(
            processor().process(
                batch(event("b4-own-zero-attempts", "Texto nunca tentado", own = true, time = clock)),
            ),
        )
        assertTrue(bindings.get(chat)!!.paused)
    }
}
