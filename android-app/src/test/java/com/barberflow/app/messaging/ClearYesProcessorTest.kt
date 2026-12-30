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
