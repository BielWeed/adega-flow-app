package com.barberflow.app.messaging

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.security.keystore.UserNotAuthenticatedException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.DataMaintenanceLock
import com.barberflow.app.data.InboundEventEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.PrintWriter
import java.io.StringWriter
import java.security.Key
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MessagingOmpKeyStore0453Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private val originalTz: TimeZone = TimeZone.getDefault()
    private val originalKeepAliveEnabled = KeepAlive.enabled
    private val originalKeepAliveStarter = KeepAlive.starter
    private val originalLicense = robotLicenseProvider
    private val originalClock = RobotWatchdog.clock
    private val originalOnBeforeLock = TestReplyProcessor.onBeforeLockForTest

    private val chat = "wa:" + "c".repeat(64)
    private val baseNow = 1_800_000_000_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("store_request_throttle", Context.MODE_PRIVATE).edit().clear().commit()
        TestReplyProcessor.onBeforeLockForTest = null
    }

    @After
    fun tearDown() {
        TimeZone.setDefault(originalTz)
        KeepAlive.enabled = originalKeepAliveEnabled
        KeepAlive.starter = originalKeepAliveStarter
        robotLicenseProvider = originalLicense
        RobotWatchdog.clock = originalClock
        TestReplyProcessor.onBeforeLockForTest = originalOnBeforeLock
        db.close()
        AppDatabase.resetForTest()
    }

    private class FakeKeyStoreBridge(
        var getKeyError: Exception? = null,
        var existingKey: Key? = null,
        var hasAlias: Boolean = false,
    ) : AndroidKeyStoreBridge {
        var deleteCalls = 0
        var generateCalls = 0
        private val realKey: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun openKeyStore(): KeyStoreHandle = object : KeyStoreHandle {
            override fun getKey(alias: String): Key? {
                getKeyError?.let { throw it }
                return existingKey ?: realKey
            }

            override fun containsAlias(alias: String): Boolean = hasAlias

            override fun deleteEntry(alias: String) {
                deleteCalls += 1
                getKeyError = null
                existingKey = null
                hasAlias = false
            }
        }

        override fun generateKey(alias: String): SecretKey {
            generateCalls += 1
            return realKey.also { existingKey = it; hasAlias = true }
        }

        override fun createCipher(): Cipher = Cipher.getInstance("AES/GCM/NoPadding")
    }

    @Test(timeout = 30_000)
    fun `keystore recovers once on write for UnrecoverableKeyException and never deletes on read`() {
        val bridge = FakeKeyStoreBridge(getKeyError = UnrecoverableKeyException("lost"))
        val box = AndroidKeyStoreSecretBox(
            keyAlias = "adega_test_recover_v1",
            aad = "aad",
            tag = "Test",
            encryptFailureMessage = "enc",
            keyStoreUnavailableMessage = "ks",
            keyStoreBridge = bridge,
            useTestEphemeralFallback = false,
        )
        // Leitura nunca deleta nem gera chave.
        try {
            box.decrypt("enc1:AAAAAAAAAAAAAAAA:AAAAAAAAAAAAAAAAAAAAAA==")
        } catch (_: Exception) {
        }
        assertEquals(0, bridge.deleteCalls)
        assertEquals(0, bridge.generateCalls)

        // Escrita recupera 1x (deleteEntry + generateKey).
        val cipher = box.encrypt("segredo")
        assertNotNull(cipher)
        assertEquals(1, bridge.deleteCalls)
        assertEquals(1, bridge.generateCalls)
        assertEquals("segredo", box.decrypt(requireNotNull(cipher)))
    }

    @Test(timeout = 30_000)
    fun `keystore blocks recovery on UserNotAuthenticatedException and preserves warnings and blind notice`() {
        val authBridge = FakeKeyStoreBridge(
            getKeyError = ProviderException("locked", UserNotAuthenticatedException("unlock")),
        )
        val authBox = AndroidKeyStoreSecretBox(
            keyAlias = "adega_test_auth_v1",
            aad = "aad",
            tag = "Test",
            encryptFailureMessage = "enc",
            keyStoreUnavailableMessage = "ks",
            keyStoreBridge = authBridge,
            useTestEphemeralFallback = false,
        )
        assertNull(authBox.encrypt("nao deve sobrescrever"))
        assertEquals(0, authBridge.deleteCalls)
        assertEquals(0, authBridge.generateCalls)
        assertTrue(AndroidKeyStoreSecretBox.isTransientOrUserAuthFailure(authBridge.getKeyError!!))

        val transientBox = object : SecretBox {
            override fun encrypt(plaintext: String): String = "enc1:payload"
            override fun decrypt(ciphertext: String): String = throw UserNotAuthenticatedException("locked")
        }
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit().putString("op_dismissed_confirmations", "enc1:salvo").commit()
        val settings = MessagingSettings(context, now = { baseNow }, secretBox = transientBox)
        assertFalse(settings.recordDismissedConfirmationWarning("Novo aviso"))
        assertEquals(0, settings.clearDismissedConfirmationWarnings())
        assertEquals("enc1:salvo", prefs.getString("op_dismissed_confirmations", null))

        // LGPD fail-closed apaga mesmo em falha transitória.
        assertTrue(settings.clearErasedClientData(listOf("c1"), emptyList()) >= 1)
        assertNull(prefs.getString("op_dismissed_confirmations", null))

        // BlindWindowNotice preserva entradas e post_pending em falha transitória.
        val blindPrefs = context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE)
        blindPrefs.edit()
            .putLong("window_from", baseNow - 60_000L)
            .putString("entries", "enc1:guardado")
            .putBoolean("post_pending", true)
            .commit()
        val blind = BlindWindowNotice(context, secretBox = transientBox)
        assertFalse(blind.record(baseNow - 60_000L, chat, "Ana"))
        assertFalse(blind.retryPending(now = baseNow))
        assertEquals("enc1:guardado", blindPrefs.getString("entries", null))
        assertTrue(blindPrefs.getBoolean("post_pending", false))
    }

    @Test(timeout = 30_000)
    fun `runCommittedTransaction runs postCommit after cancellation and rethrows exact VirtualMachineError`() = runBlocking {
        var postRan = false
        var caughtCancel: CancellationException? = null
        try {
            db.runCommittedTransaction(
                needsPostCommit = { it },
                postCommit = {
                    postRan = true
                    throw CancellationException("cancel-on-exit")
                },
            ) {
                db.dao().saveClient(ClientEntity("c-tx", "Cliente TX", ""))
                true
            }
        } catch (cancelled: CancellationException) {
            caughtCancel = cancelled
        }
        assertTrue(postRan)
        assertNotNull(caughtCancel)
        assertNotNull(db.dao().client("c-tx"))

        val exactVm = OutOfMemoryError("exact-oom")
        var caughtVm: Throwable? = null
        try {
            db.runCommittedTransaction(
                needsPostCommit = { true },
                postCommit = { throw exactVm },
            ) {
                true
            }
        } catch (vm: OutOfMemoryError) {
            caughtVm = vm
        }
        assertSame(exactVm, caughtVm)
    }

    @Test(timeout = 30_000)
    fun `OperationalMessageProcessor rejects reentrant call under processingMutex`() = runBlocking {
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = FakeMessagingAdapter(),
            enabled = { true },
            now = { baseNow },
        )
        var failed: IllegalStateException? = null
        DataMaintenanceLock.withProcessingLock {
            try {
                processor.process(
                    OperationalBatch(
                        chat,
                        OperationalIdentitySource.SHORTCUT,
                        "Cliente",
                        listOf(OperationalEvent("e1", "oi", baseNow, own = false)),
                    ),
                )
            } catch (error: IllegalStateException) {
                failed = error
            }
        }
        assertNotNull("chamada reentrante sob processingMutex deve falhar", failed)
    }

    @Test(timeout = 30_000)
    fun `expired owner speech followed by post-expiry customer message does not pause conversation`() = runBlocking {
        db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste"))
        db.dao().saveClient(ClientEntity("c-exp", "Carlos", ""))
        val bindings = ConversationBindings(db)
        bindings.observe(chat, "Carlos", baseNow - 3 * 3_600_000L)
        assertTrue(bindings.link(chat, "c-exp"))
        assertTrue(bindings.resume(chat, baseNow - 3 * 3_600_000L))
        val settings = MessagingSettings(context, now = { baseNow }).apply {
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        val fake = FakeMessagingAdapter()
        val ownAt = baseNow - PAUSE_AUTO_RESUME_MS - 30_000L
        val e1At = ownAt + 40_000L
        val e2At = ownAt + PAUSE_AUTO_RESUME_MS + 1_000L
        val batch = OperationalBatch(
            chat,
            OperationalIdentitySource.SHORTCUT,
            "Carlos",
            listOf(
                OperationalEvent("own-old", "fala da loja", ownAt, own = true),
                OperationalEvent("e1-covered", "oi antes do fim", e1At, own = false),
                OperationalEvent("e2-after", "oi depois de 1h", e2At, own = false),
            ),
        )
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = fake,
            enabled = { true },
            now = { baseNow },
            settings = settings,
            blindWindow = { (ownAt - 60_000L) to (e1At + 60_000L) },
        )
        val result = processor.process(
            batch,
            receivedAt = mapOf("own-old" to ownAt, "e1-covered" to baseNow, "e2-after" to e2At),
        )
        assertEquals(SendResult.Sent, result)
        assertFalse("fala expirada seguida de mensagem pos-expiracao nao deve pausar", requireNotNull(bindings.get(chat)).paused)
        assertNotNull("e1 coberta pela pausa expirada deve ser gravada em inbound_events", db.dao().inboundEventAt("e1-covered"))
        assertEquals(1, fake.sent.size)
    }

    @Test(timeout = 30_000)
    fun `cold path allows confirmationsOnly when newer regular event already expired but exists in inbound_events`() = runBlocking {
        db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste"))
        db.dao().saveClient(ClientEntity("c-cold", "Lucia", ""))
        val tConfirm = baseNow - 50 * 60_000L
        val tExpired = baseNow - 35 * 60_000L
        db.dao().saveMessagingBinding(
            MessagingBindingEntity(
                conversationId = chat,
                displayLabel = "Lucia",
                clientId = "c-cold",
                paused = false,
                lastSeenAt = tExpired,
                automationSince = tConfirm - 60_000L,
                lastProcessedAt = tExpired,
                blocked = false,
                invalidStreak = 0,
            ),
        )
        db.dao().insertEvent(InboundEventEntity("ev-confirm", tConfirm))
        db.dao().insertEvent(InboundEventEntity("ev-expired", tExpired))
        db.dao().enqueue(
            OutboxEntity(
                id = "reply:ev-confirm",
                conversationId = chat,
                body = "Pedido #1 confirmado!",
                deduplicationKey = "${CONFIRMATION_DEDUP_PREFIX}ev-confirm",
                state = "PENDING",
                attempts = 0,
            ),
        )
        val settings = MessagingSettings(context, now = { baseNow }).apply {
            operationalEnabled = true
            paused = false
            setListenerConnected(true)
        }
        val fake = FakeMessagingAdapter()
        val processor = OperationalMessageProcessor(
            db = db,
            adapter = fake,
            enabled = { true },
            now = { baseNow },
            settings = settings,
            blindWindow = { (tConfirm - 10_000L) to (tConfirm + 60_000L) },
        )
        val batch = OperationalBatch(
            chat,
            OperationalIdentitySource.SHORTCUT,
            "Lucia",
            listOf(
                OperationalEvent("ev-confirm", "1", tConfirm, own = false),
                OperationalEvent("ev-expired", "valeu", tExpired, own = false),
            ),
        )
        val result = processor.process(batch, receivedAt = mapOf("ev-confirm" to tConfirm, "ev-expired" to tExpired))
        assertEquals(SendResult.Sent, result)
        assertEquals(1, fake.sent.size)
        assertEquals("Pedido #1 confirmado!", fake.sent.single().second)
    }

    @Test(timeout = 30_000)
    fun `RetryDirective delayMs ignores wall clock forward jump and backward step`() = runBlocking {
        val fakeClock = AtomicLong(baseNow)
        val attempts = AtomicInteger(0)
        val firstDone = CompletableDeferred<Unit>()
        val secondDone = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dispatcher = OperationalEventDispatcher(
            scope = scope,
            now = { fakeClock.get() },
            processAttempt = {
                if (attempts.incrementAndGet() == 1) {
                    firstDone.complete(Unit)
                    RetryDirective(fakeClock.get() + 100L, delayMs = 100L)
                } else {
                    secondDone.complete(Unit)
                    null
                }
            },
        )
        try {
            assertTrue(
                dispatcher.enqueue(
                    OperationalBatch(chat, OperationalIdentitySource.SHORTCUT, "Cliente", listOf(OperationalEvent("r1", "oi", baseNow, false))),
                    "k1",
                ),
            )
            withTimeout(5_000) { firstDone.await() }
            // Salto +60s e recuo -60s não devem prender o retry fixo.
            fakeClock.addAndGet(60_000L)
            fakeClock.addAndGet(-120_000L)
            withTimeout(5_000) { secondDone.await() }
            assertEquals(2, attempts.get())
        } finally {
            dispatcher.stopAndJoin()
            scope.cancel()
        }
    }

    @Test(timeout = 30_000)
    fun `RobotWatchState connectHeartbeat commits off main thread and clearBlindWindowIfExpired pulls future lastAliveAt`() = runBlocking {
        val commitCalls = AtomicInteger(0)
        val applyCalls = AtomicInteger(0)
        val realPrefs = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)
        val spyPrefs = object : SharedPreferences by realPrefs {
            override fun edit(): SharedPreferences.Editor {
                val realEditor = realPrefs.edit()
                return object : SharedPreferences.Editor by realEditor {
                    override fun commit(): Boolean {
                        commitCalls.incrementAndGet()
                        return realEditor.commit()
                    }

                    override fun apply() {
                        applyCalls.incrementAndGet()
                        realEditor.apply()
                    }
                }
            }
        }
        val wrapped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
                if (name == "robot_watch") spyPrefs else super.getSharedPreferences(name, mode)
        }
        val state = RobotWatchState(wrapped, now = { baseNow })
        val hb = withContext(Dispatchers.IO) {
            state.connectHeartbeat(at = baseNow, openWindow = true)
        }
        assertEquals(baseNow, hb.at)
        assertEquals(1, commitCalls.get())
        assertEquals(0, applyCalls.get())

        // stamp <= 0L não altera nada; lastAliveAt futuro além da tolerância é puxado para stamp.
        state.lastAliveAt = baseNow + FUTURE_GENERATION_TOLERANCE_MS + 60_000L
        assertFalse(state.clearBlindWindowIfExpired(0L))
        assertTrue(state.lastAliveAt > baseNow)
        assertFalse(state.clearBlindWindowIfExpired(baseNow))
        assertEquals(baseNow, state.lastAliveAt)
    }

    @Test(timeout = 30_000)
    fun `DEFAULT_STORE_ZONE is used by RobotDiary report and WhatsAppNotificationService dumpForTest`() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        assertEquals(256, WhatsAppNotificationService.MAX_SWEEP_BUDGET_CONVERSATIONS)
        assertEquals(8, WhatsAppNotificationService.MAX_GLOBAL_CONSECUTIVE_SWEEPS)
        val controller = Robolectric.buildService(WhatsAppNotificationService::class.java).create()
        try {
            val service = controller.get()
            service.databaseProvider = { throw IllegalStateException("db indisponivel") }
            val sw = StringWriter()
            service.dumpForTest(null, PrintWriter(sw), null)
            assertTrue(sw.toString().contains("Diário do robô"))
        } finally {
            controller.destroy()
        }
    }

    @Test(timeout = 30_000)
    fun `KeepAlive stays enabled when paused in Adega Flow`() {
        val starts = AtomicInteger(0)
        KeepAlive.enabled = { true }
        KeepAlive.starter = { _, _ -> starts.incrementAndGet() }
        robotLicenseProvider = { true }
        RobotWatchdog.clock = { baseNow }
        MessagingSettings(context, now = { baseNow }).apply {
            operationalEnabled = true
            paused = true
        }
        RobotWatchdog.run(context)
        assertTrue("KeepAlive deve permanecer ligado mesmo com settings.paused == true", starts.get() >= 1)
    }

    @Test(timeout = 30_000)
    fun `op_chat_pause_reason expired keys are pruned on claim and TestReplyProcessor preserves Adega strings`() {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        prefs.edit()
            .putString("op_chat_pause_reason_orphan", "motivo velho")
            .commit()
        val settings = MessagingSettings(context, now = { baseNow })
        assertEquals(OperationalQuotaResult.ALLOWED, settings.claimOperationalReplyOutcome(chat, baseNow, generation = 1L))
        assertFalse(prefs.contains("op_chat_pause_reason_orphan"))

        var hookCalled = false
        TestReplyProcessor.onBeforeLockForTest = { hookCalled = true }
        assertTrue(TestReplyProcessor.isTestCommand("teste adega flow"))
        assertTrue(TestReplyProcessor.REPLY.startsWith("Adega Flow:"))
        runBlocking {
            TestReplyProcessor(settings, FakeMessagingAdapter(), now = { baseNow }).process(
                IncomingMessage("k", chat, "Cliente", "teste adega flow", baseNow),
            )
        }
        assertTrue(hookCalled)
    }
}
