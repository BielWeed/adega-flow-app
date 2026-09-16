package com.barberflow.app.domain

import org.junit.Test

class DomainModelsTest {
    @Test(expected = IllegalArgumentException::class)
    fun `service cannot have zero duration`() { Service(name = "Corte", durationMinutes = 0, priceCents = 1990) }
    @Test(expected = IllegalArgumentException::class)
    fun `service cannot have negative price`() { Service(name = "Corte", durationMinutes = 30, priceCents = -1) }
    @Test(expected = IllegalArgumentException::class)
    fun `professional must have name`() { Professional(name = " ") }
}
