package com.barberflow.app.messaging

import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationClockStore
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationPanel
import com.barberflow.app.activation.ActivationPlan
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationStore
import com.barberflow.app.activation.ActivationUiAttemptState
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.PAID_OVER_STATUS
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.activation.activationMessage
import com.barberflow.app.activation.activationSuccessMessage
import com.barberflow.app.adega.conversation.CashAnswer
import com.barberflow.app.adega.conversation.OrderConversationCoordinator
import com.barberflow.app.adega.conversation.OrderConversationState
import com.barberflow.app.adega.conversation.OrderInboundEngine
import com.barberflow.app.adega.conversation.OrderStep
import com.barberflow.app.adega.conversation.OrderTurnRunner
import com.barberflow.app.adega.conversation.RoomOrderCustomerWrites
import com.barberflow.app.adega.conversation.RoomOrderSessionStore
import com.barberflow.app.adega.conversation.isApagarCommand
import com.barberflow.app.adega.conversation.isBackCommand
import com.barberflow.app.adega.conversation.isHumanCommand
import com.barberflow.app.adega.conversation.isMenuCommand
import com.barberflow.app.adega.conversation.isOrderSessionTimedOut
import com.barberflow.app.adega.conversation.isStatusCommand
import com.barberflow.app.adega.conversation.normalizeCommand
import com.barberflow.app.adega.conversation.parseCashChange
import com.barberflow.app.adega.conversation.parseMenuNumber
import com.barberflow.app.adega.conversation.parseOrderClientName
import com.barberflow.app.adega.conversation.parsePlainMenuNumber
import com.barberflow.app.adega.conversation.parseQuantity
import com.barberflow.app.adega.data.DEFAULT_STORE_ZONE
import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.app.ui.theme.BarberColorScheme
import com.barberflow.app.ui.theme.BarberTheme
import com.barberflow.licensing.DeviceCode
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

class PipelineWaAtivacaoPanelActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            BarberTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    ActivationPanel(zone = zoneState)
                }
            }
        }
    }

    companion object {
        var zoneState: ZoneId by mutableStateOf(DEFAULT_STORE_ZONE)
    }
}

@RunWith(FreshSandboxRunner::class)
@Config(sdk = [28])
class PipelineWaAtivacao0451Test {
    @get:Rule val temporary = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val selfPerson get() = Person.Builder().setName("Loja").setKey("self").build()
    private val peerPerson get() = Person.Builder().setName("Cliente").setKey("peer").build()
    private val baseNow: Long = Instant.parse("2026-12-20T18:00:00Z").toEpochMilli()
    private val chatId = "wa:" + "b".repeat(64)
    private var panelController: ActivityController<PipelineWaAtivacaoPanelActivity>? = null

    @Before
    fun setUp() {
        ActivationRuntime.resetForTest()
        ActivationUiAttemptState.resetForTest()
        PipelineWaAtivacaoPanelActivity.zoneState = DEFAULT_STORE_ZONE
    }

    @After
    fun tearDown() {
        panelController?.let { runCatching { it.pause().stop().destroy() } }
        panelController = null
        PipelineWaAtivacaoPanelActivity.zoneState = DEFAULT_STORE_ZONE
        ActivationUiAttemptState.resetForTest()
        ActivationRuntime.resetForTest()
    }

    private fun notification(
        messages: List<Notification.MessagingStyle.Message>,
        shortcut: String? = "chat-0451",
        user: Person = selfPerson,
    ): Notification {
        val style = Notification.MessagingStyle(user).setGroupConversation(false)
        messages.forEach { style.addMessage(it) }
        return Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .setStyle(style)
            .build()
    }

    private fun parse(value: Notification) =
        OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, value)

    private fun inMemoryDb(): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    @Test(timeout = 30_000)
    fun `hasVisibleBody filters invisible marks fillers and unicode tags while keeping real text`() {
        val invisibleOnly = listOf(
            "\u200B",
            "\u200D",
            "\u3164",
            "\u2800",
            "\uFFA0",
            "\u115F",
            "\u17B4",
            "\u034F",
            "\uFE0F",
            "\uFE0E",
            "\u20E3",
            "\uDB40\uDC20", // tag U+E0020 (Cf)
            "\u00A0\u2007\u202F\u3000",
        )
        for (body in invisibleOnly) {
            assertNull(
                "corpo invisivel deve ser ignorado sozinho",
                parse(notification(listOf(Notification.MessagingStyle.Message(body, 1000L, peerPerson)))),
            )
            assertNull(
                "fala propria so de invisiveis deve falhar fechado",
                parse(notification(listOf(Notification.MessagingStyle.Message(body, 1000L, selfPerson)))),
            )
        }

        // Invisible client message alongside a real message skips only the invisible one.
        val mixed = parse(
            notification(
                listOf(
                    Notification.MessagingStyle.Message("\u3164\u200D\uDB40\uDC20", 1000L, peerPerson),
                    Notification.MessagingStyle.Message("Oi\u200D!", 1001L, peerPerson),
                ),
            ),
        )
        assertNotNull(mixed)
        assertEquals(listOf("Oi\u200D!"), mixed!!.events.map { it.body })

        // Visible emojis (including ZWJ sequence and keycap) keep rawBody intact.
        val emojiBatch = parse(
            notification(
                listOf(
                    Notification.MessagingStyle.Message("1\uFE0F\u20E3", 1002L, peerPerson),
                    Notification.MessagingStyle.Message("\uD83D\uDC68\u200D\uD83D\uDCBB", 1003L, peerPerson),
                ),
            ),
        )
        assertNotNull(emojiBatch)
        assertEquals(listOf("1\uFE0F\u20E3", "\uD83D\uDC68\u200D\uD83D\uDCBB"), emojiBatch!!.events.map { it.body })

        // Invisible selfName refuses anonymous customer; invisible later peer label does not overwrite earlier label.
        val invisibleSelf = Person.Builder().setName("\u3164\u200D").setKey("self").build()
        val anonCustomer = Person.Builder().setName("Joao").build()
        assertNull(
            parse(
                notification(
                    listOf(Notification.MessagingStyle.Message("Oi", 2000L, anonCustomer)),
                    shortcut = "12345@lid",
                    user = invisibleSelf,
                ),
            ),
        )
        val labelKept = parse(
            notification(
                listOf(
                    Notification.MessagingStyle.Message("Oi", 2000L, Person.Builder().setName("Maria").setKey("peer").build()),
                    Notification.MessagingStyle.Message("Tudo bem?", 2001L, Person.Builder().setName("\u200D\u3164").setKey("peer").build()),
                ),
            ),
        )
        assertNotNull(labelKept)
        assertEquals("Maria", labelKept!!.displayLabel)
    }

    @Test(timeout = 30_000)
    fun `matchesOutboundEcho recognizes truncated robot echoes and rejects owner speech`() = runBlocking {
        val sent = "Linha inicial do cardápio da Adega com bastante detalhe para testar o corte automático do WhatsApp no Android 16 sem pausar a conversa do cliente."
        assertTrue(OperationalMessageProcessor.matchesOutboundEcho("Curto exato", "Curto exato"))
        assertFalse(OperationalMessageProcessor.matchesOutboundEcho("", sent))
        assertFalse(OperationalMessageProcessor.matchesOutboundEcho("Oi", ""))

        val expand60 = sent.take(60)
        val expand59 = sent.take(59)
        for (suffix in listOf("... Ler mais", "… Ler mais", "... Read more", "… Ver mais", "... See more", "… Leer más", "... Leer mas")) {
            assertTrue("60 chars + '$suffix'", OperationalMessageProcessor.matchesOutboundEcho(expand60 + suffix, sent))
            assertFalse("59 chars + '$suffix'", OperationalMessageProcessor.matchesOutboundEcho(expand59 + suffix, sent))
        }

        // Trailing orphan high surrogate, replacement char and NBSP/NNBSP before expand marker.
        assertTrue(OperationalMessageProcessor.matchesOutboundEcho("$expand60\uD83D\u00A0…\u202FLer mais", sent))
        assertTrue(OperationalMessageProcessor.matchesOutboundEcho("$expand60\uFFFD ... Read more", sent))

        // Pure ellipsis requires >= 120 chars.
        val ellipsis120 = sent.take(120)
        val ellipsis119 = sent.take(119)
        assertTrue(OperationalMessageProcessor.matchesOutboundEcho("$ellipsis120...", sent))
        assertTrue(OperationalMessageProcessor.matchesOutboundEcho("$ellipsis120\u2026", sent))
        assertFalse(OperationalMessageProcessor.matchesOutboundEcho("$ellipsis119...", sent))
        assertFalse(OperationalMessageProcessor.matchesOutboundEcho("$ellipsis119\u2026", sent))

        // False-positive protection: longer text or unrelated owner text.
        assertFalse(OperationalMessageProcessor.matchesOutboundEcho("$sent extra", sent))
        assertFalse(OperationalMessageProcessor.matchesOutboundEcho("Fala diferente do dono com mais de sessenta caracteres para garantir pausa imediata... Ler mais", sent))

        // End-to-end: truncated echo of a SENT outbox row must NOT pause the conversation.
        val db = inMemoryDb()
        try {
            db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste", isOpen = true, useSchedule = false))
            db.dao().saveClient(ClientEntity("c1", "Lucas", ""))
            val bindings = ConversationBindings(db)
            bindings.observe(chatId, "Lucas", baseNow - 5_000L)
            assertTrue(bindings.link(chatId, "c1"))
            assertTrue(bindings.resume(chatId, 0L))
            db.dao().enqueue(
                OutboxEntity(
                    id = "reply:prev",
                    conversationId = chatId,
                    body = sent,
                    deduplicationKey = "reply:prev",
                    state = "SENT",
                    attempts = 1,
                ),
            )
            val adapter = FakeMessagingAdapter()
            val processor = OperationalMessageProcessor(db, adapter, { true }, now = { baseNow })
            withTimeout(5_000) {
                processor.process(
                    OperationalBatch(
                        identityHash = chatId,
                        identitySource = OperationalIdentitySource.SHORTCUT,
                        displayLabel = "Lucas",
                        events = listOf(OperationalEvent("echo-trunc", "$expand60… Ler mais", baseNow - 1_000L, own = true)),
                    ),
                )
            }
            assertFalse("eco truncado do robo nao pode pausar a conversa", db.dao().messagingBinding(chatId)!!.paused)
        } finally {
            db.close()
        }
    }

    @Test(timeout = 30_000)
    fun `provisionalName filters invisible fillers masked wa prefix and post-truncation emptiness`() = runBlocking {
        val db = inMemoryDb()
        try {
            db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste", isOpen = true, useSchedule = false))
            val labels = listOf(
                "\u200D\uFE0F" to "Cliente WhatsApp",
                "\u3164\u2800" to "Cliente WhatsApp",
                "\uDB40\uDC20\u200B" to "Cliente WhatsApp",
                "w\u200Da\u3164:abcdef" to "Cliente WhatsApp",
                "\u3164".repeat(40) + "Joao" to "Cliente WhatsApp",
                "\u200BJoão\u200E Silva\u0085" to "João Silva",
            )
            labels.forEachIndexed { idx, (label, expectedName) ->
                val chat = "wa:" + idx.toString().padStart(64, '0')
                val adapter = FakeMessagingAdapter()
                val processor = OperationalMessageProcessor(db, adapter, { true }, now = { baseNow })
                withTimeout(5_000) {
                    processor.process(
                        OperationalBatch(
                            identityHash = chat,
                            identitySource = OperationalIdentitySource.SHORTCUT,
                            displayLabel = label,
                            events = listOf(OperationalEvent("ev-$idx", "Oi", baseNow - 1_000L, own = false)),
                        ),
                    )
                }
                val clientId = db.dao().messagingBinding(chat)?.clientId
                assertNotNull("esperava cliente provisorio para label #$idx", clientId)
                assertEquals("label #$idx", expectedName, db.dao().client(clientId!!)!!.name)
            }
        } finally {
            db.close()
        }
    }

    @Test(timeout = 30_000)
    fun `testReplyProcessor normalizes invisibles unicode tags and formatting`() {
        val accepted = listOf(
            "teste adega flow",
            "*TESTE ADEGA FLOW*",
            "tes\u200Bte ade\u3164ga flow!",
            "\u00A0Teste\u202Fadega\u2060 flow\uFEFF",
            "teste\uDB40\uDC20 adega flow",
            "teste\u00AD\u034F\u180E\u2061\uFE0E adega flow",
            "teste\u3000adega\u0085flow",
        )
        for (cmd in accepted) {
            assertTrue("deveria aceitar '$cmd'", TestReplyProcessor.isTestCommand(cmd))
        }
        val rejected = listOf(
            null,
            "",
            "Olá",
            TestReplyProcessor.REPLY,
            "teste salão em dia",
            "t\u0065\u0301ste adega flow",
            "teste adega flow hoje",
        )
        for (cmd in rejected) {
            assertFalse("deveria rejeitar '$cmd'", TestReplyProcessor.isTestCommand(cmd))
        }
    }

    @Test(timeout = 30_000)
    fun `orderInputParsing accepts VS15 keycaps and expanded invisible format marks`() {
        assertEquals(1, parseMenuNumber("1\uFE0E\u20E3"))
        assertEquals(0, parseMenuNumber("0\uFE0E\u20E3"))
        assertEquals(10, parseMenuNumber("1\uFE0E\u20E30\uFE0E\u20E3"))
        assertEquals(3, parseMenuNumber("*3\uFE0E\u20E3*"))
        assertEquals(2, parseMenuNumber("opção 2\uFE0E\u20E3"))
        assertEquals(1, parseMenuNumber("\uDB40\uDC201\uDB40\uDC20"))
        assertEquals(1, parseMenuNumber("\u00AD1\u2060"))
        assertEquals(2, parsePlainMenuNumber("\u00AD2\u2060"))

        assertNull("1+VS16 sem keycap continua invalido", parseMenuNumber("1\uFE0F"))
        assertNull("1+VS15 sem keycap continua invalido", parseMenuNumber("1\uFE0E"))
        assertNull(parseMenuNumber("00"))
        assertNull(parseMenuNumber("1\uFE0E\uFE0F\u20E3"))

        assertEquals(3, parseQuantity("3\uFE0E\u20E3"))
        assertEquals(4, parseQuantity("\u00AD4\u2060"))
        assertEquals(5, parseQuantity("\uDB40\uDC205\uDB40\uDC20"))

        assertEquals(CashAnswer.NoChange, parseCashChange("1\uFE0E\u20E3"))
        assertEquals(CashAnswer.Amount(5_000L), parseCashChange("\u00ADtroco\u2060 pra\u034F 50\uFE0E"))

        val dirtyApagar = "\u00AD\u180E\u034F\u2060\u2061\u2062\u2063\u2064\uFE0E\uDB40\uDC20APAGAR"
        assertEquals("apagar", normalizeCommand(dirtyApagar))
        assertTrue(isApagarCommand(normalizeCommand(dirtyApagar)))
        assertTrue(isStatusCommand(normalizeCommand("\u2060status\u034F")))
        assertTrue(isHumanCommand(normalizeCommand("\u180Eloja\u2063")))
        assertTrue(isBackCommand(normalizeCommand("\u00ADvoltar\uFE0E")))
        assertTrue(isMenuCommand(normalizeCommand("0\uFE0E\u20E3"), "0\uFE0E\u20E3"))

        assertNull(parseOrderClientName("pi\uDB40\uDC20x"))
        assertNull(parseOrderClientName("cerveja\u2060"))
        assertEquals("Lucas", parseOrderClientName("Lucas"))
    }

    @Test(timeout = 30_000)
    fun `isOrderSessionTimedOut expires future sessions only beyond tolerance and guards negatives`() {
        val now = 5_000_000L
        assertFalse(isOrderSessionTimedOut(now + FUTURE_GENERATION_TOLERANCE_MS, now, 30))
        assertTrue(isOrderSessionTimedOut(now + FUTURE_GENERATION_TOLERANCE_MS + 1L, now, 30))
        assertTrue(isOrderSessionTimedOut(Long.MAX_VALUE, now, 30))
        assertFalse(isOrderSessionTimedOut(-1L, now, 30))
        assertFalse(isOrderSessionTimedOut(now + FUTURE_GENERATION_TOLERANCE_MS + 1L, -1L, 30))
        assertFalse(isOrderSessionTimedOut(now - 30 * 60_000L, now, 30))
        assertTrue(isOrderSessionTimedOut(now - 30 * 60_000L - 1L, now, 30))
    }

    @Test(timeout = 30_000)
    fun `orderConversationCoordinator expires session stuck in future and preserves handoff and near future`() = runBlocking {
        val db = inMemoryDb()
        try {
            seedAdegaCatalog(db)
            val sessions = RoomOrderSessionStore(db)
            val runner = OrderTurnRunner(
                catalog = RoomCatalogRepository(db),
                store = RoomStoreRepository(db),
                orders = OrderStore(db),
                customers = RoomCustomerRepository(db),
                writes = RoomOrderCustomerWrites(db),
                sessions = sessions,
            )
            val coordinator = OrderConversationCoordinator(db, runner) { false }
            val engine = OrderInboundEngine {
                OrderTurnRunner(
                    catalog = RoomCatalogRepository(db),
                    store = RoomStoreRepository(db),
                    orders = OrderStore(db),
                    customers = RoomCustomerRepository(db),
                    writes = RoomOrderCustomerWrites(db),
                    sessions = RoomOrderSessionStore(db),
                )
            }

            // 1. Future session beyond tolerance at CATEGORY with minorThisSession = true expires and resets updatedAt.
            val futureChat = "wa:" + "c".repeat(64)
            db.dao().saveClient(ClientEntity("cf1", "Ana", "", nameConfirmed = true, age18ConfirmedAt = baseNow - 10_000L))
            sessions.save(
                futureChat,
                "cf1",
                OrderConversationState(
                    step = OrderStep.CATEGORY,
                    orderKey = "old-future-key",
                    categoryId = "cat-cervejas",
                    menu = listOf("cat-cervejas"),
                    minorThisSession = true,
                ),
                baseNow + FUTURE_GENERATION_TOLERANCE_MS + 60_000L,
            )
            assertFalse(engine.isRedundantRepeat(db, futureChat, "1", null, baseNow))
            val expiredRes = withTimeout(5_000) {
                coordinator.process(
                    InboundTurn("ev-future", futureChat, "cf1", "oi", MediaKind.TEXT, baseNow),
                    preservePendingPrompt = true,
                )
            }
            assertNotNull(expiredRes.reply)
            val afterExpired = sessions.load(futureChat)!!
            assertEquals(baseNow, afterExpired.updatedAt)
            assertFalse("sessao presa no futuro deve limpar minorThisSession", afterExpired.state.minorThisSession)
            assertEquals(OrderStep.MAIN_MENU, afterExpired.state.step)

            // 2. Session within FUTURE_GENERATION_TOLERANCE_MS is NOT expired.
            val nearChat = "wa:" + "d".repeat(64)
            db.dao().saveClient(ClientEntity("cf2", "Beto", "", nameConfirmed = true, age18ConfirmedAt = baseNow - 10_000L))
            sessions.save(
                nearChat,
                "cf2",
                OrderConversationState(step = OrderStep.REVIEW, orderKey = "near-future-key"),
                baseNow + FUTURE_GENERATION_TOLERANCE_MS - 1_000L,
            )
            assertTrue(engine.isRedundantRepeat(db, nearChat, "1", null, baseNow))

            // 3. HANDOFF session stuck in the future stays in HANDOFF (silenced, farewell pending preserved).
            val handoffChat = "wa:" + "e".repeat(64)
            db.dao().saveClient(ClientEntity("cf3", "Caio", "", nameConfirmed = true, age18ConfirmedAt = baseNow - 10_000L))
            db.dao().enqueue(
                OutboxEntity(
                    id = "reply:farewell",
                    conversationId = handoffChat,
                    body = "Um atendente já vai falar com você.",
                    deduplicationKey = "reply:farewell",
                    state = "PENDING",
                    attempts = 0,
                ),
            )
            sessions.save(
                handoffChat,
                "cf3",
                OrderConversationState(step = OrderStep.HANDOFF, orderKey = "handoff-key", handoffOutboxId = "reply:farewell"),
                baseNow + FUTURE_GENERATION_TOLERANCE_MS + 60_000L,
            )
            val handoffRes = withTimeout(5_000) {
                coordinator.process(
                    InboundTurn("ev-handoff", handoffChat, "cf3", "oi", MediaKind.TEXT, baseNow),
                    preservePendingPrompt = true,
                )
            }
            assertNull(handoffRes.reply)
            assertEquals("reply:farewell", handoffRes.outboxId)
            assertEquals(OrderStep.HANDOFF, sessions.load(handoffChat)!!.state.step)
        } finally {
            db.close()
        }
    }

    @Test(timeout = 30_000)
    fun `activationController initialize uses lock-free fast-path and retries failed clock load`() = runBlocking {
        val keys = TestKeys(temporary.newFolder("vault-0451-fastpath"))
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", "com.barberflow.app")
        val token = keys.issuer(issuedAt = Instant.parse("2026-12-15T12:00:00Z")).issue(deviceId)
        val storeReads = AtomicInteger(0)
        val clockReads = AtomicInteger(0)
        var failClock = true

        val countingStore = object : ActivationStore {
            override fun read(): String? {
                storeReads.incrementAndGet()
                return token
            }

            override fun write(value: String) = Unit
            override fun clear() = Unit
        }
        val countingClockStore = object : ActivationClockStore {
            override fun read(): Instant? {
                clockReads.incrementAndGet()
                if (failClock) throw IOException("disco ocupado")
                return null
            }

            override fun write(value: Instant) = Unit
        }

        val controller = ActivationController(
            store = countingStore,
            verifier = keys.verifier,
            deviceId = { deviceId },
            clockStore = countingClockStore,
            clock = { Instant.parse("2026-12-20T12:00:00Z") },
        )

        // First call succeeds reading license store, fails clock load -> must NOT take fast-path next time.
        withTimeout(5_000) { controller.initialize() }
        assertEquals(1, storeReads.get())
        assertEquals(1, clockReads.get())
        assertTrue(controller.view().activated)

        // Clock load recovers on second call.
        failClock = false
        withTimeout(5_000) { controller.initialize() }
        assertEquals(1, storeReads.get())
        assertEquals(2, clockReads.get())

        // Healthy + clockLoaded == true takes fast-path without touching either store, even concurrently.
        withTimeout(5_000) {
            coroutineScope {
                val jobs = (1..8).map { async { controller.initialize() } }
                jobs.forEach { it.await() }
            }
        }
        assertEquals(1, storeReads.get())
        assertEquals(2, clockReads.get())
    }

    @Test(timeout = 30_000)
    fun `activationPanel colors all error feedback and clears success on zone or license change`() {
        val keys = TestKeys(temporary.newFolder("vault-0451-panel"))
        val androidId = "0123456789abcdef"
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, androidId)
        val deviceId = DeviceCode.deviceIdFor(androidId, context.packageName)
        val start = Instant.parse("2026-12-20T15:00:00Z")
        val end = Instant.parse("2026-12-27T02:59:59Z") // sabado 26/12 em SP, domingo 27/12 em UTC
        var currentNow = start
        val controller = ActivationController(
            store = MemoryActivationStore(),
            verifier = keys.verifier,
            deviceId = { deviceId },
            clockStore = MemoryClockStore(),
            clock = { currentNow },
        )
        runBlocking { controller.initialize() }
        ActivationRuntime.setForTest(controller)
        Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)

        val started = Robolectric.buildActivity(PipelineWaAtivacaoPanelActivity::class.java).setup()
        panelController = started
        val activity = started.get()
        settlePanel()
        awaitPanelCondition("ActivationPanel nao terminou de carregar") {
            allTexts(activity).any { it == "Código deste aparelho" }
        }

        val paidIssued = keys.issuer(issuedAt = start).issuePaid(deviceId, 1, null)
        val expectedPaidSuccess = activationSuccessMessage(
            ActivationView(true, null, activated = true, problem = null, plan = ActivationPlan.PAID, expiresAt = paidIssued.expiresAt),
            DEFAULT_STORE_ZONE,
        )
        setText(activity, "Código de ativação", paidIssued.token)
        click(activity, "Ativar")
        awaitPanelCondition("esperava feedback de sucesso do plano pago") {
            allTexts(activity).any { it == expectedPaidSuccess }
        }

        // Changing zone clears non-error feedback.
        PipelineWaAtivacaoPanelActivity.zoneState = ZoneOffset.UTC
        settlePanel()
        awaitPanelCondition("mudar o fuso deve limpar feedback de sucesso") {
            allTexts(activity).none { it == expectedPaidSuccess }
        }

        // Error feedback uses MaterialTheme.colorScheme.error even when feedback != problemMessage.
        setText(activity, "Código de ativação", "codigo-invalido-0451")
        click(activity, "Ativar")
        val invalidMsg = activationMessage(ActivationResult.INVALID_CODE)
        awaitPanelCondition("esperava feedback de erro para codigo invalido") {
            allTexts(activity).any { it == invalidMsg }
        }
        assertEquals(BarberColorScheme.error, textColor(activity, invalidMsg))

        // Changing zone keeps error feedback and preserves error color.
        PipelineWaAtivacaoPanelActivity.zoneState = DEFAULT_STORE_ZONE
        settlePanel()
        awaitPanelCondition("mudar o fuso nao deve apagar feedback de erro") {
            allTexts(activity).any { it == invalidMsg }
        }
        assertEquals(BarberColorScheme.error, textColor(activity, invalidMsg))

        // Already has longer paid plan -> NOT_NEWER (error), verify colored even though feedback != problemMessage.
        setText(activity, "Código de ativação", keys.paidToken(deviceId, start.plusSeconds(10), end))
        click(activity, "Ativar")
        val notNewerMsg = activationMessage(ActivationResult.PAID_NOT_NEWER)
        awaitPanelCondition("esperava PAID_NOT_NEWER em cor de erro") {
            allTexts(activity).any { it == notNewerMsg }
        }
        assertEquals(BarberColorScheme.error, textColor(activity, notNewerMsg))

        // Activate a newer paid plan so feedback becomes success, then let it expire (activeLicenseKey changes).
        val longerIssued = keys.issuer(issuedAt = start).issuePaid(deviceId, 3, null)
        assertTrue(longerIssued.expiresAt.isAfter(paidIssued.expiresAt))
        val longerSuccess = activationSuccessMessage(
            ActivationView(true, null, activated = true, problem = null, plan = ActivationPlan.PAID, expiresAt = longerIssued.expiresAt),
            DEFAULT_STORE_ZONE,
        )
        setText(activity, "Código de ativação", longerIssued.token)
        click(activity, "Ativar")
        awaitPanelCondition("esperava novo feedback de sucesso") {
            allTexts(activity).any { it == longerSuccess }
        }
        currentNow = longerIssued.expiresAt.plusSeconds(5)
        awaitPanelCondition("expirar a licenca deve limpar feedback de sucesso") {
            val texts = allTexts(activity)
            texts.any { it == PAID_OVER_STATUS } && texts.none { it == longerSuccess }
        }
    }

    private fun settlePanel() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            flushPendingLayout()
        }
    }

    private fun awaitPanelCondition(description: String, check: () -> Boolean) {
        var tries = 0
        while (!check() && tries++ < 80) {
            Thread.sleep(25)
            settlePanel()
        }
        assertTrue(description, check())
    }

    @OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
    private fun flushPendingLayout() {
        val activity = panelController?.get() ?: return
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        windows.filter { it.isAttachedToWindow }.mapNotNull { findRoot(it) }.forEach { it.measureAndLayoutForTest() }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun findRoot(view: View): RootForTest? {
        if (view is RootForTest) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findRoot(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    @OptIn(InternalComposeUiApi::class)
    private fun roots(activity: ComponentActivity): List<SemanticsNode> {
        val windows = listOf(activity.window.decorView) +
            ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }
        return windows.mapNotNull { findRoot(it)?.semanticsOwner?.rootSemanticsNode }
    }

    private fun SemanticsNode.walk(): Sequence<SemanticsNode> = sequence {
        yield(this@walk)
        children.forEach { yieldAll(it.walk()) }
    }

    private fun allTexts(activity: ComponentActivity): List<String> =
        roots(activity).flatMap { it.walk().toList() }
            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text } }

    private fun setText(activity: ComponentActivity, label: String, value: String) {
        val node = roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.SetText) &&
                candidate.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum campo '$label' na tela; textos: ${allTexts(activity)}")
        check(node.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(value))) {
            "campo '$label' recusou texto"
        }
        settlePanel()
    }

    private fun click(activity: ComponentActivity, label: String) {
        val node = roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.contains(SemanticsActions.OnClick) &&
                candidate.walk().any { child ->
                    child.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label }
                }
        } ?: error("nenhum botao '$label' na tela; textos: ${allTexts(activity)}")
        check(node.config[SemanticsActions.OnClick].action!!.invoke()) { "botao '$label' recusou o toque" }
        settlePanel()
    }

    private fun textColor(activity: ComponentActivity, exactText: String): Color {
        val node = roots(activity).asReversed().flatMap { it.walk().toList() }.firstOrNull { candidate ->
            candidate.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == exactText } &&
                candidate.config.contains(SemanticsActions.GetTextLayoutResult)
        } ?: error("nenhum texto '$exactText' com TextLayoutResult na tela; textos: ${allTexts(activity)}")
        val layoutResults = mutableListOf<TextLayoutResult>()
        val gotLayout = node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layoutResults) == true
        assertTrue("esperava TextLayoutResult para '$exactText'", gotLayout && layoutResults.isNotEmpty())
        return layoutResults.first().layoutInput.style.color
    }
}
