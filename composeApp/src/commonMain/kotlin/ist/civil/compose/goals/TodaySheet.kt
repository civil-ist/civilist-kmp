package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.database.model.RoutineCheck
import kotlinx.datetime.LocalDate

data class SheetRoutine(val action: GoalAction, val pillar: GoalPillar, val checked: Boolean)

data class SheetGroup(val goal: Goal, val routines: List<SheetRoutine>)

data class SheetTask(val goal: Goal, val action: GoalAction, val dueOn: LocalDate, val overdue: Boolean)

/**
 * The routine check sheet for one day (docs/harada-method.md, Phase 5): the routines due that day
 * across every active goal, the focus goal first, each with its tick; and the tasks due on or before
 * it that are not done.
 */
data class TodaySheet(val day: LocalDate, val groups: List<SheetGroup>, val tasks: List<SheetTask>) {
    val total: Int get() = groups.sumOf { it.routines.size }
    val done: Int get() = groups.sumOf { g -> g.routines.count { it.checked } }

    companion object {
        fun build(
            goals: List<Goal>,
            pillars: List<GoalPillar>,
            actions: List<GoalAction>,
            checks: List<RoutineCheck>,
            day: LocalDate,
        ): TodaySheet {
            val active = goals.filter { it.status == GoalStatus.ACTIVE }
                .sortedWith(compareBy({ !it.isFocus }, { it.position }, { it.createdAt }))
            val ticked = checks.filter { it.day == day.toString() }.map { it.actionId }.toSet()
            val groups = mutableListOf<SheetGroup>()
            val tasks = mutableListOf<SheetTask>()
            for (goal in active) {
                val chart = Ow64Chart(goal, pillars.filter { it.goalId == goal.id }, actions)
                val routines = Ow64Grid.POSITIONS.flatMap { p ->
                    val pillar = chart.pillarAt(p) ?: return@flatMap emptyList()
                    chart.actionsOf(p).filterNotNull()
                        .filter { RoutineSchedule.isDue(it, day) }
                        .map { SheetRoutine(it, pillar, it.id in ticked) }
                }
                if (routines.isNotEmpty()) groups += SheetGroup(goal, routines)
                chart.allActions()
                    .filter { it.kind == ActionKind.TASK && it.doneOn == null }
                    .forEach { action ->
                        val due = action.dueOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return@forEach
                        if (due <= day) tasks += SheetTask(goal, action, due, overdue = due < day)
                    }
            }
            return TodaySheet(day, groups, tasks.sortedBy { it.dueOn })
        }
    }
}
