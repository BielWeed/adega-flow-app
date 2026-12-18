package com.barberflow.app.messaging

import com.barberflow.app.adega.conversation.OrderStep
import com.barberflow.app.adega.conversation.RoomOrderSessionStore
import com.barberflow.app.adega.conversation.sample.SampleCatalog
import com.barberflow.app.adega.data.RoomCatalogRepository
import com.barberflow.app.adega.data.RoomStoreRepository
import com.barberflow.app.adega.domain.Temperature
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Porte do teste da corrida do menu do Barber Flow (2137f5b, 37f2bae) para a adega, no processador de verdade: o número
 * digitado da lista que está NA TELA, com a lista refeita ainda na fila, nunca cai num item que o cliente não viu (nem
 * muda a taxa do bairro). Só dados fictícios.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MenuRebuildRaceTest : OwnerNoticeHarness() {
    private var t: Long = clock + 60_000L

    private fun proc() = processor(now = { t })

    private fun sent(): List<String> = fake.sent.map { it.second }

    private suspend fun clientSays(id: String, body: String) {
        t += 5_000L
        proc().process(batch(chat, event(id, body, t)))
    }

    /** Dois balões no mesmo lote (rajada): o segundo chega antes do envio da resposta do primeiro. */
    private suspend fun clientBursts(firstId: String, first: String, secondId: String, second: String) {
        t += 5_000L
        proc().process(batch(chat, event(firstId, first, t - 1), event(secondId, second, t)))
    }

    private suspend fun state() = requireNotNull(RoomOrderSessionStore(db).load(chat)).state

    private suspend fun toProductList() {
        clientSays("p1", "oi")
        clientSays("p2", "1")
        clientSays("p3", "1")
        assertEquals(OrderStep.PRODUCT, state().step)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Heineken 350 ml (fardo c/ 12) · gelada"))
        assertTrue(sent().last(), sent().last().contains("2️⃣ Heineken 350 ml (fardo c/ 12) · natural"))
        assertTrue(sent().last(), sent().last().contains("3️⃣ Brahma"))
    }

    @Test
    fun `deactivated product - the number typed from the list on screen is never silently remapped`() = runBlocking<Unit> {
        toProductList()
        val before = sent().size
        assertTrue(RoomCatalogRepository(db).setVariantInStock("v-heineken-fardo", Temperature.COLD, false))

        clientBursts("d1", "abc", "d2", "3")

        assertTrue("o 3 da tela velha (Brahma) não escolhe nada", state().cart.isEmpty())
        assertEquals(OrderStep.PRODUCT, state().step)
        assertEquals("uma resposta só", before + 1, sent().size)
        val shown = sent().last()
        assertFalse(shown, shown.contains("Heineken 350 ml (fardo c/ 12) · gelada"))
        assertTrue(shown, shown.contains("1️⃣ Heineken 350 ml (fardo c/ 12) · natural"))
        assertTrue(shown, shown.contains("2️⃣ Brahma"))
        assertNull("a fila não guarda nada", db.dao().pendingOutboxForConversation(chat).firstOrNull())

        clientSays("d3", "2")
        assertEquals("depois de ver a lista nova, o 2 é a Brahma", listOf("p-brahma"), state().cart.map { it.productId })
    }

    @Test
    fun `product added later - the number typed from the list on screen keeps the item the client saw`() = runBlocking<Unit> {
        toProductList()
        val catalog = RoomCatalogRepository(db)
        val brahma = catalog.snapshot().variant("v-brahma-fardo")!!
        assertTrue(catalog.saveVariant(brahma.copy(naturalPriceCents = 4000L)))

        clientBursts("n1", "abc", "n2", "4")

        assertEquals("o 4 da tela é a Skol", listOf("p-skol-litrao"), state().cart.map { it.productId })
    }

    @Test
    fun `deactivated neighborhood - the number typed from the list on screen never picks another fee`() = runBlocking<Unit> {
        toProductList()
        clientSays("b1", "1")
        clientSays("b2", "1")
        assertEquals(OrderStep.NEIGHBORHOOD, state().step)
        assertTrue(sent().last(), sent().last().contains("1️⃣ Centro"))
        val before = sent().size
        val centro = SampleCatalog.adegaDoZe().neighborhoods.first { it.id == "nb-centro" }
        RoomStoreRepository(db).saveNeighborhood(centro.copy(active = false))

        clientBursts("b3", "abc", "b4", "2")

        assertNull("o 2 da tela velha (Vila Nova) não escolhe bairro nenhum", state().neighborhoodId)
        assertEquals(OrderStep.NEIGHBORHOOD, state().step)
        assertEquals("uma resposta só", before + 1, sent().size)
        assertFalse(sent().last(), sent().last().contains("Centro"))
        assertTrue(sent().last(), sent().last().contains("1️⃣ Vila Nova"))

        clientSays("b5", "2")
        assertEquals("o 2 da lista nova é Jardim América", "nb-jardim-america", state().neighborhoodId)
    }
}
