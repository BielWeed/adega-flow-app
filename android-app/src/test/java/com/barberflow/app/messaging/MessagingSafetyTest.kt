package com.barberflow.app.messaging

import android.content.Context
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MessagingSafetyTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    @Before fun reset() { context.getSharedPreferences("messaging_safety", 0).edit().clear().commit() }
    private fun event(id: String = "event", chat: String = "chat") = IncomingMessage(id, chat, "Cliente", "teste barber flow", 1000)

    @Test fun `default paused and consent disabled`() {
        val settings = MessagingSettings(context)
        assertTrue(settings.paused)
        assertFalse(settings.testRepliesEnabled)
        assertFalse(settings.operationalEnabled)
    }

    @Test fun `switching modes pauses and disables the previous consent`() {
        val settings = enabled()
        settings.operationalEnabled = true
        assertTrue(settings.paused)
        assertFalse(settings.testRepliesEnabled)
        settings.paused = false
        settings.testRepliesEnabled = true
        assertTrue(settings.paused)
        assertFalse(settings.operationalEnabled)
        settings.clearLocalData()
        assertFalse(settings.operationalEnabled)
    }
    @Test fun `operational rate limit persists across instances and isolates conversations`() {
        val settings = MessagingSettings(context)
        repeat(12) { assertTrue(settings.claimOperationalReply("chat", 1000L + it)) }
        assertFalse(MessagingSettings(context).claimOperationalReply("chat", 2000))
        assertTrue(settings.claimOperationalReply("other", 2000))
        assertFalse(settings.claimOperationalReply("chat", 999))
        assertTrue(settings.claimOperationalReply("chat", 61000))
    }
    @Test(timeout = 30_000) fun `global hourly cap pauses automation with safety diagnostic and resets after one hour`() {
        val settings = MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
        }
        val base = 10_000L
        assertEquals(300, MessagingSettings.MAX_HOURLY_REPLIES)
        repeat(MessagingSettings.MAX_HOURLY_REPLIES) { index ->
            val chat = "chat-${index / 10}"
            assertTrue("claim $index should succeed", settings.claimOperationalReply(chat, base + index))
        }
        assertFalse(settings.paused)
        assertFalse(settings.claimOperationalReply("chat-extra", base + MessagingSettings.MAX_HOURLY_REPLIES))
        assertTrue("Global hourly cap must pause automation", settings.paused)
        assertEquals("Muitas respostas em pouco tempo; robô pausado por segurança.", settings.lastDiagnostic)
        settings.recordOperationalResult(SendResult.Unavailable("Vínculo ou autorização alterados"))
        assertEquals("Muitas respostas em pouco tempo; robô pausado por segurança.", settings.lastDiagnostic)
        settings.paused = false
        assertTrue(settings.claimOperationalReply("chat-extra", base + 3_600_000L))
    }
    @Test(timeout = 30_000) fun `hourly window resets to now when clock moves backwards`() {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        assertTrue(
            prefs.edit()
                .putLong("op_hour_window", 500_000L)
                .putInt("op_hour_count", MessagingSettings.MAX_HOURLY_REPLIES)
                .commit(),
        )
        val settings = MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
        }

        val now = 10_000L
        assertTrue("Relógio voltando deve abrir janela nova em now", settings.claimOperationalReply("chat-back", now))
        assertFalse(settings.paused)
        assertEquals(now, prefs.getLong("op_hour_window", -1L))
        assertEquals(1, prefs.getInt("op_hour_count", -1))

        repeat(MessagingSettings.MAX_HOURLY_REPLIES - 1) { index ->
            assertTrue("claim ${index + 1} na janela nova deve passar", settings.claimOperationalReply("chat-n-${index / 10}", now + 1 + index))
        }
        assertFalse(settings.claimOperationalReply("chat-over", now + MessagingSettings.MAX_HOURLY_REPLIES))
        assertTrue(settings.paused)
        settings.paused = false
        assertTrue(settings.claimOperationalReply("chat-after-hour", now + 3_600_000L))
        assertEquals(now + 3_600_000L, prefs.getLong("op_hour_window", -1L))
    }
    @Test(timeout = 30_000) fun `per conversation hourly cap blocks only that conversation without global pause and resets on resume or after one hour`() {
        val settings = MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
        }
        val base = 10_000L
        // 30 replies in 3 minutes (10 per minute: below 12/min, hits 30/h per conversation).
        for (minute in 0 until 3) {
            for (i in 0 until 10) {
                val at = base + minute * 60_000L + i
                assertEquals(
                    OperationalQuotaResult.ALLOWED,
                    settings.claimOperationalReplyOutcome("busy", at, generation = 1L),
                )
            }
        }
        val afterLimit = base + 180_000L
        assertEquals(
            OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT,
            settings.checkOperationalQuota("busy", afterLimit, generation = 1L),
        )
        assertEquals(
            OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT,
            settings.claimOperationalReplyOutcome("busy", afterLimit, generation = 1L),
        )
        assertFalse("Per-conversation cap must never pause the robot globally", settings.paused)
        assertEquals(MessagingSettings.CONVERSATION_HOURLY_PAUSE_REASON, settings.conversationPauseReason("busy"))
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.claimOperationalReplyOutcome("other", afterLimit, generation = 1L),
        )

        // Operator resume advances automationSince (generation) and clears only that conversation's quota.
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.checkOperationalQuota("busy", afterLimit + 1_000L, generation = 2L),
        )
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.claimOperationalReplyOutcome("busy", afterLimit + 1_000L, generation = 2L),
        )
        assertNull(settings.conversationPauseReason("busy"))

        // Without generation bump, per-conversation hourly cap naturally resets after 1 hour.
        for (minute in 0 until 3) {
            for (i in 0 until 10) {
                val at = base + minute * 60_000L + i
                assertEquals(OperationalQuotaResult.ALLOWED, settings.claimOperationalReplyOutcome("slow", at))
            }
        }
        assertEquals(OperationalQuotaResult.CONVERSATION_HOURLY_LIMIT, settings.checkOperationalQuota("slow", afterLimit))
        assertEquals(
            OperationalQuotaResult.ALLOWED,
            settings.claimOperationalReplyOutcome("slow", base + MessagingSettings.HOUR_WINDOW_MS),
        )
    }
    @Test(timeout = 30_000) fun `quota unavailable results never increment operational failures or pause robot`() {
        val prefs = context.getSharedPreferences("messaging_safety", Context.MODE_PRIVATE)
        val settings = MessagingSettings(context).apply {
            operationalEnabled = true
            paused = false
        }
        val reasons = listOf(
            MessagingSettings.CONVERSATION_MINUTE_PAUSE_REASON,
            MessagingSettings.CONVERSATION_HOURLY_PAUSE_REASON,
            MessagingSettings.RATE_LIMIT_UNAVAILABLE_REASON,
        )
        repeat(5) {
            for (reason in reasons) {
                settings.recordOperationalResult(SendResult.Unavailable(reason))
            }
        }
        assertFalse("Rate-limit unavailability must never trigger global pause", settings.paused)
        assertEquals(0, prefs.getInt("op_failures", 0))
    }
    @Test fun `operational repeated failures pause and successful send resets failures`() {
        val settings = enabled()
        repeat(2) { settings.recordOperationalResult(SendResult.Failed("internal detail")) }
        assertFalse(settings.paused)
        settings.recordOperationalResult(SendResult.Sent)
        repeat(2) { settings.recordOperationalResult(SendResult.Failed("internal detail")) }
        assertFalse(settings.paused)
        settings.recordOperationalResult(SendResult.Failed("internal detail"))
        assertTrue(settings.paused)
        assertFalse(settings.lastDiagnostic.contains("internal detail"))
    }

    @Test fun `pause and consent each block replies`() = runTest {
        val settings = MessagingSettings(context)
        val adapter = FakeMessagingAdapter()
        val processor = TestReplyProcessor(settings, adapter) { 2000L }
        processor.process(event())
        settings.paused = false
        processor.process(event("second"))
        assertTrue(adapter.sent.isEmpty())
    }

    @Test fun `dedup survives processor and settings recreation`() = runTest {
        val settings = enabled()
        val adapter = FakeMessagingAdapter()
        TestReplyProcessor(settings, adapter) { 2000L }.process(event())
        TestReplyProcessor(MessagingSettings(context), adapter) { 100000L }.process(event())
        assertEquals(1, adapter.sent.size)
        assertFalse(settings.lastDiagnostic.contains("Cliente"))
        assertFalse(settings.lastDiagnostic.contains("teste barber flow"))
    }

    @Test fun `only explicit test command replies and replies cannot cascade`() = runTest {
        val settings = enabled()
        val adapter = FakeMessagingAdapter()
        val processor = TestReplyProcessor(settings, adapter) { 2000L }
        processor.process(event().copy(body = "Olá"))
        processor.process(event("echo").copy(body = TestReplyProcessor.REPLY))
        assertTrue(adapter.sent.isEmpty())
    }

    @Test fun `per conversation cooldown preserves independent chats`() = runTest {
        val adapter = FakeMessagingAdapter()
        val processor = TestReplyProcessor(enabled(), adapter) { 2000L }
        processor.process(event())
        processor.process(event("second"))
        processor.process(event("third", "other"))
        assertEquals(2, adapter.sent.size)
    }

    @Test fun `three failures pause automatically and are not retried`() = runTest {
        val settings = enabled()
        val processor = TestReplyProcessor(settings, FakeMessagingAdapter(fail = true)) { 2000L }
        repeat(3) { processor.process(event("e$it", "c$it")) }
        assertTrue(settings.paused)
    }

    @Test fun `stale notification does not trigger delayed reply`() = runTest {
        val adapter = FakeMessagingAdapter()
        TestReplyProcessor(enabled(), adapter) { 600001L }.process(event())
        assertTrue(adapter.sent.isEmpty())
    }

    @Test fun `clearing local data disables sending and removes consent`() = runTest {
        val settings = enabled()
        val adapter = FakeMessagingAdapter()
        TestReplyProcessor(settings, adapter) { 2000L }.process(event())
        settings.clearLocalData()
        val reopened = MessagingSettings(context)
        TestReplyProcessor(reopened, adapter) { 3000L }.process(event())
        assertTrue(reopened.paused)
        assertFalse(reopened.testRepliesEnabled)
        assertEquals(1, adapter.sent.size)
    }

    @Test fun `concurrent consumers cannot send the same event twice`() = runTest {
        val settings = enabled()
        val adapter = FakeMessagingAdapter()
        repeat(10) {
            launch { TestReplyProcessor(settings, adapter) { 2000L }.process(event()) }
        }
        testScheduler.advanceUntilIdle()
        assertEquals(1, adapter.sent.size)
    }

    private fun enabled() = MessagingSettings(context).apply { paused = false; testRepliesEnabled = true }
}
