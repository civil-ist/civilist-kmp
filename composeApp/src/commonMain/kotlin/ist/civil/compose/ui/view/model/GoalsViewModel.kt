package ist.civil.compose.ui.view.model

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.goals.Ow64Grid
import ist.civil.compose.goals.Rate
import ist.civil.compose.goals.RoutineStats
import ist.civil.compose.goals.TodaySheet
import ist.civil.compose.repository.GoalBook
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.view.state.GoalCard
import ist.civil.compose.ui.view.state.GoalsUIState
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** A person's goals, watched for as long as the screen lives (docs/harada-method.md, Phase 3). */
class GoalsViewModel(private val repository: GoalRepository) : ViewModel() {
    private val _state = MutableStateFlow<GoalsUIState>(GoalsUIState.Loading)
    val state: StateFlow<GoalsUIState> = _state.asStateFlow()

    private var watching: Job? = null

    fun initiate() {
        watching?.cancel()
        _state.value = GoalsUIState.Loading
        watching = viewModelScope.launch {
            combine(repository.observeBook(), repository.observeJournal()) { book, journal ->
                val today = repository.today()
                build(book, today, journalWritten = journal.any { it.day == today.toString() })
            }
                .catch { _state.value = GoalsUIState.Error(it.message) }
                .collect { _state.value = it }
        }
    }

    fun reload() = initiate()

    private fun launchWrite(block: suspend () -> Unit) {
        viewModelScope.launch { runCatching { block() } }
    }

    fun makeFocus(goalId: String) = launchWrite { repository.makeFocus(goalId) }

    fun markAchieved(goalId: String) = launchWrite { repository.markAchieved(goalId) }

    fun archive(goalId: String) = launchWrite { repository.archive(goalId) }

    fun restore(goalId: String) = launchWrite { repository.restore(goalId) }

    fun delete(goalId: String) = launchWrite { repository.deleteGoal(goalId) }

    companion object {
        fun card(book: GoalBook, goalId: String, today: LocalDate): GoalCard? {
            val chart = book.chart(goalId) ?: return null
            val routines = chart.allActions().filter { it.kind == ActionKind.ROUTINE }
            val week = routines.map { RoutineStats.rate(it, book.tickedDays(it.id), today, RoutineStats.WEEK) }
            val target = chart.goal.targetDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            return GoalCard(
                goal = chart.goal,
                completeness = Ow64Grid.completeness(chart),
                weekRate = Rate(week.sumOf { it.done }, week.sumOf { it.scheduled }),
                targetDate = target,
                daysLeft = target?.let { today.daysUntil(it) },
            )
        }

        fun build(book: GoalBook, today: LocalDate, journalWritten: Boolean): GoalsUIState.Loaded {
            val cards = book.goals.mapNotNull { card(book, it.id, today) }
            val focus = cards.firstOrNull { it.goal.isFocus && it.goal.status == GoalStatus.ACTIVE }
            val sheet = TodaySheet.build(book.goals, book.pillars, book.actions, book.checks, today)
            return GoalsUIState.Loaded(
                focus = focus,
                active = cards.filter { it.goal.status == GoalStatus.ACTIVE && it != focus },
                achieved = cards.filter { it.goal.status == GoalStatus.ACHIEVED }.sortedByDescending { it.goal.achievedAt },
                archived = cards.filter { it.goal.status == GoalStatus.ARCHIVED },
                todayDone = sheet.done,
                todayTotal = sheet.total,
                journalWritten = journalWritten,
            )
        }

        fun factory(repository: GoalRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { GoalsViewModel(repository) }
        }
    }
}
