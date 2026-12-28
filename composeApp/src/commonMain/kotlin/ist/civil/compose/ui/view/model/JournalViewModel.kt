package ist.civil.compose.ui.view.model

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.goals.GoalLimits
import ist.civil.compose.repository.GoalRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

sealed interface JournalUIState {
    data object Loading : JournalUIState
    data class Error(val cause: String?) : JournalUIState
    data class Loaded(val today: LocalDate, val entries: List<JournalEntry>) : JournalUIState {
        val todayWritten: Boolean get() = entries.any { it.day == today.toString() }
    }
}

/** The journal, newest first (docs/harada-method.md, Phase 6). */
class JournalViewModel(private val repository: GoalRepository) : ViewModel() {
    private val _state = MutableStateFlow<JournalUIState>(JournalUIState.Loading)
    val state: StateFlow<JournalUIState> = _state.asStateFlow()
    private var watching: Job? = null

    fun initiate() {
        watching?.cancel()
        watching = viewModelScope.launch {
            repository.observeJournal()
                .catch { _state.value = JournalUIState.Error(it.message) }
                .collect { _state.value = JournalUIState.Loaded(repository.today(), it) }
        }
    }

    fun reload() = initiate()

    companion object {
        fun factory(repository: GoalRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { JournalViewModel(repository) }
        }
    }
}

data class JournalEntryUIState(
    val day: LocalDate,
    val loading: Boolean = true,
    val wentWell: String = "",
    val toImprove: String = "",
    val tomorrow: String = "",
    /** Typed and not yet written. */
    val dirty: Boolean = false,
    val routinesDone: Int = 0,
    val routinesDue: Int = 0,
) {
    val tooLong: Boolean get() = listOf(wentWell, toImprove, tomorrow).any { it.trim().length > GoalLimits.TEXT }
}

/**
 * One day's entry (Phase 6): the three prompts, saved as the person types -- [saveDelayMillis] after
 * the last change, through this view model's own scope -- and once more when the page is left.
 * Beside them, read-only, how many of that day's routines were done (D11).
 */
class JournalEntryViewModel(
    private val repository: GoalRepository,
    day: LocalDate,
    private val saveDelayMillis: Long = 600,
) : ViewModel() {
    private val _state = MutableStateFlow(JournalEntryUIState(day = day.coerceAtMost(repository.today())))
    val state: StateFlow<JournalEntryUIState> = _state.asStateFlow()
    private var pending: Job? = null

    init {
        viewModelScope.launch {
            val shown = _state.value.day
            val entry = runCatching { repository.observeJournal().first().firstOrNull { it.day == shown.toString() } }.getOrNull()
            val sheet = runCatching { TodayViewModel.sheetFor(repository.book(), shown) }.getOrNull()
            _state.update {
                it.copy(
                    loading = false,
                    wentWell = entry?.wentWell.orEmpty(),
                    toImprove = entry?.toImprove.orEmpty(),
                    tomorrow = entry?.tomorrow.orEmpty(),
                    routinesDone = sheet?.done ?: 0,
                    routinesDue = sheet?.total ?: 0,
                )
            }
        }
    }

    fun update(change: (JournalEntryUIState) -> JournalEntryUIState) {
        if (_state.value.loading) return
        _state.update { change(it).copy(dirty = true) }
        pending?.cancel()
        pending = viewModelScope.launch {
            delay(saveDelayMillis)
            write()
        }
    }

    /** Writes now what is typed; [onDone] hears when it is written (or there was nothing to write). */
    fun flush(onDone: () -> Unit = {}) {
        pending?.cancel()
        viewModelScope.launch {
            write()
            onDone()
        }
    }

    private suspend fun write() {
        val s = _state.value
        if (!s.dirty || s.tooLong) return
        runCatching { repository.putJournal(s.day, s.wentWell, s.toImprove, s.tomorrow) }
            .onSuccess { _state.update { now -> if (now.wentWell == s.wentWell && now.toImprove == s.toImprove && now.tomorrow == s.tomorrow) now.copy(dirty = false) else now } }
    }

    companion object {
        fun factory(repository: GoalRepository, day: LocalDate): ViewModelProvider.Factory = viewModelFactory {
            initializer { JournalEntryViewModel(repository, day) }
        }
    }
}
