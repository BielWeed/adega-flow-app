package com.barberflow.app.messaging

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Looper
import androidx.room.InvalidationTracker
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.activation.ActivationPlan
import com.barberflow.app.activation.ActivationRuntime
import com.barberflow.app.activation.ActivationView
import com.barberflow.app.activation.MemoryActivationStore
import com.barberflow.app.activation.MemoryClockStore
import com.barberflow.app.activation.TestKeys
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.adega.domain.AttentionReason
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import com.barberflow.app.data.ConversationSessionEntity
import com.barberflow.app.data.MessagingBindingEntity
import com.barberflow.app.ui.FreshSandboxRunner
import com.barberflow.licensing.DeviceCode
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.AEADBadTagException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Testes de segurança (cifragem em repouso, fail-closed e LGPD), fuso de alertas, pausa manual pós-falhas,
 * ordem de consulta de fuso nos lembretes e cache de contagens em [RobotStatus].
 */
@RunWith(FreshSandboxRunner::class)
@Config(sdk = [34])
class SecurityAndCacheHardeningTest {
    @get:Rule val temporary = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val safetyPrefs get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val blindPrefs get() = context.getSharedPreferences(BlindWindowNotice.PREFS_FILE, Context.MODE_PRIVATE)
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    private lateinit var db: AppDatabase

    private class FakeSecretBox(
        private val prefix: String = "enc1:",
        var failEncrypt: Boolean = false,
        var failDecrypt: Boolean = false,
    ) : SecretBox {
        override fun encrypt(plaintext: String): String? =
            if (failEncrypt) null
            else prefix + Base64.getEncoder().encodeToString(plaintext.reversed().toByteArray(Charsets.UTF_8))

        override fun decrypt(ciphertext: String): String {
            if (failDecrypt) throw IllegalStateException("decifra indisponível")
            require(ciphertext.startsWith(prefix))
            return String(Base64.getDecoder().decode(ciphertext.removePrefix(prefix)), Charsets.UTF_8).reversed()
        }
    }

    private val originalBlindWindowBackground = BlindWindowNotice.background

    @Before
    fun setUp() {
        safetyPrefs.edit().clear().commit()
        blindPrefs.edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(PaidReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(TrialReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        BlindWindowNotice(context).clear()
        BlindWindowNotice.background = { it.run() }
        manager.cancelAll()
        shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        ActivationRuntime.resetForTest()
        BlindWindowNotice(context).clear()
        BlindWindowNotice.background = originalBlindWindowBackground
        safetyPrefs.edit().clear().commit()
        blindPrefs.edit().clear().commit()
        context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(PaidReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences(TrialReminder.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        MessagingSettings(context).setListenerConnected(false)
        db.close()
    }

    @Test
    fun `MessagingSettings encrypts dismissed warnings at rest, preserves Adega fields and migrates legacy JSON`() {
        val settings = MessagingSettings(context) { 1_700_000_010_000L }
        val warningText = "A resposta do pedido de Carla Mendes já foi gravada, mas não foi enviada."
        assertTrue(
            settings.recordDismissedConfirmationWarning(
                message = warningText,
                atEpochMs = 1_700_000_005_000L,
                warnedOutboxIds = listOf("out-1"),
                clientId = "cli-1",
                orderId = "ord-1",
                conversationId = "wa:conv-1",
                orderNumber = 77,
            ),
        )
        val raw = requireNotNull(safetyPrefs.getString("op_dismissed_confirmations", null))
        assertTrue("deve gravar cifrado com prefixo enc1:", raw.startsWith(MessagingSettings.DISMISSED_ENCRYPTED_PREFIX))
        assertFalse("nome do cliente não pode ficar em claro no disco", raw.contains("Carla Mendes"))
        assertFalse("orderId não pode ficar em claro no disco", raw.contains("ord-1"))
        assertEquals(
            listOf(DismissedConfirmationWarning(warningText, 1_700_000_005_000L, "cli-1", "ord-1", "wa:conv-1", 77)),
            settings.dismissedConfirmationWarnings,
        )

        // Legado em texto claro continua legível e é migrado para enc1: na próxima gravação.
        val legacyJson = """[{"message":"Aviso legado","recordedAt":1000,"clientId":"cli-old","orderNumber":12}]"""
        assertTrue(safetyPrefs.edit().putString("op_dismissed_confirmations", legacyJson).commit())
        assertEquals(
            listOf(DismissedConfirmationWarning("Aviso legado", 1_000L, clientId = "cli-old", orderNumber = 12)),
            settings.dismissedConfirmationWarnings,
        )
        assertTrue(settings.recordDismissedConfirmationWarning("Aviso novo", 2_000L, clientId = "cli-new"))
        val migratedRaw = requireNotNull(safetyPrefs.getString("op_dismissed_confirmations", null))
        assertTrue(migratedRaw.startsWith(MessagingSettings.DISMISSED_ENCRYPTED_PREFIX))
        assertFalse(migratedRaw.contains("Aviso legado"))
        assertEquals(2, settings.dismissedConfirmationWarnings.size)
    }

    @Test
    fun `MessagingSettings fails closed when encryption is unavailable and removes key during LGPD erase`() {
        val box = FakeSecretBox()
        val settings = MessagingSettings(context, { 1_700_000_010_000L }, box)

        // Falha ao cifrar: não grava texto claro nem queima warnedOutboxIds nem diagnóstico.
        box.failEncrypt = true
        assertFalse(
            settings.recordUnsentConfirmationWarningIfNew(
                clientName = "Marcos Silva",
                warnedOutboxIds = listOf("out-fail"),
                clientId = "cli-m",
            ),
        )
        assertFalse(safetyPrefs.contains("op_dismissed_confirmations"))
        assertFalse(settings.isConfirmationWarningRecorded("out-fail"))
        assertEquals("Nenhum evento", settings.lastDiagnostic)

        // Grava dois avisos válidos com caixa funcional.
        box.failEncrypt = false
        assertTrue(settings.recordDismissedConfirmationWarning("Ana", 1_000L, clientId = "cli-ana"))
        assertTrue(settings.recordDismissedConfirmationWarning("Bia", 2_000L, clientId = "cli-bia"))
        val beforeClear = safetyPrefs.getString("op_dismissed_confirmations", null)

        // clearDismissedConfirmationWarnings com cifra indisponível não apaga o restante nem grava texto claro.
        box.failEncrypt = true
        assertEquals(0, settings.clearDismissedConfirmationWarnings(listOf(DismissedConfirmationWarning("Ana", 1_000L, clientId = "cli-ana"))))
        assertEquals(beforeClear, safetyPrefs.getString("op_dismissed_confirmations", null))

        // Ciphertext adulterado não derruba leitura.
        box.failEncrypt = false
        assertTrue(safetyPrefs.edit().putString("op_dismissed_confirmations", "enc1:invalido:corrompido").commit())
        assertTrue(settings.dismissedConfirmationWarnings.isEmpty())

        // LGPD: se a cifra falhar ao regravar os avisos restantes, remove a chave para nunca manter dado apagado.
        assertTrue(settings.recordDismissedConfirmationWarning("Ana", 1_000L, clientId = "cli-ana"))
        assertTrue(settings.recordDismissedConfirmationWarning("Bia", 2_000L, clientId = "cli-bia"))
        box.failEncrypt = true
        val removed = settings.clearErasedClientData(listOf("cli-ana"), emptyList())
        assertEquals(1, removed)
        assertFalse("chave deve sumir quando falha cifrar após apagamento LGPD", safetyPrefs.contains("op_dismissed_confirmations"))

        // LGPD (fail-closed): se decifrar enc1: falhar durante APAGAR, remove a chave mesmo sem conseguir ler os IDs.
        box.failEncrypt = false
        assertTrue(settings.recordDismissedConfirmationWarning("Ana", 1_000L, clientId = "cli-ana"))
        box.failDecrypt = true
        assertEquals(1, settings.clearErasedClientData(listOf("cli-ana"), emptyList()))
        assertFalse("chave ilegível deve sumir durante apagamento LGPD", safetyPrefs.contains("op_dismissed_confirmations"))
        box.failDecrypt = false
    }

    @Test
    fun `manual pause after three failures clears failure state and pauseForSafety preserves existing safety stop`() {
        val settings = MessagingSettings(context)
        settings.operationalEnabled = true
        settings.paused = false
        settings.setListenerConnected(true)

        repeat(3) { settings.recordOperationalResult(SendResult.Failed("erro")) }
        assertTrue(settings.paused)
        assertTrue(settings.stoppedForSafety())
        assertEquals(3, safetyPrefs.getInt("op_failures", 0))

        // Segunda parada de segurança preserva safetyStop = true e op_failures.
        assertFalse(settings.pauseForSafety())
        assertTrue(settings.stoppedForSafety())
        assertEquals(3, safetyPrefs.getInt("op_failures", 0))

        // Pausa manual direta após 3 falhas limpa KEY_FAILURE_PAUSED e op_failures (vigia não ressuscita FALHAS).
        settings.setPausedByOwner(context, true)
        assertFalse(settings.stoppedForSafety())
        assertEquals(0, safetyPrefs.getInt("op_failures", 0))
    }

    @Test
    fun `AndroidKeyStoreSecretBox ByteSecretBox round-trips and rejects tampered or truncated envelopes`() {
        val box = AndroidKeyStoreSecretBox(
            keyAlias = "adega_test_dek_v1",
            aad = "adega_test_aad",
            tag = "SecurityTest",
            encryptFailureMessage = "falha cifra",
            keyStoreUnavailableMessage = "sem keystore",
        )
        val otherAadBox = AndroidKeyStoreSecretBox(
            keyAlias = "adega_test_dek_v1",
            aad = "outra_aad",
            tag = "SecurityTest",
            encryptFailureMessage = "falha cifra",
            keyStoreUnavailableMessage = "sem keystore",
        )
        val plain = ByteArray(32) { it.toByte() }
        val wrapped = requireNotNull(box.encryptBytes(plain))
        assertArrayEquals(plain, box.decryptBytes(wrapped))

        val tampered = wrapped.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        assertThrows(AEADBadTagException::class.java) { box.decryptBytes(tampered) }
        assertThrows(IllegalArgumentException::class.java) { box.decryptBytes(ByteArray(10)) }
        assertThrows(AEADBadTagException::class.java) { otherAadBox.decryptBytes(wrapped) }
    }

    @Test
    fun `BlindWindowNotice encrypts entries at rest, migrates legacy, fails closed and wipes on LGPD cipher failure`() {
        val notice = BlindWindowNotice(context)
        assertTrue(notice.record(1_800_000_000_000L, "wa:1", "Helena Costa"))
        val raw = requireNotNull(blindPrefs.getString("entries", null))
        assertTrue(raw.startsWith(BlindWindowNotice.ENCRYPTED_PREFIX))
        assertFalse("nome não pode ficar em claro", raw.contains("Helena Costa"))
        assertEquals(listOf("wa:1" to "Helena Costa"), notice.readEntries())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
        assertNotNull(shadowOf(manager).getNotification(BlindWindowNotice.NOTIFICATION_ID))

        // Falha ao cifrar em record(): retorna false e não grava texto claro.
        notice.clear()
        val toggleBox = FakeSecretBox(failEncrypt = true)
        val toggleNotice = BlindWindowNotice(context, toggleBox, null)
        assertFalse(toggleNotice.record(1_800_000_000_000L, "wa:2", "Pedro Alves"))
        assertFalse(blindPrefs.contains("entries"))

        // Legado em texto claro continua legível e migra na próxima escrita.
        val legacyJson = """[{"id":"wa:old","name":"Cliente Legado"}]"""
        assertTrue(
            blindPrefs.edit()
                .putLong("window_from", 1_800_000_000_000L)
                .putString("entries", legacyJson)
                .putBoolean("post_pending", true)
                .commit(),
        )
        assertEquals(listOf("wa:old" to "Cliente Legado"), notice.readEntries())
        assertTrue(notice.record(1_800_000_000_000L, "wa:new", "Cliente Novo"))
        val migratedRaw = requireNotNull(blindPrefs.getString("entries", null))
        assertTrue(migratedRaw.startsWith(BlindWindowNotice.ENCRYPTED_PREFIX))
        assertFalse(migratedRaw.contains("Cliente Legado"))

        // LGPD: removeConversations com cifra falhando limpa prefs para nunca reter o nome apagado.
        toggleNotice.clear()
        toggleBox.failEncrypt = false
        toggleBox.failDecrypt = false
        assertTrue(toggleNotice.record(1_800_000_000_000L, "wa:old", "Cliente Apagado"))
        assertTrue(toggleNotice.record(1_800_000_000_000L, "wa:keep", "Cliente Mantido"))
        toggleBox.failEncrypt = true
        assertTrue(toggleNotice.removeConversations(listOf("wa:old"), now = 1_800_000_000_000L))
        assertTrue(blindPrefs.all.isEmpty())

        // LGPD (fail-closed): se decifrar enc1: falhar durante APAGAR, limpa prefs e cancela a notificação ativa.
        toggleBox.failEncrypt = false
        assertTrue(toggleNotice.record(1_800_000_000_000L, "wa:old", "Cliente Apagado"))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(BlindWindowNotice.POST_DELAY_MS))
        assertNotNull(shadowOf(manager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        toggleBox.failDecrypt = true
        assertTrue(toggleNotice.removeConversations(listOf("wa:old"), now = 1_800_000_000_000L))
        assertTrue(blindPrefs.all.isEmpty())
        assertNull(shadowOf(manager).getNotification(BlindWindowNotice.NOTIFICATION_ID))
        toggleBox.failDecrypt = false
    }

    @Test
    fun `PaidReminder and TrialReminder skip zone when already notified and resolve zone once when posting`() {
        val saoPaulo = ZoneId.of("America/Sao_Paulo")
        val paidEnds = Instant.parse("2026-04-19T02:59:59Z")
        val paidNow = Instant.parse("2026-04-14T15:00:00Z")
        val paidView = ActivationView(
            initialized = true,
            deviceCode = "ABCD-EFGH",
            activated = true,
            problem = null,
            plan = ActivationPlan.PAID,
            expiresAt = paidEnds,
            licenseId = UUID.fromString("11111111-1111-4111-8111-111111111111"),
        )
        val paidZoneCalls = AtomicInteger(0)
        val paidReminder = PaidReminder(context, zone = { paidZoneCalls.incrementAndGet(); saoPaulo })
        assertTrue(paidReminder.notifyIfDue(paidView, paidNow))
        assertEquals("deve resolver zone() uma única vez ao postar", 1, paidZoneCalls.get())
        assertFalse(paidReminder.notifyIfDue(paidView, paidNow))
        assertEquals("já notificado não deve chamar zone()", 1, paidZoneCalls.get())

        val trialEnds = Instant.parse("2026-12-27T02:59:59Z")
        val trialNow = Instant.parse("2026-12-25T15:00:00Z")
        val trialView = ActivationView(
            initialized = true,
            deviceCode = "ABCD-EFGH",
            activated = true,
            problem = null,
            plan = ActivationPlan.TRIAL,
            trialExpiresAt = trialEnds,
            trialLicenseId = UUID.fromString("22222222-2222-4222-8222-222222222222"),
        )
        val trialZoneCalls = AtomicInteger(0)
        val trialReminder = TrialReminder(context, zone = { trialZoneCalls.incrementAndGet(); saoPaulo })
        assertTrue(trialReminder.notifyIfDue(trialView, trialNow))
        assertEquals("deve resolver zone() uma única vez ao postar", 1, trialZoneCalls.get())
        assertFalse(trialReminder.notifyIfDue(trialView, trialNow))
        assertEquals("já notificado não deve chamar zone()", 1, trialZoneCalls.get())
    }

    @Test
    fun `readConversationStatusCounts caches hits, invalidates on table writes and respects expiry and TTL`() = runBlocking {
        val t0 = 1_700_000_000_000L
        val fetches = AtomicInteger(0)
        db.dao().saveClient(ClientEntity("c1", "Ana", ""))
        db.dao().saveMessagingBinding(
            MessagingBindingEntity("wa:1", "Ana", "c1", paused = true, lastSeenAt = t0, pausedAt = t0),
        )
        suspend fun query(now: Long, mono: Long): ConversationStatusCounts =
            readConversationStatusCounts(db, now, mono) {
                fetches.incrementAndGet()
                evaluateStatusCountsWindow(db.dao().allMessagingBindings(), db.dao().allConversations(), now)
            }

        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), query(t0, 100L))
        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), query(t0 + PAUSE_AUTO_RESUME_MS - 1L, 200L))
        assertEquals("cache hit dentro da janela e TTL", 1, fetches.get())

        // Exatamente no vencimento da pausa: invalida pela janela temporal.
        assertEquals(ConversationStatusCounts(needsYou = 0, blocked = 0), query(t0 + PAUSE_AUTO_RESUME_MS, 300L))
        assertEquals(2, fetches.get())

        // Após expirar TTL monotônico (5 s), refaz leitura mesmo com mesmo `now`.
        assertEquals(ConversationStatusCounts(needsYou = 0, blocked = 0), query(t0 + PAUSE_AUTO_RESUME_MS, 300L + STATUS_COUNTS_CACHE_MAX_TTL_MS))
        assertEquals(3, fetches.get())

        // Escrita em conversation_sessions/messaging_bindings invalida imediatamente via InvalidationTracker.
        val t2 = t0 + PAUSE_AUTO_RESUME_MS
        awaitInvalidation(arrayOf("messaging_bindings", "conversation_sessions")) {
            db.dao().saveClient(ClientEntity("c2", "Bruno", ""))
            db.dao().saveConversation(ConversationSessionEntity("wa:2", "c2", "HANDOFF", t2, "k1"))
            db.dao().saveMessagingBinding(
                MessagingBindingEntity(
                    "wa:2", "Bruno", "c2", paused = false, lastSeenAt = t2,
                    attentionReason = AttentionReason.LOOP.name, attentionAt = t2,
                ),
            )
            db.invalidationTracker.refreshVersionsAsync()
        }
        assertEquals(ConversationStatusCounts(needsYou = 1, blocked = 0), query(t2, 400L + STATUS_COUNTS_CACHE_MAX_TTL_MS))
        assertEquals(4, fetches.get())

        // Expiração de anti-laço (LOOP) também respeita a janela temporal.
        val tShared = t2 + PAUSE_AUTO_RESUME_MS
        assertEquals(ConversationStatusCounts(needsYou = 0, blocked = 0), query(tShared, 500L + STATUS_COUNTS_CACHE_MAX_TTL_MS))
        assertEquals(5, fetches.get())

        // Invalidação na tabela clients (anonimização LGPD de cliente com duas conversas compartilhadas).
        awaitInvalidation(arrayOf("messaging_bindings", "conversation_sessions")) {
            db.dao().saveClient(ClientEntity("c-shared", "Cliente Compartilhado", ""))
            db.dao().saveMessagingBinding(MessagingBindingEntity("wa:s1", "Ana", "c-shared", paused = false, lastSeenAt = tShared))
            db.dao().saveMessagingBinding(MessagingBindingEntity("wa:s2", "Ana", "c-shared", paused = false, lastSeenAt = tShared))
            db.invalidationTracker.refreshVersionsAsync()
        }
        suspend fun queryWithAnon(now: Long, mono: Long): ConversationStatusCounts =
            readConversationStatusCounts(db, now, mono) {
                fetches.incrementAndGet()
                val bindings = db.dao().allMessagingBindings()
                val sessions = db.dao().allConversations()
                val anon = if (sharedClientIds(bindings).isNotEmpty()) {
                    db.adegaCustomers().anonymizedClientIds().toHashSet()
                } else {
                    emptySet()
                }
                evaluateStatusCountsWindow(bindings, sessions, now, anon)
            }
        assertEquals(ConversationStatusCounts(needsYou = 2, blocked = 0), queryWithAnon(tShared, 600L + STATUS_COUNTS_CACHE_MAX_TTL_MS))
        assertEquals(6, fetches.get())
        awaitInvalidation(arrayOf("clients")) {
            db.dao().saveClient(ClientEntity("c-shared", "Cliente removido", "", anonymizedAt = tShared))
            db.invalidationTracker.refreshVersionsAsync()
        }
        assertEquals(ConversationStatusCounts(needsYou = 0, blocked = 0), queryWithAnon(tShared, 700L + STATUS_COUNTS_CACHE_MAX_TTL_MS))
        assertEquals(7, fetches.get())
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
    fun `readRobotStatus delivers HourlyPause alert using store timezone`() = runBlocking {
        android.provider.Settings.Secure.putString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID, "0123456789abcdef")
        val deviceId = DeviceCode.deviceIdFor("0123456789abcdef", context.packageName)
        val keys = TestKeys(temporary.newFolder("vault"))
        val token = keys.issuer().issue(deviceId)
        ActivationRuntime.setForTest(
            com.barberflow.app.activation.ActivationController(MemoryActivationStore(token), keys.verifier, { deviceId }, MemoryClockStore()),
        )
        db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Manaus"))
        db.dao().saveSettings(BotSettingsEntity(timezone = "America/Manaus"))

        val resumeAt = System.currentTimeMillis() + 30 * 60_000L
        val manaus = ZoneId.of("America/Manaus")
        val saoPaulo = ZoneId.of("America/Sao_Paulo")
        val clockFormat = DateTimeFormatter.ofPattern("HH:mm")
        val expectedManaus = clockFormat.withZone(manaus).format(Instant.ofEpochMilli(resumeAt))
        val unexpectedSaoPaulo = clockFormat.withZone(saoPaulo).format(Instant.ofEpochMilli(resumeAt))
        assertTrue("pré-condição: Manaus e SP exibem horas diferentes", expectedManaus != unexpectedSaoPaulo)
        val settings = MessagingSettings(context)
        settings.operationalEnabled = true
        settings.paused = false
        settings.pauseForGlobalHourlyLimit()
        // Garante que o sinal aponte para o resumeAt exato esperado (futuro relativo ao relógio real).
        assertTrue(
            safetyPrefs.edit()
                .putLong("op_hourly_limit_resume_at", resumeAt)
                .putString("op_alert_signal", "hourly:$resumeAt")
                .commit(),
        )

        readRobotStatus(context, db)

        val alert = requireNotNull(shadowOf(manager).getNotification(RobotAlerts.NOTIFICATION_ID))
        assertEquals("Robô em pausa até $expectedManaus", alert.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }

    @Test
    fun `AppDao suspend queries match Flow ordering`() = runBlocking {
        db.dao().saveMessagingBinding(MessagingBindingEntity("wa:b", "B", null, paused = false, lastSeenAt = 100L))
        db.dao().saveMessagingBinding(MessagingBindingEntity("wa:a", "A", null, paused = false, lastSeenAt = 100L))
        db.dao().saveMessagingBinding(MessagingBindingEntity("wa:c", "C", null, paused = false, lastSeenAt = 200L))
        assertEquals(listOf("wa:c", "wa:a", "wa:b"), db.dao().allMessagingBindings().map { it.conversationId })

        db.dao().saveConversation(ConversationSessionEntity("wa:b", "c1", "SERVICE", 100L, "k1"))
        db.dao().saveConversation(ConversationSessionEntity("wa:a", "c1", "SERVICE", 100L, "k2"))
        db.dao().saveConversation(ConversationSessionEntity("wa:c", "c1", "SERVICE", 200L, "k3"))
        assertEquals(listOf("wa:c", "wa:a", "wa:b"), db.dao().allConversations().map { it.conversationId })
    }
}
