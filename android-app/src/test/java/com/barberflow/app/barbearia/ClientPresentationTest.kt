package com.barberflow.app.barbearia

import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.ClientEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class ClientPresentationTest {
    private val zone = ZoneId.of("America/Sao_Paulo")

    private fun epochMs(
        date: LocalDate,
        time: LocalTime,
        targetZone: ZoneId = zone,
    ): Long = LocalDateTime.of(date, time).atZone(targetZone).toInstant().toEpochMilli()

    private fun appointment(
        id: String,
        clientId: String = "cli-1",
        date: LocalDate,
        time: LocalTime = LocalTime.of(10, 0),
        status: String = "CONFIRMED",
        targetZone: ZoneId = zone,
    ): AppointmentEntity {
        val start = epochMs(date, time, targetZone)
        return AppointmentEntity(
            id = id,
            clientId = clientId,
            professionalId = "pro-1",
            serviceId = "svc-1",
            startsAtEpochMs = start,
            endsAtEpochMs = start + 30 * 60_000L,
            status = status,
        )
    }

    @Test
    fun `normalizeSearchText strips accents casing and outer whitespace`() {
        assertEquals("joao pedro", normalizeSearchText("  João Pedro  "))
        assertEquals("andre souza", normalizeSearchText("ANDRÉ SOUZA"))
        assertEquals("tiago goncalves", normalizeSearchText("Tiago Gonçalves"))
        assertEquals("erico muller", normalizeSearchText("Érico Müller"))
    }

    @Test
    fun `filterClients matches names ignoring accents and case and matches phones by digits`() {
        val clients = listOf(
            ClientEntity("1", "André Souza", "+5534998112020"),
            ClientEntity("2", "João Pedro", "(34) 99123-4567"),
            ClientEntity("3", "Tiago Gonçalves", "34997023344"),
            ClientEntity("4", "Bruno Lima", ""),
        )

        assertEquals(clients, filterClients(clients, ""))
        assertEquals(clients, filterClients(clients, "   "))

        assertEquals(listOf("2"), filterClients(clients, "joao").map { it.id })
        assertEquals(listOf("2"), filterClients(clients, "JOÃO").map { it.id })
        assertEquals(listOf("1"), filterClients(clients, "andre").map { it.id })
        assertEquals(listOf("3"), filterClients(clients, "goncalves").map { it.id })

        assertEquals(listOf("2"), filterClients(clients, "99123").map { it.id })
        assertEquals(listOf("2"), filterClients(clients, "34991234567").map { it.id })
        assertEquals(listOf("1"), filterClients(clients, "(34) 99811-2020").map { it.id })
        assertEquals(listOf("3"), filterClients(clients, "99702-3344").map { it.id })

        assertTrue(filterClients(clients, "zzz").isEmpty())
        assertTrue(filterClients(clients, "9999999").isEmpty())
    }

    @Test
    fun `formatPhone handles Brazilian formats country code empty and non-BR numbers`() {
        assertEquals("(34) 99123-4567", formatPhone("34991234567"))
        assertEquals("(34) 99123-4567", formatPhone("+5534991234567"))
        assertEquals("(34) 99123-4567", formatPhone("5534991234567"))
        assertEquals("(34) 99123-4567", formatPhone("(34) 99123-4567"))
        assertEquals("(34) 3212-4567", formatPhone("3432124567"))
        assertEquals("(34) 3212-4567", formatPhone("+553432124567"))
        assertEquals("99123-4567", formatPhone("991234567"))
        assertEquals("3212-4567", formatPhone("32124567"))
        assertEquals("", formatPhone(""))
        assertEquals("", formatPhone("   "))
        assertEquals("+1 202 555 0143", formatPhone("+1 202 555 0143"))
        assertEquals("1234", formatPhone(" 1234 "))
        assertEquals("ramal 12345678", formatPhone("ramal 12345678"))
    }

    @Test
    fun `nameInitials builds one or two uppercase initials`() {
        assertEquals("AS", nameInitials("André Souza"))
        assertEquals("JP", nameInitials("João Pedro"))
        assertEquals("PS", nameInitials("Pedro da Silva"))
        assertEquals("M", nameInitials("Maria"))
        assertEquals("R", nameInitials("Rafael", maxChars = 1))
        assertEquals("B", nameInitials("Bruno Lima", maxChars = 1))
        assertEquals("?", nameInitials("   "))
    }

    @Test
    fun `buildClientVisitSummary returns Novo cliente when there are no confirmed appointments`() {
        val now = epochMs(LocalDate.of(2026, 12, 16), LocalTime.of(9, 10))

        val empty = buildClientVisitSummary("cli-1", emptyList(), now, zone)
        assertEquals("Novo cliente", empty.text)
        assertFalse(empty.hasUpcoming)
        assertFalse(empty.isTodayUpcoming)

        val onlyCancelledAndOtherClient = listOf(
            appointment("a1", clientId = "cli-1", date = LocalDate.of(2026, 11, 28), status = "CANCELLED"),
            appointment("a2", clientId = "cli-1", date = LocalDate.of(2026, 12, 20), status = "CANCELLED"),
            appointment("a3", clientId = "cli-2", date = LocalDate.of(2026, 12, 20), status = "CONFIRMED"),
        )
        val ignored = buildClientVisitSummary("cli-1", onlyCancelledAndOtherClient, now, zone)
        assertEquals("Novo cliente", ignored.text)
        assertFalse(ignored.hasUpcoming)
    }

    @Test
    fun `buildClientVisitSummary picks latest past and earliest upcoming confirmed appointments`() {
        val now = epochMs(LocalDate.of(2026, 12, 16), LocalTime.of(9, 10))
        val entries = listOf(
            appointment("old-1", date = LocalDate.of(2026, 10, 14)),
            appointment("old-2", date = LocalDate.of(2026, 11, 28)),
            appointment("old-cancelled", date = LocalDate.of(2026, 12, 10), status = "CANCELLED"),
            appointment("next-1", date = LocalDate.of(2026, 12, 20)),
            appointment("next-2", date = LocalDate.of(2026, 12, 28)),
            appointment("next-cancelled", date = LocalDate.of(2026, 12, 17), status = "CANCELLED"),
        )

        val both = buildClientVisitSummary("cli-1", entries, now, zone)
        assertEquals("Veio 28 nov · volta 20 dez", both.text)
        assertTrue(both.hasUpcoming)
        assertFalse(both.isTodayUpcoming)

        val onlyPast = buildClientVisitSummary("cli-1", entries.take(2), now, zone)
        assertEquals("Veio 28 nov", onlyPast.text)
        assertFalse(onlyPast.hasUpcoming)

        val onlyFuture = buildClientVisitSummary("cli-1", entries.subList(3, 5), now, zone)
        assertEquals("Volta 20 dez", onlyFuture.text)
        assertTrue(onlyFuture.hasUpcoming)
    }

    @Test
    fun `buildClientVisitSummary treats exact now as upcoming and one ms earlier as past`() {
        val nowDate = LocalDate.of(2026, 12, 16)
        val nowTime = LocalTime.of(9, 30)
        val now = epochMs(nowDate, nowTime)

        val atNow = AppointmentEntity("a1", "cli-1", "pro-1", "svc-1", now, now + 1_800_000L, "CONFIRMED")
        val exact = buildClientVisitSummary("cli-1", listOf(atNow), now, zone)
        assertEquals("Volta 16 dez", exact.text)
        assertTrue(exact.hasUpcoming)
        assertTrue(exact.isTodayUpcoming)

        val justBefore = AppointmentEntity("a2", "cli-1", "pro-1", "svc-1", now - 1L, now + 1_800_000L, "CONFIRMED")
        val past = buildClientVisitSummary("cli-1", listOf(justBefore), now, zone)
        assertEquals("Veio 16 dez", past.text)
        assertFalse(past.hasUpcoming)
        assertFalse(past.isTodayUpcoming)
    }

    @Test
    fun `buildClientVisitSummary respects business timezone across midnight`() {
        // 2026-11-29T02:30:00Z = 28/11 23:30 em America/Sao_Paulo, mas 29/11 02:30 em UTC.
        val latePast = AppointmentEntity(
            id = "late",
            clientId = "cli-1",
            professionalId = "pro-1",
            serviceId = "svc-1",
            startsAtEpochMs = Instant.parse("2026-11-29T02:30:00Z").toEpochMilli(),
            endsAtEpochMs = Instant.parse("2026-11-29T03:00:00Z").toEpochMilli(),
            status = "CONFIRMED",
        )
        val now = Instant.parse("2026-12-16T12:00:00Z").toEpochMilli()

        assertEquals("Veio 28 nov", buildClientVisitSummary("cli-1", listOf(latePast), now, zone).text)
        assertEquals("Veio 29 nov", buildClientVisitSummary("cli-1", listOf(latePast), now, ZoneId.of("UTC")).text)
    }

    @Test
    fun `buildClientVisitSummaries batches multiple clients and formats all twelve months without dots`() {
        val now = epochMs(LocalDate.of(2026, 12, 16), LocalTime.of(9, 10))
        val entries = listOf(
            appointment("a1", clientId = "c1", date = LocalDate.of(2026, 11, 28)),
            appointment("a2", clientId = "c2", date = LocalDate.of(2026, 12, 20)),
            appointment("a3", clientId = "c3", date = LocalDate.of(2026, 12, 3), status = "CANCELLED"),
        )

        val map = buildClientVisitSummaries(entries, now, zone)
        assertEquals("Veio 28 nov", map["c1"]?.text)
        assertEquals("Volta 20 dez", map["c2"]?.text)
        assertFalse(map.containsKey("c3"))

        val allMonths = (1..12).map { month -> formatShortDayMonth(LocalDate.of(2026, month, 5)) }
        assertEquals(
            listOf(
                "5 jan", "5 fev", "5 mar", "5 abr", "5 mai", "5 jun",
                "5 jul", "5 ago", "5 set", "5 out", "5 nov", "5 dez",
            ),
            allMonths,
        )
    }
}
