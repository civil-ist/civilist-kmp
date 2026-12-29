package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.RoutineCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month

/** The month sheet's marks, rate and streak (Phase 5's model). */
class MonthSheetTest {
    private val today = LocalDate(2026, 12, 28)

    @Test
    fun `a tick, a blank, a dash and the days to come`() {
        val gym = Ow64Fixtures.karmaActions(kind = ActionKind.ROUTINE).take(1).map {
            it.copy(routineSince = "2026-12-07", weekdays = Weekdays.bit(DayOfWeek.MONDAY) or Weekdays.bit(DayOfWeek.WEDNESDAY))
        }
        val checks = listOf("2026-12-07", "2026-12-09", "2026-12-21", "2026-12-28").map { RoutineCheck("g1-k0", it, Ow64Fixtures.OWNER) }

        val sheet = MonthSheet.build(listOf(Ow64Fixtures.goal()), Ow64Fixtures.pillars(), gym, checks, 2026, Month.DECEMBER, today)

        assertEquals(31, sheet.days)
        val marks = sheet.rows.single().marks
        assertEquals(SheetMark.OFF, marks[0], "1 December: before it was a routine")
        assertEquals(SheetMark.TICK, marks[6], "Monday 7")
        assertEquals(SheetMark.OFF, marks[7], "Tuesday 8: not scheduled")
        assertEquals(SheetMark.BLANK, marks[13], "Monday 14: missed")
        assertEquals(SheetMark.TICK, marks[27], "Monday 28, today")
        assertEquals(SheetMark.FUTURE, marks[28])
        assertEquals(1, sheet.rows.single().streak, "today, and Wednesday 23 before it was missed")
        assertEquals(27, sheet.todayIndex, "the sheet opens on the 28th's column")
        assertEquals(null, MonthSheet.build(listOf(Ow64Fixtures.goal()), Ow64Fixtures.pillars(), gym, checks, 2026, Month.NOVEMBER, today).todayIndex)
        assertEquals(30, MonthSheet.build(listOf(Ow64Fixtures.goal()), Ow64Fixtures.pillars(), gym, checks, 2026, Month.DECEMBER, LocalDate(2026, 12, 31)).todayIndex)
    }

    @Test
    fun `months move back freely and forward only to this one`() {
        assertEquals(2026 to Month.NOVEMBER, MonthSheet.previous(2026, Month.DECEMBER))
        assertEquals(2025 to Month.DECEMBER, MonthSheet.previous(2026, Month.JANUARY))
        assertEquals(2026 to Month.DECEMBER, MonthSheet.next(2026, Month.NOVEMBER, today))
        assertNull(MonthSheet.next(2026, Month.DECEMBER, today))
        assertEquals(28, MonthSheet.daysIn(2026, Month.FEBRUARY))
        assertEquals(29, MonthSheet.daysIn(2028, Month.FEBRUARY))
    }
}
