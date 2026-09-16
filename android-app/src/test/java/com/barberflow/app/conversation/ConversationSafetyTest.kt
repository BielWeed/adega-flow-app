package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test

class ConversationSafetyTest {
    private val engine = ConversationEngine()

    @Test fun `booking intent does not claim successful reservation`() {
        val result = engine.handle(Session(Step.REVIEW, "cut", "barber", "16/09", "10:00"), "confirmar")
        assertNotEquals(Step.COMPLETE, result.session.step)
        assertFalse(result.reply.contains("confirmado", ignoreCase = true))
        assertTrue(result.command is Command.ConfirmBooking)
    }

    @Test fun `human handoff cannot be undone by inbound menu`() {
        val result = engine.handle(Session(step = Step.HUMAN), "menu")
        assertEquals(Step.HUMAN, result.session.step)
        assertEquals("", result.reply)
        assertNull(result.command)
    }

    @Test fun `paused session produces no outbound message`() {
        assertEquals("", engine.handle(Session(paused = true), "oi").reply)
    }

    @Test fun `impossible calendar date is rejected`() {
        assertEquals(Step.DATE, engine.handle(Session(step = Step.DATE), "31/02").session.step)
    }

    @Test fun `blank selection cannot advance`() {
        assertEquals(Step.SERVICE, engine.handle(Session(step = Step.SERVICE), "  ").session.step)
    }

    @Test fun `incomplete review does not crash or confirm`() {
        val result = engine.handle(Session(step = Step.REVIEW), "confirmar")
        assertNull(result.command)
        assertNotEquals(Step.COMPLETE, result.session.step)
    }
}
