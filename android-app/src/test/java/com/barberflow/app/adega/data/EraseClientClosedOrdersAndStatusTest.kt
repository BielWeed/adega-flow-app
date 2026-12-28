package com.barberflow.app.adega.data

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import android.provider.Settings
import androidx.room.InvalidationTracker
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationController
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.adega.domain.EraseResult
import com.barberflow.app.conversas.ConversasSummaryCounts
import com.barberflow.app.conversas.summarizeConversationStates
import com.barberflow.app.conversas.waitingForStore
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.instalacao.ConversationCounts
import com.barberflow.app.instalacao.summarizeConversations
import com.barberflow.app.messaging.BlindWindowNotice
import com.barberflow.app.messaging.ConversationStatusCounts
import com.barberflow.app.messaging.ManualNotifyEcho
import com.barberflow.app.messaging.MessagingSettings
import com.barberflow.app.messaging.PAUSE_AUTO_RESUME_MS
import com.barberflow.app.messaging.WHATSAPP_BUSINESS_PACKAGE
import com.barberflow.app.messaging.conversationAttention
import com.barberflow.app.messaging.conversationStatusCounts
import com.barberflow.app.messaging.readRobotStatus
import com.barberflow.app.messaging.sharedClientIds
import com.barberflow.licensing.DeviceCode
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EraseClientClosedOrdersAndStatusTest {
    @get:Rule val temporary = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    private val chatMaria = "wa:" + "a".repeat(64)
    private val chatMariaTwo = "wa:" + "b".repeat(64)
    private val chatDetached = "wa:" + "c".repeat(64)
    private val chatRelinked = "wa:" + "d".repeat(64)
    private val chatSessionJoao = "wa:" + "e".repeat(64)
    private val chatOpenOrderJoao = "wa:" + "f".repeat(64)
    private val chatJoao = "wa:" + "1".repeat(64)
    private val chatAna = "wa:" + "2".repeat(64)
    private val chatClosedOrderJoao = "wa:" + "3".repeat(64)

    private val eraseReplyText =
        "Seus dados foram apagados deste atendimento. Se quiser fazer um novo pedido no futuro, é só mandar uma mensagem por aqui."

    private val blindPrefs get() = context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE)
    private val notificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val originalBlindWindowBackground = BlindWindowNotice.background

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        BlindWindowNotice(context).clear()
        BlindWindowNotice.background = { it.run() }
        blindPrefs.edit().clear().commit()
        shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @After
    fun tearDown() {
        ActivationRuntime.resetForTest()
        MessagingSettings(context).setListenerConnected(false)
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        BlindWindowNotice(context).clear()
        BlindWindowNotice.background = originalBlindWindowBackground
        blindPrefs.edit().clear().commit()
        db.close()
    }

    private suspend fun seedClients() {
        db.dao().saveClient(ClientEntity(id = "cli-maria", name = "Maria Teste", phone = "11900000001"))
        db.dao().saveClient(ClientEntity(id = "cli-joao", name = "Joao Teste", phone = "11900000002"))
        db.dao().saveMessagingBinding(MessagingBindingEntity(chatMaria, "Maria", "cli-maria", paused = false, lastSeenAt = 10L))
        db.dao().saveMessagingBinding(MessagingBindingEntity(chatRelinked, "Joao", "cli-joao", paused = false, lastSeenAt = 20L))
        db.dao().saveMessagingBinding(MessagingBindingEntity(chatDetached, "Conversa", null, paused = true, lastSeenAt = 15L))
    }

    private fun orderRow(
        id: String,
        number: Int,
        clientId: String,
        conversationId: String?,
        status: String,
    ) = OrderEntity(
        id = id,
        orderNumber = number,
        clientId = clientId,
        conversationId = conversationId,
        status = status,
        subtotalCents = 1000L,
        depositTotalCents = 0L,
        deliveryFeeCents = 500L,
        totalCents = 1500L,
        paymentMethod = "PIX",
        cashChangeForCents = null,
        pixPrepayRequired = false,
        neighborhoodId = null,
        neighborhoodName = "Centro",
        deliveryAddress = "Rua das Flores, 123",
        deliveryReference = "Portao azul",
        hasLocationPin = false,
        customerNameSnapshot = "Maria Teste",
        customerPhoneSnapshot = "11900000001",
        isNewCustomer = false,
        containsAlcohol = false,
        age18ConfirmedAt = null,
        needsBottleExchange = false,
        estimatedDeliveryLabel = "30 min",
        createdAt = 1_000L,
    )

    private suspend fun putOutbox(
        id: String,
        chat: String,
        state: String,
        key: String,
        body: String,
    ) {
        db.dao().enqueue(OutboxEntity(id = id, conversationId = chat, body = body, deduplicationKey = key, state = state))
    }

    private suspend fun outbox(id: String): OutboxEntity = requireNotNull(db.dao().outboxMessage(id))

    private fun flushBlindNotice() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
    }

    private fun configureRobotReady() {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val keys = TestKeys(temporary.newFolder("vault"))
        val token = keys.issuer().issue(deviceId)
        ActivationRuntime.setForTest(
            ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
        )
        Settings.Secure.putString(
            context.contentResolver,
            "enabled_notification_listeners",
            "${context.packageName}/com.barberflow.app.messaging.WhatsAppNotificationService",
        )
        val info = PackageInfo().apply {
            packageName = WHATSAPP_BUSINESS_PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = WHATSAPP_BUSINESS_PACKAGE }
        }
        shadowOf(context.packageManager).installPackage(info)
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        runBlocking { db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste")) }
    }

    @Test
    fun `eraseClient cancels and clears pending and uncertain confirmations of closed orders even on relinked chat`() = runBlocking {
        seedClients()
        db.orders().insertOrder(orderRow("ord-del", 1, "cli-maria", chatRelinked, "DELIVERED"))
        db.orders().insertOrder(orderRow("ord-can", 2, "cli-maria", chatDetached, "CANCELLED"))
        db.orders().insertOrder(orderRow("ord-open", 3, "cli-maria", chatMaria, "NEW"))

        putOutbox("del-pend", chatRelinked, "PENDING", "confirm:e1|o:ord-del", "Pedido #1 Maria Teste, Rua das Flores")
        putOutbox("can-unc", chatDetached, "UNCERTAIN", "confirm:e2|o:ord-can", "Pedido #2 Maria Teste em envio")
        putOutbox("del-sent", chatRelinked, "SENT", "confirm:e3|o:ord-del", "Pedido #1 Maria Teste entregue")
        putOutbox("suffix-col", chatRelinked, "PENDING", "confirm:e4|o:ord-del-2", "Outro pedido sufixo")
        putOutbox("prefix-col", chatRelinked, "PENDING", "confirm:e5|o:xord-del", "Outro pedido prefixo")
        putOutbox("open-pend", chatMaria, "PENDING", "confirm:e6|o:ord-open", "Pedido #3 Maria Teste aberto")
        putOutbox("erase-reply", chatMaria, "PENDING", "reply:erase-1", eraseReplyText)

        val repo = RoomCustomerRepository(db)
        assertEquals(EraseResult.Erased(anonymizedOrders = 2, openOrdersKept = 1), repo.eraseClient("cli-maria", 5_000L))

        assertEquals("CANCELLED", outbox("del-pend").state)
        assertEquals("", outbox("del-pend").body)
        assertEquals("CANCELLED", outbox("can-unc").state)
        assertEquals("", outbox("can-unc").body)
        assertEquals("SENT", outbox("del-sent").state)
        assertEquals("", outbox("del-sent").body)

        // Colisoes de sufixo/prefixo, resposta do APAGAR e confirmacao de pedido aberto seguem intactas.
        assertEquals("PENDING", outbox("suffix-col").state)
        assertEquals("Outro pedido sufixo", outbox("suffix-col").body)
        assertEquals("PENDING", outbox("prefix-col").state)
        assertEquals("Outro pedido prefixo", outbox("prefix-col").body)
        assertEquals("PENDING", outbox("open-pend").state)
        assertEquals("Pedido #3 Maria Teste aberto", outbox("open-pend").body)
        assertEquals("PENDING", outbox("erase-reply").state)
        assertEquals(eraseReplyText, outbox("erase-reply").body)

        // Repetir eraseClient no mesmo instante e idempotente.
        assertEquals(EraseResult.Erased(anonymizedOrders = 0, openOrdersKept = 1), repo.eraseClient("cli-maria", 5_000L))
        assertEquals("PENDING", outbox("open-pend").state)

        // Se a dona chamar eraseClientByOwner depois que a cliente ja pediu APAGAR, nao cancela o pedido aberto.
        assertEquals(EraseResult.Erased(anonymizedOrders = 0, openOrdersKept = 1), repo.eraseClientByOwner("cli-maria", 6_000L))
        assertEquals("PENDING", outbox("open-pend").state)
        assertEquals(eraseReplyText, outbox("erase-reply").body)
    }

    @Test
    fun `eraseClientByOwner cancels and clears both open and closed order confirmations on relinked chat without touching active client`() = runBlocking {
        seedClients()
        db.orders().insertOrder(orderRow("ord-open", 1, "cli-maria", chatRelinked, "ACCEPTED"))
        db.orders().insertOrder(orderRow("ord-closed", 2, "cli-maria", chatRelinked, "DELIVERED"))

        putOutbox("open-pend", chatRelinked, "PENDING", "confirm:o1|o:ord-open", "Pedido #1 Maria aberto")
        putOutbox("closed-unc", chatRelinked, "UNCERTAIN", "confirm:c1|o:ord-closed", "Pedido #2 Maria fechado")
        putOutbox("joao-reply", chatRelinked, "SENT", "reply:joao-1", "Pedido de Joao Teste")
        putOutbox("joao-pend", chatRelinked, "PENDING", "confirm:j1|o:ord-joao", "Confirmacao Joao")
        val joaoManualId = ManualNotifyEcho.record(db, chatRelinked, "Oi Joao, seu pedido saiu!")

        val result = RoomCustomerRepository(db).eraseClientByOwner("cli-maria", 5_000L)
        assertEquals(EraseResult.Erased(anonymizedOrders = 1, openOrdersKept = 1), result)

        assertEquals("CANCELLED", outbox("open-pend").state)
        assertEquals("", outbox("open-pend").body)
        assertEquals("CANCELLED", outbox("closed-unc").state)
        assertEquals("", outbox("closed-unc").body)

        // Conversa religada ao cliente B ativo: mensagens nao-confirmacao e confirmacoes de B ficam intactas.
        assertEquals("Pedido de Joao Teste", outbox("joao-reply").body)
        assertEquals("PENDING", outbox("joao-pend").state)
        assertEquals("Confirmacao Joao", outbox("joao-pend").body)
        assertEquals("Oi Joao, seu pedido saiu!", outbox(joaoManualId).body)
    }

    @Test
    fun `eraseClient clears finished non-confirmation outbox rows on detached exclusive conversation while keeping pending and erase confirmation`() = runBlocking {
        seedClients()
        db.orders().insertOrder(orderRow("ord-det-closed", 1, "cli-maria", chatDetached, "DELIVERED"))

        putOutbox("det-reply", chatDetached, "SENT", "reply:r1", "Resumo Maria Teste, Rua das Flores")
        putOutbox("det-handoff", chatDetached, "FAILED", "handoff:$chatDetached:100:e1", "Atendimento Maria Teste")
        putOutbox("det-wait", chatDetached, "CANCELLED", "wait:$chatDetached:200:e2", "Lembrete")
        putOutbox("det-legacy-conf", chatDetached, "SENT", "confirm:leg1", "Confirmacao legada Maria Teste")
        val detManualId = ManualNotifyEcho.record(db, chatDetached, "Aviso manual Maria Teste")
        putOutbox("det-erase-sent", chatDetached, "SENT", "reply:erase-prev", eraseReplyText)
        putOutbox("det-pend", chatDetached, "PENDING", "reply:open-1", "Pendente preservado")
        putOutbox("det-unc", chatDetached, "UNCERTAIN", "reply:open-2", "Em envio preservado")

        assertTrue(RoomCustomerRepository(db).eraseClient("cli-maria", 5_000L) is EraseResult.Erased)

        assertEquals("", outbox("det-reply").body)
        assertEquals("", outbox("det-handoff").body)
        assertEquals("", outbox("det-wait").body)
        assertEquals("", outbox("det-legacy-conf").body)
        assertEquals("", outbox(detManualId).body)
        assertEquals(eraseReplyText, outbox("det-erase-sent").body)
        assertEquals("PENDING", outbox("det-pend").state)
        assertEquals("Pendente preservado", outbox("det-pend").body)
        assertEquals("UNCERTAIN", outbox("det-unc").state)
        assertEquals("Em envio preservado", outbox("det-unc").body)

        val closed = requireNotNull(db.orders().order("ord-det-closed"))
        assertNull(closed.clientId)
        assertNull(closed.conversationId)
        assertEquals(ANONYMIZED_CLIENT_NAME, closed.customerNameSnapshot)
    }

    @Test
    fun `eraseClientByOwner cancels and clears unsent non-confirmation rows on detached exclusive conversation`() = runBlocking {
        seedClients()
        db.orders().insertOrder(orderRow("ord-det-open", 1, "cli-maria", chatDetached, "NEW"))

        putOutbox("det-pend", chatDetached, "PENDING", "reply:r1", "Endereco Maria Teste")
        putOutbox("det-unc", chatDetached, "UNCERTAIN", "handoff:$chatDetached:100:e1", "Atendimento Maria Teste")
        putOutbox("det-sent", chatDetached, "SENT", "reply:r2", "Resumo Maria Teste")
        val detManualId = ManualNotifyEcho.record(db, chatDetached, "Manual Maria Teste")

        assertTrue(RoomCustomerRepository(db).eraseClientByOwner("cli-maria", 5_000L) is EraseResult.Erased)

        assertEquals("CANCELLED", outbox("det-pend").state)
        assertEquals("", outbox("det-pend").body)
        assertEquals("CANCELLED", outbox("det-unc").state)
        assertEquals("", outbox("det-unc").body)
        assertEquals("", outbox("det-sent").body)
        assertEquals("", outbox(detManualId).body)
    }

    @Test
    fun `exclusive detached cleanup and owner outcome guard against active other client binding session open or closed order`() = runBlocking {
        seedClients()
        db.orders().insertOrder(orderRow("ord-m-det", 10, "cli-maria", chatDetached, "DELIVERED"))
        db.orders().insertOrder(orderRow("ord-m-rel", 11, "cli-maria", chatRelinked, "DELIVERED"))

        db.dao().saveMessagingBinding(MessagingBindingEntity(chatSessionJoao, "Joao", null, paused = true, lastSeenAt = 30L))
        db.dao().saveConversation(ConversationSessionEntity(chatSessionJoao, "cli-joao", "MENU", 30L, "k-s"))
        db.orders().insertOrder(orderRow("ord-m-sess", 1, "cli-maria", chatSessionJoao, "DELIVERED"))
        putOutbox("sess-sent", chatSessionJoao, "SENT", "reply:s1", "Mensagem com sessao ativa de Joao")
        putOutbox("sess-pend", chatSessionJoao, "PENDING", "reply:s2", "Pendente com sessao ativa de Joao")

        db.dao().saveMessagingBinding(MessagingBindingEntity(chatOpenOrderJoao, "Joao", null, paused = true, lastSeenAt = 40L))
        db.orders().insertOrder(orderRow("ord-m-open", 2, "cli-maria", chatOpenOrderJoao, "CANCELLED"))
        db.orders().insertOrder(orderRow("ord-j-open", 3, "cli-joao", chatOpenOrderJoao, "NEW"))
        val joaoOpenManual = ManualNotifyEcho.record(db, chatOpenOrderJoao, "Aviso manual do pedido aberto de Joao")
        putOutbox("open-pend", chatOpenOrderJoao, "PENDING", "reply:o1", "Pendente com pedido aberto de Joao")

        db.dao().saveMessagingBinding(MessagingBindingEntity(chatClosedOrderJoao, "Joao", null, paused = true, lastSeenAt = 50L))
        db.orders().insertOrder(orderRow("ord-m-closed-j", 4, "cli-maria", chatClosedOrderJoao, "DELIVERED"))
        db.orders().insertOrder(orderRow("ord-j-closed", 5, "cli-joao", chatClosedOrderJoao, "DELIVERED"))
        putOutbox("closed-j-sent", chatClosedOrderJoao, "SENT", "reply:cj1", "Historico de pedido fechado de Joao")
        putOutbox("closed-j-pend", chatClosedOrderJoao, "PENDING", "reply:cj2", "Pendente com pedido fechado de Joao")

        val repo = RoomCustomerRepository(db)
        val outcome = repo.eraseClientByOwnerWithConversations("cli-maria", 5_000L)
        assertTrue(outcome.result is EraseResult.Erased)
        assertEquals(listOf(chatMaria), outcome.boundConversationIds)
        assertEquals(setOf(chatMaria, chatDetached), outcome.exclusiveConversationIds.toSet())

        assertEquals("Mensagem com sessao ativa de Joao", outbox("sess-sent").body)
        assertEquals("PENDING", outbox("sess-pend").state)
        assertEquals("Pendente com sessao ativa de Joao", outbox("sess-pend").body)
        assertEquals("Aviso manual do pedido aberto de Joao", outbox(joaoOpenManual).body)
        assertEquals("PENDING", outbox("open-pend").state)
        assertEquals("Pendente com pedido aberto de Joao", outbox("open-pend").body)
        assertEquals("Historico de pedido fechado de Joao", outbox("closed-j-sent").body)
        assertEquals("PENDING", outbox("closed-j-pend").state)
        assertEquals("Pendente com pedido fechado de Joao", outbox("closed-j-pend").body)

        // Repeticao em cliente ja anonimizado ou inexistente devolve listas vazias (sem TOCTOU de avisos).
        val repeated = repo.eraseClientByOwnerWithConversations("cli-maria", 6_000L)
        assertEquals(EraseResult.Erased(anonymizedOrders = 0, openOrdersKept = 0), repeated.result)
        assertTrue(repeated.boundConversationIds.isEmpty())
        assertTrue(repeated.exclusiveConversationIds.isEmpty())

        val missing = repo.eraseClientByOwnerWithConversations("inexistente", 6_000L)
        assertEquals(EraseResult.NotFound, missing.result)
        assertTrue(missing.boundConversationIds.isEmpty())
        assertTrue(missing.exclusiveConversationIds.isEmpty())
        assertTrue(missing.orderIds.isEmpty())
    }

    @Test
    fun `eraseClientByOwnerWithConversations returns open and closed orderIds only for erased client and empty on repeat`() = runBlocking {
        seedClients()
        db.orders().insertOrder(orderRow("ord-m-open", 1, "cli-maria", chatMaria, "NEW"))
        db.orders().insertOrder(orderRow("ord-m-delivered", 2, "cli-maria", chatDetached, "DELIVERED"))
        db.orders().insertOrder(orderRow("ord-m-cancelled", 3, "cli-maria", chatRelinked, "CANCELLED"))
        db.orders().insertOrder(orderRow("ord-j-open", 4, "cli-joao", chatMaria, "NEW"))

        val repo = RoomCustomerRepository(db)
        val outcome = repo.eraseClientByOwnerWithConversations("cli-maria", 5_000L)
        assertTrue(outcome.result is EraseResult.Erased)
        assertEquals(setOf("ord-m-open", "ord-m-delivered", "ord-m-cancelled"), outcome.orderIds.toSet())

        val repeated = repo.eraseClientByOwnerWithConversations("cli-maria", 6_000L)
        assertTrue(repeated.result is EraseResult.Erased)
        assertTrue(repeated.orderIds.isEmpty())

        val missing = repo.eraseClientByOwnerWithConversations("inexistente", 6_000L)
        assertEquals(EraseResult.NotFound, missing.result)
        assertTrue(missing.orderIds.isEmpty())
    }

    @Test
    fun `anonymized clients are excluded from sharedClientIds counts attention summaries waitingForStore and readRobotStatus`() = runBlocking {
        configureRobotReady()
        val now = 1_800_000_000_000L
        val expiredAt = now - PAUSE_AUTO_RESUME_MS

        val anonClient = ClientEntity("cli-anon", ANONYMIZED_CLIENT_NAME, "", anonymizedAt = now - 60_000L)
        val activeClient = ClientEntity("cli-active", "Joao Ativo", "11900000002", nameConfirmed = true)
        db.dao().saveClient(anonClient)
        db.dao().saveClient(activeClient)

        val anonA = MessagingBindingEntity(chatMaria, "Conversa", "cli-anon", paused = false, lastSeenAt = now)
        val anonB = MessagingBindingEntity(chatMariaTwo, "Conversa", "cli-anon", paused = false, lastSeenAt = now)
        val activeA = MessagingBindingEntity(chatRelinked, "Joao A", "cli-active", paused = false, lastSeenAt = now)
        val activeB = MessagingBindingEntity(chatJoao, "Joao B", "cli-active", paused = false, lastSeenAt = now)

        val allBindings = listOf(anonA, anonB, activeA, activeB)
        val anonymized = setOf("cli-anon")

        // Sem passar anonymizedClientIds, o comportamento legado e mantido.
        assertEquals(setOf("cli-anon", "cli-active"), sharedClientIds(allBindings))
        // Excluindo anonimizados, apenas clientes ativos duplicados entram.
        assertEquals(setOf("cli-active"), sharedClientIds(allBindings, anonymized))
        assertEquals(ConversationStatusCounts(needsYou = 2, blocked = 0), conversationStatusCounts(allBindings, emptyList(), now, anonymized))
        assertEquals(0 to 2, conversationAttention(allBindings, emptyList(), now, anonymized))
        assertEquals(
            ConversasSummaryCounts(robotActive = 2, ownerTookOver = 0, needsYou = 2),
            summarizeConversationStates(allBindings, emptyMap(), now, anonymized),
        )
        assertEquals(
            ConversationCounts(active = 2, paused = 2, unlinked = 0),
            summarizeConversations(allBindings, emptyList(), now, anonymized),
        )

        // waitingForStore: pausa vencida de cliente anonimizado sai da fila; de cliente ativo compartilhado permanece.
        val waitingBindings = listOf(
            anonA.copy(paused = true, pausedAt = expiredAt, attentionReason = "HUMAN", attentionAt = expiredAt),
            anonB,
            activeA.copy(paused = true, pausedAt = expiredAt, attentionReason = "HUMAN", attentionAt = expiredAt),
            activeB,
        )
        val waitingSessions = listOf(
            ConversationSessionEntity(chatMaria, "cli-anon", "HANDOFF", expiredAt, "k1"),
            ConversationSessionEntity(chatRelinked, "cli-active", "HANDOFF", expiredAt, "k2"),
        )
        val waiting = waitingForStore(waitingBindings, waitingSessions, listOf(anonClient, activeClient), now)
        assertEquals(listOf(chatRelinked), waiting.map { it.conversationId })

        // readRobotStatus com banco real: somente cliente anonimizado em 2 conversas nao infla needsAttention.
        awaitInvalidation(arrayOf("messaging_bindings")) {
            db.withTransaction {
                db.dao().saveMessagingBinding(anonA)
                db.dao().saveMessagingBinding(anonB)
            }
            db.invalidationTracker.refreshVersionsAsync()
        }
        val onlyAnonStatus = readRobotStatus(context, db, now = now)
        assertEquals(0, onlyAnonStatus.pausedConversations)
        assertFalse(onlyAnonStatus.needsAttention)

        awaitInvalidation(arrayOf("messaging_bindings")) {
            db.withTransaction {
                db.dao().saveMessagingBinding(activeA)
                db.dao().saveMessagingBinding(activeB)
            }
            db.invalidationTracker.refreshVersionsAsync()
        }
        val withActiveSharedStatus = readRobotStatus(context, db, now = now)
        assertEquals(2, withActiveSharedStatus.pausedConversations)
        assertTrue(withActiveSharedStatus.needsAttention)
    }

    private suspend fun awaitInvalidation(tables: Array<String>, write: suspend () -> Unit) {
        val notified = CountDownLatch(1)
        val observer = object : InvalidationTracker.Observer(tables) {
            override fun onInvalidated(tables: Set<String>) {
                notified.countDown()
            }
        }
        db.invalidationTracker.addObserver(observer)
        try {
            write()
            assertTrue(
                "InvalidationTracker deve notificar alteração em ${tables.joinToString()}",
                notified.await(5, TimeUnit.SECONDS),
            )
        } finally {
            db.invalidationTracker.removeObserver(observer)
        }
    }

    @Test
    fun `BlindWindowNotice removeConversations removes only target chats keeps others and clears last entry`() {
        val windowFrom = 1_800_000_000_000L
        val now = windowFrom + 1_000L
        val notice = BlindWindowNotice(context)

        assertTrue(notice.record(windowFrom, chatMaria, "Maria Teste"))
        assertTrue(notice.record(windowFrom, chatJoao, "Joao Teste"))
        flushBlindNotice()
        assertNotNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

        assertFalse(notice.removeConversations(emptyList(), now = now))
        assertTrue(notice.removeConversations(listOf("  $chatMaria  ", "wa:inexistente"), now = now))
        assertNull("notificacao antiga com nome removido deve sair na hora", shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

        flushBlindNotice()
        val updated = requireNotNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        val title = updated.extras.getCharSequence(Notification.EXTRA_TITLE).toString()
        val text = updated.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertEquals("1 cliente ficou sem resposta", title)
        assertTrue(text.contains("Joao Teste"))
        assertFalse(text.contains("Maria Teste"))

        // Repetir para conversa ja removida nao mexe na notificacao ativa de Joao.
        assertFalse(notice.removeConversations(listOf(chatMaria), now = now))
        assertNotNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

        // Remover o ultimo item apaga a notificacao e limpa as preferencias.
        assertTrue(notice.removeConversations(listOf(chatJoao), now = now))
        flushBlindNotice()
        assertNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        assertTrue(blindPrefs.all.isEmpty())
    }

    @Test
    fun `BlindWindowNotice removeConversations does not renotify dismissed or expired notice`() {
        val windowFrom = 1_800_000_000_000L
        val notice = BlindWindowNotice(context)

        // Aviso ja postado e dispensado pela dona (post_pending = false, sem notificacao ativa).
        assertTrue(notice.record(windowFrom, chatMaria, "Maria Teste"))
        assertTrue(notice.record(windowFrom, chatJoao, "Joao Teste"))
        flushBlindNotice()
        notificationManager.cancel(BlindWindowNotice.NOTIFICATION_ID)
        assertNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        assertFalse(blindPrefs.getBoolean("post_pending", true))

        assertTrue(notice.removeConversations(listOf(chatMaria), now = windowFrom + 1_000L))
        flushBlindNotice()
        assertNull("aviso dispensado nao pode renotificar", shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        assertFalse(blindPrefs.getBoolean("post_pending", true))
        val remainingEntries = blindPrefs.getString("entries", "").orEmpty()
        val remainingIds = notice.readEntries().map { it.first }
        assertTrue(remainingIds.contains(chatJoao))
        assertFalse(remainingIds.contains(chatMaria))
        assertTrue(remainingEntries.startsWith(BlindWindowNotice.ENCRYPTED_PREFIX))

        // Aviso ativo porem fora de PENDING_MAX_AGE_MS: cancela Maria e nao renotifica.
        assertTrue(notice.record(windowFrom, chatMaria, "Maria Teste"))
        flushBlindNotice()
        assertNotNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

        val expiredNow = windowFrom + BlindWindowNotice.PENDING_MAX_AGE_MS + 1L
        assertTrue(notice.removeConversations(listOf(chatMaria), now = expiredNow))
        assertNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        flushBlindNotice()
        assertNull("janela expirada nao pode renotificar", shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        assertFalse(blindPrefs.getBoolean("post_pending", true))
    }

    @Test(timeout = 30_000)
    fun `BlindWindowNotice removeConversations concurrent with deliver and record cancels resurrected notification and reposts remaining`() {
        val windowFrom = 1_800_000_000_000L
        val intercepted = AtomicBoolean(false)
        val noticeRef = AtomicReference<BlindWindowNotice>()

        val notice = BlindWindowNotice(context) { id, notification ->
            if (intercepted.compareAndSet(false, true)) {
                // Simula removeConversations seguido de record() entrando entre a checagem de geracao e notify():
                // record() avanca deliveryGeneration apos removeConversations(), mas clearGeneration mudou.
                assertTrue(noticeRef.get().removeConversations(listOf(chatMaria), now = windowFrom + 1_000L))
                assertTrue(noticeRef.get().record(windowFrom, chatAna, "Ana Teste"))
            }
            notificationManager.notify(id, notification)
        }
        noticeRef.set(notice)

        assertTrue(notice.record(windowFrom, chatMaria, "Maria Teste"))
        assertTrue(notice.record(windowFrom, chatJoao, "Joao Teste"))
        flushBlindNotice()

        assertTrue(intercepted.get())
        // Fase 3 cancelou imediatamente a notificacao que ressuscitou com Maria mesmo apos record() avancar deliveryGeneration.
        assertNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

        // O reagendamento feito por record() posta apenas Joao e Ana (sem Maria).
        flushBlindNotice()
        val reposted = requireNotNull(shadowOf(notificationManager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        val text = reposted.extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text.contains("Joao Teste"))
        assertTrue(text.contains("Ana Teste"))
        assertFalse(text.contains("Maria Teste"))
    }
}
