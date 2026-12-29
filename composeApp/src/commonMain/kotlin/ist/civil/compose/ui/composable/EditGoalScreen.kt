package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import ist.civil.app.resources.Res
import ist.civil.app.resources.add_goal
import ist.civil.app.resources.edit_goal
import ist.civil.app.resources.goal_measure
import ist.civil.app.resources.goal_measure_help
import ist.civil.app.resources.goal_obstacles
import ist.civil.app.resources.goal_obstacles_help
import ist.civil.app.resources.goal_problem_title
import ist.civil.app.resources.goal_problem_too_long
import ist.civil.app.resources.goal_save
import ist.civil.app.resources.goal_saved
import ist.civil.app.resources.goal_not_saved
import ist.civil.app.resources.goal_serves
import ist.civil.app.resources.goal_serves_help
import ist.civil.app.resources.goal_target_date
import ist.civil.app.resources.goal_title
import ist.civil.app.resources.goal_title_help
import ist.civil.app.resources.goal_why
import ist.civil.app.resources.goal_why_help
import ist.civil.app.resources.goals_error
import ist.civil.compose.goals.DraftProblem
import ist.civil.compose.goals.GoalDraft
import ist.civil.compose.goals.GoalLimits
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.composable.widgets.goals.GoalDateField
import ist.civil.compose.ui.view.model.EditGoalViewModel
import mobi.giza.compose.ui.composable.widgets.ErrorState
import mobi.giza.compose.ui.composable.widgets.LoadingDataIndicator
import mobi.giza.compose.ui.composable.widgets.LocalSnackbarHostState
import mobi.giza.compose.ui.composable.widgets.NavigateBackButton
import mobi.giza.compose.ui.composable.widgets.ScreenStateTransition
import mobi.giza.compose.ui.composable.widgets.rememberNotifier
import mobi.giza.compose.ui.theme.readableContent
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/**
 * Adding or editing a goal (docs/harada-method.md, *Adding a goal*): the goal, why it matters, how
 * they'll know, by when, who else it serves and what stands in the way (D16). Only the goal is
 * required.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditGoalScreen(
    repository: GoalRepository,
    goalId: String?,
    onSaved: (String) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val viewModel: EditGoalViewModel = viewModel(key = "edit-goal-$goalId", factory = EditGoalViewModel.factory(repository, goalId))
    val state by viewModel.state.collectAsState()
    val notify = rememberNotifier(rememberCoroutineScope())
    val saved = stringResource(Res.string.goal_saved)
    val notSaved = stringResource(Res.string.goal_not_saved)

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (goalId == null) Res.string.add_goal else Res.string.edit_goal)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
                actions = {
                    TextButton(
                        enabled = state.canSave,
                        onClick = { viewModel.save { id -> if (id != null) { notify(saved); onSaved(id) } else notify(notSaved) } },
                    ) { Text(stringResource(Res.string.goal_save)) }
                },
            )
        },
    ) { padding ->
        ScreenStateTransition(state.loading to state.missing) { (loading, missing) ->
            when {
                loading -> LoadingDataIndicator(modifier = Modifier.fillMaxSize().padding(padding).readableContent())
                missing -> ErrorState(
                    message = stringResource(Res.string.goals_error),
                    onRetry = null,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
                else -> GoalForm(
                    draft = state.draft,
                    enabled = !state.saving,
                    problems = state.problems,
                    update = viewModel::update,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
            }
        }
    }
}

@Composable
private fun GoalForm(
    draft: GoalDraft,
    enabled: Boolean,
    problems: Set<DraftProblem>,
    update: ((GoalDraft) -> GoalDraft) -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(MaterialTheme.spacing.screenMargin),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
    ) {
        val titleProblem = when {
            DraftProblem.TITLE_TOO_LONG in problems -> Res.string.goal_problem_too_long
            DraftProblem.TITLE_MISSING in problems && draft.title.isNotEmpty() -> Res.string.goal_problem_title
            else -> null
        }
        OutlinedTextField(
            value = draft.title,
            onValueChange = { v -> update { it.copy(title = v) } },
            enabled = enabled,
            label = { Text(stringResource(Res.string.goal_title)) },
            isError = titleProblem != null,
            supportingText = { Text(stringResource(titleProblem ?: Res.string.goal_title_help)) },
            modifier = Modifier.fillMaxWidth(),
        )
        PromptField(draft.why, Res.string.goal_why, Res.string.goal_why_help, enabled) { v -> update { it.copy(why = v) } }
        PromptField(draft.measure, Res.string.goal_measure, Res.string.goal_measure_help, enabled) { v -> update { it.copy(measure = v) } }
        GoalDateField(
            label = stringResource(Res.string.goal_target_date),
            date = draft.targetDate,
            enabled = enabled,
            onDate = { d -> update { it.copy(targetDate = d) } },
        )
        PromptField(draft.serves, Res.string.goal_serves, Res.string.goal_serves_help, enabled) { v -> update { it.copy(serves = v) } }
        PromptField(draft.obstacles, Res.string.goal_obstacles, Res.string.goal_obstacles_help, enabled) { v -> update { it.copy(obstacles = v) } }
    }
}

/** A longer, optional prompt with a line saying what it is for (D16). */
@Composable
private fun PromptField(value: String, label: StringResource, help: StringResource, enabled: Boolean, onValue: (String) -> Unit) {
    val tooLong = value.trim().length > GoalLimits.TEXT
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        enabled = enabled,
        label = { Text(stringResource(label)) },
        isError = tooLong,
        supportingText = { Text(stringResource(if (tooLong) Res.string.goal_problem_too_long else help)) },
        minLines = 2,
        modifier = Modifier.fillMaxWidth(),
    )
}
