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
import ist.civil.compose.goals.Ow64Chart
import ist.civil.compose.goals.Weekdays
import ist.civil.compose.repository.ClearImpact
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.view.state.GoalCard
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
) {
    val showsRoutineHint: Boolean get() = routines > GoalLimits.ROUTINE_HINT
}

/**
 * One goal's chart (docs/harada-method.md, Phase 4a): which block the grid is zoomed to, and the
 * edits the cell sheet makes. The place the person is in survives a configuration change.
 */
class GoalViewModel(
    private val repository: GoalRepository,
    private val goalId: String,
    private val saved: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {
    private val _state = MutableStateFlow(
        GoalUIState(pillar = saved.get<Int>(KEY_PILLAR)?.takeIf { it >= 0 }, wholeGrid = saved.get<Boolean>(KEY_WHOLE) ?: false),
    )
    val state: StateFlow<GoalUIState> = _state.asStateFlow()

    private var watching: Job? = null

    fun initiate() {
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

    /** Back steps out of a block or the whole grid before it leaves the page; true when it did. */
    fun stepOut(): Boolean {
        val s = _state.value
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
            val ok = runCatching {
                when (target) {
                    is CellTarget.Pillar -> repository.setPillar(goalId, target.position, draft.text)
                    is CellTarget.Action -> repository.setAction(goalId, target.pillarPosition, target.position, draft)
                }
            }.isSuccess
            onDone(ok)
        }
    }

    /** What clearing [target] would take, for D10's dialog. */
    suspend fun clearImpact(target: CellTarget): ClearImpact = runCatching {
        when (target) {
            is CellTarget.Pillar -> repository.clearImpact(goalId, target.position)
            is CellTarget.Action -> repository.clearImpact(goalId, target.pillarPosition, target.position)
        }
    }.getOrDefault(ClearImpact(0, 0))

    fun clear(target: CellTarget, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = runCatching {
                when (target) {
                    is CellTarget.Pillar -> repository.clearPillar(goalId, target.position)
                    is CellTarget.Action -> repository.clearAction(goalId, target.pillarPosition, target.position)
                }
            }.getOrDefault(false)
            onDone(ok)
        }
    }

    /** Swaps [target] with the place [to] beside it: another pillar place, or another action place in its pillar. */
    fun move(target: CellTarget, to: Int, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val ok = runCatching {
                when (target) {
                    is CellTarget.Pillar -> repository.swapPillars(goalId, target.position, to)
                    is CellTarget.Action -> repository.swapActions(goalId, target.pillarPosition, target.position, to)
                }
            }.isSuccess
            if (ok && target is CellTarget.Pillar && _state.value.pillar == target.position) goTo(to)
            onDone(ok)
        }
    }

    fun setTaskDone(actionId: String, done: Boolean) {
        viewModelScope.launch { runCatching { repository.setTaskDone(actionId, done) } }
    }

    private fun launchWrite(block: suspend () -> Unit) {
        viewModelScope.launch { runCatching { block() } }
    }

    fun makeFocus() = launchWrite { repository.makeFocus(goalId) }

    fun markAchieved() = launchWrite { repository.markAchieved(goalId) }

    fun archive() = launchWrite { repository.archive(goalId) }

    fun restore() = launchWrite { repository.restore(goalId) }

    fun delete(onDone: () -> Unit) = viewModelScope.launch {
        runCatching { repository.deleteGoal(goalId) }
        onDone()
    }

    companion object {
        private const val KEY_PILLAR = "goal.pillar"
        private const val KEY_WHOLE = "goal.whole"

        fun factory(repository: GoalRepository, goalId: String): ViewModelProvider.Factory = viewModelFactory {
            initializer { GoalViewModel(repository, goalId, createSavedStateHandle()) }
        }
    }
}
