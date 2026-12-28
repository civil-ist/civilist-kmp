package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.database.model.RoutineCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate

/** The check sheet for a day (Phase 5's model). */
class TodaySheetTest {
    private val monday = LocalDate(2026, 12, 28)

    private fun karma(kind: ActionKind = ActionKind.ROUTINE) =
        Ow64Fixtures.karmaActions(kind = kind).map { it.copy(routineSince = "2026-12-01", weekdays = Weekdays.EVERY_DAY) }

    @Test
    fun `routines due today across active goals, focus first, with their ticks`() {
        val focus = Ow64Fixtures.goal("g1")
        val other = Ow64Fixtures.goal("g2").copy(isFocus = false, position = -1)
        val pillars = Ow64Fixtures.pillars("g1") + Ow64Fixtures.pillars("g2")
        val actions = karma() + Ow64Fixtures.karmaActions("g2", ActionKind.ROUTINE).take(1)
            .map { it.copy(routineSince = "2026-12-01", weekdays = Weekdays.bit(DayOfWeek.MONDAY)) }
        val checks = listOf(RoutineCheck("g1-k1", monday.toString(), Ow64Fixtures.OWNER), RoutineCheck("g1-k2", "2026-12-27", Ow64Fixtures.OWNER))

        val sheet = TodaySheet.build(listOf(other, focus), pillars, actions, checks, monday)

        assertEquals(listOf("g1", "g2"), sheet.groups.map { it.goal.id })
        assertEquals(listOf(false, true, false, false), sheet.groups[0].routines.map { it.checked })
        assertEquals(5, sheet.total)
        assertEquals(1, sheet.done)
    }

    @Test
    fun `an archived goal and a routine not due today are left off`() {
        val archived = Ow64Fixtures.goal().copy(status = GoalStatus.ARCHIVED)
        assertEquals(0, TodaySheet.build(listOf(archived), Ow64Fixtures.pillars(), karma(), emptyList(), monday).total)

        val tuesdaysOnly = karma().map { it.copy(weekdays = Weekdays.bit(DayOfWeek.TUESDAY)) }
        assertEquals(0, TodaySheet.build(listOf(Ow64Fixtures.goal()), Ow64Fixtures.pillars(), tuesdaysOnly, emptyList(), monday).total)
    }

    @Test
    fun `tasks due today or overdue, and not done`() {
        val tasks = Ow64Fixtures.karmaActions(kind = ActionKind.TASK).mapIndexed { i, a ->
            when (i) {
                0 -> a.copy(dueOn = "2026-12-28")
                1 -> a.copy(dueOn = "2026-12-20")
                2 -> a.copy(dueOn = "2026-12-20", doneOn = "2026-12-21")
                else -> a.copy(dueOn = "2027-01-05")
            }
        }
        val sheet = TodaySheet.build(listOf(Ow64Fixtures.goal()), Ow64Fixtures.pillars(), tasks, emptyList(), monday)
        assertEquals(listOf("g1-k1", "g1-k0"), sheet.tasks.map { it.action.id })
        assertEquals(listOf(true, false), sheet.tasks.map { it.overdue })
    }
}
