package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewmodel.compose.viewModel
import ist.civil.app.resources.Res
import ist.civil.app.resources.month_open
import ist.civil.app.resources.today_back_to_today
import ist.civil.app.resources.today_empty
import ist.civil.app.resources.today_error
import ist.civil.app.resources.today_next
import ist.civil.app.resources.today_previous
import ist.civil.app.resources.today_summary
import ist.civil.app.resources.today_task_due
import ist.civil.app.resources.today_task_overdue
import ist.civil.app.resources.today_tasks
import ist.civil.app.resources.today_title
import ist.civil.app.resources.today_yesterday
import ist.civil.app.resources.today_not_saved
import androidx.compose.runtime.rememberCoroutineScope
import mobi.giza.compose.ui.composable.widgets.rememberNotifier
import ist.civil.compose.goals.SheetRoutine
import ist.civil.compose.goals.SheetTask
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.composable.widgets.goals.JournalChip
import ist.civil.compose.ui.view.model.TodayUIState
import ist.civil.compose.ui.view.model.TodayViewModel
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import mobi.giza.compose.ui.composable.widgets.EmptyState
import mobi.giza.compose.ui.composable.widgets.ErrorState
import mobi.giza.compose.ui.composable.widgets.LoadingDataIndicator
import mobi.giza.compose.ui.composable.widgets.LocalSnackbarHostState
import mobi.giza.compose.ui.composable.widgets.NavigateBackButton
import mobi.giza.compose.ui.composable.widgets.ScreenStateTransition
import mobi.giza.compose.ui.theme.readableContent
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.stringResource

/**
 * The routine check sheet (docs/harada-method.md, Phase 5): today's routines across every active
 * goal, the focus goal first, and the tasks due. Earlier days can be ticked, never a day to come (D9).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(
    repository: GoalRepository,
    initialDay: LocalDate?,
    onOpenMonth: () -> Unit,
    onOpenJournal: (LocalDate) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val viewModel: TodayViewModel = viewModel(key = "today-$initialDay", factory = TodayViewModel.factory(repository, initialDay))
    LaunchedEffect(true) { viewModel.initiate() }
    val uiState by viewModel.state.collectAsState()
    val notify = rememberNotifier(rememberCoroutineScope())
    val notSaved = stringResource(Res.string.today_not_saved)
    LaunchedEffect(viewModel) { viewModel.notSaved.collect { notify(notSaved) } }

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.today_title)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
                actions = {
                    IconButton(onClick = onOpenMonth) {
                        Icon(Icons.Default.CalendarMonth, contentDescription = stringResource(Res.string.month_open))
                    }
                },
            )
        },
    ) { padding ->
        ScreenStateTransition(uiState) { state ->
            when (state) {
                TodayUIState.Loading -> LoadingDataIndicator(modifier = Modifier.fillMaxSize().padding(padding).readableContent())
                is TodayUIState.Error -> ErrorState(
                    message = stringResource(Res.string.today_error),
                    onRetry = viewModel::reload,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
                is TodayUIState.Loaded -> LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                    contentPadding = PaddingValues(MaterialTheme.spacing.screenMargin),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.compactPadding),
                ) {
                    item(key = "switcher") { DaySwitcher(state, viewModel) }
                    if (state.isEmpty) {
                        item(key = "empty") { EmptyState(message = stringResource(Res.string.today_empty), icon = Icons.Default.Checklist) }
                    } else {
                        item(key = "summary") {
                            Text(stringResource(Res.string.today_summary, state.sheet.done, state.sheet.total), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    state.sheet.groups.forEach { group ->
                        item(key = "goal-${group.goal.id}") {
                            Text(
                                group.goal.title,
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(top = MaterialTheme.spacing.itemGap).semantics { heading() },
                            )
                        }
                        items(group.routines, key = { "routine-${it.action.id}" }) { routine ->
                            RoutineRow(routine, onTick = { viewModel.tick(routine.action.id, it) })
                        }
                    }
                    if (state.sheet.tasks.isNotEmpty()) {
                        item(key = "tasks") {
                            Text(
                                stringResource(Res.string.today_tasks),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.padding(top = MaterialTheme.spacing.itemGap).semantics { heading() },
                            )
                        }
                        items(state.sheet.tasks, key = { "task-${it.action.id}" }) { task ->
                            TaskRow(task, onDone = { viewModel.setTaskDone(task.action.id, it) })
                        }
                    }
                    item(key = "journal") {
                        // The day's journal entry closes the day (Phase 6).
                        Row(modifier = Modifier.padding(top = MaterialTheme.spacing.itemGap)) {
                            JournalChip(state.journalWritten, onOpen = { onOpenJournal(state.day) })
                        }
                    }
                }
            }
        }
    }
}

/** Earlier days, back to today; never past it (D9). */
@Composable
private fun DaySwitcher(state: TodayUIState.Loaded, viewModel: TodayViewModel) {
    val label = when (state.day) {
        state.today -> stringResource(Res.string.today_title)
        state.today.minus(DatePeriod(days = 1)) -> stringResource(Res.string.today_yesterday)
        else -> state.day.toString()
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        IconButton(onClick = viewModel::previousDay) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(Res.string.today_previous))
        }
        Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
        if (!state.isToday) {
            TextButton(onClick = viewModel::goToToday) { Text(stringResource(Res.string.today_back_to_today)) }
        }
        IconButton(onClick = viewModel::nextDay, enabled = state.canGoForward) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(Res.string.today_next))
        }
    }
}

/** A routine with its tick; the whole row is the target. */
@Composable
private fun RoutineRow(routine: SheetRoutine, onTick: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = routine.checked, role = Role.Checkbox, onValueChange = onTick)
            .minimumInteractiveComponentSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
    ) {
        Checkbox(checked = routine.checked, onCheckedChange = null)
        androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
            Text(routine.action.title, style = MaterialTheme.typography.bodyLarge)
            Text(routine.pillar.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A task due today or overdue, marked done here. */
@Composable
private fun TaskRow(task: SheetTask, onDone: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = false, role = Role.Checkbox, onValueChange = onDone)
            .minimumInteractiveComponentSize(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
    ) {
        Checkbox(checked = false, onCheckedChange = null)
        androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
            Text(task.action.title, style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(if (task.overdue) Res.string.today_task_overdue else Res.string.today_task_due, task.dueOn.toString()),
                style = MaterialTheme.typography.bodyMedium,
                color = if (task.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
