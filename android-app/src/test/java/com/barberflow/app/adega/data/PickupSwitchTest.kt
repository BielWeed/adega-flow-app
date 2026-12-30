package com.barberflow.app.adega.data

import com.barberflow.app.adega.domain.Neighborhood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    @Test
    fun `with both, the marked one wins and the old one stays a neighborhood`() {
        assertEquals(listOf(marked), change(listOf(old, marked.copy(active = false)), on = true))
    }

    @Test
    fun `the switch reads only marked and active places`() {
        assertTrue(pickupIsOn(listOf(centro, marked)))
        assertFalse(pickupIsOn(listOf(centro, old, marked.copy(active = false))))
        assertEquals(old, oldPickupNeighborhood(listOf(centro, old)))
        assertNull(oldPickupNeighborhood(listOf(centro, marked, old.copy(active = false))))
    }
}
