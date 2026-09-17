package com.barberflow.app

import com.barberflow.app.data.WorkingHoursEntity
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ScheduleDraftTest {
    @Test fun expectedValidationHasSafeSpecificMessageForUi() {
        val failure = assertThrows(IllegalArgumentException::class.java) { ScheduleDraft(emptySet(),540,1080).windows("p") }
        assertEquals("ScheduleInputException",failure.javaClass.simpleName)
        assertEquals("Selecione ao menos um dia da semana.",failure.message)
        val blockFailure = assertThrows(IllegalArgumentException::class.java) { scheduleBlockRange(LocalDate.of(2026,9,17),ZoneId.of("America/Sao_Paulo"),false,1080,540) }
        assertEquals("ScheduleInputException",blockFailure.javaClass.simpleName)
        assertEquals("O fim do bloqueio deve ser depois do início.",blockFailure.message)
    }
    @Test fun multipleDaysAndLunchBecomeSeparateWindows() {
        val rows = ScheduleDraft(setOf(1, 5), 540, 1080, 720, 780).windows("p")
        assertEquals(listOf(1,1,5,5), rows.map { it.dayOfWeek })
        assertEquals(listOf(540 to 720,780 to 1080,540 to 720,780 to 1080), rows.map { it.startMinute to it.endMinute })
    }
    @Test fun invalidHoursAndLunchAreRejected() {
        listOf(ScheduleDraft(emptySet(),540,1080), ScheduleDraft(setOf(8),540,1080),
            ScheduleDraft(setOf(1),1080,540), ScheduleDraft(setOf(1),540,1080,540,780),
            ScheduleDraft(setOf(1),540,1080,780,720), ScheduleDraft(setOf(1),540,1080,720,null)
        ).forEach { assertThrows(IllegalArgumentException::class.java) { it.windows("p") } }
    }
    @Test fun overlapIsRejectedButAdjacentAndOtherProfessionalAreAllowed() {
        val draft = ScheduleDraft(setOf(1),540,720)
        draft.validateAgainst("p", listOf(WorkingHoursEntity("a","p",1,720,900),WorkingHoursEntity("b","q",1,540,720)))
        assertThrows(IllegalArgumentException::class.java) { draft.validateAgainst("p", listOf(WorkingHoursEntity("a","p",1,600,800))) }
    }
    @Test fun wholeDayUsesLocalMidnightAndNextDayAcrossDst() {
        val zone = ZoneId.of("America/New_York")
        val range = scheduleBlockRange(LocalDate.of(2026,3,8),zone,true,540,1080)
        assertEquals(23L*60*60*1000,range.second-range.first)
    }
    @Test fun partialBlockRejectsBackwardHours() {
        assertThrows(IllegalArgumentException::class.java) { scheduleBlockRange(LocalDate.of(2026,9,17),ZoneId.of("America/Sao_Paulo"),false,1080,540) }
    }
}
