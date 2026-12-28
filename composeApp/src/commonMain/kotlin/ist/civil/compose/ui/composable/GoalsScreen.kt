package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import ist.civil.app.resources.goals_pick_one
import mobi.giza.compose.ui.theme.breakpoint
import mobi.giza.compose.ui.theme.listPaneWidthFor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material3.IconButton
import ist.civil.app.resources.journal
import ist.civil.compose.ui.composable.widgets.goals.JournalChip
import androidx.compose.material3.Card
import androidx.compose.ui.Alignment
import ist.civil.app.resources.today_open
import ist.civil.app.resources.today_summary
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import ist.civil.app.resources.Res
import ist.civil.app.resources.add_goal
import ist.civil.app.resources.goals
import ist.civil.app.resources.goals_achieved
import ist.civil.app.resources.goals_active
import ist.civil.app.resources.goals_archived
import ist.civil.app.resources.goals_empty
import ist.civil.app.resources.goals_error
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.composable.navigation.routes.EditGoalRoute
import ist.civil.compose.ui.composable.widgets.goals.GoalActions
import ist.civil.compose.ui.composable.widgets.goals.GoalCardView
import ist.civil.compose.ui.composable.widgets.goals.SectionToggle
import ist.civil.compose.ui.view.model.GoalsViewModel
import ist.civil.compose.ui.view.state.GoalCard
import ist.civil.compose.ui.view.state.GoalsUIState
import mobi.giza.compose.ui.composable.navigation.routes.Route
import mobi.giza.compose.ui.composable.widgets.Decorative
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
 * A person's goals (docs/harada-method.md, *What a person sees*): the focus goal first, the other
 * active ones, then the achieved and archived ones folded away.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalsScreen(
    activeUserPublicKey: String,
    repository: GoalRepository,
    onOpenGoal: (String) -> Unit,
    onNavigateToRoute: (Route) -> Unit,
    onNavigateBack: () -> Unit,
    onOpenToday: () -> Unit,
    onOpenJournal: () -> Unit,
    onOpenTodayEntry: () -> Unit,
    onEditGoal: (String) -> Unit,
) {
    // From Expanded up the list keeps a fixed width and the chosen goal's chart fills the rest --
    // the focus goal until another is chosen; below, a goal is a route (Phase 7).
    val listPaneWidth = listPaneWidthFor(MaterialTheme.breakpoint)
    var selectedGoalId by rememberSaveable { mutableStateOf<String?>(null) }
    val openGoal: (String) -> Unit = { id -> if (listPaneWidth != null) selectedGoalId = id else onOpenGoal(id) }
    val viewModel: GoalsViewModel = viewModel(factory = GoalsViewModel.factory(repository))
    LaunchedEffect(true) { viewModel.initiate() }
    val uiState by viewModel.state.collectAsState()
    val actions = GoalActions(
        makeFocus = viewModel::makeFocus,
        markAchieved = viewModel::markAchieved,
        archive = viewModel::archive,
        restore = viewModel::restore,
        delete = viewModel::delete,
    )

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.goals)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
                actions = {
                    IconButton(onClick = onOpenJournal) {
                        Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = stringResource(Res.string.journal))
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { onNavigateToRoute(EditGoalRoute(activeUserPublicKey, goalId = null)) },
                icon = { Icon(Icons.Default.Add, contentDescription = Decorative) },
                text = { Text(stringResource(Res.string.add_goal)) },
            )
        },
    ) { padding ->
        ScreenStateTransition(uiState) { state ->
            when (state) {
                GoalsUIState.Loading -> LoadingDataIndicator(modifier = Modifier.fillMaxSize().padding(padding).readableContent())

                is GoalsUIState.Error -> ErrorState(
                    message = stringResource(Res.string.goals_error),
                    onRetry = viewModel::reload,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is GoalsUIState.Loaded -> if (state.isEmpty) {
                    EmptyState(
                        message = stringResource(Res.string.goals_empty),
                        icon = Icons.Default.Flag,
                        modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                    )
                } else if (listPaneWidth != null) {
                    Row(modifier = Modifier.padding(padding).fillMaxSize()) {
                        GoalList(state, actions, openGoal, onOpenToday, onOpenTodayEntry, Modifier.width(listPaneWidth).fillMaxHeight())
                        Spacer(modifier = Modifier.width(MaterialTheme.spacing.paneGap))
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            val all = listOfNotNull(state.focus) + state.active + state.achieved + state.archived
                            val goalId = selectedGoalId?.takeIf { id -> all.any { it.goal.id == id } } ?: state.focus?.goal?.id
                            if (goalId == null) {
                                EmptyState(message = stringResource(Res.string.goals_pick_one), icon = Icons.Default.Flag)
                            } else {
                                // The list beside it is the way back, so the pane has no back button.
                                GoalScreen(
                                    goalId = goalId,
                                    repository = repository,
                                    onEditGoal = { onEditGoal(goalId) },
                                    onDeleted = { selectedGoalId = null },
                                    onNavigateBack = null,
                                    allowPanes = false,
                                )
                            }
                        }
                    }
                } else {
                    GoalList(state, actions, openGoal, onOpenToday, onOpenTodayEntry, Modifier.fillMaxSize().padding(padding).readableContent())
                }
            }
        }
    }
}

@Composable
private fun GoalList(
    state: GoalsUIState.Loaded,
    actions: GoalActions,
    onOpenGoal: (String) -> Unit,
    onOpenToday: () -> Unit,
    onOpenTodayEntry: () -> Unit,
    modifier: Modifier,
) {
    var achievedOpen by rememberSaveable { mutableStateOf(false) }
    var archivedOpen by rememberSaveable { mutableStateOf(false) }
    val achieved = stringResource(Res.string.goals_achieved)
    val archived = stringResource(Res.string.goals_archived)
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(MaterialTheme.spacing.screenMargin),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
    ) {
        if (state.todayTotal > 0) {
            item(key = "today") { TodayCard(state, onOpenToday, onOpenTodayEntry) }
        }
        state.focus?.let { focus -> item(key = focus.goal.id) { GoalCardView(focus, actions, onOpen = { onOpenGoal(focus.goal.id) }) } }
        if (state.active.isNotEmpty()) {
            item(key = "active-heading") {
                Text(stringResource(Res.string.goals_active), style = MaterialTheme.typography.titleSmall)
            }
            cards(state.active, actions, onOpenGoal)
        }
        if (state.achieved.isNotEmpty()) {
            item(key = "achieved-heading") { SectionToggle(achieved, achievedOpen, onToggle = { achievedOpen = !achievedOpen }) }
            if (achievedOpen) cards(state.achieved, actions, onOpenGoal)
        }
        if (state.archived.isNotEmpty()) {
            item(key = "archived-heading") { SectionToggle(archived, archivedOpen, onToggle = { archivedOpen = !archivedOpen }) }
            if (archivedOpen) cards(state.archived, actions, onOpenGoal)
        }
    }
}

private fun LazyListScope.cards(cards: List<GoalCard>, actions: GoalActions, onOpenGoal: (String) -> Unit) {
    items(cards, key = { it.goal.id }) { card -> GoalCardView(card, actions, onOpen = { onOpenGoal(card.goal.id) }) }
}

/** Today's routines at the top of the list (Phase 5): how many are done, opening the check sheet. */
@Composable
private fun TodayCard(state: GoalsUIState.Loaded, onOpenToday: () -> Unit, onOpenTodayEntry: () -> Unit) {
    Card(onClick = onOpenToday, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(MaterialTheme.spacing.containerPadding),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        ) {
            Icon(Icons.Default.Checklist, contentDescription = Decorative)
            // The chip goes under the words, not beside them, so the title keeps the card's width.
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(Res.string.today_open), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(Res.string.today_summary, state.todayDone, state.todayTotal), style = MaterialTheme.typography.bodyMedium)
                JournalChip(state.journalWritten, onOpenTodayEntry)
            }
        }
    }
}
