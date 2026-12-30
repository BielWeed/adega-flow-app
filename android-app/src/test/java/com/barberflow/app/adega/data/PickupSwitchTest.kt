package com.barberflow.app.adega.data

import com.barberflow.app.adega.domain.Neighborhood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A chave "Retirada na loja" da tela Adega: o que ela grava em cada situação do cadastro. */
class PickupSwitchTest {
    private val centro = Neighborhood("b1", "Centro", 500L, sortOrder = 3)
    private val marked = Neighborhood("r1", "Retirar na loja", 0L, sortOrder = 5, isPickup = true)
    private val old = Neighborhood("a1", "Retirada", 0L, sortOrder = 7)

    private fun change(list: List<Neighborhood>, on: Boolean) = pickupChanges(list, on) { "novo" }

    @Test
    fun `turning on without any pickup creates one after the neighborhoods`() {
        assertEquals(
            listOf(Neighborhood("novo", "Retirar na loja", 0L, sortOrder = 4, isPickup = true)),
            change(listOf(centro), on = true),
        )
        assertEquals(1, change(emptyList(), on = true).single().sortOrder)
    }

    @Test
    fun `turning off only pauses and turning on again brings the same one back`() {
        val off = change(listOf(centro, marked), on = false)
        assertEquals(listOf(marked.copy(active = false)), off)
        assertEquals(listOf(marked), change(listOf(centro) + off, on = true))
    }

    /** Retirada em dois lugares: pausar pelo formulário o que valia e religar pela chave traz o mesmo de volta. */
    @Test
    fun `pausing the last place in the form keeps it first for the switch`() {
        val inUse = marked.copy(id = "r2", name = "Retirar no depósito", sortOrder = 9)
        val paused = marked.copy(active = false)
        val list = listOf(centro, paused, inUse)
        val saved = neighborhoodSaveChanges(list, inUse.copy(active = false))
        val after = list.map { before -> saved.firstOrNull { it.id == before.id } ?: before }
        assertTrue(after.filter { it.isPickup }.none { it.active })
        assertEquals("r2", change(after, on = true).single().id)

        // O resto do formulário grava só o que foi salvo.
        assertEquals(listOf(centro.copy(active = false)), neighborhoodSaveChanges(list, centro.copy(active = false)))
        assertEquals(listOf(inUse.copy(name = "Retirar aqui")), neighborhoodSaveChanges(list, inUse.copy(name = "Retirar aqui")))
        assertEquals(listOf(marked), neighborhoodSaveChanges(list, marked))
        val both = listOf(marked, inUse)
        assertEquals(listOf(marked.copy(active = false)), neighborhoodSaveChanges(both, marked.copy(active = false)))
    }

    @Test
    fun `turning off pauses every pickup place and repeating the tap changes nothing`() {
        val second = marked.copy(id = "r2", name = "Retirar no depósito")
        assertEquals(2, change(listOf(marked, second), on = false).size)
        assertEquals(emptyList<Neighborhood>(), change(listOf(marked), on = true))
        assertEquals(emptyList<Neighborhood>(), change(listOf(marked.copy(active = false)), on = false))
    }

    @Test
    fun `the old registration is reused, stops charging and is never duplicated`() {
        val charged = old.copy(deliveryFeeCents = 300L)
        assertEquals(listOf(old.copy(isPickup = true)), change(listOf(centro, charged), on = true))
        assertEquals(listOf(old.copy(isPickup = true)), change(listOf(old.copy(active = false)), on = true))
        // Desligada, a chave não encosta no cadastro antigo: ele segue como estava.
        assertEquals(emptyList<Neighborhood>(), change(listOf(old), on = false))
    }

    private fun after(list: List<Neighborhood>, on: Boolean): List<Neighborhood> {
        val changed = change(list, on).associateBy { it.id }
        return list.map { changed[it.id] ?: it } + changed.values.filter { new -> list.none { it.id == new.id } }
    }

    private fun offered(list: List<Neighborhood>) = list.filter { it.active }.map { it.name }

    @Test
    fun `turning off and on brings back the place in use, not one the owner had paused`() {
        val streetA = marked.copy(id = "rA", name = "Retirar na Rua A", sortOrder = 1, active = false)
        for (orderOfB in listOf(2, 1)) {
            val streetB = marked.copy(id = "rB", name = "Retirar na Rua B", sortOrder = orderOfB)
            var list = listOf(centro, streetA, streetB)
            repeat(3) {
                list = after(list, on = false)
                assertEquals(listOf("Centro"), offered(list))
                list = after(list, on = true)
                assertEquals(listOf("Centro", "Retirar na Rua B"), offered(list))
            }
            assertEquals(centro, list.first())
        }
    }

    @Test
    fun `an old registration in use is adopted even when a marked one is paused`() {
        val list = after(listOf(old, marked.copy(active = false)), on = true)
        assertEquals(listOf(old.copy(isPickup = true)), list.filter { it.active })
        assertEquals(emptyList<Neighborhood>(), oldPickupNeighborhoods(list))
    }

    @Test
    fun `every old registration in use is adopted, so none keeps asking the address`() {
        val second = old.copy(id = "a2", name = "Retirar na loja", deliveryFeeCents = 300L)
        val list = after(listOf(centro, old, second), on = true)
        assertEquals(emptyList<Neighborhood>(), oldPickupNeighborhoods(list))
        assertEquals(listOf(0L, 0L), list.filter { it.isPickup && it.active }.map { it.deliveryFeeCents })
        assertEquals(centro, list.first())
    }

    @Test
    fun `with a marked and an old one in use, off and on leaves no option asking the address`() {
        val list = after(after(listOf(old, marked), on = false), on = true)
        assertTrue(pickupIsOn(list))
        assertEquals(emptyList<Neighborhood>(), oldPickupNeighborhoods(list))
    }

    @Test
    fun `other ways of writing pickup are adopted and real neighborhoods never are`() {
        for (name in listOf("Buscar na adega", "Retirar no depósito", "RETIRADA  NO BALCÃO", "Buscar na loja (centro)")) {
            assertEquals(name, listOf(old.copy(name = name, isPickup = true)), change(listOf(centro, old.copy(name = name)), on = true))
        }
        for (name in listOf("Retiro", "Vila Buscapé", "Jardim da Adega", "Loja Nova", "Retirolândia", "Centro")) {
            assertFalse(name, soundsLikePickup(name))
        }
    }

    @Test
    fun `the switch reads only marked and active places`() {
        assertTrue(pickupIsOn(listOf(centro, marked)))
        assertFalse(pickupIsOn(listOf(centro, old, marked.copy(active = false))))
        assertEquals(listOf(old), oldPickupNeighborhoods(listOf(centro, old)))
        assertEquals(emptyList<Neighborhood>(), oldPickupNeighborhoods(listOf(centro, marked, old.copy(active = false))))
    }
}
