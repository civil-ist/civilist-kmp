package ist.civil.compose.ui.view.model

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.goals.GoalLimits
import ist.civil.compose.repository.GoalRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    /** The day's entry could not be read: nothing can be typed, so nothing can overwrite it. */
    val loadFailed: Boolean = false,
    val wentWell: String = "",
    val toImprove: String = "",
    val tomorrow: String = "",
    /** Typed and not yet written. */
    val dirty: Boolean = false,
    /** The last write failed; what is typed is still here. */
    val saveFailed: Boolean = false,
    val routinesDone: Int = 0,
    val routinesDue: Int = 0,
) {
    val tooLong: Boolean get() = listOf(wentWell, toImprove, tomorrow).any { it.trim().length > GoalLimits.TEXT }
    val editable: Boolean get() = !loading && !loadFailed
}

/**
 * One day's entry (Phase 6): the three prompts, saved as the person types -- [saveDelayMillis] after
 * the last change, through this view model's own scope -- and once more when the page is left.
 * Beside them, read-only, how many of that day's routines were done (D11).
 *
 * Nothing typed is lost to a failure. An entry that cannot be read cannot be edited, so a blank form
 * never overwrites a day's real text. Writes run one at a time, and [flush] reports whether
 * everything typed is written, so the page leaves only when it is.
 */
class JournalEntryViewModel(
    private val repository: GoalRepository,
    day: LocalDate,
    private val saveDelayMillis: Long = 600,
) : ViewModel() {
    private val _state = MutableStateFlow(JournalEntryUIState(day = day.coerceAtMost(repository.today())))
    val state: StateFlow<JournalEntryUIState> = _state.asStateFlow()
    private var pending: Job? = null
    private val writing = Mutex()

    init {
        load()
    }

    /** Reads the day's entry; on failure the page says so and offers this again. */
    fun load() {
        _state.update { it.copy(loading = true, loadFailed = false) }
        viewModelScope.launch {
            val shown = _state.value.day
            val entry = try {
                repository.observeJournal().first().firstOrNull { it.day == shown.toString() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, loadFailed = true) }
                return@launch
            }
            // The count beside the entry is a nicety: without it the entry is still the entry.
            val sheet = try {
                TodayViewModel.sheetFor(repository.book(), shown)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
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
        if (!_state.value.editable) return
        _state.update { change(it).copy(dirty = true) }
        pending?.cancel()
        pending = viewModelScope.launch {
            delay(saveDelayMillis)
            writing.withLock { write() }
        }
    }

    /**
     * Writes now what is typed, then tells [onDone] whether all of it is written. Edits made while a
     * write is in flight are written too before it answers. False leaves the text here, dirty.
     */
    fun flush(onDone: (saved: Boolean) -> Unit = {}) {
        pending?.cancel()
        viewModelScope.launch {
            var saved = true
            var passes = 0
            // Each pass writes what was typed when it began; another pass picks up typing since.
            while (saved && _state.value.dirty && passes < MAX_FLUSH_PASSES) {
                saved = writing.withLock { write() }
                passes++
            }
            onDone(saved && !_state.value.dirty)
        }
    }

    /** Writes the typed text if it needs writing; true when nothing typed is left unwritten by it. */
    private suspend fun write(): Boolean {
        val s = _state.value
        if (!s.dirty) return true
        if (s.tooLong) return false
        return try {
            repository.putJournal(s.day, s.wentWell, s.toImprove, s.tomorrow)
            _state.update { now ->
                val unchanged = now.wentWell == s.wentWell && now.toImprove == s.toImprove && now.tomorrow == s.tomorrow
                now.copy(dirty = !unchanged, saveFailed = false)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(saveFailed = true) }
            false
        }
    }

    companion object {
        private const val MAX_FLUSH_PASSES = 3

        fun factory(repository: GoalRepository, day: LocalDate): ViewModelProvider.Factory = viewModelFactory {
            initializer { JournalEntryViewModel(repository, day) }
        }
    }
}
