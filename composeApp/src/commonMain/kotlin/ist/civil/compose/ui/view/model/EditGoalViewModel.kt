package ist.civil.compose.ui.view.model

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.goals.GoalDraft
import ist.civil.compose.repository.GoalRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

data class EditGoalUIState(
    val loading: Boolean = true,
    val goalId: String? = null,
    val draft: GoalDraft = GoalDraft(),
    val saving: Boolean = false,
    /** The goal being edited has gone. */
    val missing: Boolean = false,
    val today: LocalDate,
) {
    val problems get() = draft.problems()
    val canSave get() = !loading && !saving && draft.canSave
}

/**
 * The goal form (docs/harada-method.md, *Adding a goal*): a new goal when [goalId] is null. It saves
 * only for the profile open when it was made.
 */
class EditGoalViewModel(
    private val repository: GoalRepository,
    private val goalId: String?,
) : ViewModel() {
    private val _state = MutableStateFlow(EditGoalUIState(loading = goalId != null, goalId = goalId, today = repository.today()))
    val state: StateFlow<EditGoalUIState> = _state.asStateFlow()
    /** Whose goal the form is: the profile open when it was made. */
    private val owner = repository.ownerPubKey

    init {
        if (goalId != null) {
            viewModelScope.launch {
                val goal = runCatching { repository.book().goal(goalId) }.getOrNull()
                _state.update {
                    if (goal == null) {
                        it.copy(loading = false, missing = true)
                    } else {
                        it.copy(
                            loading = false,
                            draft = GoalDraft(
                                title = goal.title,
                                why = goal.why.orEmpty(),
                                measure = goal.measure.orEmpty(),
                                serves = goal.serves.orEmpty(),
                                obstacles = goal.obstacles.orEmpty(),
                                targetDate = goal.targetDate?.let { d -> runCatching { LocalDate.parse(d) }.getOrNull() },
                            ),
                        )
                    }
                }
            }
        }
    }

    fun update(change: (GoalDraft) -> GoalDraft) = _state.update { it.copy(draft = change(it.draft)) }

    /** Saves, then hands [onSaved] the goal's id; null when it could not be saved. */
    fun save(onSaved: (String?) -> Unit) {
        val current = _state.value
        if (!current.canSave) return
        if (repository.ownerPubKey != owner) {
            // Another profile opened under the form: what it shows is the last one's.
            _state.update { it.copy(missing = goalId != null) }
            onSaved(null)
            return
        }
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            val id = runCatching {
                if (goalId == null) {
                    repository.createGoal(current.draft)
                } else {
                    goalId.takeIf { repository.editGoal(goalId, current.draft) }
                }
            }.getOrNull()
            _state.update { it.copy(saving = false) }
            onSaved(id)
        }
    }

    companion object {
        fun factory(repository: GoalRepository, goalId: String?): ViewModelProvider.Factory = viewModelFactory {
            initializer { EditGoalViewModel(repository, goalId) }
        }
    }
}
