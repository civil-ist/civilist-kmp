package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.database.model.RoutineCheck
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.Month
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** One day of one routine on the month sheet. */
enum class SheetMark {
    /** Scheduled and ticked. */
    TICK,
    /** Scheduled, today or before, and not ticked. */
    BLANK,
    /** Not scheduled that day, or before it was a routine: a dash. */
    OFF,
    /** Not yet come. */
    FUTURE,
}

data class MonthRow(
    val goal: Goal,
    val pillar: GoalPillar,
    val action: GoalAction,
    /** One per day of the month, the 1st first. */
    val marks: List<SheetMark>,
    val rate: Rate,
    val streak: Int,
)

/**
 * The month sheet (docs/harada-method.md, Phase 5): one row per routine of an active goal, focus
 * first, one column per day, and each row's 30-day rate and current streak (D12).
 */
data class MonthSheet(
    val year: Int,
    val month: Month,
    val days: Int,
    val rows: List<MonthRow>,
    /** Today's column, 0-based, when today falls in this month; null for any other month. */
    val todayIndex: Int? = null,
) {
    companion object {
        fun daysIn(year: Int, month: Month): Int {
            val first = LocalDate(year, month, 1)
            return (first.plus(DatePeriod(months = 1)).minus(DatePeriod(days = 1))).day
        }

        fun build(
            goals: List<Goal>,
            pillars: List<GoalPillar>,
            actions: List<GoalAction>,
            checks: List<RoutineCheck>,
            year: Int,
            month: Month,
            today: LocalDate,
        ): MonthSheet {
            val days = daysIn(year, month)
            val ticks = checks.groupBy({ it.actionId }, { it.day }).mapValues { (_, d) -> d.mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet() }
            val active = goals.filter { it.status == GoalStatus.ACTIVE }.sortedWith(compareBy({ !it.isFocus }, { it.position }, { it.createdAt }))
            val rows = active.flatMap { goal ->
                val chart = Ow64Chart(goal, pillars.filter { it.goalId == goal.id }, actions)
                Ow64Grid.POSITIONS.flatMap { p ->
                    val pillar = chart.pillarAt(p) ?: return@flatMap emptyList()
                    chart.actionsOf(p).filterNotNull().filter { it.kind == ActionKind.ROUTINE }.map { action ->
                        val ticked = ticks[action.id].orEmpty()
                        MonthRow(
                            goal = goal,
                            pillar = pillar,
                            action = action,
                            marks = (1..days).map { d ->
                                val day = LocalDate(year, month, d)
                                when {
                                    day > today -> SheetMark.FUTURE
                                    !RoutineSchedule.isDue(action, day) -> SheetMark.OFF
                                    day in ticked -> SheetMark.TICK
                                    else -> SheetMark.BLANK
                                }
                            },
                            rate = RoutineStats.rate(action, ticked, today, RoutineStats.MONTH),
                            streak = RoutineStats.streak(action, ticked, today),
                        )
                    }
                }
            }
            val todayIndex = if (today.year == year && today.month == month) today.day - 1 else null
            return MonthSheet(year, month, days, rows, todayIndex)
        }

        /** The month before [year]-[month]. */
        fun previous(year: Int, month: Month): Pair<Int, Month> =
            LocalDate(year, month, 1).minus(DatePeriod(months = 1)).let { it.year to it.month }

        /** The month after, or null when that would be after [today]'s month. */
        fun next(year: Int, month: Month, today: LocalDate): Pair<Int, Month>? {
            val next = LocalDate(year, month, 1).plus(DatePeriod(months = 1))
            return if (next > today) null else next.year to next.month
        }
    }
}
