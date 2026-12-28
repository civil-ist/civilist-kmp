package ist.civil.compose.ui.view.model

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.goals.CellDraft
import ist.civil.compose.goals.GoalLimits
import ist.civil.compose.goals.GoalView
import ist.civil.compose.goals.Ow64Chart
import ist.civil.compose.goals.Weekdays
import ist.civil.compose.repository.ClearImpact
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.view.state.GoalCard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** A cell of the chart the person is editing. */
sealed interface CellTarget {
    data class Pillar(val position: Int) : CellTarget
    data class Action(val pillarPosition: Int, val position: Int) : CellTarget
}

data class GoalUIState(
    val loading: Boolean = true,
    val missing: Boolean = false,
    val chart: Ow64Chart? = null,
    val card: GoalCard? = null,
    /** The pillar the person is in: the block zoomed to in the grid. Null for the centre block. */
    val pillar: Int? = null,
    /** All 81 cells rather than one block. */
    val wholeGrid: Boolean = false,
    /** Routines across this goal, for D13's hint. */
    val routines: Int = 0,
    /** Grid or list, remembered for the profile (D17, D18). */
    val view: GoalView = GoalView.GRID,
    /** The list's open pillars, kept while the page is and never stored (D19). */
    val openPillars: Set<Int> = emptySet(),
) {
    val showsRoutineHint: Boolean get() = routines > GoalLimits.ROUTINE_HINT

    /**
     * Whether back has somewhere to step out to before it leaves the page: a zoomed block or the
     * whole grid. The list has neither, so there back always leaves.
     */
    val backStepsOut: Boolean get() = view == GoalView.GRID && (wholeGrid || pillar != null)
}

/**
 * One goal's chart (docs/harada-method.md, Phases 4a and 4b): grid or list, which block the grid is
 * zoomed to and which pillars the list has open, and the edits the cell sheet makes, the same from
 * either view. The place the person is in survives a configuration change, and follows the toggle:
 * the block zoomed to is the pillar opened, and the other way round.
 */
class GoalViewModel(
    private val repository: GoalRepository,
    private val goalId: String,
    private val saved: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val _state = MutableStateFlow(
        GoalUIState(
            pillar = saved.get<Int>(KEY_PILLAR)?.takeIf { it >= 0 },
            wholeGrid = saved.get<Boolean>(KEY_WHOLE) ?: false,
            openPillars = saved.get<IntArray>(KEY_OPEN)?.toSet() ?: emptySet(),
        ),
    )
    val state: StateFlow<GoalUIState> = _state.asStateFlow()

    private var watching: Job? = null
    private var watchingView: Job? = null

    fun initiate() {
        watchingView?.cancel()
        watchingView = viewModelScope.launch {
            repository.observeView().catch { }.collect { view -> _state.update { it.copy(view = view) } }
        }
        watching?.cancel()
        watching = viewModelScope.launch {
            repository.observeBook()
                .catch { _state.update { s -> s.copy(loading = false, missing = true) } }
                .collect { book ->
                    val chart = book.chart(goalId)
                    _state.update { s ->
                        if (chart == null) {
                            s.copy(loading = false, missing = true, chart = null, card = null)
                        } else {
                            s.copy(
                                loading = false,
                                missing = false,
                                chart = chart,
                                card = GoalsViewModel.card(book, goalId, repository.today()),
                                routines = chart.allActions().count { it.kind == ActionKind.ROUTINE },
                            )
                        }
                    }
                }
        }
    }

    fun today(): LocalDate = repository.today()

    /** Zooms the grid to [pillar]'s block, or to the centre when null. */
    fun goTo(pillar: Int?) {
        saved[KEY_PILLAR] = pillar ?: -1
        saved[KEY_WHOLE] = false
        _state.update { it.copy(pillar = pillar, wholeGrid = false) }
    }

    fun showWholeGrid(whole: Boolean) {
        saved[KEY_WHOLE] = whole
        _state.update { it.copy(wholeGrid = whole) }
    }

    /**
     * Shows the chart as [view], keeping the place: the grid zooms to the pillar the list was in, and
     * the list opens the pillar the grid was zoomed to.
     */
    fun setView(view: GoalView) {
        val current = _state.value
        if (view == GoalView.LIST) current.pillar?.let { p -> setOpen(current.openPillars + p) }
        _state.update { it.copy(view = view, wholeGrid = false) }
        saved[KEY_WHOLE] = false
        viewModelScope.launch { attempt { repository.setView(view) } }
    }

    /** Opens or closes [pillar] in the list; the pillar opened last is the place the grid zooms to. */
    fun togglePillar(pillar: Int) {
        val open = _state.value.openPillars
        if (pillar in open) {
            setOpen(open - pillar)
            if (_state.value.pillar == pillar) setPlace(null)
        } else {
            setOpen(open + pillar)
            setPlace(pillar)
        }
    }

    fun expandAll() = setOpen(ist.civil.compose.goals.Ow64Grid.POSITIONS.toSet())

    fun collapseAll() {
        setOpen(emptySet())
        setPlace(null)
    }

    private fun setOpen(open: Set<Int>) {
        saved[KEY_OPEN] = open.sorted().toIntArray()
        _state.update { it.copy(openPillars = open) }
    }

    private fun setPlace(pillar: Int?) {
        saved[KEY_PILLAR] = pillar ?: -1
        _state.update { it.copy(pillar = pillar) }
    }

    /** Back steps out of a block or the whole grid before it leaves the page; true when it did. */
    fun stepOut(): Boolean {
        val s = _state.value
        if (!s.backStepsOut) return false
        return when {
            s.wholeGrid -> { showWholeGrid(false); true }
            s.pillar != null -> { goTo(null); true }
            else -> false
        }
    }

    /** What the sheet starts with for [target]. */
    fun draftFor(target: CellTarget): CellDraft {
        val chart = _state.value.chart ?: return CellDraft()
        return when (target) {
            is CellTarget.Pillar -> CellDraft(text = chart.pillarAt(target.position)?.title.orEmpty())
            is CellTarget.Action -> chart.actionAt(target.pillarPosition, target.position)?.let { a ->
                CellDraft(
                    text = a.title,
                    kind = a.kind,
                    dueOn = a.dueOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                    weekdays = a.weekdays ?: Weekdays.EVERY_DAY,
                )
            } ?: CellDraft()
        }
    }

    fun isFilled(target: CellTarget): Boolean {
        val chart = _state.value.chart ?: return false
        return when (target) {
            is CellTarget.Pillar -> chart.pillarAt(target.position) != null
            is CellTarget.Action -> chart.actionAt(target.pillarPosition, target.position) != null
        }
    }

    /** Saves the sheet; [onDone] hears whether it was written. */
    fun save(target: CellTarget, draft: CellDraft, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = attempt {
                when (target) {
                    is CellTarget.Pillar -> repository.setPillar(goalId, target.position, draft.text)
                    is CellTarget.Action -> repository.setAction(goalId, target.pillarPosition, target.position, draft)
                }
            } != null
            onDone(ok)
        }
    }

    /**
     * What clearing [target] would take, for D10's dialog; null when it could not be counted, so the
     * dialog never understates what a clear would delete.
     */
    suspend fun clearImpact(target: CellTarget): ClearImpact? = attempt {
        when (target) {
            is CellTarget.Pillar -> repository.clearImpact(goalId, target.position)
            is CellTarget.Action -> repository.clearImpact(goalId, target.pillarPosition, target.position)
        }
    }

    fun clear(target: CellTarget, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = attempt {
                when (target) {
                    is CellTarget.Pillar -> repository.clearPillar(goalId, target.position)
                    is CellTarget.Action -> repository.clearAction(goalId, target.pillarPosition, target.position)
                }
            } ?: false
            onDone(ok)
        }
    }

    /** Swaps [target] with the place [to] beside it: another pillar place, or another action place in its pillar. */
    fun move(target: CellTarget, to: Int, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = attempt {
                when (target) {
                    is CellTarget.Pillar -> repository.swapPillars(goalId, target.position, to)
                    is CellTarget.Action -> repository.swapActions(goalId, target.pillarPosition, target.position, to)
                }
            } != null
            if (ok && target is CellTarget.Pillar) {
                val s = _state.value
                if (s.pillar == target.position) setPlace(to)
                // An open pillar stays open where it went; one opened there moves back.
                val open = s.openPillars
                val next = open.map { p -> if (p == target.position) to else if (p == to) target.position else p }.toSet()
                if (next != open) setOpen(next)
            }
            onDone(ok)
        }
    }

    fun setTaskDone(actionId: String, done: Boolean, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch { onDone(attempt { repository.setTaskDone(actionId, done) } == true) }
    }

    private fun launchWrite(block: suspend () -> Unit) {
        viewModelScope.launch { attempt { block() } }
    }

    /** [block]'s result, or null if it failed. Cancellation is never mistaken for a failure. */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    fun makeFocus() = launchWrite { repository.makeFocus(goalId) }

    fun markAchieved() = launchWrite { repository.markAchieved(goalId) }

    fun archive() = launchWrite { repository.archive(goalId) }

    fun restore() = launchWrite { repository.restore(goalId) }

    /** Deletes the goal; [onDone] runs only once it is gone. */
    fun delete(onDone: () -> Unit) = viewModelScope.launch {
        if (attempt { repository.deleteGoal(goalId) } == true) onDone()
    }

    companion object {
        private const val KEY_PILLAR = "goal.pillar"
        private const val KEY_WHOLE = "goal.whole"
        private const val KEY_OPEN = "goal.open"

        fun factory(repository: GoalRepository, goalId: String): ViewModelProvider.Factory = viewModelFactory {
            initializer { GoalViewModel(repository, goalId, createSavedStateHandle()) }
        }
    }
}
