package ist.civil.compose.ui.view.state

import ist.civil.compose.database.model.Goal
import ist.civil.compose.goals.Completeness
import ist.civil.compose.goals.Rate
import kotlinx.datetime.LocalDate

/** One goal in the list: how much of its chart is filled, and how its routines went this week. */
data class GoalCard(
    val goal: Goal,
    val completeness: Completeness,
    val weekRate: Rate,
    val targetDate: LocalDate?,
    /** Days from today to the target date; negative when overdue. */
    val daysLeft: Int?,
) {
    val overdue: Boolean get() = daysLeft != null && daysLeft < 0
}

/** A person's goals (docs/harada-method.md, *What a person sees*). */
sealed interface GoalsUIState {
    data object Loading : GoalsUIState

    data class Error(val cause: String?) : GoalsUIState

    data class Loaded(
        val focus: GoalCard?,
        val active: List<GoalCard>,
        val achieved: List<GoalCard>,
        val archived: List<GoalCard>,
        /** Routines due today, and how many are ticked (Phase 5). */
        val todayDone: Int,
        val todayTotal: Int,
        val journalWritten: Boolean,
    ) : GoalsUIState {
        val isEmpty: Boolean get() = focus == null && active.isEmpty() && achieved.isEmpty() && archived.isEmpty()
    }
}
