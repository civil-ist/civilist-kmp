package ist.civil.compose.ui.view.model

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.goals.MonthSheet
import ist.civil.compose.goals.TodaySheet
import ist.civil.compose.repository.GoalBook
import ist.civil.compose.repository.GoalRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus

sealed interface TodayUIState {
    data object Loading : TodayUIState
    data class Error(val cause: String?) : TodayUIState
    data class Loaded(
        val sheet: TodaySheet,
        val today: LocalDate,
        val journalWritten: Boolean,
    ) : TodayUIState {
        val day: LocalDate get() = sheet.day
        val isToday: Boolean get() = day == today
        /** A day that has not come is never shown, so never ticked (D9). */
        val canGoForward: Boolean get() = day < today
        val isEmpty: Boolean get() = sheet.total == 0 && sheet.tasks.isEmpty()
    }
}

/** The routine check sheet for a day (docs/harada-method.md, Phase 5), today unless moved back. */
class TodayViewModel(
    private val repository: GoalRepository,
    initialDay: LocalDate? = null,
) : ViewModel() {
    private val _state = MutableStateFlow<TodayUIState>(TodayUIState.Loading)
    val state: StateFlow<TodayUIState> = _state.asStateFlow()

    private val day = MutableStateFlow(initialDay?.coerceAtMost(repository.today()) ?: repository.today())
    private val today = MutableStateFlow(repository.today())
    private var watching: Job? = null
    private var watchingToday: Job? = null

    fun initiate() {
        // At midnight a sheet showing today moves to the new today; one showing an earlier day stays.
        watchingToday?.cancel()
        watchingToday = viewModelScope.launch {
            repository.observeToday().collect { now ->
                val before = today.value
                today.value = now
                if (day.value == before && now != before) day.value = now
            }
        }
        watching?.cancel()
        watching = viewModelScope.launch {
            combine(repository.observeBook(), repository.observeJournal(), day, today) { book, journal, shown, now ->
                TodayUIState.Loaded(
                    sheet = sheetFor(book, shown),
                    today = now,
                    journalWritten = journal.any { it.day == shown.toString() },
                )
            }
                .catch { _state.value = TodayUIState.Error(it.message) }
                .collect { _state.value = it }
        }
    }

    fun reload() = initiate()

    fun previousDay() {
        day.value = day.value.minus(DatePeriod(days = 1))
    }

    fun nextDay() {
        val next = day.value.plus(DatePeriod(days = 1))
        if (next <= repository.today()) day.value = next
    }

    fun goToToday() {
        day.value = repository.today()
    }

    fun tick(actionId: String, checked: Boolean) {
        val shown = day.value
        write { repository.tick(actionId, shown, checked) }
    }

    fun setTaskDone(actionId: String, done: Boolean) = write { repository.setTaskDone(actionId, done) }

    /**
     * A tick that did not land: the box shows what is stored, so it springs back, and the page says
     * so once for each.
     */
    private val _notSaved = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val notSaved: SharedFlow<Unit> = _notSaved.asSharedFlow()

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _notSaved.tryEmit(Unit)
            }
        }
    }

    companion object {
        fun sheetFor(book: GoalBook, day: LocalDate): TodaySheet =
            TodaySheet.build(book.goals, book.pillars, book.actions, book.checks, day)

        fun factory(repository: GoalRepository, initialDay: LocalDate?): ViewModelProvider.Factory = viewModelFactory {
            initializer { TodayViewModel(repository, initialDay) }
        }
    }
}

sealed interface MonthSheetUIState {
    data object Loading : MonthSheetUIState
    data class Error(val cause: String?) : MonthSheetUIState
    data class Loaded(val sheet: MonthSheet, val canGoForward: Boolean) : MonthSheetUIState
}

/** The month sheet (Phase 5): every routine against every day of a month, this month unless moved. */
class MonthSheetViewModel(private val repository: GoalRepository) : ViewModel() {
    private val _state = MutableStateFlow<MonthSheetUIState>(MonthSheetUIState.Loading)
    val state: StateFlow<MonthSheetUIState> = _state.asStateFlow()

    private val month = MutableStateFlow(repository.today().let { it.year to it.month })
    private var watching: Job? = null

    fun initiate() {
        watching?.cancel()
        watching = viewModelScope.launch {
            combine(repository.observeBook(), month, repository.observeToday()) { book, (year, m), today ->
                MonthSheetUIState.Loaded(
                    sheet = MonthSheet.build(book.goals, book.pillars, book.actions, book.checks, year, m, today),
                    canGoForward = MonthSheet.next(year, m, today) != null,
                )
            }
                .catch { _state.value = MonthSheetUIState.Error(it.message) }
                .collect { _state.value = it }
        }
    }

    fun reload() = initiate()

    fun previousMonth() {
        val (year, m) = month.value
        month.value = MonthSheet.previous(year, m)
    }

    fun nextMonth() {
        val (year, m) = month.value
        MonthSheet.next(year, m, repository.today())?.let { month.value = it }
    }

    companion object {
        fun factory(repository: GoalRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { MonthSheetViewModel(repository) }
        }
    }
}
