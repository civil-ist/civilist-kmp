package ist.civil.compose.repository

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.database.model.RoutineCheck
import ist.civil.compose.goals.CellDraft
import ist.civil.compose.goals.GoalDraft
import ist.civil.compose.goals.GoalView
import ist.civil.compose.goals.Ow64Chart
import kotlinx.coroutines.flow.Flow
import kotlinx.datetime.LocalDate

/** Everything about a profile's goals the screens show at once, opened. */
data class GoalBook(
    val ownerPubKey: HexKey?,
    val goals: List<Goal> = emptyList(),
    val pillars: List<GoalPillar> = emptyList(),
    val actions: List<GoalAction> = emptyList(),
    val checks: List<RoutineCheck> = emptyList(),
) {
    val focus: Goal? get() = goals.firstOrNull { it.isFocus && it.status == GoalStatus.ACTIVE }

    fun goal(goalId: String): Goal? = goals.firstOrNull { it.id == goalId }

    fun chart(goalId: String): Ow64Chart? = goal(goalId)?.let { goal ->
        Ow64Chart(goal, pillars.filter { it.goalId == goal.id }, actions)
    }

    /** The days [actionId] was ticked on. */
    fun tickedDays(actionId: String): Set<LocalDate> =
        checks.filter { it.actionId == actionId }.mapNotNull { runCatching { LocalDate.parse(it.day) }.getOrNull() }.toSet()
}

/** What clearing a cell would take with it, for D10's dialog. */
data class ClearImpact(val actions: Int, val ticks: Int)

/**
 * A profile's goals on its own device (docs/harada-method.md, Phase 2). Every write takes the owner
 * from the active identity, never from an argument a screen passes.
 */
interface GoalRepository {
    val ownerPubKey: HexKey?

    fun observeBook(): Flow<GoalBook>

    suspend fun book(): GoalBook

    /** Saves a new goal; the first active one is the focus. Returns its id. */
    suspend fun createGoal(draft: GoalDraft): String

    suspend fun editGoal(goalId: String, draft: GoalDraft): Boolean

    suspend fun makeFocus(goalId: String): Boolean

    suspend fun markAchieved(goalId: String): Boolean

    suspend fun archive(goalId: String): Boolean

    suspend fun restore(goalId: String): Boolean

    /** Deletes a goal with its pillars, actions and ticks, never the journal (D10). */
    suspend fun deleteGoal(goalId: String): Boolean

    /** Names the pillar at [position], making it if the slot is empty. Returns its id. */
    suspend fun setPillar(goalId: String, position: Int, title: String): String

    suspend fun clearPillar(goalId: String, position: Int): Boolean

    /** Swaps two pillar places around the goal; either may be empty. */
    suspend fun swapPillars(goalId: String, from: Int, to: Int)

    /** Writes the action at [position] in a pillar that exists. Returns its id. */
    suspend fun setAction(goalId: String, pillarPosition: Int, position: Int, draft: CellDraft): String

    suspend fun clearAction(goalId: String, pillarPosition: Int, position: Int): Boolean

    /** Swaps two action places in one pillar; either may be empty. */
    suspend fun swapActions(goalId: String, pillarPosition: Int, from: Int, to: Int)

    /** What clearing a pillar, or one action when [actionPosition] is given, would take. */
    suspend fun clearImpact(goalId: String, pillarPosition: Int, actionPosition: Int? = null): ClearImpact

    suspend fun setTaskDone(actionId: String, done: Boolean): Boolean

    /** Ticks or unticks a routine on [day]; a day after today is refused (D9). */
    suspend fun tick(actionId: String, day: LocalDate, checked: Boolean)

    fun observeJournal(): Flow<List<JournalEntry>>

    /** Writes the entry for [day]; a day after today is refused. */
    suspend fun putJournal(day: LocalDate, wentWell: String, toImprove: String, tomorrow: String)

    fun observeView(): Flow<GoalView>

    suspend fun setView(view: GoalView)

    /** Today, as the repository's clock and zone see it. */
    fun today(): LocalDate

    /** Today, now and again each time the date changes, so an open screen notices midnight. */
    fun observeToday(): Flow<LocalDate>
}
