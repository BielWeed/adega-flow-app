package com.barberflow.app.messaging

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.conversation.ProductionOrderEngine
import com.barberflow.app.adega.data.ANONYMIZED_CLIENT_NAME
import com.barberflow.app.adega.data.OrderEntity
import com.barberflow.app.adega.data.RoomCustomerRepository
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.adega.domain.EraseResult
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.MessagingBindingEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EraseWhatsAppPostCommitAndBlindRaceTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val app: Application get() = context as Application
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private lateinit var db: AppDatabase

    private val minute = 60_000L
    private val baseClock = Instant.parse("2026-12-26T14:00:00Z").toEpochMilli()
    private var clock = baseClock

    private val chatAnaExclusive = "wa:" + "a".repeat(64)
    private val chatSharedOrder = "wa:" + "b".repeat(64)
    private val chatAnaOldOrder = "wa:" + "c".repeat(64)
    private val chatAnaEq = "wa:" + "d".repeat(64)
    private val chatBia = "wa:" + "e".repeat(64)

    private class RecordingAdapter : MessagingAdapter {
        val sent = mutableListOf<Pair<String, String>>()
        override suspend fun send(conversationId: String, body: String): SendResult {
            sent += conversationId to body
            return SendResult.Sent
        }
    }

    private fun settings() = MessagingSettings(context, now = { clock }).apply {
        setListenerConnected(true)
        operationalEnabled = true
        paused = false
    }

    private fun flushNotice() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
    }

    private fun postedNoticeText(): String {
        val notification = shadowOf(manager).getNotification(BlindWindowNotice.NOTIFICATION_ID)
        assertNotNull("aviso de clientes sem resposta deve estar ativo na bandeja", notification)
        return notification!!.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
    }

    private fun sampleOrder(
        id: String,
        orderNumber: Int,
        clientId: String,
        conversationId: String,
        status: String = "DELIVERED",
    ) = OrderEntity(
        id = id,
        orderNumber = orderNumber,
        clientId = clientId,
        conversationId = conversationId,
        status = status,
        subtotalCents = 1_000L,
        depositTotalCents = 0L,
        deliveryFeeCents = 500L,
        totalCents = 1_500L,
        paymentMethod = "PIX",
        cashChangeForCents = null,
        pixPrepayRequired = false,
        neighborhoodId = null,
        neighborhoodName = "Centro",
        deliveryAddress = "Rua Um, 10",
        deliveryReference = "",
        hasLocationPin = false,
        customerNameSnapshot = "Ana",
        customerPhoneSnapshot = "",
        isNewCustomer = false,
        containsAlcohol = false,
        age18ConfirmedAt = null,
        needsBottleExchange = false,
        estimatedDeliveryLabel = "30-45 min",
        createdAt = clock - 30 * minute,
        deliveredAt = if (status == "DELIVERED") clock - 10 * minute else null,
    )

    @Before
    fun setUp() {
        clock = baseClock
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        BlindWindowNotice(context).clear()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        runBlocking {
            db.store().upsertSettings(StoreSettingsEntity(singleton = 1, storeName = "Adega Teste", isOpen = true))
        }
    }

    @After
    fun tearDown() {
        BlindWindowNotice(context).clear()
        db.close()
    }

    @Test
    fun `whatsapp apagar commits and clears only exclusive blind window conversations post-commit`() = runBlocking {
        val blindFrom = clock - 120 * minute
        db.dao().saveClient(ClientEntity(id = "cli-ana", name = "Ana", phone = "11999990001", nameConfirmed = true))
        db.dao().saveClient(ClientEntity(id = "cli-bia", name = "Bia", phone = "11999990002", nameConfirmed = true))
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatAnaExclusive,
                displayLabel = "Ana",
                clientId = "cli-ana",
                paused = false,
                lastSeenAt = clock,
            ),
        )
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatSharedOrder,
                displayLabel = "Bia",
                clientId = "cli-bia",
                paused = false,
                lastSeenAt = clock,
            ),
        )
        db.orders().insertOrder(sampleOrder("ord-shared", 1, "cli-ana", chatSharedOrder))
        db.orders().insertOrder(sampleOrder("ord-old", 2, "cli-ana", chatAnaOldOrder))

        val notice = BlindWindowNotice(context)
        assertTrue(notice.record(blindFrom, chatAnaExclusive, "Ana"))
        assertTrue(notice.record(blindFrom, chatSharedOrder, "Bia"))
        assertTrue(notice.record(blindFrom, chatAnaOldOrder, "Ana Antiga"))
        flushNotice()
        assertTrue(postedNoticeText().contains("Ana"))
        assertTrue(postedNoticeText().contains("Bia"))

        val adapter = RecordingAdapter()
        val erasedCalls = mutableListOf<List<String>>()
        val sawInTransaction = AtomicBoolean(true)
        val sawProcessingMutexLocked = AtomicBoolean(false)
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = adapter,
            enabled = { true },
            now = { clock },
            settings = settings(),
            conversationEngine = ProductionOrderEngine,
            onClientErasedConversations = { ids ->
                sawInTransaction.set(db.inTransaction())
                sawProcessingMutexLocked.set(DataMaintenanceLock.processingMutex.isLocked)
                erasedCalls += ids
                BlindWindowNotice(context).removeConversations(ids, now = clock)
            },
        )

        val askResult = processor.process(
            OperationalBatch(
                chatAnaExclusive,
                OperationalIdentitySource.SHORTCUT,
                "Ana",
                listOf(OperationalEvent("wa-er-1", "apagar", clock, own = false)),
            ),
        )
        assertEquals(SendResult.Sent, askResult)
        assertTrue("pedido de confirmação não pode apagar nem limpar aviso", erasedCalls.isEmpty())

        clock += 1_000L
        val confirmResult = processor.process(
            OperationalBatch(
                chatAnaExclusive,
                OperationalIdentitySource.SHORTCUT,
                "Ana",
                listOf(OperationalEvent("wa-er-2", "1", clock, own = false)),
            ),
        )
        assertEquals(SendResult.Sent, confirmResult)
        assertNotNull(db.dao().client("cli-ana")?.anonymizedAt)
        assertEquals(ANONYMIZED_CLIENT_NAME, db.dao().client("cli-ana")?.name)
        assertEquals(1, erasedCalls.size)
        assertEquals(setOf(chatAnaExclusive, chatAnaOldOrder), erasedCalls.single().toSet())
        assertFalse("callback pós-commit deve rodar fora de db.withTransaction", sawInTransaction.get())
        assertTrue("callback pós-commit deve rodar sob processingMutex", sawProcessingMutexLocked.get())

        flushNotice()
        val updatedText = postedNoticeText()
        assertTrue("conversa compartilhada com Bia deve permanecer no aviso", updatedText.contains("Bia"))
        assertFalse("conversas exclusivas de Ana devem sair do aviso", updatedText.contains("Ana"))
    }

    @Test
    fun `whatsapp apagar rolled back by StaleBatchException does not clear blind window notice`() = runBlocking {
        val blindFrom = clock - 120 * minute
        db.dao().saveClient(ClientEntity(id = "cli-ana", name = "Ana", phone = "11999990001", nameConfirmed = true))
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatAnaExclusive,
                displayLabel = "Ana",
                clientId = "cli-ana",
                paused = false,
                lastSeenAt = clock,
            ),
        )
        assertTrue(BlindWindowNotice(context).record(blindFrom, chatAnaExclusive, "Ana"))
        flushNotice()

        val stale = AtomicBoolean(false)
        val innerEngine = ProductionOrderEngine
        val staleAfterEraseEngine = object : InboundConversationEngine by innerEngine {
            override fun open(
                db: AppDatabase,
                isBlocked: suspend (conversationId: String) -> Boolean,
            ): InboundConversationCoordinator {
                val delegate = innerEngine.open(db, isBlocked)
                return object : InboundConversationCoordinator {
                    override suspend fun process(
                        turn: InboundTurn,
                        preservePendingPrompt: Boolean,
                    ): InboundTurnResult {
                        val result = delegate.process(turn, preservePendingPrompt)
                        if (result.erasedExclusiveConversationIds.isNotEmpty()) {
                            stale.set(true)
                        }
                        return result
                    }
                }
            }
        }

        val adapter = RecordingAdapter()
        val erasedCalls = AtomicInteger(0)
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = adapter,
            enabled = { true },
            now = { clock },
            settings = settings(),
            snapshotCurrent = { !stale.get() },
            conversationEngine = staleAfterEraseEngine,
            onClientErasedConversations = {
                erasedCalls.incrementAndGet()
                BlindWindowNotice(context).removeConversations(it, now = clock)
            },
        )

        assertEquals(
            SendResult.Sent,
            processor.process(
                OperationalBatch(
                    chatAnaExclusive,
                    OperationalIdentitySource.SHORTCUT,
                    "Ana",
                    listOf(OperationalEvent("rb-er-1", "apagar", clock, own = false)),
                ),
            ),
        )

        clock += 1_000L
        val confirmResult = processor.process(
            OperationalBatch(
                chatAnaExclusive,
                OperationalIdentitySource.SHORTCUT,
                "Ana",
                listOf(OperationalEvent("rb-er-2", "1", clock, own = false)),
            ),
        )
        assertNull("StaleBatchException deve desfazer o lote", confirmResult)
        assertTrue("wrapper deve ter disparado staleness após erase", stale.get())
        assertNull("rollback deve manter o cliente intacto", db.dao().client("cli-ana")?.anonymizedAt)
        assertEquals("rollback não pode disparar limpeza de aviso", 0, erasedCalls.get())
        val rawEntries = context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE)
            .getString("entries", null)
            .orEmpty()
        assertTrue("aviso de janela cega deve preservar Ana após rollback", rawEntries.contains("Ana"))
    }

    @Test
    fun `eraseClientWithConversations handles missing client, shared session, and repeated call`() = runBlocking {
        val repo = RoomCustomerRepository(db)
        val missing = repo.eraseClientWithConversations("nao-existe", clock)
        assertEquals(EraseResult.NotFound, missing.result)
        assertTrue(missing.boundConversationIds.isEmpty())
        assertTrue(missing.exclusiveConversationIds.isEmpty())

        val chatSharedSession = "wa:" + "f".repeat(64)
        db.dao().saveClient(ClientEntity(id = "cli-ana", name = "Ana", phone = "11999990001", nameConfirmed = true))
        db.dao().saveClient(ClientEntity(id = "cli-bia", name = "Bia", phone = "11999990002", nameConfirmed = true))
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatAnaExclusive,
                displayLabel = "Ana",
                clientId = "cli-ana",
                paused = false,
                lastSeenAt = clock,
            ),
        )
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatSharedOrder,
                displayLabel = "Conversa",
                clientId = "cli-ana",
                paused = false,
                lastSeenAt = clock,
            ),
        )
        db.orders().insertOrder(sampleOrder("ord-bia-shared", 10, "cli-bia", chatSharedOrder))
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatSharedSession,
                displayLabel = "Conversa",
                clientId = "cli-ana",
                paused = false,
                lastSeenAt = clock,
            ),
        )
        db.dao().saveConversation(
            ConversationSessionEntity(
                conversationId = chatSharedSession,
                clientId = "cli-bia",
                step = "MAIN_MENU",
                updatedAt = clock,
                orderKey = "bia-key",
            ),
        )

        val first = repo.eraseClientWithConversations("cli-ana", clock)
        assertTrue(first.result is EraseResult.Erased)
        assertEquals(listOf(chatAnaExclusive), first.exclusiveConversationIds)
        assertEquals(setOf(chatAnaExclusive, chatSharedOrder, chatSharedSession), first.boundConversationIds.toSet())

        val second = repo.eraseClientWithConversations("cli-ana", clock + 1_000L)
        assertTrue(second.result is EraseResult.Erased)
        assertTrue("conversa exclusiva segue presente", chatAnaExclusive in second.exclusiveConversationIds)
        assertFalse("conversa com pedido de cliente ativo segue excluída", chatSharedOrder in second.exclusiveConversationIds)
    }

    @Test
    fun `maybeCollectBlindOverdue skips pre-apagar snapshot for anonymized client including equal timestamp`() = runBlocking {
        val blindFrom = clock - 120 * minute
        val blindUntil = clock - 5 * minute
        val overdueAt = clock - 70 * minute

        db.dao().saveClient(
            ClientEntity(
                id = "cli-ana",
                name = "Ana Real",
                phone = "11999990001",
                nameConfirmed = true,
                anonymizedAt = overdueAt + 10_000L,
            ),
        )
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatAnaExclusive,
                displayLabel = "Conversa",
                clientId = "cli-ana",
                paused = false,
                lastSeenAt = overdueAt,
            ),
        )
        db.dao().saveClient(
            ClientEntity(
                id = "cli-ana-eq",
                name = "Ana Limite",
                phone = "11999990003",
                nameConfirmed = true,
                anonymizedAt = overdueAt,
            ),
        )
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatAnaEq,
                displayLabel = "Conversa",
                clientId = "cli-ana-eq",
                paused = false,
                lastSeenAt = overdueAt,
            ),
        )
        db.dao().saveClient(
            ClientEntity(
                id = "cli-bia",
                name = "Bia Ativa",
                phone = "11999990002",
                nameConfirmed = true,
                anonymizedAt = null,
            ),
        )
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chatBia,
                displayLabel = "Bia Ativa",
                clientId = "cli-bia",
                paused = false,
                lastSeenAt = overdueAt,
            ),
        )

        val collected = mutableListOf<Pair<String, String>>()
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = RecordingAdapter(),
            enabled = { true },
            now = { clock },
            settings = settings(),
            conversationEngine = ProductionOrderEngine,
            blindWindow = { _ -> blindFrom to blindUntil },
            onBlindOverdue = { conversationId, displayName, _ ->
                collected += conversationId to displayName
            },
        )

        processor.process(
            OperationalBatch(
                chatAnaExclusive,
                OperationalIdentitySource.SHORTCUT,
                "Ana Real",
                listOf(OperationalEvent("ov-ana", "oi", overdueAt, own = false)),
            ),
        )
        processor.process(
            OperationalBatch(
                chatAnaEq,
                OperationalIdentitySource.SHORTCUT,
                "Ana Limite",
                listOf(OperationalEvent("ov-eq", "oi", overdueAt, own = false)),
            ),
        )
        processor.process(
            OperationalBatch(
                chatBia,
                OperationalIdentitySource.SHORTCUT,
                "Bia Ativa",
                listOf(OperationalEvent("ov-bia", "oi", overdueAt, own = false)),
            ),
        )

        assertEquals(
            "somente cliente ativo deve ser coletado; snapshots <= anonymizedAt são ignorados",
            listOf(chatBia to "Bia Ativa"),
            collected,
        )
    }

    @Test
    fun `withProcessingLock serializes with withProcessingIfIdle without setting maintenance or firing hooks`() = runBlocking {
        val hookCalls = AtomicInteger(0)
        val hook: () -> Unit = { hookCalls.incrementAndGet() }
        DataMaintenanceLock.addMaintenanceHook(hook)
        try {
            val enteredLock = AtomicBoolean(false)
            val releaseLock = AtomicBoolean(false)
            val idleEnteredWhileHeld = AtomicBoolean(false)

            val ownerJob = async {
                DataMaintenanceLock.withProcessingLock {
                    enteredLock.set(true)
                    assertFalse(
                        "withProcessingLock não pode ligar isMaintenanceActive",
                        DataMaintenanceLock.isMaintenanceActive,
                    )
                    while (!releaseLock.get()) {
                        yield()
                    }
                    "dono-ok"
                }
            }
            while (!enteredLock.get()) {
                yield()
            }

            val idleJob = async {
                DataMaintenanceLock.withProcessingIfIdle {
                    if (!releaseLock.get()) idleEnteredWhileHeld.set(true)
                    "lote-ok"
                }
            }
            repeat(5) { yield() }
            assertFalse("withProcessingIfIdle não pode entrar enquanto withProcessingLock está ativo", idleEnteredWhileHeld.get())
            assertFalse(DataMaintenanceLock.isMaintenanceActive)

            releaseLock.set(true)
            assertEquals("dono-ok", ownerJob.await())
            assertEquals("lote-ok", idleJob.await())
            assertEquals("withProcessingLock não pode disparar hooks de manutenção", 0, hookCalls.get())
        } finally {
            DataMaintenanceLock.removeMaintenanceHook(hook)
        }
    }
}
