package com.barberflow.app.ui

import androidx.compose.ui.semantics.LiveRegionMode
import com.barberflow.app.ScheduleInputException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Regras puras da faixa de aviso: tempo de permanência, liveRegion e classificação do `execute`. */
class FeedbackTest {
    @Test fun `feedbackAutoDismissMs dismisses SUCCESS after 4s and keeps WARNING and ERROR until dismissed`() {
        assertEquals(4_000L, feedbackAutoDismissMs(FeedbackKind.SUCCESS))
        assertNull(feedbackAutoDismissMs(FeedbackKind.WARNING))
        assertNull(feedbackAutoDismissMs(FeedbackKind.ERROR))
    }

    @Test fun `feedbackLiveRegion uses Polite for SUCCESS and WARNING and Assertive for ERROR`() {
        assertEquals(LiveRegionMode.Polite, feedbackLiveRegion(FeedbackKind.SUCCESS))
        assertEquals(LiveRegionMode.Polite, feedbackLiveRegion(FeedbackKind.WARNING))
        assertEquals(LiveRegionMode.Assertive, feedbackLiveRegion(FeedbackKind.ERROR))
    }

    @Test fun `parseFeedbackKind restores known values and falls back to SUCCESS`() {
        for (kind in FeedbackKind.entries) {
            assertEquals(kind, parseFeedbackKind(kind.name))
        }
        assertEquals(FeedbackKind.SUCCESS, parseFeedbackKind("DESCONHECIDO"))
    }

    @Test fun `execute shows FeedbackNotice message as WARNING`() = runBlocking {
        val busyLog = mutableListOf<Boolean>()
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = { busyLog += it },
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute { throw FeedbackNotice("x") }
        }
        assertEquals(listOf("x" to FeedbackKind.WARNING), shown)
        assertEquals(listOf(true, false), busyLog)
    }

    @Test fun `execute shows returned string as SUCCESS and propagates empty string to clear`() = runBlocking {
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = {},
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute { "Salvo." }
        }
        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = {},
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute { "" }
        }
        assertEquals(listOf("Salvo." to FeedbackKind.SUCCESS, "" to FeedbackKind.SUCCESS), shown)
    }

    @Test fun `execute keeps ScheduleInputException, IllegalArgumentException and generic errors as ERROR`() = runBlocking {
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        for (failure in listOf(
            ScheduleInputException("Horário inválido."),
            IllegalArgumentException("bad"),
            IllegalStateException("boom"),
        )) {
            coroutineScope {
                val execute = operationalExecute(
                    scope = this,
                    dispatcher = Dispatchers.Unconfined,
                    onBusyChange = {},
                    onFeedback = { text, kind -> shown += text to kind },
                )
                execute { throw failure }
            }
        }
        assertEquals(
            listOf(
                "Horário inválido." to FeedbackKind.ERROR,
                "Confira os campos: valores ou intervalo inválidos." to FeedbackKind.ERROR,
                "Não foi possível salvar. Seus dados anteriores foram preservados." to FeedbackKind.ERROR,
            ),
            shown,
        )
    }

    @Test fun `execute does not turn CancellationException into feedback and resets busy`() = runBlocking {
        val busyLog = mutableListOf<Boolean>()
        val shown = mutableListOf<Pair<String, FeedbackKind>>()
        coroutineScope {
            val execute = operationalExecute(
                scope = this,
                dispatcher = Dispatchers.Unconfined,
                onBusyChange = { busyLog += it },
                onFeedback = { text, kind -> shown += text to kind },
            )
            execute { throw CancellationException("cancelled") }
        }
        assertTrue(shown.isEmpty())
        assertEquals(listOf(true, false), busyLog)
    }
}
