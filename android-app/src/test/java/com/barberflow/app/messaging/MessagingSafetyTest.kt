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
