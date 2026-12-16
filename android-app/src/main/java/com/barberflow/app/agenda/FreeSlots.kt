package com.barberflow.app.agenda

import com.barberflow.app.data.AppointmentEntity
import com.barberflow.app.data.TimeBlockEntity
import com.barberflow.app.data.WorkingHoursEntity
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId


/**
 * Calcula todos os horários de início livres de [professionalId] na data [date] (no fuso [zone])
 * para um serviço de duração [durationMs], sem depender de DAO, relógio do sistema ou Compose.
 *
 * Regras aplicadas (espelhando `BookingStore` e `PersistentConversationCoordinator`):
 * - Considera apenas janelas de [workingHours] de [professionalId] cujo `dayOfWeek` coincide com
 *   `date.dayOfWeek.value` (ISO: 1=segunda .. 7=domingo).
 * - Em cada janela `[from, until]`, percorre candidatos a partir de `from` em passos de [durationMs]
 *   enquanto o atendimento couber inteiro na janela (`start + durationMs <= until`).
 * - Exige horário estritamente futuro (`start > nowEpochMs`).
 * - Exclui horários locais ambíguos ou inexistentes em transições de horário de verão
 *   (`zone.rules.getValidOffsets(local).size != 1`), espelhando `slot()` do coordenador.
 * - Exclui qualquer intervalo `[start, start + durationMs)` que sobreponha um bloqueio/folga
 *   ([TimeBlockEntity]) do mesmo profissional (`startsAtEpochMs < end && endsAtEpochMs > start`).
 * - Exclui qualquer intervalo que sobreponha um agendamento `CONFIRMED` ([AppointmentEntity]) do
 *   mesmo profissional (`startsAtEpochMs < end && endsAtEpochMs > start`). Agendamentos com outro
 *   status (ex.: `CANCELLED`) não ocupam; intervalos apenas adjacentes não conflitam.
 * - Devolve a lista ordenada cronologicamente e sem duplicatas (sem truncar a quantidade).
 */
fun freeSlots(
    date: LocalDate,
    durationMs: Long,
    nowEpochMs: Long,
    zone: ZoneId,
    workingHours: List<WorkingHoursEntity>,
    blocks: List<TimeBlockEntity>,
    appointments: List<AppointmentEntity>,
    professionalId: String,
): List<LocalTime> {
    if (durationMs <= 0L || professionalId.isBlank()) return emptyList()

    val dayOfWeek = date.dayOfWeek.value
    val dayWindows = workingHours.filter {
        it.professionalId == professionalId && it.dayOfWeek == dayOfWeek
    }
    if (dayWindows.isEmpty()) return emptyList()

    val professionalBlocks = blocks.filter { it.professionalId == professionalId }
    val confirmedAppointments = appointments.filter {
        it.professionalId == professionalId && it.status == STATUS_CONFIRMED
    }

    val starts = sortedSetOf<Long>()
    for (hours in dayWindows) {
        var start = date.atStartOfDay()
            .plusMinutes(hours.startMinute.toLong())
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
        val until = date.atStartOfDay()
            .plusMinutes(hours.endMinute.toLong())
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
        while (until - start >= durationMs) {
            val end = start + durationMs
            if (start > nowEpochMs && isSlotFree(start, end, professionalBlocks, confirmedAppointments)) {
                val local = Instant.ofEpochMilli(start).atZone(zone).toLocalDateTime()
                if (local.toLocalDate() == date && zone.rules.getValidOffsets(local).size == 1) {
                    starts.add(start)
                }
            }
            start = end
        }
    }

    return starts
        .map { Instant.ofEpochMilli(it).atZone(zone).toLocalTime() }
        .distinct()
}

private fun isSlotFree(
    startEpochMs: Long,
    endEpochMs: Long,
    professionalBlocks: List<TimeBlockEntity>,
    confirmedAppointments: List<AppointmentEntity>,
): Boolean {
    val blocked = professionalBlocks.any { block ->
        block.startsAtEpochMs < endEpochMs && block.endsAtEpochMs > startEpochMs
    }
    if (blocked) return false
    return confirmedAppointments.none { appointment ->
        appointment.startsAtEpochMs < endEpochMs && appointment.endsAtEpochMs > startEpochMs
    }
}
