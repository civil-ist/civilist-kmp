package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import ist.civil.app.resources.journal_leave_unsaved
import ist.civil.app.resources.journal_not_saved
import ist.civil.app.resources.journal_not_saved_body
import ist.civil.app.resources.journal_not_saved_title
import ist.civil.app.resources.journal_stay
import ist.civil.app.resources.journal_too_long_body
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import ist.civil.app.resources.Res
import ist.civil.app.resources.goal_problem_too_long
import ist.civil.app.resources.journal
import ist.civil.app.resources.journal_empty
import ist.civil.app.resources.journal_error
import ist.civil.app.resources.journal_profile_changed
import ist.civil.app.resources.journal_routines_that_day
import ist.civil.app.resources.journal_saved
import ist.civil.app.resources.journal_saving
import ist.civil.app.resources.journal_to_improve
import ist.civil.app.resources.journal_tomorrow
import ist.civil.app.resources.journal_went_well
import ist.civil.app.resources.journal_went_well_help
import ist.civil.app.resources.journal_write_today
import ist.civil.app.resources.today_title
import ist.civil.app.resources.today_yesterday
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.goals.GoalLimits
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.view.model.JournalEntryViewModel
import ist.civil.compose.ui.view.model.JournalUIState
import ist.civil.compose.ui.view.model.JournalViewModel
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import mobi.giza.compose.ui.composable.widgets.Decorative
import mobi.giza.compose.ui.composable.widgets.EmptyState
import mobi.giza.compose.ui.composable.widgets.ErrorState
import mobi.giza.compose.ui.composable.widgets.LoadingDataIndicator
import mobi.giza.compose.ui.composable.widgets.LocalSnackbarHostState
import mobi.giza.compose.ui.composable.widgets.NavigateBackButton
import mobi.giza.compose.ui.composable.widgets.ScreenStateTransition
import mobi.giza.compose.ui.theme.readableContent
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Today, yesterday, or the date. */
@Composable
fun dayName(day: LocalDate, today: LocalDate): String = when (day) {
    today -> stringResource(Res.string.today_title)
    today.minus(DatePeriod(days = 1)) -> stringResource(Res.string.today_yesterday)
    else -> day.toString()
}

/** The journal, newest first, with today's entry at the top whether or not it is written (Phase 6). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JournalScreen(repository: GoalRepository, onOpenDay: (LocalDate) -> Unit, onNavigateBack: () -> Unit) {
    val viewModel: JournalViewModel = viewModel(factory = JournalViewModel.factory(repository))
    LaunchedEffect(true) { viewModel.initiate() }
    val uiState by viewModel.state.collectAsState()

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(title = { Text(stringResource(Res.string.journal)) }, navigationIcon = { NavigateBackButton(onNavigateBack) })
        },
    ) { padding ->
        ScreenStateTransition(uiState) { state ->
            when (state) {
                JournalUIState.Loading -> LoadingDataIndicator(modifier = Modifier.fillMaxSize().padding(padding).readableContent())
                is JournalUIState.Error -> ErrorState(
                    message = stringResource(Res.string.journal_error),
                    onRetry = viewModel::reload,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
                is JournalUIState.Loaded -> LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                    contentPadding = PaddingValues(MaterialTheme.spacing.screenMargin),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
                ) {
                    if (!state.todayWritten) {
                        item(key = "write-today") {
                            Card(onClick = { onOpenDay(state.today) }, modifier = Modifier.fillMaxWidth()) {
                                androidx.compose.foundation.layout.Row(
                                    modifier = Modifier.padding(MaterialTheme.spacing.containerPadding),
                                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = Decorative)
                                    Text(stringResource(Res.string.journal_write_today), style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                    if (state.entries.isEmpty()) {
                        item(key = "empty") { EmptyState(message = stringResource(Res.string.journal_empty), icon = Icons.AutoMirrored.Filled.MenuBook) }
                    }
                    items(state.entries, key = { it.id }) { entry -> EntryCard(entry, state.today, onOpenDay) }
                }
            }
        }
    }
}

@Composable
private fun EntryCard(entry: JournalEntry, today: LocalDate, onOpenDay: (LocalDate) -> Unit) {
    val day = LocalDate.parse(entry.day)
    Card(onClick = { onOpenDay(day) }, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(MaterialTheme.spacing.containerPadding),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.compactPadding),
        ) {
            Text(dayName(day, today), style = MaterialTheme.typography.titleMedium)
            val first = listOfNotNull(entry.wentWell, entry.toImprove, entry.tomorrow).firstOrNull()
            first?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/**
 * One day's entry (Phase 6): what went well first, then what to improve and the plan for tomorrow,
 * saved as the person types and once more on the way out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun JournalEntryScreen(repository: GoalRepository, day: LocalDate, onNavigateBack: () -> Unit) {
    val viewModel: JournalEntryViewModel = viewModel(key = "journal-$day", factory = JournalEntryViewModel.factory(repository, day))
    val state by viewModel.state.collectAsState()
    var unsaved by remember { mutableStateOf(false) }
    // The page goes only once everything typed is written; otherwise it asks first.
    val leave = { viewModel.leave { saved -> if (saved) onNavigateBack() else unsaved = true } }

    // The system's back, the edge swipe and Esc write what is typed before the page goes.
    val backState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(state = backState, isBackEnabled = state.dirty, onBackCompleted = { leave() })

    // Going to the background writes too: a process killed there would lose the last keystrokes.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.flush() }

    if (unsaved) {
        AlertDialog(
            onDismissRequest = { unsaved = false },
            title = { Text(stringResource(Res.string.journal_not_saved_title)) },
            text = { Text(stringResource(if (state.tooLong) Res.string.journal_too_long_body else Res.string.journal_not_saved_body)) },
            confirmButton = { TextButton(onClick = { unsaved = false }) { Text(stringResource(Res.string.journal_stay)) } },
            dismissButton = {
                TextButton(onClick = { unsaved = false; onNavigateBack() }) { Text(stringResource(Res.string.journal_leave_unsaved)) }
            },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(dayName(state.day, repository.today())) },
                navigationIcon = { NavigateBackButton { leave() } },
                actions = {
                    if (state.editable) {
                        val label = when {
                            state.saveFailed || (state.dirty && state.tooLong) -> Res.string.journal_not_saved
                            state.dirty -> Res.string.journal_saving
                            else -> Res.string.journal_saved
                        }
                        Text(
                            stringResource(label),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = MaterialTheme.spacing.containerPadding),
                        )
                    }
                },
            )
        },
    ) { padding ->
        ScreenStateTransition(state.loading to state.loadFailed) { (loading, failed) ->
            if (loading) {
                LoadingDataIndicator(modifier = Modifier.fillMaxSize().padding(padding).readableContent())
            } else if (failed) {
                // Not a blank form: typing into one would overwrite the day's real entry.
                ErrorState(
                    message = stringResource(if (state.profileChanged) Res.string.journal_profile_changed else Res.string.journal_error),
                    onRetry = viewModel::load,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent()
                        .verticalScroll(rememberScrollState()).padding(MaterialTheme.spacing.screenMargin),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
                ) {
                    if (state.routinesDue > 0) {
                        Text(
                            stringResource(Res.string.journal_routines_that_day, state.routinesDone, state.routinesDue),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Prompt(state.wentWell, Res.string.journal_went_well, Res.string.journal_went_well_help) { v -> viewModel.update { it.copy(wentWell = v) } }
                    Prompt(state.toImprove, Res.string.journal_to_improve, null) { v -> viewModel.update { it.copy(toImprove = v) } }
                    Prompt(state.tomorrow, Res.string.journal_tomorrow, null) { v -> viewModel.update { it.copy(tomorrow = v) } }
                }
            }
        }
    }
}

@Composable
private fun Prompt(value: String, label: StringResource, help: StringResource?, onValue: (String) -> Unit) {
    val tooLong = value.trim().length > GoalLimits.TEXT
    val supporting = if (tooLong) Res.string.goal_problem_too_long else help
    OutlinedTextField(
        value = value,
        onValueChange = onValue,
        label = { Text(stringResource(label)) },
        isError = tooLong,
        supportingText = supporting?.let { { Text(stringResource(it)) } },
        minLines = 3,
        modifier = Modifier.fillMaxWidth(),
    )
}
