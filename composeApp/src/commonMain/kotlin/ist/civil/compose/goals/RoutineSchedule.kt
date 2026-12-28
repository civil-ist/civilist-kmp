package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.GoalAction
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber

/** A routine's days as a 7-bit mask, Monday the lowest bit (docs/harada-method.md, D8). */
object Weekdays {
    const val EVERY_DAY: Int = 0b1111111

    fun bit(day: DayOfWeek): Int = 1 shl (day.isoDayNumber - 1)

    fun includes(mask: Int, day: DayOfWeek): Boolean = mask and bit(day) != 0

    fun toggle(mask: Int, day: DayOfWeek): Int = mask xor bit(day)

    /** Monday to Sunday, the order the chips are shown in. */
    val WEEK: List<DayOfWeek> = DayOfWeek.entries.sortedBy { it.isoDayNumber }
}

object RoutineSchedule {
    /** The day [action] became a routine, or null if it is not one. */
    fun since(action: GoalAction): LocalDate? =
        action.routineSince?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    /** Whether [action] is a routine scheduled on [day], and was one by then. */
    fun isDue(action: GoalAction, day: LocalDate): Boolean {
        if (action.kind != ActionKind.ROUTINE) return false
        val since = since(action)
        if (since != null && day < since) return false
        return Weekdays.includes(action.weekdays ?: Weekdays.EVERY_DAY, day.dayOfWeek)
    }
}
