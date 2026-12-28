package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import kotlinx.datetime.LocalDate

/** The limits of D15, enforced by the drafts and not the schema. */
object GoalLimits {
    const val TITLE = 120
    const val TEXT = 2000
    const val CELL = 80
    /** Past this many routines the grid shows D13's hint. */
    const val ROUTINE_HINT = 10
}

/** What can be wrong with a draft, for the form to say. */
enum class DraftProblem { TITLE_MISSING, TITLE_TOO_LONG, TEXT_TOO_LONG, NO_WEEKDAYS }

/** What the goal form holds (docs/harada-method.md, *Adding a goal*). Only the title is required. */
data class GoalDraft(
    val title: String = "",
    val why: String = "",
    val measure: String = "",
    val serves: String = "",
    val obstacles: String = "",
    val targetDate: LocalDate? = null,
) {
    fun problems(): Set<DraftProblem> = buildSet {
        if (title.isBlank()) add(DraftProblem.TITLE_MISSING)
        if (title.trim().length > GoalLimits.TITLE) add(DraftProblem.TITLE_TOO_LONG)
        if (listOf(why, measure, serves, obstacles).any { it.trim().length > GoalLimits.TEXT }) add(DraftProblem.TEXT_TOO_LONG)
    }

    val canSave: Boolean get() = problems().isEmpty()

    /** A target date in the past is allowed -- a goal can be late -- and the screen says so. */
    fun isOverdue(today: LocalDate): Boolean = targetDate != null && targetDate < today

    companion object {
        fun blankToNull(text: String): String? = text.trim().ifEmpty { null }
    }
}

/** What the cell sheet holds: a pillar's or action's text, and for an action its kind (D7, D8). */
data class CellDraft(
    val text: String = "",
    val kind: ActionKind = ActionKind.IDEA,
    val dueOn: LocalDate? = null,
    val weekdays: Int = Weekdays.EVERY_DAY,
) {
    fun problems(): Set<DraftProblem> = buildSet {
        if (text.isBlank()) add(DraftProblem.TITLE_MISSING)
        if (text.trim().length > GoalLimits.CELL) add(DraftProblem.TITLE_TOO_LONG)
        if (kind == ActionKind.ROUTINE && weekdays and Weekdays.EVERY_DAY == 0) add(DraftProblem.NO_WEEKDAYS)
    }

    val canSave: Boolean get() = problems().isEmpty()
}
