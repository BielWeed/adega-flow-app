package com.barberflow.app.adega.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderRulesInvalidQuantityBeforeStockTest {
    private val catBeer = Category("cat-cerveja", "Cervejas", sortOrder = 1)
    private val heineken = Product("p-hnk", catBeer.id, "Heineken", isAlcoholic = true)
    private val fardo = ProductVariant(
        id = "v-fardo",
        productId = heineken.id,
        label = "350 ml (fardo c/ 12)",
        naturalPriceCents = 5990L,
        coldPriceCents = 6490L,
    )
    private val centro = Neighborhood("b-centro", "Centro", deliveryFeeCents = 700L)
    private val settings = StoreSettings(
        storeName = "Adega Central",
        isOpen = true,
        minOrderCents = 3000L,
        pixKey = "adega@exemplo.com",
    )
    private val openStatus = StoreStatus(
        open = true,
        closedReason = null,
        alcoholAllowed = true,
        nextOpeningAt = null,
    )
    private val adultCustomer = CustomerProfile(
        clientId = "cli-1",
        name = "Lucas Teste",
        phone = "+5511999990001",
        nameConfirmed = true,
        savedAddress = null,
        savedReference = null,
        savedNeighborhoodId = null,
        age18ConfirmedAt = 1_700_000_000_000L,
        lgpdNoticeShownAt = 1_700_000_000_000L,
        createdAt = 1_700_000_000_000L,
        lastOrderAt = null,
        anonymizedAt = null,
    )

    private fun ruleInput(
        stockCount: Int?,
        items: List<OrderDraftItem>,
        expectedTotalCents: Long = 19_670L,
    ) = OrderRuleInput(
        draft = OrderDraft(
            orderKey = "ord-qty-stock",
            clientId = adultCustomer.clientId,
            conversationId = "wa:conv-1",
            items = items,
            customerBringsDeposit = null,
            neighborhoodId = centro.id,
            deliveryAddress = "Rua das Flores, 123",
            paymentMethod = PaymentMethod.PIX,
            expectedTotalCents = expectedTotalCents,
        ),
        catalog = CatalogSnapshot(
            categories = listOf(catBeer),
            products = listOf(heineken),
            variants = listOf(fardo.copy(stockCount = stockCount, stockSetAt = stockCount?.let { 1_000L })),
        ),
        settings = settings,
        storeStatus = openStatus,
        neighborhood = centro,
        customer = adultCustomer,
        isNewCustomer = false,
        openOrders = emptyList(),
        now = 1_800_000_000_000L,
    )

    private fun cold(quantity: Int) = OrderDraftItem(
        productId = heineken.id,
        variantId = fardo.id,
        temperature = Temperature.COLD,
        quantity = quantity,
        expectedUnitPriceCents = 6490L,
    )

    private fun natural(quantity: Int) = OrderDraftItem(
        productId = heineken.id,
        variantId = fardo.id,
        temperature = Temperature.NATURAL,
        quantity = quantity,
        expectedUnitPriceCents = 5990L,
    )

    @Test
    fun `negative quantity in second line of sold out variant returns InvalidQuantity instead of negative StockShortage`() {
        val result = OrderRules.price(ruleInput(stockCount = 0, items = listOf(cold(2), natural(-5))))
        assertEquals(
            PricingOutcome.Rejected(OrderRejection.InvalidQuantity(heineken.id, fardo.id, -5, 50)),
            result,
        )
    }

    @Test
    fun `zero or negative offsetting quantity in second line returns InvalidQuantity before stock check`() {
        assertEquals(
            PricingOutcome.Rejected(OrderRejection.InvalidQuantity(heineken.id, fardo.id, 0, 50)),
            OrderRules.price(ruleInput(stockCount = 1, items = listOf(cold(2), natural(0)))),
        )
        assertEquals(
            PricingOutcome.Rejected(OrderRejection.InvalidQuantity(heineken.id, fardo.id, -2, 50)),
            OrderRules.price(ruleInput(stockCount = 2, items = listOf(cold(3), natural(-2)))),
        )
    }

    @Test
    fun `above max and extreme quantities in second line return InvalidQuantity instead of inflated or overflowed StockShortage`() {
        assertEquals(
            PricingOutcome.Rejected(OrderRejection.InvalidQuantity(heineken.id, fardo.id, 51, 50)),
            OrderRules.price(ruleInput(stockCount = 3, items = listOf(cold(2), natural(51)))),
        )
        assertEquals(
            PricingOutcome.Rejected(OrderRejection.InvalidQuantity(heineken.id, fardo.id, Int.MAX_VALUE, 50)),
            OrderRules.price(ruleInput(stockCount = 3, items = listOf(cold(2), natural(Int.MAX_VALUE)))),
        )
        assertEquals(
            PricingOutcome.Rejected(OrderRejection.InvalidQuantity(heineken.id, fardo.id, Int.MIN_VALUE, 50)),
            OrderRules.price(ruleInput(stockCount = 3, items = listOf(cold(1), natural(Int.MIN_VALUE)))),
        )
    }

    @Test
    fun `control - valid cold and natural quantities on same variant still sum against stockCount`() {
        assertEquals(
            PricingOutcome.Rejected(OrderRejection.StockShortage(heineken.id, fardo.id, requested = 4, available = 3)),
            OrderRules.price(ruleInput(stockCount = 3, items = listOf(cold(2), natural(2)), expectedTotalCents = 25_660L)),
        )
        assertTrue(
            OrderRules.price(ruleInput(stockCount = 3, items = listOf(cold(2), natural(1)), expectedTotalCents = 19_670L)) is PricingOutcome.Priced,
        )
    }
}
