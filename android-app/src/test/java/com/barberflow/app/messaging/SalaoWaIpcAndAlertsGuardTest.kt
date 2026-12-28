package com.barberflow.app.messaging

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.BadParcelableException
import android.os.DeadObjectException
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.room.Room
import com.barberflow.app.activation.ActivationResult
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.OutboxEntity
import com.barberflow.app.testOrderEntity
import com.barberflow.licensing.DeviceCode
import java.io.File
import java.time.Instant
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowPendingIntent

/** Shadow de PendingIntent para simular falhas de IPC (RuntimeException, RemoteException, CancellationException, Error). */
@Implements(PendingIntent::class)
class IpcGuardPendingIntentShadow05101 : ShadowPendingIntent() {
    var creatorUser: UserHandle? = Process.myUserHandle()
    var creatorPackageError: Throwable? = null
    var creatorUserHandleError: Throwable? = null

    @Implementation
    public override fun getCreatorPackage(): String? {
        creatorPackageError?.let { throw it }
        return super.getCreatorPackage()
    }

    @Implementation
    fun getCreatorUserHandle(): UserHandle? {
        creatorUserHandleError?.let { throw it }
        return creatorUser
    }
}

/**
 * Testes portados do Salao em Dia (0.5.101 #7 e 0.5.102 #1) para o dominio Adega Flow:
 * 1) Falha transitoria de IPC em UserManager (`serial < 0`), PendingIntent (`creatorPackage`/`creatorUserHandle`)
 *    ou `RemoteException` vira indisponibilidade transitoria sem queimar `op_failures` nem pausar o robo,
 *    e `matchesLookup` com `serial < 0` ou `RemoteException` tenta de novo sem marcar metadados inseguros;
 * 2) Corrida entre `deliverIfCurrent` e `bindings.pauseIfCurrent` no estouro de cota por conversa
 *    (minuto e hora) nunca sobrescreve block/resume/relink/separate/unlink concorrente;
 * 3) Canal `pedido_loja` silenciado (`IMPORTANCE_LOW`/`IMPORTANCE_MIN`) posta visualmente na bandeja
 *    sem invocar `onPosted` nem consumir a janela de 30 min do throttle de som;
 * 4) Confirmacao `PENDING` orfa e `dismissedConfirmationWarnings` nos Caminhos A e B (sumico entre
 *    `initialLookup` e `snapshotCurrent`, e atualizacao limpa para > 25 mensagens), preservando o controle
 *    de `BadParcelableException`, outra notificacao da mesma conversa e `serial < 0` em `closeOrphanConfirmations`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [IpcGuardPendingIntentShadow05101::class])
class SalaoWaIpcAndAlertsGuardTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val context: Context get() = app
    private val manager: NotificationManager get() = context.getSystemService(NotificationManager::class.java)
    private val safetyPrefs: SharedPreferences
        get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val watchPrefs: SharedPreferences
        get() = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)

    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter

    private val chat = "wa:" + "a".repeat(64)
    private val chatHour = "wa:" + "b".repeat(64)
    private val baseClock = Instant.parse("2026-10-15T12:00:00Z").toEpochMilli()
    private val minute = 60_000L

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        StoreRequestThrottle(context).clear()
        KeepAlive.resetPendingForTest()
        KeepAlive.enabled = { false }
        KeepAlive.starter = { _, _ -> }
        MessagingSettings(context).setListenerConnected(false)
        manager.cancelAll()
        manager.deleteNotificationChannel(StoreRequestAlerts.CHANNEL_ID)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build().also {
            it.openHelper.writableDatabase
        }
    }

    @After
    fun tearDown() {
        db.close()
        KeepAlive.enabled = originalKeepAliveEnabled
        KeepAlive.starter = originalKeepAliveStarter
        MessagingSettings(context).setListenerConnected(false)
        KeepAlive.resetPendingForTest()
        ActivationRuntime.resetForTest()
        File(context.noBackupFilesDir, "activation.v1").delete()
        File(context.noBackupFilesDir, ActivationRuntime.CLOCK_FILE_NAME).delete()
        StoreRequestThrottle(context).clear()
        manager.cancelAll()
        manager.deleteNotificationChannel(StoreRequestAlerts.CHANNEL_ID)
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
    }

    private fun activateDevice(): File {
        File(context.noBackupFilesDir, "activation.v1").delete()
        File(context.noBackupFilesDir, ActivationRuntime.CLOCK_FILE_NAME).delete()
        ActivationRuntime.resetForTest()
        val keysDir = File(context.cacheDir, "adega-ipc-keys-${System.nanoTime()}").apply { mkdirs() }
        Settings.Secure.putString(context.contentResolver, Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val keys = TestKeys(keysDir)
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val activation = ActivationRuntime.newController(context, keys.verifier)
        runBlocking {
            activation.initialize()
            assertEquals(ActivationResult.ACTIVATED, activation.activate(keys.issuer().issue(deviceId)))
        }
        ActivationRuntime.setForTest(activation)
        return keysDir
    }

    private fun person(name: String, key: String): Person =
        Person.Builder().setName(name).setKey(key).build()

    private fun pendingIntentForReply(
        requestCode: Int,
        actionName: String = "local.test.adega.ipc.$requestCode",
        creatorPackage: String = "com.whatsapp.w4b",
    ): PendingIntent = PendingIntent.getBroadcast(
        context,
        requestCode,
        Intent(actionName).setPackage("com.whatsapp.w4b"),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    ).also { pi ->
        shadowOf(pi).setCreatorPackage(creatorPackage)
    }

    private fun sbnWithMessages(
        id: Int,
        shortcut: String,
        messages: List<Pair<String, Long>>,
        withReplyAction: Boolean = true,
        creatorPackage: String = "com.whatsapp.w4b",
    ): Pair<StatusBarNotification, PendingIntent?> {
        val style = Notification.MessagingStyle(person("Adega", "self"))
            .setGroupConversation(false)
        for ((body, at) in messages) {
            style.addMessage(Notification.MessagingStyle.Message(body, at, person("Carlos Mendes", "peer-$shortcut")))
        }
        val builder = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setShortcutId(shortcut)
            .setStyle(style)
        val pending = if (withReplyAction) {
            pendingIntentForReply(id, creatorPackage = creatorPackage).also { pi ->
                val action = Notification.Action.Builder(null, "Responder", pi)
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                    .addRemoteInput(RemoteInput.Builder("reply").setAllowFreeFormInput(true).build())
                    .build()
                builder.addAction(action)
            }
        } else {
            null
        }
        val sbn = StatusBarNotification(
            "com.whatsapp.w4b",
            "com.whatsapp.w4b",
            id,
            null,
            0,
            0,
            0,
            builder.build(),
            Process.myUserHandle(),
            messages.last().second,
        )
        return sbn to pending
    }

    private fun replySbn(
        id: Int,
        shortcut: String,
        body: String = "oi",
        at: Long = baseClock - 1_000L,
        withReplyAction: Boolean = true,
        creatorPackage: String = "com.whatsapp.w4b",
    ): Pair<StatusBarNotification, PendingIntent?> = sbnWithMessages(
        id = id,
        shortcut = shortcut,
        messages = listOf(body to at),
        withReplyAction = withReplyAction,
        creatorPackage = creatorPackage,
    )

    @Suppress("DEPRECATION")
    private fun sbnOver25Messages(
        id: Int,
        shortcut: String,
        baseAt: Long,
        prefix: String = "mensagem",
    ): StatusBarNotification {
        val messages = (1..25).map { index -> "$prefix $index" to (baseAt + index * 100L) }
        val (sbn, _) = sbnWithMessages(id, shortcut, messages)
        // MessagingStyle.addMessage descarta acima de 25 no builder; injeta o 26o item em EXTRA_MESSAGES (como OperationalNotificationParserTest).
        val payload = requireNotNull(sbn.notification.extras.getParcelableArray(Notification.EXTRA_MESSAGES))
        sbn.notification.extras.putParcelableArray(Notification.EXTRA_MESSAGES, payload + payload.first())
        return sbn
    }

    private suspend fun seedPendingOrderConfirmation(
        sbn: StatusBarNotification,
        clientId: String,
        clientName: String,
        orderId: String,
        orderNumber: Int,
        at: Long,
        replyBody: String = "Pedido #$orderNumber recebido!",
    ): Pair<String, String> {
        val dao = db.dao()
        dao.saveSettings(BotSettingsEntity(paused = true))
        // Sem loja cadastrada, ProductionOrderEngine.acceptsTurns() devolve false e o processador silencia tudo.
        db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste"))
        dao.saveClient(ClientEntity(id = clientId, name = clientName, phone = ""))
        val parsed = requireNotNull(OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, sbn.notification))
        val chatId = parsed.identityHash
        val eventKey = parsed.events.single().eventKey
        val outboxId = "reply:$eventKey"
        val bindings = ConversationBindings(db)
        bindings.observe(chatId, clientName, at - 10_000L)
        assertTrue(bindings.link(chatId, clientId))
        assertTrue(bindings.resume(chatId, 0L))
        db.orders().insertOrder(
            testOrderEntity(
                id = orderId,
                orderNumber = orderNumber,
                clientId = clientId,
                status = "NEW",
                createdAt = at - 5_000L,
            ),
        )
        dao.insertEvent(InboundEventEntity(eventKey, at))
        dao.enqueue(
            OutboxEntity(
                id = outboxId,
                conversationId = chatId,
                body = replyBody,
                deduplicationKey = "confirm:$eventKey|o:$orderId",
                state = "PENDING",
                attempts = 0,
                nextAttemptAt = at - 10L,
            ),
        )
        return chatId to outboxId
    }

    private suspend fun seedConversation(
        bindings: ConversationBindings,
        chatId: String = chat,
        clientId: String = "client-1",
        clientName: String = "Ana Souza",
    ): ConversationBinding {
        val dao = db.dao()
        dao.saveSettings(BotSettingsEntity(paused = true))
        dao.saveClient(ClientEntity(id = clientId, name = clientName, phone = ""))
        bindings.observe(chatId, clientName, baseClock)
        assertTrue(bindings.link(chatId, clientId))
        assertTrue(bindings.resume(chatId, 0L))
        return requireNotNull(bindings.get(chatId))
    }

    private fun activate(settings: MessagingSettings) {
        settings.operationalEnabled = true
        settings.paused = false
        settings.setListenerConnected(true)
    }

    private suspend fun waitUntil(message: String, timeoutMs: Long = 15_000L, predicate: suspend () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(25L)
            }
        }
        assertTrue(message, predicate())
    }

    private suspend fun assertClosedAndWarned(settings: MessagingSettings, outboxId: String) {
        waitUntil("linha $outboxId deve ser cancelada") {
            db.dao().outboxMessage(outboxId)?.state == "CANCELLED"
        }
        waitUntil("aviso de confirmacao nao enviada deve ser gravado") {
            settings.isConfirmationWarningRecorded(outboxId)
        }
        assertEquals(1, settings.dismissedConfirmationWarnings.size)
    }

    private fun runOnDaemonThreadAndJoin(block: () -> Unit) {
        val failure = AtomicReference<Throwable?>(null)
        val thread = Thread({
            try {
                block()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }, "adega-ipc-alerts-guard").apply {
            isDaemon = true
            start()
        }
        thread.join(5_000L)
        assertFalse("thread auxiliar nao terminou no prazo", thread.isAlive)
        failure.get()?.let { throw AssertionError("falha na thread auxiliar", it) }
    }

    private fun setStoreChannelImportance(importance: Int) {
        // Apagar e recriar devolve o canal apagado com a importancia antiga no Android/Robolectric 4.14.1.
        val existing = manager.getNotificationChannel(StoreRequestAlerts.CHANNEL_ID)
        if (existing != null) {
            existing.importance = importance
        } else {
            manager.createNotificationChannel(
                NotificationChannel(StoreRequestAlerts.CHANNEL_ID, StoreRequestAlerts.CHANNEL_NAME, importance),
            )
            manager.getNotificationChannel(StoreRequestAlerts.CHANNEL_ID)?.importance = importance
        }
        assertEquals(importance, manager.getNotificationChannel(StoreRequestAlerts.CHANNEL_ID)?.importance)
    }

    // ---------- 1) IPC em OperationalNotificationParser + OperationalAndroidAdapter ----------

    @Test(timeout = 30_000)
    fun `replyActionOutcome distinguishes transient IPC failures from missing reply action and never swallows cancellation or error`() {
        val (noActionSbn, _) = replySbn(1, "no-action", withReplyAction = false)
        assertEquals(
            OperationalReplyActionOutcome.Missing,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, noActionSbn.notification) { 7L },
        )

        val (otherPkgSbn, _) = replySbn(2, "other-pkg", creatorPackage = "other.app")
        assertEquals(
            OperationalReplyActionOutcome.Missing,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, otherPkgSbn.notification) { 7L },
        )

        val (validSbn, validPending) = replySbn(3, "valid")
        val shadow = Shadow.extract<IpcGuardPendingIntentShadow05101>(requireNotNull(validPending))

        // Serial diferente (>= 0) continua Missing (outro perfil, nao erro de IPC).
        assertEquals(
            OperationalReplyActionOutcome.Missing,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) { 8L },
        )

        // profileSerial < 0 ou profileSerialForUser < 0 ou excecoes de IPC -> TransientIpcFailure (e replyAction retorna null).
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", -1L, validSbn.notification) { -1L },
        )
        assertNull(OperationalNotificationParser.replyAction("com.whatsapp.w4b", -1L, validSbn.notification) { -1L })

        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) { -1L },
        )
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) {
                throw RuntimeException("binder timeout")
            },
        )
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) {
                throw DeadObjectException("user manager died")
            },
        )

        shadow.creatorPackageError = RuntimeException("binder creatorPackage")
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) { 7L },
        )
        shadow.creatorPackageError = DeadObjectException("remote creatorPackage")
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) { 7L },
        )
        shadow.creatorPackageError = null

        shadow.creatorUserHandleError = RuntimeException("binder creatorUserHandle")
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) { 7L },
        )
        shadow.creatorUserHandleError = DeadObjectException("remote creatorUserHandle")
        assertEquals(
            OperationalReplyActionOutcome.TransientIpcFailure,
            OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) { 7L },
        )
        shadow.creatorUserHandleError = null

        // Segunda acao valida vence mesmo quando a primeira sofre falha transitoria de IPC.
        val failingPending = pendingIntentForReply(4)
        Shadow.extract<IpcGuardPendingIntentShadow05101>(failingPending).creatorPackageError = DeadObjectException("primeira")
        val workingPending = pendingIntentForReply(5)
        val multiNotification = Notification.Builder(context, "test")
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .addAction(
                Notification.Action.Builder(null, "Responder 1", failingPending)
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                    .addRemoteInput(RemoteInput.Builder("r1").setAllowFreeFormInput(true).build())
                    .build(),
            )
            .addAction(
                Notification.Action.Builder(null, "Responder 2", workingPending)
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                    .addRemoteInput(RemoteInput.Builder("r2").setAllowFreeFormInput(true).build())
                    .build(),
            )
            .build()
        val found = OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, multiNotification) { 7L }
        assertTrue(found is OperationalReplyActionOutcome.Found)
        assertEquals("r2", (found as OperationalReplyActionOutcome.Found).remoteInput.resultKey)

        // CancellationException e Error nunca sao engolidos.
        shadow.creatorPackageError = CancellationException("cancelado")
        assertTrue(
            runCatching {
                OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) { 7L }
            }.exceptionOrNull() is CancellationException,
        )
        shadow.creatorPackageError = AssertionError("erro fatal")
        assertTrue(
            runCatching {
                OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) { 7L }
            }.exceptionOrNull() is AssertionError,
        )
        shadow.creatorPackageError = null

        assertTrue(
            runCatching {
                OperationalNotificationParser.replyActionOutcome("com.whatsapp.w4b", 7L, validSbn.notification) {
                    throw CancellationException("cancel serial")
                }
            }.exceptionOrNull() is CancellationException,
        )
    }

    @Test(timeout = 30_000)
    fun `OperationalAndroidAdapter maps negative serial, replyAction IPC failures and RemoteException to race unavailable without pausing robot`() = runBlocking {
        val (sbn, pending) = replySbn(10, "adapter-ipc", at = baseClock - 1_000L)
        val batch = requireNotNull(OperationalNotificationParser.parse(sbn.packageName, 7L, sbn.notification))
        val shadow = Shadow.extract<IpcGuardPendingIntentShadow05101>(requireNotNull(pending))
        val settings = MessagingSettings(context, now = { baseClock })
        activate(settings)

        fun assertDoesNotPauseRobot(result: SendResult) {
            assertEquals(SendResult.Unavailable("Notificação indisponível"), result)
            assertTrue("deve ser corrida, nao falha do aparelho: $result", MessagingSettings.isRaceUnavailable(result))
            repeat(3) { settings.recordOperationalResult(result) }
            assertFalse("falha transitoria de IPC nao pode pausar o robo", settings.paused)
            assertEquals(0, safetyPrefs.getInt("op_failures", 0))
        }

        // 1) profileSerial(current.user) retorna -1 (IPC do UserManager falhou).
        val negSerialAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { -1L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock },
        )
        assertDoesNotPauseRobot(negSerialAdapter.send(batch.identityHash, "Oi"))

        // 2) profileSerial funciona no parse (7L) e falha (-1L) em replyAction.
        val serialCalls = AtomicInteger(0)
        val replySerialFailAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { if (serialCalls.incrementAndGet() == 1) 7L else -1L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock },
        )
        assertDoesNotPauseRobot(replySerialFailAdapter.send(batch.identityHash, "Oi"))

        // 3) creatorPackage lanca DeadObjectException dentro de replyAction.
        shadow.creatorPackageError = DeadObjectException("binder morto")
        val creatorPkgAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { 7L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock },
        )
        assertDoesNotPauseRobot(creatorPkgAdapter.send(batch.identityHash, "Oi"))
        shadow.creatorPackageError = null

        // 4) creatorUserHandle lanca RuntimeException dentro de replyAction.
        shadow.creatorUserHandleError = RuntimeException("binder creatorUser")
        assertDoesNotPauseRobot(creatorPkgAdapter.send(batch.identityHash, "Oi"))
        shadow.creatorUserHandleError = null

        // 5) RemoteException direta em currentNotification retorna Notificacao indisponivel.
        val remoteCurrentAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { throw DeadObjectException("listener binder") },
            profileSerial = { 7L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock },
        )
        assertDoesNotPauseRobot(remoteCurrentAdapter.send(batch.identityHash, "Oi"))

        // 6) RemoteException direta em profileSerial retorna Notificacao indisponivel.
        val remoteSerialAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { throw DeadObjectException("user manager binder") },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock },
        )
        assertDoesNotPauseRobot(remoteSerialAdapter.send(batch.identityHash, "Oi"))

        // 7) Notificacao genuinamente sem acao de resposta continua devolvendo "Sem acao de resposta compativel".
        val (noActionSbn, _) = replySbn(11, "adapter-no-action", at = baseClock - 1_000L, withReplyAction = false)
        val noActionBatch = requireNotNull(OperationalNotificationParser.parse(noActionSbn.packageName, 7L, noActionSbn.notification))
        val noActionAdapter = OperationalAndroidAdapter(
            context = context,
            expected = noActionBatch,
            notificationKey = noActionSbn.key,
            currentNotification = { noActionSbn },
            profileSerial = { 7L },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock },
        )
        val noActionResult = noActionAdapter.send(noActionBatch.identityHash, "Oi")
        assertEquals(SendResult.Unavailable("Sem ação de resposta compatível"), noActionResult)
        assertFalse(MessagingSettings.isRaceUnavailable(noActionResult))

        // 8) Error nunca e engolido.
        val errorAdapter = OperationalAndroidAdapter(
            context = context,
            expected = batch,
            notificationKey = sbn.key,
            currentNotification = { sbn },
            profileSerial = { throw AssertionError("erro fatal") },
            authorized = { true },
            deliver = { effect -> effect() },
            now = { baseClock },
        )
        assertTrue(
            runCatching { errorAdapter.send(batch.identityHash, "Oi") }.exceptionOrNull() is AssertionError,
        )
    }

    // ---------- 1b) WhatsAppNotificationService: lookupTrayNotification, matchesLookup e handlePosted ----------

    @Test(timeout = 30_000)
    fun `lookupTrayNotification maps RemoteException to Unreadable and rethrows CancellationException`() {
        val unreadableCalls = AtomicInteger(0)
        val lookup = lookupTrayNotification(
            notificationKey = "k",
            readActiveNotifications = { throw DeadObjectException("bandeja remota") },
            onUnreadable = { unreadableCalls.incrementAndGet() },
        )
        assertEquals(TrayNotificationLookup.Unreadable, lookup)
        assertEquals(1, unreadableCalls.get())

        val cancelled = runCatching {
            lookupTrayNotification(
                notificationKey = "k",
                readActiveNotifications = { throw CancellationException("cancelado") },
                onUnreadable = { unreadableCalls.incrementAndGet() },
            )
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertEquals(1, unreadableCalls.get())
    }

    @Test(timeout = 30_000)
    fun `matchesLookup with negative serial from UserManager retries and delivers on recovery without pausing`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            diagnostic("Nenhum evento")
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(21, "neg-serial-init", body = "confirmar", at = now - 1_000L)
            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-neg", "Nora Teste", "ord-neg", 41, now - 1_000L)

            service.databaseProvider = { db }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(60_000L)
            settings.setListenerConnected(true)

            val serialCalls = AtomicInteger(0)
            val returnedNeg = AtomicBoolean(false)
            val sawUnreadableDiag = AtomicBoolean(false)
            val sawExhaustedEver = AtomicBoolean(false)
            service.profileSerialProvider = {
                val diag = settings.lastDiagnostic
                if (diag == TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC) sawExhaustedEver.set(true)
                if (returnedNeg.get() && diag == "Notificações do Android indisponíveis no momento.") {
                    sawUnreadableDiag.set(true)
                }
                if (serialCalls.incrementAndGet() == 2 && returnedNeg.compareAndSet(false, true)) {
                    -1L
                } else {
                    7L
                }
            }
            service.activeNotificationsProvider = { arrayOf(sbn) }
            service.onNotificationPosted(sbn)

            waitUntil("entrega apos serial < 0 transitorio em matchesLookup") {
                db.dao().outboxMessage(outboxId)?.state == "SENT"
            }
            val row = requireNotNull(db.dao().outboxMessage(outboxId))
            assertTrue("matchesLookup deve ter observado serial < 0", returnedNeg.get())
            assertTrue("deve registrar diagnostico transitorio de bandeja indisponivel", sawUnreadableDiag.get())
            assertFalse("nao pode registrar diagnostico de esgotamento antes do limite", sawExhaustedEver.get())
            assertEquals(1, row.attempts)
            assertFalse("erro transitorio de UserManager nao pode pausar o robo", settings.paused)
            assertEquals(0, safetyPrefs.getInt("op_failures", 0))
            assertEquals(1, shadowOf(app).broadcastIntents.size)
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `matchesLookup with RemoteException on initial lookup retries and delivers on recovery`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            diagnostic("Nenhum evento")
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(22, "remote-init", body = "confirmar", at = now - 1_000L)
            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-rem", "Rui Teste", "ord-rem", 42, now - 1_000L)

            service.databaseProvider = { db }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(60_000L)
            settings.setListenerConnected(true)

            val serialCalls = AtomicInteger(0)
            val threwRemote = AtomicBoolean(false)
            service.profileSerialProvider = {
                if (serialCalls.incrementAndGet() == 2 && threwRemote.compareAndSet(false, true)) {
                    throw DeadObjectException("UserManager IPC caiu")
                }
                7L
            }
            service.activeNotificationsProvider = { arrayOf(sbn) }
            service.onNotificationPosted(sbn)

            waitUntil("entrega apos RemoteException em matchesLookup") {
                db.dao().outboxMessage(outboxId)?.state == "SENT"
            }
            assertTrue(threwRemote.get())
            assertEquals(1, db.dao().outboxMessage(outboxId)?.attempts)
            assertFalse(settings.paused)
            assertEquals(0, safetyPrefs.getInt("op_failures", 0))
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `handlePosted with negative serial, RemoteException or RuntimeException never emits unsafe metadata diagnostic`() {
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
            diagnostic("Nenhum evento")
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(23, "ipc-handle-posted", body = "oi", at = now - 1_000L)
            service.databaseProvider = { db }

            val cases: List<(UserHandle) -> Long> = listOf(
                { _ -> -1L },
                { _ -> throw DeadObjectException("UserManager indisponivel") },
                { _ -> throw RuntimeException("binder transitorio") },
            )
            for (provider in cases) {
                settings.diagnostic("Nenhum evento")
                service.profileSerialProvider = provider
                service.onNotificationPosted(sbn)
                assertEquals("Notificações do Android indisponíveis no momento.", settings.lastDiagnostic)
                assertFalse(settings.lastDiagnostic == UNSAFE_METADATA_DIAGNOSTIC)
                assertFalse(settings.paused)
            }
        } finally {
            controller.destroy()
        }
    }

    // ---------- 2) Corrida entre deliverIfCurrent e bindings.pauseIfCurrent no estouro de cota ----------

    @Test(timeout = 30_000)
    fun `pauseIfCurrent pauses unchanged binding and skips when blocked resumed relinked separated or unlinked`() = runBlocking {
        val bindings = ConversationBindings(db)
        db.dao().saveClient(ClientEntity(id = "client-2", name = "Bia Lima", phone = ""))

        // 1) Vinculo inalterado: pausa com needsAttention e cancela outbox pendente.
        val unchanged = seedConversation(bindings, chatId = chat, clientId = "client-1", clientName = "Ana Souza")
        db.dao().enqueue(OutboxEntity("reply:unchanged", chat, "Oi", "dedup:unchanged"))
        assertTrue(bindings.pauseIfCurrent(unchanged, needsAttention = true, now = baseClock + 10L))
        val pausedRow = requireNotNull(bindings.get(chat))
        assertTrue(pausedRow.paused)
        assertEquals(OperationalMessageProcessor.LOOP_BREAKER_LIMIT, pausedRow.invalidStreak)
        assertEquals(baseClock + 10L, pausedRow.pausedAt)
        assertEquals("CANCELLED", db.dao().outboxMessage("reply:unchanged")?.state)

        // 2) Conversa bloqueada concorrentemente: nao altera blocked, invalidStreak nem pausedAt.
        assertTrue(bindings.resume(chat, baseClock + 20L))
        val beforeBlock = requireNotNull(bindings.get(chat))
        assertTrue(bindings.block(chat))
        assertFalse(bindings.pauseIfCurrent(beforeBlock, needsAttention = true, now = baseClock + 30L))
        val afterBlockedAttempt = requireNotNull(bindings.get(chat))
        assertTrue(afterBlockedAttempt.blocked)
        assertEquals(0, afterBlockedAttempt.invalidStreak)
        assertEquals(0L, afterBlockedAttempt.pausedAt)

        // 3) Geracao alterada por resume: nao repausa nem cancela outbox da nova geracao.
        assertTrue(bindings.unblock(chat, baseClock + 40L))
        val beforeResume = requireNotNull(bindings.get(chat))
        assertTrue(bindings.resume(chat, baseClock + 50L))
        db.dao().enqueue(OutboxEntity("reply:fresh-gen", chat, "Nova", "dedup:fresh-gen"))
        assertFalse(bindings.pauseIfCurrent(beforeResume, needsAttention = true, now = baseClock + 60L))
        val afterResumeAttempt = requireNotNull(bindings.get(chat))
        assertFalse(afterResumeAttempt.paused)
        assertEquals(0, afterResumeAttempt.invalidStreak)
        assertEquals("PENDING", db.dao().outboxMessage("reply:fresh-gen")?.state)

        // 4) Relink concorrente: nao pausa novo vinculo.
        val beforeRelink = requireNotNull(bindings.get(chat))
        assertTrue(bindings.relink(chat, "client-2", baseClock + 70L))
        assertFalse(bindings.pauseIfCurrent(beforeRelink, needsAttention = true, now = baseClock + 80L))
        val afterRelinkAttempt = requireNotNull(bindings.get(chat))
        assertEquals("client-2", afterRelinkAttempt.clientId)
        assertFalse(afterRelinkAttempt.paused)
        assertEquals(0, afterRelinkAttempt.invalidStreak)

        // 5) Separate concorrente: nao pausa conversa separada.
        val beforeSeparate = requireNotNull(bindings.get(chat))
        assertTrue(bindings.separate(chat, baseClock + 90L))
        assertFalse(bindings.pauseIfCurrent(beforeSeparate, needsAttention = true, now = baseClock + 100L))
        val afterSeparateAttempt = requireNotNull(bindings.get(chat))
        assertNull(afterSeparateAttempt.clientId)
        assertFalse(afterSeparateAttempt.paused)
        assertEquals(0, afterSeparateAttempt.invalidStreak)

        // 6) Unlink concorrente (clientId virou null): nao eleva invalidStreak.
        assertTrue(bindings.link(chat, "client-1"))
        assertTrue(bindings.resume(chat, baseClock + 110L))
        val beforeUnlink = requireNotNull(bindings.get(chat))
        assertTrue(bindings.unlink(chat))
        assertFalse(bindings.pauseIfCurrent(beforeUnlink, needsAttention = true, now = baseClock + 120L))
        val afterUnlinkAttempt = requireNotNull(bindings.get(chat))
        assertNull(afterUnlinkAttempt.clientId)
        assertEquals(0, afterUnlinkAttempt.invalidStreak)
        assertEquals(0L, afterUnlinkAttempt.pausedAt)
    }

    @Test(timeout = 30_000)
    fun `deliverOperationalReply does not overwrite concurrent block on minute limit or concurrent resume on hourly limit`() = runBlocking {
        val bindings = ConversationBindings(db)
        val expectedMin = seedConversation(bindings, chatId = chat, clientId = "client-min", clientName = "Ana Teste")
        val expectedHour = seedConversation(bindings, chatId = chatHour, clientId = "client-hour", clientName = "Bia Teste")
        val settings = MessagingSettings(context, now = { baseClock })
        activate(settings)

        // 1) Estouro de cota por minuto + block concorrente entre deliverIfCurrent e pauseIfCurrent.
        repeat(MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES) {
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chat, baseClock, expectedMin.automationSince),
            )
        }
        val minNowCalls = AtomicInteger(0)
        val minEffectCalls = AtomicInteger(0)
        val minResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expectedMin,
            conversationId = chat,
            now = {
                val call = minNowCalls.incrementAndGet()
                if (call == 2) {
                    // Janela exata entre o fim de deliverIfCurrent e o inicio de bindings.pauseIfCurrent.
                    runOnDaemonThreadAndJoin { runBlocking { assertTrue(bindings.block(chat)) } }
                }
                baseClock + call
            },
            extraPermitted = { true },
            effect = {
                minEffectCalls.incrementAndGet()
                SendResult.Sent
            },
        )
        assertEquals(SendResult.Unavailable(MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON), minResult)
        assertEquals(0, minEffectCalls.get())
        assertEquals(2, minNowCalls.get())
        val afterMinBlock = requireNotNull(bindings.get(chat))
        assertTrue("bloqueio concorrente deve permanecer", afterMinBlock.blocked)
        assertEquals("block nao pode ter invalidStreak sobrescrito por cota velha", 0, afterMinBlock.invalidStreak)
        assertEquals("block nao pode ter pausedAt sobrescrito", 0L, afterMinBlock.pausedAt)

        // 2) Estouro de cota por hora (120/h, 10/min para nao bater 20/min) + resume concorrente.
        for (n in 0 until MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES) {
            val at = baseClock - 15 * minute + (n / 10) * minute + (n % 10)
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chatHour, at, expectedHour.automationSince),
            )
        }
        val hourNowCalls = AtomicInteger(0)
        val hourEffectCalls = AtomicInteger(0)
        val hourResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expectedHour,
            conversationId = chatHour,
            now = {
                val call = hourNowCalls.incrementAndGet()
                if (call == 2) {
                    runOnDaemonThreadAndJoin {
                        runBlocking {
                            assertTrue(bindings.resume(chatHour, baseClock + 100L))
                            db.dao().enqueue(OutboxEntity("reply:new-gen-hour", chatHour, "Nova resposta", "dedup:new-gen-hour"))
                        }
                    }
                }
                baseClock + call
            },
            extraPermitted = { true },
            effect = {
                hourEffectCalls.incrementAndGet()
                SendResult.Sent
            },
        )
        assertEquals(SendResult.Unavailable(MessagingSettings.CONVERSATION_HOURLY_PAUSE_REASON), hourResult)
        assertEquals(0, hourEffectCalls.get())
        assertEquals(2, hourNowCalls.get())
        val afterHourResume = requireNotNull(bindings.get(chatHour))
        assertFalse("resume concorrente nao pode ser repausado por cota da geracao antiga", afterHourResume.paused)
        assertEquals(0, afterHourResume.invalidStreak)
        assertTrue(afterHourResume.automationSince > expectedHour.automationSince)
        assertEquals("PENDING", db.dao().outboxMessage("reply:new-gen-hour")?.state)
    }

    // ---------- 3) Canal pedido_loja silenciado (IMPORTANCE_LOW / IMPORTANCE_MIN) ----------

    @Test(timeout = 30_000)
    fun `muted pedido_loja channel posts visually without invoking onPosted or burning 30-min sound throttle`() = runBlocking {
        val bindings = ConversationBindings(db)
        seedConversation(bindings, chatId = chat, clientId = "client-muted", clientName = "Lucas Teste")
        db.dao().saveMessagingBinding(
            requireNotNull(bindings.get(chat)).copy(
                attentionReason = AttentionReason.HUMAN.name,
                attentionAt = baseClock - 1_000L,
            ),
        )
        db.dao().saveConversation(
            ConversationSessionEntity(chat, "client-muted", "HANDOFF", baseClock - 1_000L, "ord-muted"),
        )
        val throttle = StoreRequestThrottle(context)

        // 1) IMPORTANCE_LOW: posta na bandeja, devolve true, NAO chama onPosted e NAO consome throttle.
        setStoreChannelImportance(NotificationManager.IMPORTANCE_LOW)
        val lowOnPosted = AtomicInteger(0)
        assertTrue(
            StoreRequestAlerts(context).raise(
                conversationId = chat,
                displayName = "Lucas Teste",
                onPosted = { lowOnPosted.incrementAndGet() },
            ),
        )
        assertNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        assertEquals("canal silenciado nao pode disparar onPosted", 0, lowOnPosted.get())

        manager.cancelAll()
        OwnerNoticeDelivery.deliver(context, db, OwnerNotice.StoreRequested(chat, at = baseClock))
        assertNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        assertTrue("canal em IMPORTANCE_LOW nao pode queimar a janela de 30 min", throttle.allows(chat, baseClock + 1_000L))

        // 2) IMPORTANCE_MIN: mesmo comportamento.
        manager.cancelAll()
        setStoreChannelImportance(NotificationManager.IMPORTANCE_MIN)
        val minOnPosted = AtomicInteger(0)
        assertTrue(
            StoreRequestAlerts(context).raise(
                conversationId = chat,
                displayName = "Lucas Teste",
                onPosted = { minOnPosted.incrementAndGet() },
            ),
        )
        assertNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        assertEquals(0, minOnPosted.get())

        manager.cancelAll()
        OwnerNoticeDelivery.deliver(context, db, OwnerNotice.StoreRequested(chat, at = baseClock + 2 * minute))
        assertNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        assertTrue("canal em IMPORTANCE_MIN nao pode queimar a janela de 30 min", throttle.allows(chat, baseClock + 3 * minute))

        // 3) Dona reativa som (IMPORTANCE_HIGH) dentro dos 30 min: proximo aviso toca e agora grava throttle.
        manager.cancelAll()
        setStoreChannelImportance(NotificationManager.IMPORTANCE_HIGH)
        OwnerNoticeDelivery.deliver(context, db, OwnerNotice.StoreRequested(chat, at = baseClock + 5 * minute))
        val audibleNotif = requireNotNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        @Suppress("DEPRECATION")
        assertEquals(Notification.PRIORITY_HIGH, audibleNotif.priority)
        assertFalse("agora que tocou, throttle de 30 min deve estar ativo", throttle.allows(chat, baseClock + 6 * minute))

        // 4) Aviso explicitamente silencioso em canal audivel posta visualmente mas nao chama onPosted.
        val silentOnPosted = AtomicInteger(0)
        assertTrue(
            StoreRequestAlerts(context).raise(
                conversationId = chat,
                displayName = "Lucas Teste",
                silent = true,
                onPosted = { silentOnPosted.incrementAndGet() },
            ),
        )
        assertEquals(0, silentOnPosted.get())

        // 5) IMPORTANCE_NONE (canal bloqueado) continua devolvendo false sem postar nem chamar onPosted.
        manager.cancelAll()
        setStoreChannelImportance(NotificationManager.IMPORTANCE_NONE)
        val blockedOnPosted = AtomicInteger(0)
        assertFalse(
            StoreRequestAlerts(context).raise(
                conversationId = chat,
                displayName = "Lucas Teste",
                onPosted = { blockedOnPosted.incrementAndGet() },
            ),
        )
        assertNull(shadowOf(manager).getNotification(chat, StoreRequestAlerts.NOTIFICATION_ID))
        assertEquals(0, blockedOnPosted.get())
    }

    // ---------- 4) 0.5.102 #1: Caminhos A e B + controles de BadParcelableException e IPC ----------

    @Test(timeout = 30_000)
    fun `caminho A - notification disappearing between initial lookup and snapshotCurrent closes confirmation and warns`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(31, "caminho-a", body = "1", at = now - 1_000L)
            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-cam-a", "Lucas Mendes", "ord-cam-a", 51, now - 1_000L)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            settings.setListenerConnected(true)

            val reads = AtomicInteger(0)
            service.activeNotificationsProvider = {
                // 1a leitura (initialLookup) encontra a notificacao; 2a+ (snapshotCurrent e seguintes) ja sumiu.
                if (reads.incrementAndGet() == 1) arrayOf(sbn) else emptyArray()
            }
            service.onNotificationPosted(sbn)

            assertClosedAndWarned(settings, outboxId)
            assertTrue("snapshotCurrent deve ter sido alcancado apos initialLookup", reads.get() >= 2)
            assertEquals(0, shadowOf(app).broadcastIntents.size)
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `caminho B - same notification updated cleanly to over 25 messages closes confirmation and warns`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(32, "caminho-b", body = "1", at = now - 1_000L)
            val sbnOver25 = sbnOver25Messages(32, "caminho-b", now - 30_000L, prefix = "mensagem")
            assertEquals("mesma chave de notificacao", sbn.key, sbnOver25.key)
            assertNull("parser deve rejeitar > 25 mensagens limpamente", OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, sbnOver25.notification))

            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-cam-b", "Marina Silva", "ord-cam-b", 52, now - 1_000L)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            settings.setListenerConnected(true)
            service.activeNotificationsProvider = { arrayOf(sbnOver25) }

            service.onNotificationPosted(sbn)

            assertClosedAndWarned(settings, outboxId)
            assertEquals(0, shadowOf(app).broadcastIntents.size)
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `caminho B during snapshotCurrent closes confirmation and warns`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(33, "caminho-b-snap", body = "1", at = now - 1_000L)
            val sbnOver25 = sbnOver25Messages(33, "caminho-b-snap", now - 30_000L, prefix = "msg")
            assertEquals(sbn.key, sbnOver25.key)
            assertNull("parser deve rejeitar > 25 mensagens limpamente", OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, sbnOver25.notification))

            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-cam-b2", "Paulo Costa", "ord-cam-b2", 53, now - 1_000L)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            settings.setListenerConnected(true)
            val reads = AtomicInteger(0)
            service.activeNotificationsProvider = {
                if (reads.incrementAndGet() == 1) arrayOf(sbn) else arrayOf(sbnOver25)
            }

            service.onNotificationPosted(sbn)

            assertClosedAndWarned(settings, outboxId)
            assertEquals(0, shadowOf(app).broadcastIntents.size)
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `caminho B keeps confirmation pending when another notification of same conversation remains in tray`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(34, "caminho-b-keep", body = "1", at = now - 1_000L)
            val sbnOver25 = sbnOver25Messages(34, "caminho-b-keep", now - 30_000L, prefix = "msg")
            assertNull("parser deve rejeitar > 25 mensagens limpamente", OperationalNotificationParser.parse("com.whatsapp.w4b", 7L, sbnOver25.notification))
            val (sbnOtherKeySameChat, _) = replySbn(35, "caminho-b-keep", body = "oi de novo", at = now - 500L)

            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-cam-bk", "Clara Dias", "ord-cam-bk", 54, now - 1_000L)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            settings.setListenerConnected(true)
            service.activeNotificationsProvider = { arrayOf(sbnOver25, sbnOtherKeySameChat) }

            service.onNotificationPosted(sbn)
            delay(2_600L)

            assertEquals("PENDING", db.dao().outboxMessage(outboxId)?.state)
            assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `malformed notification throwing BadParcelableException is never treated as dismissed before recovery`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(36, "bad-parcel", body = "1", at = now - 1_000L)
            val brokenNotification = object : Notification() {
                init {
                    extras = sbn.notification.extras
                }

                override fun getShortcutId(): String = throw BadParcelableException("parcel malformado")
            }
            val sbnBroken = StatusBarNotification(
                "com.whatsapp.w4b",
                "com.whatsapp.w4b",
                36,
                null,
                0,
                0,
                0,
                brokenNotification,
                Process.myUserHandle(),
                now - 1_000L,
            )
            assertEquals(sbn.key, sbnBroken.key)
            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-bad", "Bruno Lima", "ord-bad", 55, now - 1_000L)

            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.replyPacing = ReplyPacing.None
            service.reconnectSweepRetryDelaysMs = listOf(60_000L)
            settings.setListenerConnected(true)

            val reads = AtomicInteger(0)
            val readTimesMs = Collections.synchronizedList(mutableListOf<Long>())
            val sawUnreadableDiag = AtomicBoolean(false)
            service.activeNotificationsProvider = {
                val n = reads.incrementAndGet()
                readTimesMs += TimeUnit.NANOSECONDS.toMillis(System.nanoTime())
                if (n >= 2 && settings.lastDiagnostic == TRAY_UNREADABLE_EXHAUSTED_DIAGNOSTIC) {
                    sawUnreadableDiag.set(true)
                }
                // Tentativas 0 e 1 veem BadParcelableException (matchesLookup retorna null); tentativa 2 recupera.
                if (n <= OperationalEventDispatcher.MAX_RETRIES) {
                    arrayOf(sbnBroken)
                } else {
                    arrayOf(sbn)
                }
            }
            service.onNotificationPosted(sbn)

            waitUntil("apos recuperar de BadParcelableException a confirmacao deve ser enviada") {
                db.dao().outboxMessage(outboxId)?.state == "SENT"
            }
            assertTrue("deve ter repetido apos BadParcelableException", reads.get() > OperationalEventDispatcher.MAX_RETRIES)
            assertTrue("deve registrar diagnostico de bandeja ilegivel", sawUnreadableDiag.get())
            assertTrue(
                "intervalo entre read 1 e read 2 deve respeitar o retry (>= 800 ms): $readTimesMs",
                readTimesMs.size >= 2 && readTimesMs[1] - readTimesMs[0] >= 800L,
            )
            assertTrue("dismissedConfirmationWarnings deve permanecer vazio", settings.dismissedConfirmationWarnings.isEmpty())
            assertFalse(settings.paused)
            assertEquals(1, shadowOf(app).broadcastIntents.size)
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `reconnecting when tray has a notification with negative serial does not close orphan confirmation`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        try {
            val now = System.currentTimeMillis()
            val (sbn, _) = replySbn(37, "orphan-ipc", body = "1", at = now - 1_000L)
            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-orph", "Helena Rocha", "ord-orph", 56, now - 1_000L)

            service.databaseProvider = { db }
            service.profileSerialProvider = { -1L }
            service.activeNotificationsProvider = { arrayOf(sbn) }

            service.onListenerConnected()
            delay(1_400L)

            assertEquals("PENDING", db.dao().outboxMessage(outboxId)?.state)
            assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
            assertFalse(settings.paused)
        } finally {
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }

    @Test(timeout = 30_000)
    fun `transient IPC failure inside adapter send on MAX_RETRIES keeps confirmation PENDING and schedules tray sweep`() = runBlocking {
        val keysDir = activateDevice()
        val settings = MessagingSettings(context).apply {
            setListenerConnected(false)
            clearLocalData()
            operationalEnabled = true
            paused = false
        }
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        val service = controller.get()
        val (sbn, _) = replySbn(38, "adapter-ipc-sweep", body = "1", at = System.currentTimeMillis() - 1_000L)
        val pendingShadow = Shadow.extract<IpcGuardPendingIntentShadow05101>(sbn.notification.actions[0].actionIntent)
        try {
            val now = System.currentTimeMillis()
            service.databaseProvider = { db }
            service.profileSerialProvider = { 7L }
            service.activeNotificationsProvider = { emptyArray() }
            // Registra activeInstance = service para isCurrentConnectedInstance() liberar scheduleTraySweep().
            service.onListenerConnected()

            val (_, outboxId) = seedPendingOrderConfirmation(sbn, "c-ipc-sw", "Marina Lopes", "ord-ipc-sw", 57, now - 1_000L)

            val pacingCalls = AtomicInteger(0)
            service.activeNotificationsProvider = { arrayOf(sbn) }
            service.reconnectSweepRetryDelaysMs = listOf(1_200L, 60_000L)
            service.replyPacing = ReplyPacing {
                val call = pacingCalls.incrementAndGet()
                // Tentativas 0, 1 e 2 (MAX_RETRIES) falham apenas dentro de adapter.send();
                // a 4a chamada so ocorre quando scheduleTraySweep(closeOrphans = true) reenfileira.
                pendingShadow.creatorPackageError = if (call <= OperationalEventDispatcher.MAX_RETRIES + 1) {
                    DeadObjectException("PendingIntent IPC transitorio")
                } else {
                    null
                }
            }

            service.onNotificationPosted(sbn)

            waitUntil("aguarda esgotar MAX_RETRIES (3 tentativas) em adapter.send") {
                pacingCalls.get() >= OperationalEventDispatcher.MAX_RETRIES + 1
            }
            delay(300L)
            val afterMaxRetries = requireNotNull(db.dao().outboxMessage(outboxId))
            assertEquals("PENDING", afterMaxRetries.state)
            assertEquals(0, afterMaxRetries.attempts)
            assertTrue("nao pode avisar falso 'nao enviada' antes do sweep", settings.dismissedConfirmationWarnings.isEmpty())
            assertFalse(settings.paused)
            assertEquals(0, shadowOf(app).broadcastIntents.size)

            waitUntil("sweep tardio agendado deve reprocessar e enviar a confirmacao") {
                db.dao().outboxMessage(outboxId)?.state == "SENT"
            }
            assertTrue("sweep tardio deve ter disparado nova passada", pacingCalls.get() >= OperationalEventDispatcher.MAX_RETRIES + 2)
            assertTrue(settings.dismissedConfirmationWarnings.isEmpty())
            assertFalse(settings.paused)
            assertEquals(1, shadowOf(app).broadcastIntents.size)
        } finally {
            pendingShadow.creatorPackageError = null
            controller.destroy()
            keysDir.deleteRecursively()
        }
    }
}
