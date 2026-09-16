package com.barberflow.app.conversation

import org.junit.Assert.*
import org.junit.Test

class ConversationEngineTest {
    private val engine = ConversationEngine()
    @Test fun `happy path emits booking command once`() {
        var state = engine.handle(Session(), "oi").session
        state = engine.handle(state, "Corte").session
        state = engine.handle(state, "qualquer").session
        state = engine.handle(state, "20/09").session
        state = engine.handle(state, "14:30").session
        val result = engine.handle(state, "confirmar")
        assertEquals(Step.CONFIRMING, result.session.step)
        assertTrue(result.command is Command.ConfirmBooking)
        assertNull(engine.handle(result.session, "confirmar").command)
    }
    @Test fun `invalid date preserves state`() { assertEquals(Step.DATE, engine.handle(Session(Step.DATE), "amanhã").session.step) }
    @Test fun `human handoff suspends automation`() { assertEquals(Step.HUMAN, engine.handle(Session(), "atendente").session.step) }
    @Test fun `paused session never advances`() { assertEquals(Step.START, engine.handle(Session(paused=true), "oi").session.step) }
}
