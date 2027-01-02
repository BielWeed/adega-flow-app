package com.barberflow.app.messaging

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Intent
import android.os.Process
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.room.Room
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.adega.domain.OpenOrderPolicy
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OUTBOX_ACKNOWLEDGED_UNCERTAIN
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.testOrderEntity
import com.barberflow.licensing.DeviceCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A confirmação que ficaria PENDING para sempre no serviço: notificação dispensada entre tentativas, bandeja ilegível até a
 * última, robô desligado com nova tentativa na fila e processo morto com a notificação já sumida.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], shadows = [OperationalPendingIntentShadow::class])
class StuckConfirmationServiceTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var keysDir: File
    private lateinit var settings: MessagingSettings
    private lateinit var db: AppDatabase
    private lateinit var controller: ServiceController<WhatsAppNotificationService>
    private val service: WhatsAppNotificationService get() = controller.get()
    private var now = 0L
    private var chatId = ""

    @Before fun setup() = runBlocking<Unit> {
        File(context.noBackupFilesDir, "activation.v1").delete()
        File(context.noBackupFilesDir, ActivationRuntime.CLOCK_FILE_NAME).delete()
        ActivationRuntime.resetForTest()
        keysDir = File(context.cacheDir, "stuck-keys-${System.nanoTime()}").apply { mkdirs() }
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val keys = TestKeys(keysDir)
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val activation = ActivationRuntime.newController(context, keys.verifier)
        activation.initialize()
        assertEquals(ActivationResult.ACTIVATED, activation.activate(keys.issuer().issue(deviceId)))
        ActivationRuntime.setForTest(activation)

        settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also { it.openHelper.writableDatabase }
        db.dao().saveSettings(BotSettingsEntity(paused = true))
        seedAdegaCatalog(db)
        now = System.currentTimeMillis()
        val registeredAt = now - 86_400_000L
        db.dao().saveClient(
            ClientEntity(
                id = "client", name = "Carlos Mendes", phone = "", source = "whatsapp", nameConfirmed = true,
                age18ConfirmedAt = registeredAt, lgpdNoticeShownAt = registeredAt, createdAt = registeredAt,
            ),
        )
        chatId = parse(sbn("oi" to now - 50_000L)).identityHash
        val bindings = ConversationBindings(db)
        bindings.observe(chatId, "Carlos Mendes", now - 60_000L)
        assertTrue(bindings.link(chatId, "client"))
        assertTrue(bindings.resume(chatId, 0L))

        controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        service.databaseProvider = { db }
        service.profileSerialProvider = { 7L }
    }

    @After fun teardown() {
        controller.destroy()
        db.close()
        settings.setListenerConnected(false)
        settings.clearLocalData()
        ActivationRuntime.resetForTest()
        File(context.noBackupFilesDir, "activation.v1").delete()
        File(context.noBackupFilesDir, ActivationRuntime.CLOCK_FILE_NAME).delete()
        keysDir.deleteRecursively()
    }

    private fun sbn(vararg messages: Pair<String, Long>): StatusBarNotification {
        val self = Person.Builder().setName("Loja").setKey("self").build()
        val peer = Person.Builder().setName("Carlos Mendes").setKey("peer-stuck").build()
        val pending = PendingIntent.getBroadcast(context, 0, Intent("local.test.reply.stuck"), PendingIntent.FLAG_UPDATE_CURRENT)
        shadowOf(pending).setCreatorPackage("com.whatsapp.w4b")
        val reply = Notification.Action.Builder(null, "Responder", pending)
            .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
            .addRemoteInput(RemoteInput.Builder("reply").build())
            .build()
        val style = Notification.MessagingStyle(self).setGroupConversation(false)
        for ((body, at) in messages) style.addMessage(Notification.MessagingStyle.Message(body, at, peer))
        val at = messages.last().second
        return StatusBarNotification(
            "com.whatsapp.w4b", "com.whatsapp.w4b", 1, null, 0, 0, 0,
            Notification.Builder(context, "test")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setShortcutId("chat-stuck")
                .addAction(reply)
                .setStyle(style)
                .build(),
            Process.myUserHandle(),
            at,
        )
    }

    private fun parse(value: StatusBarNotification): OperationalBatch =
        requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, value.notification))

    private fun lineIds(value: StatusBarNotification): List<String> = parse(value).events.map { "reply:${it.eventKey}" }

    /** Leva a conversa até o resumo: o próximo "1" grava o pedido. */
    private suspend fun goToReview() {
        val steps = listOf("Oi", "1", "1", "1", "1", "1", "1", "1", "Rua das Flores, 120, portão azul", "4", "100")
        steps.forEachIndexed { index, body ->
            val at = now - 40_000L + index * 1_000L
            val result = OperationalMessageProcessor(
                db = db,
                adapter = FakeMessagingAdapter(),
                enabled = { true },
                now = { at },
                conversationEngine = adegaRoomEngine(),
            ).process(
                OperationalBatch(
                    chatId, OperationalIdentitySource.SHORTCUT, "Carlos Mendes",
                    listOf(OperationalEvent("pre-$index", body, at, own = false)),
                ),
            )
            assertEquals("passo $index ($body)", SendResult.Sent, result)
        }
        assertEquals("REVIEW", db.dao().conversation(chatId)?.step)
    }

    /** Pedido gravado com a confirmação ainda na fila, como ficou antes de o processo morrer. */
    private suspend fun queuedConfirmation(
        lineId: String,
        orderedAt: Long = now - OpenOrderPolicy.OPEN_ORDER_WINDOW_MS - 1000,
    ) {
        db.orders().insertOrder(
            testOrderEntity(
                id = "ord-old", orderNumber = 900, clientId = "client", status = "NEW",
                createdAt = orderedAt,
            ),
        )
        val eventKey = lineId.removePrefix("reply:")
        db.dao().enqueue(OutboxEntity(lineId, chatId, "Pedido #900 recebido", "confirm:$eventKey|o:ord-old"))
    }

    /** Ouvinte ligado sem a varredura da reconexão (ela tem os testes próprios abaixo). */
    private fun connect() = settings.setListenerConnected(true)

    private fun reconnect() {
        service.activeNotificationsProvider = { emptyArray() }
        service.onListenerConnected()
    }

    private suspend fun state(id: String): String? = db.dao().outboxMessage(id)?.state

    private suspend fun awaitState(id: String, expected: String) {
        withTimeoutOrNull(10_000) { while (state(id) != expected) delay(20) }
        assertEquals("linha $id", expected, state(id))
    }

    private suspend fun assertClosedAndWarned(id: String) {
        awaitState(id, "CANCELLED")
        withTimeoutOrNull(5_000) { while (!settings.isConfirmationWarningRecorded(id)) delay(20) }
        assertTrue("a dona precisa saber", settings.isConfirmationWarningRecorded(id))
    }

    /** Posta o "1" do resumo com a bandeja falhando logo depois da espera; [after] diz o que ela responde depois. */
    private fun postWithTrayFailing(
        value: StatusBarNotification,
        failures: Int,
        after: () -> Array<StatusBarNotification>,
    ): AtomicInteger {
        val failTray = AtomicBoolean(false)
        val failed = AtomicInteger(0)
        val pacing = AtomicBoolean(true)
        service.replyPacing = ReplyPacing { if (pacing.getAndSet(false)) failTray.set(true) }
        service.activeNotificationsProvider = {
            if (failTray.get() && failed.get() < failures) {
                failed.incrementAndGet()
                throw SecurityException("ouvinte indisponível")
            }
            if (failed.get() == 0) arrayOf(value) else after()
        }
        service.onNotificationPosted(value)
        return failed
    }

    @Test(timeout = 60_000)
    fun `a notification dismissed between tries closes the confirmation and warns`() = runBlocking<Unit> {
        goToReview()
        connect()
        val value = sbn("1" to now - 1_000L)

        postWithTrayFailing(value, failures = 2) { emptyArray() }

        assertClosedAndWarned(lineIds(value).single())
        assertEquals(0, shadowOf(context).broadcastIntents.size)
    }

    @Test(timeout = 60_000)
    fun `a tray unreadable until the last try closes the confirmation and warns`() = runBlocking<Unit> {
        goToReview()
        connect()
        val value = sbn("1" to now - 1_000L)

        postWithTrayFailing(value, failures = Int.MAX_VALUE) { emptyArray() }

        assertClosedAndWarned(lineIds(value).single())
        assertEquals(0, shadowOf(context).broadcastIntents.size)
    }

    @Test(timeout = 60_000)
    fun `the robot turned off with a retry queued closes the confirmation and warns`() = runBlocking<Unit> {
        goToReview()
        connect()
        val value = sbn("1" to now - 1_000L)

        val failed = postWithTrayFailing(value, failures = 2) { arrayOf(value) }
        withTimeoutOrNull(10_000) { while (failed.get() < 2) delay(20) }
        delay(300) // a nova tentativa já está marcada para dali a 1 s
        assertEquals("PENDING", state(lineIds(value).single()))
        settings.operationalEnabled = false

        assertClosedAndWarned(lineIds(value).single())
        assertEquals(0, shadowOf(context).broadcastIntents.size)
    }

    /** Uma confirmação antiga na fila e o "1" do pedido novo, na mesma notificação. */
    private suspend fun twoConfirmations(): StatusBarNotification {
        goToReview()
        val value = sbn("beleza" to now - 2_000L, "1" to now - 1_000L)
        val first = lineIds(value).first()
        db.dao().insertEvent(InboundEventEntity(first.removePrefix("reply:"), now - 2_000L))
        queuedConfirmation(first)
        connect()
        return value
    }

    @Test(timeout = 60_000)
    fun `an unreadable tray between two confirmations retries and sends the second once`() = runBlocking<Unit> {
        val value = twoConfirmations()
        val (first, second) = lineIds(value)
        val failed = AtomicInteger(0)
        service.replyPacing = ReplyPacing.None
        service.activeNotificationsProvider = {
            if (shadowOf(context).broadcastIntents.isNotEmpty() && failed.incrementAndGet() <= 2) {
                throw SecurityException("ouvinte indisponível")
            }
            arrayOf(value)
        }

        service.onNotificationPosted(value)

        awaitState(second, "SENT")
        assertEquals("SENT", state(first))
        delay(300)
        assertEquals("cada uma sai uma vez", 2, shadowOf(context).broadcastIntents.size)
        assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
    }

    @Test(timeout = 60_000)
    fun `a tray that stays unreadable after the first confirmation closes the second and warns`() = runBlocking<Unit> {
        val value = twoConfirmations()
        val (first, second) = lineIds(value)
        service.replyPacing = ReplyPacing.None
        service.activeNotificationsProvider = {
            if (shadowOf(context).broadcastIntents.isNotEmpty()) throw SecurityException("ouvinte indisponível")
            arrayOf(value)
        }

        service.onNotificationPosted(value)

        assertClosedAndWarned(second)
        assertEquals("SENT", state(first))
        assertEquals(1, shadowOf(context).broadcastIntents.size)
    }

    @Test(timeout = 30_000)
    fun `control - a newer notification of the same chat keeps the confirmation queued`() = runBlocking<Unit> {
        val old = sbn("1" to now - 2_000L)
        val newer = sbn("1" to now - 2_000L, "oi" to now - 500L)
        val line = lineIds(old).single()
        db.dao().insertEvent(InboundEventEntity(line.removePrefix("reply:"), now - 2_000L))
        queuedConfirmation(line)
        service.activeNotificationsProvider = { arrayOf(newer) }
        settings.setListenerConnected(true)

        service.onNotificationPosted(old)
        delay(1_500)

        assertEquals("PENDING", state(line))
        assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `a notification dismissed before the robot got to it closes the confirmation and warns`() = runBlocking<Unit> {
        val value = sbn("1" to now - 2_000L)
        val line = lineIds(value).single()
        db.dao().insertEvent(InboundEventEntity(line.removePrefix("reply:"), now - 2_000L))
        queuedConfirmation(line)
        connect()
        service.activeNotificationsProvider = { emptyArray() }

        service.onNotificationPosted(value)

        assertClosedAndWarned(line)
    }

    @Test(timeout = 30_000)
    fun `a notification that comes back within a second is answered instead of reported as unsent`() = runBlocking<Unit> {
        val value = sbn("1" to now - 2_000L)
        val line = lineIds(value).single()
        db.dao().insertEvent(InboundEventEntity(line.removePrefix("reply:"), now - 2_000L))
        queuedConfirmation(line)
        connect()
        val gone = AtomicBoolean(true)
        service.replyPacing = ReplyPacing.None
        service.activeNotificationsProvider = { if (gone.get()) emptyArray() else arrayOf(value) }

        service.onNotificationPosted(value)
        delay(400)
        gone.set(false) // o WhatsApp só tinha tirado para repor

        awaitState(line, "SENT")
        assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `reconnecting with the notification gone closes the orphan confirmation and warns`() = runBlocking<Unit> {
        queuedConfirmation("reply:orfa")

        reconnect()

        assertClosedAndWarned("reply:orfa")
    }

    @Test(timeout = 30_000)
    fun `reconnecting closes the confirmation of an order from days ago without a warning`() = runBlocking<Unit> {
        queuedConfirmation("reply:velha", orderedAt = now - 3 * 86_400_000L)

        reconnect()

        awaitState("reply:velha", "CANCELLED")
        delay(300)
        assertTrue("aviso velho não ajuda", settings.dismissedConfirmationWarnings.isEmpty())
    }

    /** O Android matou o app entre encerrar a confirmação no banco e anotar o aviso: a linha ficou encerrada e ninguém soube. */
    private suspend fun lostWithTheApp(state: String, orderedAt: Long = now - 60_000L, nextAttemptAt: Long = 0L) {
        queuedConfirmation("reply:perdida", orderedAt)
        db.openHelper.writableDatabase.execSQL("UPDATE outbox SET state = '$state', nextAttemptAt = $nextAttemptAt WHERE id = 'reply:perdida'")
    }

    private suspend fun assertNoWarningAfterReconnect(why: String) {
        reconnect()
        delay(1_500)
        assertTrue(why, settings.dismissedConfirmationWarnings.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `a confirmation lost when Android killed the app warns once when the robot comes back`() = runBlocking<Unit> {
        lostWithTheApp("CANCELLED")

        reconnect()
        assertClosedAndWarned("reply:perdida")
        assertEquals(900, settings.dismissedConfirmationWarnings.single().orderNumber)

        // O dono já viu e limpou: voltar de novo não repete o aviso.
        settings.clearDismissedConfirmationWarnings()
        assertNoWarningAfterReconnect("o mesmo aviso não volta")
    }

    @Test(timeout = 30_000)
    fun `a confirmation that failed for good before the app died also warns`() = runBlocking<Unit> {
        lostWithTheApp("FAILED")
        reconnect()
        withTimeoutOrNull(5_000) { while (!settings.isConfirmationWarningRecorded("reply:perdida")) delay(20) }
        assertEquals(1, settings.dismissedConfirmationWarnings.size)
    }

    @Test(timeout = 30_000)
    fun `control - a confirmation that went out or may have gone out does not warn`() = runBlocking<Unit> {
        lostWithTheApp("FAILED", nextAttemptAt = OUTBOX_ACKNOWLEDGED_UNCERTAIN)
        assertNoWarningAfterReconnect("o dono já conferiu esta")
        db.openHelper.writableDatabase.execSQL("UPDATE outbox SET state = 'SENT' WHERE id = 'reply:perdida'")
        assertNoWarningAfterReconnect("esta saiu")
    }

    @Test(timeout = 30_000)
    fun `control - a lost confirmation of a closed order does not warn`() = runBlocking<Unit> {
        lostWithTheApp("CANCELLED")
        db.openHelper.writableDatabase.execSQL("UPDATE orders SET status = 'DELIVERED'")
        assertNoWarningAfterReconnect("pedido já entregue")
    }

    @Test(timeout = 30_000)
    fun `control - a lost confirmation from days ago does not warn`() = runBlocking<Unit> {
        lostWithTheApp("CANCELLED", orderedAt = now - 3 * 86_400_000L)
        assertNoWarningAfterReconnect("aviso velho não ajuda")
    }

    @Test(timeout = 30_000)
    fun `control - a lost confirmation of a blocked chat does not warn`() = runBlocking<Unit> {
        lostWithTheApp("CANCELLED")
        db.openHelper.writableDatabase.execSQL("UPDATE messaging_bindings SET blocked = 1")
        assertNoWarningAfterReconnect("o dono bloqueou a conversa")
    }

    @Test(timeout = 30_000)
    fun `control - a lost confirmation of an erased customer does not warn`() = runBlocking<Unit> {
        lostWithTheApp("CANCELLED")
        db.openHelper.writableDatabase.execSQL("UPDATE clients SET anonymizedAt = $now WHERE id = 'client'")
        assertNoWarningAfterReconnect("o dono apagou os dados deste cliente")
    }

    @Test(timeout = 30_000)
    fun `the recovered warning names who ordered, not who owns the chat now`() = runBlocking<Unit> {
        lostWithTheApp("CANCELLED")
        db.dao().saveClient(ClientEntity(id = "outro", name = "Marina Lopes", phone = ""))
        db.openHelper.writableDatabase.execSQL("UPDATE messaging_bindings SET clientId = 'outro'")
        reconnect()
        assertClosedAndWarned("reply:perdida")
        assertTrue("Carlos Mendes" in settings.dismissedConfirmationWarnings.single().message)
    }

    @Test(timeout = 30_000)
    fun `control - an order whose confirmation went out on another line does not warn`() = runBlocking<Unit> {
        lostWithTheApp("CANCELLED")
        db.dao().enqueue(OutboxEntity("reply:outra", chatId, "Pedido #900 recebido", "confirm:outra|o:ord-old", state = "SENT"))
        assertNoWarningAfterReconnect("o cliente já recebeu a confirmação")
    }

    @Test(timeout = 60_000)
    fun `a notification replaced during a retry is answered by the new one instead of reported as unsent`() = runBlocking<Unit> {
        goToReview()
        connect()
        val value = sbn("1" to now - 2_000L)
        val newer = sbn("1" to now - 2_000L, "oi" to now - 500L)
        val gone = AtomicBoolean(true)

        val failed = postWithTrayFailing(value, failures = 2) { if (gone.get()) emptyArray() else arrayOf(newer) }
        withTimeoutOrNull(10_000) { while (failed.get() < 2) delay(20) }
        delay(1_400) // a 2ª tentativa (1 s depois) já viu a bandeja vazia
        gone.set(false)
        service.onNotificationPosted(newer)

        awaitState(lineIds(value).single(), "SENT")
        assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
    }

    @Test(timeout = 60_000)
    fun `a notification swapped right after the order was saved sends the confirmation without a false warning`() = runBlocking<Unit> {
        goToReview()
        connect()
        val value = sbn("1" to now - 2_000L)
        val newer = sbn("1" to now - 2_000L, "obrigado" to now - 500L)
        val gone = AtomicBoolean(false)
        val swapped = AtomicBoolean(false)
        val pacing = AtomicBoolean(true)
        service.replyPacing = ReplyPacing { if (pacing.getAndSet(false)) gone.set(true) }
        service.activeNotificationsProvider = {
            when {
                swapped.get() -> arrayOf(newer)
                gone.get() -> emptyArray()
                else -> arrayOf(value)
            }
        }

        service.onNotificationPosted(value)
        withTimeoutOrNull(10_000) { while (!gone.get()) delay(20) }
        assertTrue("o pedido precisa ter chegado ao envio", gone.get())
        delay(300)
        swapped.set(true)
        service.onNotificationPosted(newer)

        awaitState(lineIds(value).single(), "SENT")
        assertTrue("a confirmação saiu: não há o que avisar", settings.dismissedConfirmationWarnings.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `control - reconnecting with the notification still there sends the confirmation instead of closing it`() = runBlocking<Unit> {
        val value = sbn("1" to now - 2_000L)
        val line = lineIds(value).single()
        db.dao().insertEvent(InboundEventEntity(line.removePrefix("reply:"), now - 2_000L))
        queuedConfirmation(line)
        service.replyPacing = ReplyPacing.None
        service.activeNotificationsProvider = { arrayOf(value) }

        service.onListenerConnected()

        awaitState(line, "SENT")
        assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
    }

    @Test(timeout = 30_000)
    fun `disconnecting cancels pending orphan confirmation check even if another instance reconnects`() = runBlocking<Unit> {
        queuedConfirmation("reply:orfa-desc")
        val reads = AtomicInteger(0)
        service.activeNotificationsProvider = {
            reads.incrementAndGet()
            emptyArray()
        }
        service.listenerAccessReader = { true }
        service.rebindRequester = { }

        service.onListenerConnected()
        delay(150)
        assertEquals(1, reads.get())

        val otherController = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            service.onListenerDisconnected()
            // Simula outra instância do ouvinte já conectada: settings.listenerConnected volta a true,
            // mas a instância antiga não é mais activeInstance e seu Job já foi cancelado.
            WhatsAppNotificationService.activeInstance = otherController.get()
            settings.setListenerConnected(true)
            delay(1_400)

            assertEquals("Job cancelado ao desconectar não relê a bandeja", 1, reads.get())
            assertEquals("confirmação segue PENDING na instância antiga", "PENDING", state("reply:orfa-desc"))
            assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
        } finally {
            otherController.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `stale instance whose activeInstance was replaced does not close orphan confirmations`() = runBlocking<Unit> {
        queuedConfirmation("reply:orfa-trocada")
        val reads = AtomicInteger(0)
        val firstReadDone = CountDownLatch(1)
        service.activeNotificationsProvider = {
            reads.incrementAndGet()
            firstReadDone.countDown()
            emptyArray()
        }

        val otherController = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            service.onListenerConnected()
            assertTrue(firstReadDone.await(5, TimeUnit.SECONDS))
            delay(150)
            // Substitui activeInstance sem chamar onListenerDisconnected na instância antiga.
            WhatsAppNotificationService.activeInstance = otherController.get()
            settings.setListenerConnected(true)
            delay(1_400)

            assertEquals("instância substituída não encerra confirmações", "PENDING", state("reply:orfa-trocada"))
            assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
        } finally {
            otherController.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `reconnecting a second time cancels the previous orphan check so only one check runs`() = runBlocking<Unit> {
        queuedConfirmation("reply:orfa-recon")
        val reads = AtomicInteger(0)
        service.activeNotificationsProvider = {
            reads.incrementAndGet()
            emptyArray()
        }

        service.onListenerConnected()
        delay(650)
        assertEquals(1, reads.get())

        service.onListenerConnected()
        assertEquals(2, reads.get())
        // 1150 ms desde a 1ª conexão (já teria vencido se não fosse cancelada) e apenas 500 ms da 2ª (500 ms de margem).
        delay(500)
        assertEquals("o primeiro check foi cancelado e ainda não leu de novo", 2, reads.get())
        assertEquals("PENDING", state("reply:orfa-recon"))

        assertClosedAndWarned("reply:orfa-recon")
    }

    @Test(timeout = 60_000)
    fun `an unreadable tray on all tries closes an older confirmation not in the new batch only on the last try and warns once`() = runBlocking<Unit> {
        val oldId = "reply:lote-anterior"
        queuedConfirmation(oldId)
        connect()
        val value = sbn("oi" to now - 1_000L)
        assertTrue("o evento antigo não está no lote novo", oldId !in lineIds(value))
        val reads = AtomicInteger(0)
        val lastTryReached = CountDownLatch(1)
        val releaseLastTry = CountDownLatch(1)
        service.activeNotificationsProvider = {
            if (reads.incrementAndGet() > OperationalEventDispatcher.MAX_RETRIES) {
                lastTryReached.countDown()
                releaseLastTry.await(10, TimeUnit.SECONDS)
            }
            throw SecurityException("ouvinte indisponível")
        }

        try {
            service.onNotificationPosted(value)

            // Só chega na última tentativa depois que as tentativas anteriores (0 e 1) já rodaram sem encerrar nada.
            assertTrue("a última tentativa precisa rodar", lastTryReached.await(15, TimeUnit.SECONDS))
            assertEquals("enquanto há tentativa sobrando nada é encerrado", "PENDING", state(oldId))
            assertTrue("sem aviso antes da última tentativa", settings.dismissedConfirmationWarnings.isEmpty())
        } finally {
            releaseLastTry.countDown()
        }

        assertClosedAndWarned(oldId)
        assertEquals("o aviso de confirmação não enviada sai uma vez", 1, settings.dismissedConfirmationWarnings.size)
        assertEquals(0, shadowOf(context).broadcastIntents.size)
    }
}
