package com.barberflow.app.messaging

import com.barberflow.app.adega.data.OrderStore
import com.barberflow.app.adega.domain.OrderStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * O "sim" escrito fecha pedido só quando responde ao resumo, pelo processador de verdade: "ok" que agradece outra mensagem,
 * ou digitado antes de o resumo sair, mostra o resumo de novo (0.4.56).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ClearYesProcessorTest : OwnerNoticeHarness() {
    private var t = 0L
    private var seq = 0

    private fun next(): Long {
        t = (if (t == 0L) clock + 600_000L else t + 5_000L)
        return t
    }

    private suspend fun say(body: String, kind: MediaKind = MediaKind.TEXT) {
        val at = next()
        // A resposta sai 2 s depois de a mensagem chegar.
        processor(now = { at + 2_000L }).process(batch(chat, event("y${++seq}", body, at, mediaKind = kind)))
    }

    private suspend fun step(): String? = db.dao().conversation(chat)?.step
    private suspend fun orders(): Int = OrderStore(db).ordersBetween(0L, Long.MAX_VALUE).size
    private fun last(): String = fake.sent.last().second

    private suspend fun toReview() {
        for (body in listOf("0", "carvão", "1", "9", "1")) say(body)
        if (step() == "NEIGHBORHOOD") for (body in listOf("1", "Rua das Acácias, 450, casa 2")) say(body)
        if (step() == "ADDRESS_CHOICE") say("1")
        assertEquals("PAYMENT", step())
        say("1")
        assertEquals("REVIEW", step())
    }

    @Test
    fun `ok right after the summary places the order`() = runBlocking<Unit> {
        say("Oi")
        toReview()
        say("ok")
        assertEquals(1, orders())
    }

    /** [other] acontece com o resumo na tela: o "ok" seguinte só mostra o resumo de novo, e o próximo confirma. */
    private fun okAfter(other: suspend () -> Unit) = runBlocking<Unit> {
        say("Oi")
        toReview()
        other()
        assertEquals("REVIEW", step())
        say("ok")
        assertEquals(0, orders())
        assertTrue(last(), "Confira seu pedido" in last())
        say("beleza")
        assertEquals(1, orders())
    }

    @Test
    fun `ok after a request the robot did not understand`() = okAfter { say("sim, só troca a cerveja") }

    @Test
    fun `ok after an audio`() = okAfter { say("Mensagem de voz", MediaKind.AUDIO) }

    @Test
    fun `ok after the store warned the client by hand`() =
        okAfter { ManualNotifyEcho.record(db, chat, "Seu pedido saiu para entrega!") }

    /** O status de um pedido em andamento não traz o resumo do pedido novo: o "ok" agradece o status. */
    @Test
    fun `ok after the status of another order does not place the new one`() = runBlocking<Unit> {
        say("Oi")
        toReview()
        say("ok")
        val store = OrderStore(db)
        val first = store.ordersBetween(0L, Long.MAX_VALUE).single().id
        for (status in listOf(OrderStatus.ACCEPTED, OrderStatus.OUT_FOR_DELIVERY, OrderStatus.DELIVERED)) {
            store.moveStatus(first, status, t)
        }
        toReview()
        say("ok")
        assertEquals("o segundo fica em andamento", 2, orders())
        toReview()
        say("status")
        assertEquals("REVIEW", step())
        assertFalse(last(), "Confira seu pedido" in last())
        say("ok")
        assertEquals(2, orders())
        assertTrue(last(), "Confira seu pedido" in last())
        say("beleza")
        assertEquals(3, orders())
    }

    private fun msg(body: String, at: Long) =
        event("y${++seq}", body, at, mediaKind = if (body == audio) MediaKind.AUDIO else MediaKind.TEXT)

    private val audio = "Mensagem de voz"
    private val confirmations = listOf("ok", "1", "👍")

    /** Cada confirmação num banco novo, com o resumo na tela há um minuto. */
    private fun eachConfirmation(block: suspend (String) -> Unit) = runBlocking<Unit> {
        for (yes in confirmations) {
            db.close()
            teardownOwnerNotices()
            setupOwnerNotices()
            t = 0L
            say("Oi")
            toReview()
            t += 60_000L
            block(yes)
        }
    }

    private suspend fun nextOkConfirms(label: String) {
        assertEquals(label, "REVIEW", step())
        assertEquals("$label fechou sem a mudança", 0, orders())
        // Quem já recebeu o resumo de novo confirma de primeira, com palavra ou com número.
        if ("Confira seu pedido" !in last()) say("ok")
        say(if (seq % 2 == 0) "ok" else "1")
        assertEquals(label, 1, orders())
    }

    @Test
    fun `a change and the ok in the same burst never place the order`() {
        for (burst in listOf(
            listOf("tira uma cerveja", "YES"), listOf("troca o endereço", "YES"), listOf(audio, "YES"),
            listOf("tira uma cerveja", "troca o endereço", "YES"), listOf("tira uma cerveja", "YES", "troca o endereço"),
        )) {
            eachConfirmation { yes ->
                val events = burst.mapIndexed { i, body -> msg(if (body == "YES") yes else body, t + i * 1_000L) }
                processor(now = { t + 4_000L }).process(batch(chat, *events.toTypedArray()))
                nextOkConfirms("$burst $yes")
            }
        }
    }

    @Test
    fun `an ok after a change whose reply never went out shows the summary again`() = eachConfirmation { yes ->
        val change = msg("tira uma cerveja", t)
        processor(now = { t + 1_000L }, adapter = FakeMessagingAdapter(fail = true)).process(batch(chat, change))
        assertEquals("FAILED", db.dao().outboxMessage("reply:${change.eventKey}")?.state)
        t += 10_000L
        processor(now = { t + 1_000L }).process(batch(chat, change, msg(yes, t)))
        assertTrue(last(), "Confira seu pedido" in last())
        nextOkConfirms(yes)
    }

    @Test
    fun `an ok typed before the reply to the change arrives shows the summary again`() = eachConfirmation { yes ->
        val change = msg("tira uma cerveja", t)
        processor(now = { t + 3_000L }).process(batch(chat, change))
        processor(now = { t + 5_000L }).process(batch(chat, change, msg(yes, t + 1_000L)))
        assertTrue(last(), "Confira seu pedido" in last())
        nextOkConfirms(yes)
    }

    /** O robô viu a mudança e não respondeu nada: não sobra linha na fila para avisar que ela ficou para trás. */
    private fun silentThen(silence: suspend () -> Unit) = eachConfirmation { yes ->
        silence()
        say(yes)
        assertTrue("$yes: ${last()}", "Confira seu pedido" in last())
        nextOkConfirms(yes)
    }

    @Test
    fun `a change sent while the robot was off is not confirmed over`() = silentThen {
        val at = next()
        OperationalMessageProcessor(db = db, adapter = fake, enabled = { false }, now = { at + 1_000L }, conversationEngine = orderEngine())
            .process(batch(chat, msg("tira uma cerveja", at)))
    }

    @Test
    fun `a store notice does not hide the change whose reply failed`() = eachConfirmation { yes ->
        val change = msg("tira uma cerveja", t)
        processor(now = { t + 1_000L }, adapter = FakeMessagingAdapter(fail = true)).process(batch(chat, change))
        ManualNotifyEcho.record(db, chat, "Seu pedido saiu para entrega!")
        t += 10_000L
        processor(now = { t + 1_000L }).process(batch(chat, change, msg(yes, t)))
        assertTrue("$yes: ${last()}", "Confira seu pedido" in last())
        nextOkConfirms(yes)
    }

    /** Relógio da loja 90 s adiantado: a hora do cliente fica sempre antes da hora do envio, e ele não pode ficar preso no resumo. */
    @Test
    fun `a store clock running ahead never traps the client in the summary`() = runBlocking<Unit> {
        say("Oi")
        toReview()
        t += 60_000L
        val seen = mutableListOf<OperationalEvent>()
        for (body in listOf("tira uma cerveja", "1", "1")) {
            assertEquals(body, 0, orders())
            t += 10_000L
            seen += msg(body, t)
            processor(now = { t + 90_000L }).process(batch(chat, *seen.toTypedArray()))
        }
        assertEquals(1, orders())
    }

    @Test
    fun `a change too old to answer is not confirmed over`() = eachConfirmation { yes ->
        val change = msg("tira uma cerveja", t)
        t += 6 * 60_000L
        processor(now = { t + 1_000L }).process(batch(chat, change, msg(yes, t)))
        assertTrue("$yes: ${last()}", "Confira seu pedido" in last())
        // A mudança antiga continua na notificação: não pode prender o cliente no resumo.
        t += 10_000L
        processor(now = { t + 1_000L }).process(batch(chat, change, msg("1", t)))
        assertEquals(yes, 1, orders())
    }

    @Test
    fun `a reaction after the confirmation does not undo it`() = eachConfirmation { yes ->
        val events = arrayOf(msg(yes, t), event("y${++seq}", "Reagiu", t + 1_000L, mediaKind = MediaKind.REACTION))
        processor(now = { t + 2_000L }).process(batch(chat, *events))
        assertEquals(yes, 1, orders())
    }

    @Test
    fun `the number after reading the reply still places the order`() = runBlocking<Unit> {
        say("Oi")
        toReview()
        say("tira uma cerveja")
        say("1")
        assertEquals(1, orders())
    }

    @Test
    fun `ok typed before the summary went out does not place the order`() = runBlocking<Unit> {
        say("Oi")
        toReview()
        // Escrito 1 s depois do "1" do pagamento, quando o resumo ainda ia sair.
        val typedAt = t + 1_000L
        processor(now = { t + 4_000L }).process(batch(chat, event("late", "ok", typedAt)))
        assertEquals(0, orders())
        assertTrue(last(), "Confira seu pedido" in last())
        say("1")
        assertEquals(1, orders())
    }
}
