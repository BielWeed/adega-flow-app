package com.barberflow.app.adega.ui

import com.barberflow.app.adega.data.toDomain
import com.barberflow.app.adega.domain.Neighborhood
import com.barberflow.app.adega.domain.OrderStatus
import com.barberflow.app.adega.domain.OrderWithItems
import com.barberflow.app.adega.domain.PICKUP_ADDRESS
import com.barberflow.app.adega.domain.Product
import com.barberflow.app.adega.domain.ProductVariant
import com.barberflow.app.testOrderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

/** Como a dona vê o pedido de retirada, e o que o topo do Cardápio conta (0.4.54). */
class RetiradaPedido0454Test {
    private val zone = ZoneId.of("America/Sao_Paulo")

    private fun order(address: String, status: OrderStatus) = OrderWithItems(
        testOrderEntity("o-1", status = status.name).toDomain().copy(
            deliveryAddress = address, neighborhoodName = "Retirar na loja",
        ),
        emptyList(),
    )

    @Test
    fun `pickup order has no courier and is ready instead of out for delivery`() {
        val sheet = orderSheetModel(order(PICKUP_ADDRESS, OrderStatus.OUT_FOR_DELIVERY), 2_000L, zone)
        assertEquals("PRONTO", sheet.card.statusLabel)
        assertEquals(PICKUP_ADDRESS, sheet.card.addressLine)
        assertEquals(PICKUP_ADDRESS, sheet.addressBlock)
        assertEquals(listOf("Novo", "Aceito", "Pronto", "Entregue"), sheet.steps.map { it.first })
        assertFalse(OrderAction.SEND_TO_COURIER in sheet.card.actions)
        assertTrue(OrderAction.NOTIFY_CUSTOMER in sheet.card.actions)
        assertEquals("Pedido #1 pronto para retirada.", statusMovedMessage(1, OrderStatus.OUT_FOR_DELIVERY, isPickup = true))
    }

    @Test
    fun `notice to the customer says come and get it only for pickup`() {
        val ready = OrderMessages.customerDispatchText(order(PICKUP_ADDRESS, OrderStatus.OUT_FOR_DELIVERY), withEmojis = false)
        assertTrue(ready, ready.contains("Pode vir buscar na loja"))
        assertFalse(ready, ready.contains("entrega"))
        val sent = OrderMessages.customerDispatchText(order("Rua A, 1", OrderStatus.OUT_FOR_DELIVERY), withEmojis = false)
        assertTrue(sent, sent.contains("saiu para entrega"))
    }

    @Test
    fun `summary of neighborhoods leaves pickup to its own line`() {
        val centro = Neighborhood("b1", "Centro", 500L)
        val vila = Neighborhood("b2", "Vila Nova", 700L)
        val pickup = Neighborhood("b3", "Retirar na loja", 0L, isPickup = true)
        assertEquals("2 bairros · R$ 5 a 7", neighborhoodsLabel(listOf(centro, vila, pickup)))
        assertEquals("Nenhum bairro", neighborhoodsLabel(listOf(pickup)))
        assertEquals("Só o resto da cidade · R$ 9", neighborhoodsLabel(listOf(pickup), cityFeeCents = 900L))
        assertEquals("1 bairro · R$ 5", neighborhoodsLabel(listOf(centro, pickup.copy(active = false))))
    }

    @Test
    fun `pickup line tells when one of the places stayed paused`() {
        val pickup = Neighborhood("b3", "Retirar na loja", 0L, isPickup = true)
        val paused = pickup.copy(id = "b4", name = "Retirar no depósito", active = false)
        assertEquals("Ligada: o cliente pede pelo robô e vem buscar, sem taxa", pickupSubtitle(listOf(pickup)))
        assertEquals("Ligada, com lugar pausado. Toque aqui para ver os lugares", pickupSubtitle(listOf(pickup, paused)))
        assertEquals("Desligada. Ligue se o cliente pode vir buscar", pickupSubtitle(listOf(paused)))
        val old = Neighborhood("b5", "Retirada", 300L)
        assertEquals(
            "Ligada, mas \"Retirada\" ainda está entre os bairros e pede endereço. Desligue e ligue de novo para corrigir",
            pickupSubtitle(listOf(pickup, old)),
        )
    }

    @Test
    fun `out of stock counts only products with nothing left to sell`() {
        val beer = Product("p", "c", "Cerveja")
        val ok = ProductVariant("v1", "p", "Lata", 500L, 600L)
        val missing = ok.copy(id = "v2", naturalInStock = false, coldInStock = false)
        assertFalse(isProductOutOfStock(beer, listOf(ok)))
        assertTrue(isProductOutOfStock(beer.copy(inStock = false), listOf(ok)))
        assertTrue(isProductOutOfStock(beer, listOf(missing)))
        assertTrue(isProductOutOfStock(beer, listOf(missing, ok.copy(stockCount = 0))))
        assertFalse("ainda há a outra embalagem", isProductOutOfStock(beer, listOf(missing, ok)))
        assertFalse("a natural ainda vende", isProductOutOfStock(beer, listOf(ok.copy(coldInStock = false))))
        assertTrue("embalagem inativa não salva", isProductOutOfStock(beer, listOf(missing, ok.copy(active = false))))
    }
}
