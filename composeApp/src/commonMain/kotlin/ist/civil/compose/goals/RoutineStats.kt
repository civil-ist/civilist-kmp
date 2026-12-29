package ist.civil.compose.goals

import ist.civil.compose.database.model.GoalAction
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

/** Ticks on scheduled days over scheduled days, in a window. */
data class Rate(val done: Int, val scheduled: Int) {
    /** 0..100, or null when nothing was scheduled. */
    val percent: Int? get() = if (scheduled == 0) null else (done * 100) / scheduled
}

/**
 * A routine's rate and streak (docs/harada-method.md, D12), worked out each time from its ticks and
 * never stored: a stored figure goes stale the moment a past day is ticked.
 */
object RoutineStats {
    const val WEEK = 7
    const val MONTH = 30

    /** The rate over the [window] days ending [today], never counting a day before it was a routine. */
    fun rate(action: GoalAction, ticked: Set<LocalDate>, today: LocalDate, window: Int): Rate {
        var done = 0
        var scheduled = 0
        for (back in 0 until window) {
            val day = today.minus(DatePeriod(days = back))
            if (!RoutineSchedule.isDue(action, day)) continue
            scheduled++
            if (day in ticked) done++
        }
        return Rate(done, scheduled)
    }

    /**
     * Consecutive scheduled days ticked, ending at the latest scheduled day: today if it is ticked,
     * otherwise the scheduled day before it, because today is not over yet.
     */
    fun streak(action: GoalAction, ticked: Set<LocalDate>, today: LocalDate): Int {
        val earliest = RoutineSchedule.since(action) ?: ticked.minOrNull() ?: return 0
        var streak = 0
        var day = today
        while (day >= earliest) {
            if (RoutineSchedule.isDue(action, day)) {
                if (day in ticked) {
                    streak++
                } else if (day != today) {
                    break
                }
            }
            day = day.minus(DatePeriod(days = 1))
        }
        return streak
    }
}
