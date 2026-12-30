package com.barberflow.app.messaging

import com.barberflow.app.data.ConversationPreferencesEntity
import com.barberflow.app.data.OutboxEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A confirmação do APAGAR começa com um cadeado quando os emojis estão ligados (o padrão). O WhatsApp devolve a mensagem
 * como fala da loja: sem o texto guardado, o robô não se reconhecia e parava de atender aquele cliente.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EraseConfirmationEchoTest : OwnerNoticeHarness() {
    private suspend fun erase(style: String): String {
        db.dao().saveConversationPreferences(ConversationPreferencesEntity(stylePresetId = style))
        say(chat, "oi", "APAGAR", "1")
        assertNotNull(db.dao().client("client")?.anonymizedAt)
        val confirmation = fake.sent.last().second
        assertTrue(confirmation, "Seus dados foram apagados deste atendimento." in confirmation)
        assertEquals(style == "PADRAO", confirmation.startsWith("🔒 "))
        return confirmation
    }

    private fun onlyTheConfirmationIsKept(style: String) = runBlocking<Unit> {
        val confirmation = erase(style)
        val rows = db.dao().echoCandidatesForConversation(chat, 100)
        assertEquals("só a confirmação guarda o texto", listOf("", confirmation), rows.map { it.body }.distinct().sorted())
    }

    private fun eraseThenEcho(style: String) = runBlocking<Unit> {
        val confirmation = erase(style)
        val at = clock + 60_000L
        processor(now = { at }).process(batch(chat, event("eco", confirmation, time = at, own = true)))
        assertFalse("o robô tomou a própria mensagem por fala da loja", requireNotNull(bindings.get(chat)).paused)

        val before = fake.sent.size
        val later = clock + 120_000L
        assertEquals(SendResult.Sent, processor(now = { later }).process(batch(chat, event("volta", "oi", time = later))))
        assertEquals("o cliente volta a ser atendido", before + 1, fake.sent.size)
    }

    @Test fun `with emojis the robot recognizes its own erase confirmation`() = eraseThenEcho("PADRAO")

    @Test fun `without emojis the robot recognizes its own erase confirmation`() = eraseThenEcho("ENXUTO")

    @Test fun `with emojis only the erase confirmation keeps its text`() = onlyTheConfirmationIsKept("PADRAO")

    @Test fun `without emojis only the erase confirmation keeps its text`() = onlyTheConfirmationIsKept("ENXUTO")

    /** O texto fixo só vale no começo: conversa que o cite no meio continua sendo apagada. */
    @Test fun `only the fixed text at the start survives the erase`() = runBlocking<Unit> {
        val phrase = "Seus dados foram apagados deste atendimento."
        val bodies = listOf("🔒 $phrase Até mais.", "$phrase Até mais.", "Lucas Teste, Rua das Flores. $phrase", "Oi, $phrase", "🔒 Lucas Teste")
        bodies.forEachIndexed { i, body ->
            db.dao().enqueue(OutboxEntity(id = "b$i", conversationId = chat, body = body, deduplicationKey = "reply:b$i", state = "UNCERTAIN"))
        }
        db.dao().clearAnonymizedOutboxBodiesForConversation(chat)
        assertEquals(listOf(bodies[0], bodies[1], "", "", ""), bodies.indices.map { db.dao().outboxMessage("b$it")?.body })
    }
}
