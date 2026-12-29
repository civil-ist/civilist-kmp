package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.GoalAction
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate

/** D8's schedules and D12's rate and streak. */
class RoutineStatsTest {
    private val mwf = Weekdays.bit(DayOfWeek.MONDAY) or Weekdays.bit(DayOfWeek.WEDNESDAY) or Weekdays.bit(DayOfWeek.FRIDAY)

    private fun routine(weekdays: Int = Weekdays.EVERY_DAY, since: String = "2026-11-01") = GoalAction(
        id = "r", ownerPubKey = Ow64Fixtures.OWNER, pillarId = "p", position = 0, title = "Stretch",
        kind = ActionKind.ROUTINE, weekdays = weekdays, routineSince = since,
    )

    private fun d(day: String) = LocalDate.parse(day)

    @Test
    fun `a weekday routine is due on its days only, and never before it was one`() {
        val gym = routine(mwf, since = "2026-12-07")
        assertTrue(RoutineSchedule.isDue(gym, d("2026-12-07"))) // Monday
        assertFalse(RoutineSchedule.isDue(gym, d("2026-12-08"))) // Tuesday
        assertTrue(RoutineSchedule.isDue(gym, d("2026-12-09"))) // Wednesday
        assertFalse(RoutineSchedule.isDue(gym, d("2026-11-30")), "due before it became a routine")
        assertFalse(RoutineSchedule.isDue(gym.copy(kind = ActionKind.IDEA), d("2026-12-07")))
    }

    @Test
    fun `Mon Wed Fri over two weeks with one miss`() {
        val gym = routine(mwf, since = "2026-12-07")
        // Mon 7 .. Fri 18 December: six scheduled days; Wednesday 16 missed.
        val ticked = setOf("2026-12-07", "2026-12-09", "2026-12-11", "2026-12-14", "2026-12-18").map(::d).toSet()
        val rate = RoutineStats.rate(gym, ticked, today = d("2026-12-18"), window = 14)
        assertEquals(Rate(done = 5, scheduled = 6), rate)
        assertEquals(83, rate.percent)
        assertEquals(1, RoutineStats.streak(gym, ticked, today = d("2026-12-18")))
    }

    @Test
    fun `a streak ending yesterday counts, one ending the day before does not`() {
        val daily = routine()
        val toYesterday = setOf("2026-12-25", "2026-12-26", "2026-12-27").map(::d).toSet()
        assertEquals(3, RoutineStats.streak(daily, toYesterday, today = d("2026-12-28")))
        assertEquals(4, RoutineStats.streak(daily, toYesterday + d("2026-12-28"), today = d("2026-12-28")))
        val toDayBefore = setOf("2026-12-24", "2026-12-25", "2026-12-26").map(::d).toSet()
        assertEquals(0, RoutineStats.streak(daily, toDayBefore, today = d("2026-12-28")))
    }

    @Test
    fun `a weekday streak skips the days off`() {
        val gym = routine(mwf, since = "2026-12-07")
        // Fri 25, Wed 23, Mon 21 ticked; today Sunday 27, Saturday not scheduled.
        val ticked = setOf("2026-12-21", "2026-12-23", "2026-12-25").map(::d).toSet()
        assertEquals(3, RoutineStats.streak(gym, ticked, today = d("2026-12-27")))
    }

    @Test
    fun `a routine made on day 10 is not missed on day 3`() {
        val late = routine(since = "2026-12-10")
        val rate = RoutineStats.rate(late, setOf(d("2026-12-10"), d("2026-12-11")), today = d("2026-12-11"), window = 30)
        assertEquals(Rate(2, 2), rate)
    }

    @Test
    fun `nothing scheduled has no percent`() {
        assertEquals(null, Rate(0, 0).percent)
    }
}
