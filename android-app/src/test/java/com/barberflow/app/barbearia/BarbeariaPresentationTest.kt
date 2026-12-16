package com.barberflow.app.barbearia

import com.barberflow.app.data.WorkingHoursEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BarbeariaPresentationTest {

    private fun hours(
        id: String,
        dayOfWeek: Int,
        startHour: Int,
        startMinute: Int = 0,
        endHour: Int,
        endMinute: Int = 0,
        professionalId: String = "pro-1",
    ) = WorkingHoursEntity(
        id = id,
        professionalId = professionalId,
        dayOfWeek = dayOfWeek,
        startMinute = startHour * 60 + startMinute,
        endMinute = endHour * 60 + endMinute,
    )

    @Test
    fun `formatPriceReais formats whole and fractional reais in pt-BR`() {
        assertEquals("R$ 0", formatPriceReais(0L))
        assertEquals("R$ 25", formatPriceReais(2500L))
        assertEquals("R$ 35", formatPriceReais(3500L))
        assertEquals("R$ 55", formatPriceReais(5500L))
        assertEquals("R$ 19,90", formatPriceReais(1990L))
        assertEquals("R$ 35,50", formatPriceReais(3550L))
        assertEquals("R$ 0,05", formatPriceReais(5L))
        assertEquals("R$ 1.250", formatPriceReais(125_000L))
        assertEquals("R$ 1.250,75", formatPriceReais(125_075L))
    }

    @Test
    fun `formatPriceInput outputs editable comma decimal without thousand separators`() {
        assertEquals("0,00", formatPriceInput(0L))
        assertEquals("35,00", formatPriceInput(3500L))
        assertEquals("19,90", formatPriceInput(1990L))
        assertEquals("0,05", formatPriceInput(5L))
        assertEquals("1250,75", formatPriceInput(125_075L))
    }

    @Test
    fun `parsePriceCents accepts valid Brazilian and dot formats and rejects malformed values`() {
        assertEquals(0L, parsePriceCents("0"))
        assertEquals(0L, parsePriceCents("0,00"))
        assertEquals(3500L, parsePriceCents("35"))
        assertEquals(3500L, parsePriceCents("35,00"))
        assertEquals(3550L, parsePriceCents("35,5"))
        assertEquals(3550L, parsePriceCents("35,50"))
        assertEquals(3550L, parsePriceCents("35.50"))
        assertEquals(3550L, parsePriceCents("35.5"))
        assertEquals(3500L, parsePriceCents("R$ 35,00"))
        assertEquals(3500L, parsePriceCents("  r$ 35  "))
        assertEquals(125_050L, parsePriceCents("1.250,50"))
        assertEquals(5L, parsePriceCents("0,05"))

        assertNull(parsePriceCents(""))
        assertNull(parsePriceCents("   "))
        assertNull(parsePriceCents("-10"))
        assertNull(parsePriceCents("35,555"))
        assertNull(parsePriceCents("35.555"))
        assertNull(parsePriceCents("35,"))
        assertNull(parsePriceCents("35."))
        assertNull(parsePriceCents(",50"))
        assertNull(parsePriceCents("1.23,50"))
        assertNull(parsePriceCents("1.2.3"))
        assertNull(parsePriceCents("abc"))
        assertNull(parsePriceCents("99999999999999999999"))
    }

    @Test
    fun `parseDurationMinutes enforces domain bounds of 1 to 1440`() {
        assertEquals(1, parseDurationMinutes("1"))
        assertEquals(30, parseDurationMinutes(" 30 "))
        assertEquals(1440, parseDurationMinutes("1440"))

        assertNull(parseDurationMinutes("0"))
        assertNull(parseDurationMinutes("-15"))
        assertNull(parseDurationMinutes("1441"))
        assertNull(parseDurationMinutes("30.5"))
        assertNull(parseDurationMinutes(""))
    }

    @Test
    fun `formatDaysCompact groups consecutive days and formats singles pairs and ranges`() {
        assertEquals("Sáb", formatDaysCompact(listOf(6)))
        assertEquals("Sex e Sáb", formatDaysCompact(listOf(5, 6)))
        assertEquals("Seg a Sáb", formatDaysCompact(listOf(1, 2, 3, 4, 5, 6)))
        assertEquals("Ter a Sáb", formatDaysCompact(listOf(6, 4, 2, 5, 3, 2)))
        assertEquals("Seg a Dom", formatDaysCompact(listOf(1, 2, 3, 4, 5, 6, 7)))
        assertEquals("Seg, Qua, Sex", formatDaysCompact(listOf(1, 3, 5)))
        assertEquals("Seg a Qua, Sex", formatDaysCompact(listOf(1, 2, 3, 5)))
        assertEquals("", formatDaysCompact(emptyList()))
    }

    @Test
    fun `formatWorkingHoursSummary handles empty uniform split two-pattern and varied schedules`() {
        assertEquals(
            "Sem expediente configurado",
            formatWorkingHoursSummary("pro-1", emptyList()),
        )

        val segASab = (1..6).map { day -> hours("d-$day", day, startHour = 9, endHour = 19) }
        assertEquals(
            "Seg a Sáb · 09:00–19:00",
            formatWorkingHoursSummary("pro-1", segASab),
        )

        val withLunch = (1..5).flatMap { day ->
            listOf(
                hours("am-$day", day, startHour = 9, endHour = 12),
                hours("pm-$day", day, startHour = 13, endHour = 19),
            )
        }
        assertEquals(
            "Seg a Sex · 09:00–12:00, 13:00–19:00",
            formatWorkingHoursSummary("pro-1", withLunch),
        )

        val contiguous = listOf(
            hours("a", dayOfWeek = 1, startHour = 9, endHour = 12),
            hours("b", dayOfWeek = 1, startHour = 12, endHour = 18),
        )
        assertEquals(
            "Seg · 09:00–18:00",
            formatWorkingHoursSummary("pro-1", contiguous),
        )

        val twoPatterns = (2..5).map { day -> hours("w-$day", day, startHour = 9, endHour = 19) } +
            hours("sat", dayOfWeek = 6, startHour = 9, endHour = 16)
        assertEquals(
            "Ter a Sex 09:00–19:00 · Sáb 09:00–16:00",
            formatWorkingHoursSummary("pro-1", twoPatterns),
        )

        val varied = listOf(
            hours("d1", dayOfWeek = 1, startHour = 8, endHour = 17),
            hours("d2", dayOfWeek = 2, startHour = 9, endHour = 18),
            hours("d3", dayOfWeek = 3, startHour = 10, endHour = 19),
        )
        assertEquals(
            "Seg a Qua · horários variados",
            formatWorkingHoursSummary("pro-1", varied),
        )

        val endOfDay = listOf(
            hours("late", dayOfWeek = 5, startHour = 18, endHour = 24),
            hours("other", dayOfWeek = 1, startHour = 8, endHour = 12, professionalId = "pro-2"),
        )
        assertEquals(
            "Sex · 18:00–24:00",
            formatWorkingHoursSummary("pro-1", endOfDay),
        )
    }
}
