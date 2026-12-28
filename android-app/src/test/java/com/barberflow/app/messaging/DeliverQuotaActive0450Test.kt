package com.barberflow.app.messaging

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.barberflow.app.adega.data.StoreSettingsEntity
import com.barberflow.app.data.AppDatabase
import com.barberflow.app.data.BotSettingsEntity
import com.barberflow.app.data.ClientEntity
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Onda 4 (0.4.50), portado do Salão 0.5.100 (`a0cf149da`):
 * 1) `deliverOperationalReply` invoca `extraPermitted()` exatamente uma vez (sem rechecagem pós-claim);
 * 2) `claimOperationalReplyOutcomeIfActive` retorna `null` sem `.commit()` e sem mutar contadores nem
 *    motivos de pausa quando `!operationalEnabled`, `paused` gravado == `true` ou `!listenerConnected`;
 * 3) `claimOperationalReplyOutcome` preserva o comportamento direto sem exigir flags ativos;
 * 4) Mudança concorrente de `paused`, `operational` ou `listenerConnected` entre `baseOk` e o claim
 *    aborta sem `.commit()`, sem queimar cota e sem executar `effect()`;
 * 5) Resultados de cota excedida (`CONVERSATION_MINUTE_LIMIT`, `CONVERSATION_HOURLY_LIMIT`,
 *    `GLOBAL_HOURLY_LIMIT`, `REJECTED`) continuam devolvendo o motivo certo sem executar `effect()`;
 * 6) Na Adega, `baseOk` mantém `!settings.paused` (liberando pausa horária vencida antes do claim),
 *    enquanto `claimOperationalReplyOutcomeIfActive` sozinho lê a pausa gravada sem liberá-la.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class DeliverQuotaActive0450Test {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val safetyPrefs get() = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
    private val watchPrefs get() = context.getSharedPreferences("robot_watch", Context.MODE_PRIVATE)
    private val chat = "wa:" + "a".repeat(64)
    private val chatHour = "wa:" + "b".repeat(64)
    private val chatGlobal = "wa:" + "c".repeat(64)
    private val baseClock = Instant.parse("2026-10-01T12:00:00Z").toEpochMilli()
    private val minute = 60_000L
    private var t = baseClock

    private lateinit var db: AppDatabase
    private lateinit var bindings: ConversationBindings

    private data class CommitEvent(val prefsName: String, val inTransaction: Boolean)

    private class CommitSpyEditor(
        private val delegate: SharedPreferences.Editor,
        private val prefsName: String,
        private val inTransaction: () -> Boolean,
        private val commits: MutableList<CommitEvent>,
    ) : SharedPreferences.Editor {
        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { delegate.putString(key, value) }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply { delegate.putStringSet(key, values) }
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply { delegate.putInt(key, value) }
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply { delegate.putLong(key, value) }
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply { delegate.putFloat(key, value) }
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply { delegate.putBoolean(key, value) }
        override fun remove(key: String?): SharedPreferences.Editor = apply { delegate.remove(key) }
        override fun clear(): SharedPreferences.Editor = apply { delegate.clear() }
        override fun commit(): Boolean {
            commits += CommitEvent(prefsName, inTransaction())
            return delegate.commit()
        }
        override fun apply() {
            delegate.apply()
        }
    }

    private class CommitSpyPrefs(
        private val delegate: SharedPreferences,
        private val prefsName: String,
        private val inTransaction: () -> Boolean,
        private val commits: MutableList<CommitEvent>,
    ) : SharedPreferences by delegate {
        override fun edit(): SharedPreferences.Editor =
            CommitSpyEditor(delegate.edit(), prefsName, inTransaction, commits)
    }

    private fun spyContext(
        inTransaction: () -> Boolean,
        commits: MutableList<CommitEvent>,
    ): Context = object : ContextWrapper(context) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
            val resolved = name ?: ""
            return CommitSpyPrefs(context.getSharedPreferences(name, mode), resolved, inTransaction, commits)
        }
    }

    @Before fun setUp() = runBlocking {
        t = baseClock
        MessagingSettings(context).setListenerConnected(false)
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        bindings = ConversationBindings(db)
        db.dao().saveSettings(BotSettingsEntity(paused = true))
        db.store().upsertSettings(StoreSettingsEntity(storeName = "Adega Teste"))
    }

    @After fun tearDown() {
        MessagingSettings(context).setListenerConnected(false)
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        db.close()
    }

    private suspend fun seedLinkedChat(
        chatId: String = chat,
        clientId: String = "client",
        clientName: String = "Ana Souza",
    ): ConversationBinding {
        db.dao().saveClient(ClientEntity(id = clientId, name = clientName, phone = "", source = null, nameConfirmed = true))
        bindings.observe(chatId, clientName, baseClock)
        assertTrue(bindings.link(chatId, clientId))
        assertTrue(bindings.resume(chatId, 0))
        return requireNotNull(bindings.get(chatId))
    }

    private fun settings() = MessagingSettings(context, now = { t })

    private fun activate(settings: MessagingSettings) {
        settings.operationalEnabled = true
        settings.paused = false
        settings.setListenerConnected(true)
    }

    private fun digest(conversationId: String): String = NotificationParser.digest(conversationId)

    private fun runOnDaemonThreadAndJoin(mutate: () -> Unit) {
        val failure = AtomicReference<Throwable?>(null)
        val mutator = Thread({
            try {
                mutate()
            } catch (error: Throwable) {
                failure.set(error)
            }
        }, "deliver-quota-active-mutator").apply {
            isDaemon = true
            start()
        }
        mutator.join(5_000L)
        assertFalse("thread mutadora não terminou no prazo", mutator.isAlive)
        failure.get()?.let { throw AssertionError("falha na thread mutadora", it) }
    }

    private fun assertNoQuotaConsumed(conversationId: String) {
        val key = digest(conversationId)
        assertEquals(0, safetyPrefs.getInt("op_hour_count", 0))
        assertEquals(0, safetyPrefs.getInt("op_count_$key", 0))
        assertEquals(0, safetyPrefs.getInt("op_chat_hour_count_$key", 0))
        assertFalse(safetyPrefs.contains("op_hour_window"))
        assertFalse(safetyPrefs.contains("op_window_$key"))
        assertFalse(safetyPrefs.contains("op_chat_hour_window_$key"))
    }

    private fun seedSaturatedQuota(conversationId: String, at: Long) {
        val key = digest(conversationId)
        check(
            safetyPrefs.edit()
                .putLong("op_window_$key", at)
                .putInt("op_count_$key", MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES)
                .putLong("op_chat_hour_window_$key", at)
                .putInt("op_chat_hour_count_$key", MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES)
                .putLong("op_hour_window", at)
                .putInt("op_hour_count", MessagingSettings.MAX_HOURLY_REPLIES)
                .commit(),
        )
    }

    private fun assertSaturatedQuotaUntouched(conversationId: String) {
        val key = digest(conversationId)
        assertEquals(MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES, safetyPrefs.getInt("op_count_$key", -1))
        assertEquals(MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES, safetyPrefs.getInt("op_chat_hour_count_$key", -1))
        assertEquals(MessagingSettings.MAX_HOURLY_REPLIES, safetyPrefs.getInt("op_hour_count", -1))
        assertFalse(safetyPrefs.contains("op_chat_pause_reason_$key"))
        assertFalse(safetyPrefs.getBoolean("op_hourly_limit_paused", false))
        assertFalse(safetyPrefs.contains("op_alert_signal"))
    }

    // ---------- deliverOperationalReply ----------

    @Test(timeout = 30_000) fun `extraPermitted is called exactly once on the happy path and quota commits once`() = runBlocking {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val expected = seedLinkedChat()
        val settings = MessagingSettings(spyContext({ db.inTransaction() }, commits), now = { t })
        activate(settings)
        commits.clear()

        val extraCalls = AtomicInteger(0)
        val effectCalls = AtomicInteger(0)
        // Uma 2ª chamada devolveria false e provaria rechecagem pós-claim (queima de cota sem envio).
        val result = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expected,
            conversationId = chat,
            now = { t },
            extraPermitted = { extraCalls.incrementAndGet() == 1 },
            effect = {
                effectCalls.incrementAndGet()
                SendResult.Sent
            },
        )

        assertEquals(SendResult.Sent, result)
        assertEquals("effect() deve rodar no caminho feliz", 1, effectCalls.get())
        assertEquals("extraPermitted() deve ser chamado exatamente 1 vez", 1, extraCalls.get())
        val insideSafety = commits.count { it.prefsName == "messaging_safety" && it.inTransaction }
        assertEquals("apenas o claim de cota deve commitar dentro de deliverIfCurrent", 1, insideSafety)
        assertTrue(commits.none { it.prefsName == "robot_watch" && it.inTransaction })
        val key = digest(chat)
        assertEquals(1, safetyPrefs.getInt("op_hour_count", 0))
        assertEquals(1, safetyPrefs.getInt("op_count_$key", 0))
        assertEquals(1, safetyPrefs.getInt("op_chat_hour_count_$key", 0))
    }

    @Test(timeout = 30_000) fun `extraPermitted returning false skips claim and commits nothing`() = runBlocking {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val expected = seedLinkedChat()
        val settings = MessagingSettings(spyContext({ db.inTransaction() }, commits), now = { t })
        activate(settings)
        commits.clear()

        val extraCalls = AtomicInteger(0)
        val effectCalls = AtomicInteger(0)
        val result = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expected,
            conversationId = chat,
            now = { t },
            extraPermitted = {
                extraCalls.incrementAndGet()
                false
            },
            effect = {
                effectCalls.incrementAndGet()
                SendResult.Sent
            },
        )

        assertEquals(SendResult.Unavailable("Vínculo ou autorização alterados"), result)
        assertEquals(0, effectCalls.get())
        assertEquals(1, extraCalls.get())
        assertTrue("nenhum commit pode ocorrer quando extraPermitted falha: $commits", commits.isEmpty())
        assertNoQuotaConsumed(chat)
    }

    @Test(timeout = 30_000) fun `deliverOperationalReply aborts without commit or quota when paused flips between baseOk and claim`() = runBlocking {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val expected = seedLinkedChat()
        val settings = MessagingSettings(spyContext({ db.inTransaction() }, commits), now = { t })
        activate(settings)
        commits.clear()

        val extraCalls = AtomicInteger(0)
        val effectCalls = AtomicInteger(0)
        val result = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expected,
            conversationId = chat,
            now = { t },
            extraPermitted = {
                extraCalls.incrementAndGet()
                runOnDaemonThreadAndJoin { settings.paused = true }
                commits.clear()
                true
            },
            effect = {
                effectCalls.incrementAndGet()
                SendResult.Sent
            },
        )

        assertEquals(SendResult.Unavailable("Vínculo ou autorização alterados"), result)
        assertEquals(0, effectCalls.get())
        assertEquals(1, extraCalls.get())
        assertTrue(settings.pausedAsStored)
        assertTrue("claimOperationalReplyOutcomeIfActive não pode commitar após pausa concorrente: $commits", commits.isEmpty())
        assertNoQuotaConsumed(chat)
    }

    @Test(timeout = 30_000) fun `deliverOperationalReply aborts without commit or quota when operational disables between baseOk and claim`() = runBlocking {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val expected = seedLinkedChat()
        val settings = MessagingSettings(spyContext({ db.inTransaction() }, commits), now = { t })
        activate(settings)
        commits.clear()

        val extraCalls = AtomicInteger(0)
        val effectCalls = AtomicInteger(0)
        val result = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expected,
            conversationId = chat,
            now = { t },
            extraPermitted = {
                extraCalls.incrementAndGet()
                // Altera somente `operational` (mantendo `paused == false`) para isolar a guarda `!operational`.
                runOnDaemonThreadAndJoin {
                    check(safetyPrefs.edit().putBoolean("operational", false).commit())
                }
                commits.clear()
                true
            },
            effect = {
                effectCalls.incrementAndGet()
                SendResult.Sent
            },
        )

        assertEquals(SendResult.Unavailable("Vínculo ou autorização alterados"), result)
        assertEquals(0, effectCalls.get())
        assertEquals(1, extraCalls.get())
        assertFalse(settings.operationalEnabled)
        assertFalse(settings.pausedAsStored)
        assertTrue("claimOperationalReplyOutcomeIfActive não pode commitar com operational=false: $commits", commits.isEmpty())
        assertNoQuotaConsumed(chat)
    }

    @Test(timeout = 30_000) fun `deliverOperationalReply aborts without commit or quota when listener disconnects between baseOk and claim`() = runBlocking {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val expected = seedLinkedChat()
        val settings = MessagingSettings(spyContext({ db.inTransaction() }, commits), now = { t })
        activate(settings)
        commits.clear()

        val extraCalls = AtomicInteger(0)
        val effectCalls = AtomicInteger(0)
        val result = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expected,
            conversationId = chat,
            now = { t },
            extraPermitted = {
                extraCalls.incrementAndGet()
                runOnDaemonThreadAndJoin { settings.setListenerConnected(false) }
                commits.clear()
                true
            },
            effect = {
                effectCalls.incrementAndGet()
                SendResult.Sent
            },
        )

        assertEquals(SendResult.Unavailable("Vínculo ou autorização alterados"), result)
        assertEquals(0, effectCalls.get())
        assertEquals(1, extraCalls.get())
        assertFalse(settings.listenerConnected)
        assertTrue("claimOperationalReplyOutcomeIfActive não pode commitar desconectado: $commits", commits.isEmpty())
        assertNoQuotaConsumed(chat)
    }

    @Test(timeout = 30_000) fun `deliverOperationalReply releases expired hourly pause in baseOk and delivers`() = runBlocking {
        val expected = seedLinkedChat()
        val settings = settings()
        activate(settings)
        assertEquals(OperationalQuotaResult.ALLOWED, settings.claimOperationalReplyOutcome(chat, t, expected.automationSince))
        settings.pauseForGlobalHourlyLimit()
        assertTrue(settings.pausedAsStored)

        // Pausa horária venceu: `baseOk` lê `!settings.paused` (Adega) e libera a pausa antes de chamar IfActive.
        t = baseClock + 61 * minute
        val extraCalls = AtomicInteger(0)
        val effectCalls = AtomicInteger(0)
        val result = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expected,
            conversationId = chat,
            now = { t },
            extraPermitted = { extraCalls.incrementAndGet() == 1 },
            effect = {
                effectCalls.incrementAndGet()
                SendResult.Sent
            },
        )

        assertEquals(SendResult.Sent, result)
        assertEquals(1, extraCalls.get())
        assertEquals(1, effectCalls.get())
        assertFalse(settings.pausedAsStored)
        assertEquals(1, safetyPrefs.getInt("op_hour_count", 0))
    }

    @Test(timeout = 30_000) fun `deliverOperationalReply preserves conversation minute and hourly quota outcomes without running effect`() = runBlocking {
        val expectedMin = seedLinkedChat(chatId = chat, clientId = "client-min", clientName = "Ana")
        val expectedHour = seedLinkedChat(chatId = chatHour, clientId = "client-hour", clientName = "Bia")
        val settings = settings()
        activate(settings)

        repeat(MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES) {
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chat, t, expectedMin.automationSince),
            )
        }
        val minExtraCalls = AtomicInteger(0)
        val minEffectCalls = AtomicInteger(0)
        val minResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expectedMin,
            conversationId = chat,
            now = { t },
            extraPermitted = { minExtraCalls.incrementAndGet() == 1 },
            effect = {
                minEffectCalls.incrementAndGet()
                SendResult.Sent
            },
        )
        assertEquals(SendResult.Unavailable(MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON), minResult)
        assertEquals(0, minEffectCalls.get())
        assertEquals(1, minExtraCalls.get())
        assertTrue(requireNotNull(bindings.get(chat)).paused)
        assertEquals(MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES, safetyPrefs.getInt("op_count_${digest(chat)}", 0))
        assertEquals(MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES, safetyPrefs.getInt("op_hour_count", 0))

        // 120 respostas em 12 lotes de 10/min avançando a partir de `t` (mantém a janela global aberta):
        // avança `t` 12 min (último lote a >= 60 s e dentro da hora) para cair exatamente no limite da hora por conversa.
        for (n in 0 until MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES) {
            val at = t + (n / 10) * minute + (n % 10)
            assertEquals(
                OperationalQuotaResult.ALLOWED,
                settings.claimOperationalReplyOutcome(chatHour, at, expectedHour.automationSince),
            )
        }
        t += 12 * minute
        val hourExtraCalls = AtomicInteger(0)
        val hourEffectCalls = AtomicInteger(0)
        val hourResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expectedHour,
            conversationId = chatHour,
            now = { t },
            extraPermitted = { hourExtraCalls.incrementAndGet() == 1 },
            effect = {
                hourEffectCalls.incrementAndGet()
                SendResult.Sent
            },
        )
        assertEquals(SendResult.Unavailable(MessagingSettings.CONVERSATION_HOURLY_PAUSE_REASON), hourResult)
        assertEquals(0, hourEffectCalls.get())
        assertEquals(1, hourExtraCalls.get())
        assertTrue(requireNotNull(bindings.get(chatHour)).paused)
        assertEquals(
            MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES,
            safetyPrefs.getInt("op_chat_hour_count_${digest(chatHour)}", 0),
        )
        assertEquals(
            MessagingSettings.MAX_CONVERSATION_MINUTE_REPLIES + MessagingSettings.MAX_CONVERSATION_HOURLY_REPLIES,
            safetyPrefs.getInt("op_hour_count", 0),
        )
    }

    @Test(timeout = 30_000) fun `deliverOperationalReply preserves global hourly limit and rejected outcomes without running effect`() = runBlocking {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val expectedGlobal = seedLinkedChat(chatId = chatGlobal, clientId = "client-global", clientName = "Clara")
        val settings = MessagingSettings(spyContext({ db.inTransaction() }, commits), now = { t })
        activate(settings)

        // 1) GLOBAL_HOURLY_LIMIT
        check(
            safetyPrefs.edit()
                .putLong("op_hour_window", t)
                .putInt("op_hour_count", MessagingSettings.MAX_HOURLY_REPLIES)
                .commit(),
        )
        commits.clear()
        val globalExtraCalls = AtomicInteger(0)
        val globalEffectCalls = AtomicInteger(0)
        val globalResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expectedGlobal,
            conversationId = chatGlobal,
            now = { t },
            extraPermitted = { globalExtraCalls.incrementAndGet() == 1 },
            effect = {
                globalEffectCalls.incrementAndGet()
                SendResult.Sent
            },
        )
        assertEquals(SendResult.Unavailable(MessagingSettings.HOURLY_LIMIT_DIAGNOSTIC), globalResult)
        assertEquals(0, globalEffectCalls.get())
        assertEquals(1, globalExtraCalls.get())
        assertTrue(settings.pausedAsStored)
        assertTrue(settings.pausedOnlyForHourlyLimit())
        assertTrue(safetyPrefs.getLong("op_hourly_limit_resume_at", -1L) > t)
        assertEquals(MessagingSettings.MAX_HOURLY_REPLIES, safetyPrefs.getInt("op_hour_count", 0))

        // 2) REJECTED (timestamp negativo)
        safetyPrefs.edit().clear().commit()
        activate(settings)
        commits.clear()
        val rejectedExtraCalls = AtomicInteger(0)
        val rejectedEffectCalls = AtomicInteger(0)
        val rejectedResult = deliverOperationalReply(
            bindings = bindings,
            settings = settings,
            expected = expectedGlobal,
            conversationId = chatGlobal,
            now = { -1L },
            extraPermitted = { rejectedExtraCalls.incrementAndGet() == 1 },
            effect = {
                rejectedEffectCalls.incrementAndGet()
                SendResult.Sent
            },
        )
        assertEquals(SendResult.Unavailable(MessagingSettings.RATE_LIMIT_UNAVAILABLE_REASON), rejectedResult)
        assertEquals(0, rejectedEffectCalls.get())
        assertEquals(1, rejectedExtraCalls.get())
        assertTrue("REJECTED não pode commitar: $commits", commits.isEmpty())
        assertNoQuotaConsumed(chatGlobal)
    }

    // ---------- claimOperationalReplyOutcomeIfActive ----------

    @Test(timeout = 30_000) fun `claimOperationalReplyOutcomeIfActive returns null without commit when operational is disabled`() {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val settings = MessagingSettings(spyContext({ false }, commits), now = { t })
        check(
            safetyPrefs.edit()
                .putBoolean("operational", false)
                .putBoolean("paused", false)
                .commit(),
        )
        settings.setListenerConnected(true)
        commits.clear()

        assertNull(settings.claimOperationalReplyOutcomeIfActive(chat, t, generation = 1L))
        assertTrue("não pode commitar com operational=false: $commits", commits.isEmpty())
        assertNoQuotaConsumed(chat)

        seedSaturatedQuota(chat, t)
        commits.clear()
        assertNull(settings.claimOperationalReplyOutcomeIfActive(chat, t, generation = 1L))
        assertTrue("não pode avaliar cota saturada nem commitar com operational=false: $commits", commits.isEmpty())
        assertSaturatedQuotaUntouched(chat)
        assertFalse(settings.pausedAsStored)
    }

    @Test(timeout = 30_000) fun `claimOperationalReplyOutcomeIfActive returns null without commit when paused manually or by expired hourly limit`() {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val settings = MessagingSettings(spyContext({ false }, commits), now = { t })
        settings.operationalEnabled = true
        settings.paused = true
        settings.setListenerConnected(true)
        commits.clear()

        assertNull(settings.claimOperationalReplyOutcomeIfActive(chat, t, generation = 1L))
        assertTrue("não pode commitar com paused=true: $commits", commits.isEmpty())
        assertNoQuotaConsumed(chat)

        seedSaturatedQuota(chat, t)
        commits.clear()
        assertNull(settings.claimOperationalReplyOutcomeIfActive(chat, t, generation = 1L))
        assertTrue("não pode gravar motivo de pausa nem commitar com paused=true: $commits", commits.isEmpty())
        assertSaturatedQuotaUntouched(chat)

        // Pausa horária vencida também não pode ser liberada nem consumida por claimOperationalReplyOutcomeIfActive.
        safetyPrefs.edit().clear().commit()
        watchPrefs.edit().clear().commit()
        activate(settings)
        assertEquals(OperationalQuotaResult.ALLOWED, settings.claimOperationalReplyOutcome(chat, t, generation = 1L))
        settings.pauseForGlobalHourlyLimit()
        t = baseClock + 61 * minute
        val countBefore = safetyPrefs.getInt("op_hour_count", 0)
        commits.clear()

        assertNull(settings.claimOperationalReplyOutcomeIfActive(chat, t, generation = 1L))
        assertTrue("pausa horária vencida não pode commitar nem liberar aqui: $commits", commits.isEmpty())
        assertTrue(settings.pausedAsStored)
        assertEquals(countBefore, safetyPrefs.getInt("op_hour_count", 0))
    }

    @Test(timeout = 30_000) fun `claimOperationalReplyOutcomeIfActive returns null without commit when listener is disconnected`() {
        val commits = CopyOnWriteArrayList<CommitEvent>()
        val settings = MessagingSettings(spyContext({ false }, commits), now = { t })
        settings.operationalEnabled = true
        settings.paused = false
        settings.setListenerConnected(false)
        commits.clear()

        assertNull(settings.claimOperationalReplyOutcomeIfActive(chat, t, generation = 1L))
        assertTrue("não pode commitar desconectado: $commits", commits.isEmpty())
        assertNoQuotaConsumed(chat)

        seedSaturatedQuota(chat, t)
        commits.clear()
        assertNull(settings.claimOperationalReplyOutcomeIfActive(chat, t, generation = 1L))
        assertTrue("não pode avaliar cota saturada nem commitar desconectado: $commits", commits.isEmpty())
        assertSaturatedQuotaUntouched(chat)
        assertFalse(settings.pausedAsStored)
    }

    @Test(timeout = 30_000) fun `claimOperationalReplyOutcome keeps working directly when inactive flags are set`() {
        val settings = settings()
        assertFalse(settings.operationalEnabled)
        assertTrue(settings.pausedAsStored)
        assertFalse(settings.listenerConnected)

        val result = settings.claimOperationalReplyOutcome(chat, t, generation = 1L)
        assertEquals(OperationalQuotaResult.ALLOWED, result)
        assertTrue(settings.claimOperationalReply(chat, t + 1_000L, generation = 1L))
        val key = digest(chat)
        assertEquals(2, safetyPrefs.getInt("op_hour_count", 0))
        assertEquals(2, safetyPrefs.getInt("op_count_$key", 0))
        assertEquals(2, safetyPrefs.getInt("op_chat_hour_count_$key", 0))
    }
}
