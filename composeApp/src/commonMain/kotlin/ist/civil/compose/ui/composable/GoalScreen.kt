package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import mobi.giza.compose.ui.theme.breakpoint
import mobi.giza.compose.ui.theme.listPaneWidthFor
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.GridView
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import ist.civil.app.resources.export_with_kind
import ist.civil.app.resources.goal_by_date
import ist.civil.app.resources.goal_copied
import ist.civil.app.resources.goal_copy_text
import ist.civil.app.resources.goal_page_measure
import ist.civil.app.resources.goal_page_why
import ist.civil.app.resources.kind_routine
import ist.civil.app.resources.kind_task
import ist.civil.app.resources.kind_task_done
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.goals.GoalTextWords
import ist.civil.compose.goals.asText
import mobi.giza.compose.ui.composable.ClipboardExpiry
import mobi.giza.compose.ui.composable.widgets.rememberNotifier
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import ist.civil.app.resources.collapse_all
import ist.civil.app.resources.expand_all
import ist.civil.app.resources.view_grid
import ist.civil.app.resources.view_list
import ist.civil.compose.goals.GoalView
import ist.civil.compose.goals.outline
import ist.civil.compose.ui.composable.widgets.goals.Ow64OutlineView
import ist.civil.compose.ui.composable.widgets.goals.rowOf
import mobi.giza.compose.ui.composable.widgets.Decorative
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import ist.civil.app.resources.Res
import ist.civil.app.resources.goal_actions_filled
import ist.civil.app.resources.goal_edit
import ist.civil.app.resources.goal_not_found
import ist.civil.app.resources.goal_page_add_obstacles
import ist.civil.app.resources.goal_page_add_serves
import ist.civil.app.resources.goal_page_obstacles
import ist.civil.app.resources.goal_page_serves
import ist.civil.app.resources.grid_back_to_goal
import ist.civil.app.resources.grid_block
import ist.civil.app.resources.grid_help
import ist.civil.app.resources.grid_whole
import ist.civil.app.resources.routine_hint
import ist.civil.app.resources.sheet_not_cleared
import ist.civil.app.resources.sheet_not_moved
import ist.civil.app.resources.sheet_not_saved
import ist.civil.app.resources.swap_cancel
import ist.civil.app.resources.swap_hint
import ist.civil.compose.goals.Ow64Cell
import ist.civil.compose.goals.Ow64Chart
import ist.civil.compose.goals.Ow64Grid
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.composable.widgets.goals.BlockView
import ist.civil.compose.ui.composable.widgets.goals.CellHandlers
import ist.civil.compose.ui.composable.widgets.goals.EditCellSheet
import ist.civil.compose.ui.composable.widgets.goals.GoalActions
import ist.civil.compose.ui.composable.widgets.goals.GoalDeadline
import ist.civil.compose.ui.composable.widgets.goals.GoalMenu
import ist.civil.compose.ui.composable.widgets.goals.WholeGridView
import ist.civil.compose.ui.composable.widgets.goals.target
import ist.civil.compose.ui.view.model.CellTarget
import ist.civil.compose.ui.view.model.GoalUIState
import ist.civil.compose.ui.view.model.GoalViewModel
import mobi.giza.compose.ui.composable.widgets.ErrorState
import mobi.giza.compose.ui.composable.widgets.LoadingDataIndicator
import mobi.giza.compose.ui.composable.widgets.LocalSnackbarHostState
import mobi.giza.compose.ui.composable.widgets.NavigateBackButton
import mobi.giza.compose.ui.composable.widgets.ScreenStateTransition
import mobi.giza.compose.ui.theme.readableContent
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Which of the page's three states to draw. */
private enum class GoalPageState { LOADING, MISSING, LOADED }

/**
 * One goal's Open Window 64 (docs/harada-method.md, Phases 4a and 4b), as the grid or the list. On a
 * phone the grid opens on the centre block; a pillar zooms to its block; **Whole grid** shows all 81
 * cells. The list opens pillars onto their actions. Back steps out of a block or the whole grid
 * before it leaves the page. [onNavigateBack] null is the pane beside the list
 * (Phase 7), where the list is the way back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalScreen(
    goalId: String,
    repository: GoalRepository,
    onEditGoal: () -> Unit,
    onDeleted: () -> Unit,
    onNavigateBack: (() -> Unit)?,
    /** False inside a pane beside the goals list, which is itself the second pane (Phase 7). */
    allowPanes: Boolean = true,
) {
    // From Expanded up the grid is the whole grid with the chosen block beside it (Phase 7).
    val paneWidth = if (allowPanes) listPaneWidthFor(MaterialTheme.breakpoint) else null
    val viewModel: GoalViewModel = viewModel(key = "goal-$goalId", factory = GoalViewModel.factory(repository, goalId))
    LaunchedEffect(goalId) { viewModel.initiate() }
    val state by viewModel.state.collectAsState()
    var editing by remember { mutableStateOf<CellTarget?>(null) }
    var sheetError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(editing) { sheetError = null }
    val notSaved = stringResource(Res.string.sheet_not_saved)
    val notMoved = stringResource(Res.string.sheet_not_moved)
    val notCleared = stringResource(Res.string.sheet_not_cleared)
    var swapFrom by remember { mutableStateOf<CellTarget?>(null) }

    val clipboard = LocalClipboardManager.current
    val notify = rememberNotifier(rememberCoroutineScope())
    val copied = stringResource(Res.string.goal_copied)

    val backState = rememberNavigationEventState(NavigationEventInfo.None)
    NavigationBackHandler(
        state = backState,
        // Only while there is a block or a swap to step out of: otherwise the gesture is the page's.
        isBackEnabled = state.backStepsOut || swapFrom != null,
        onBackCompleted = { if (swapFrom != null) swapFrom = null else viewModel.stepOut() },
    )

    val actions = GoalActions(
        makeFocus = { viewModel.makeFocus() },
        markAchieved = { viewModel.markAchieved() },
        archive = { viewModel.archive() },
        restore = { viewModel.restore() },
        delete = { viewModel.delete(onDeleted) },
    )

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(state.chart?.goal?.title.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (onNavigateBack != null) NavigateBackButton { if (!viewModel.stepOut()) onNavigateBack() }
                },
                actions = {
                    val chart = state.chart ?: return@TopAppBar
                    if (state.view == GoalView.GRID && paneWidth == null) {
                        IconButton(onClick = { viewModel.showWholeGrid(!state.wholeGrid) }) {
                            Icon(
                                if (state.wholeGrid) Icons.Default.GridView else Icons.Default.Apps,
                                contentDescription = stringResource(if (state.wholeGrid) Res.string.grid_block else Res.string.grid_whole),
                            )
                        }
                    }
                    val text = chart.outline().asText(goalTextWords())
                    GoalMenu(chart.goal.id, chart.goal.status, chart.goal.isFocus, actions) { dismiss ->
                        DropdownMenuItem(text = { Text(stringResource(Res.string.goal_edit)) }, onClick = { dismiss(); onEditGoal() })
                        // Phase 8: by hand, to the clipboard, cleared after a minute. Nothing is sent.
                        DropdownMenuItem(
                            text = { Text(stringResource(Res.string.goal_copy_text)) },
                            onClick = {
                                dismiss()
                                clipboard.setText(AnnotatedString(text))
                                notify(copied)
                                ClipboardExpiry.clearLater(clipboard, text)
                            },
                        )
                        if (state.view == GoalView.LIST) {
                            DropdownMenuItem(text = { Text(stringResource(Res.string.expand_all)) }, onClick = { dismiss(); viewModel.expandAll() })
                            DropdownMenuItem(text = { Text(stringResource(Res.string.collapse_all)) }, onClick = { dismiss(); viewModel.collapseAll() })
                        }
                    }
                },
            )
        },
    ) { padding ->
        val page = when {
            state.loading -> GoalPageState.LOADING
            state.missing -> GoalPageState.MISSING
            else -> GoalPageState.LOADED
        }
        ScreenStateTransition(page) { shown ->
            when (shown) {
                GoalPageState.LOADING -> LoadingDataIndicator(modifier = Modifier.fillMaxSize().padding(padding).readableContent())
                GoalPageState.MISSING -> ErrorState(
                    message = stringResource(Res.string.goal_not_found),
                    onRetry = null,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
                GoalPageState.LOADED -> state.chart?.let { chart ->
                    val wideGrid = paneWidth != null && state.view == GoalView.GRID
                    Column(modifier = Modifier.fillMaxSize().padding(padding).let { if (wideGrid) it else it.readableContent() }) {
                        ViewToggle(
                            view = state.view,
                            onView = viewModel::setView,
                            modifier = Modifier.padding(horizontal = MaterialTheme.spacing.screenMargin, vertical = MaterialTheme.spacing.compactPadding),
                        )
                        if (state.view == GoalView.LIST) {
                            val outline = remember(chart) { chart.outline() }
                            val listState = rememberLazyListState()
                            // Keep the place across the toggle: the pillar the grid was in, at the top.
                            LaunchedEffect(state.view) {
                                state.pillar?.let { listState.scrollToItem(outline.rowOf(it, state.openPillars)) }
                            }
                            Ow64OutlineView(
                                outline = outline,
                                open = state.openPillars,
                                listState = listState,
                                onTogglePillar = viewModel::togglePillar,
                                onEdit = { target -> editing = target },
                                header = { ListHeader(state, chart, onEditGoal) },
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        } else if (paneWidth != null) {
                            GoalWidePage(
                                state = state,
                                chart = chart,
                                paneWidth = paneWidth,
                                onWholeCell = { cell -> onCell(state.copy(wholeGrid = true), cell, viewModel, onEditGoal) { editing = it } },
                                onBlockCell = { cell -> onCell(state.copy(wholeGrid = false), cell, viewModel, onEditGoal) { editing = it } },
                                onEditGoal = onEditGoal,
                                onBackToGoal = { viewModel.goTo(null) },
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        } else {
                            GoalGridPage(
                                state = state,
                                chart = chart,
                                swapFrom = swapFrom,
                                onCell = { cell ->
                                    val from = swapFrom
                                    val to = cell.target()
                                    if (from != null) {
                                        swapFrom = null
                                        swapPosition(from, to)?.let { viewModel.move(from, it) }
                                    } else {
                                        onCell(state, cell, viewModel, onEditGoal) { editing = it }
                                    }
                                },
                                onLongCell = { cell -> cell.target()?.takeIf { viewModel.isFilled(it) }?.let { swapFrom = it } },
                                onEditGoal = onEditGoal,
                                onBackToGoal = { viewModel.goTo(null) },
                                onCancelSwap = { swapFrom = null },
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }

    editing?.let { target ->
        val chart = state.chart ?: return@let
        // The sheet closes only when its write succeeds; a failure keeps it, and its draft, open.
        EditCellSheet(
            target = target,
            initial = viewModel.draftFor(target),
            filled = viewModel.isFilled(target),
            places = placesFor(chart, target),
            onSave = { draft -> viewModel.save(target, draft) { ok -> if (ok) editing = null else sheetError = notSaved } },
            onMove = { to -> viewModel.move(target, to) { ok -> if (ok) editing = null else sheetError = notMoved } },
            impact = { viewModel.clearImpact(target) },
            onClear = { viewModel.clear(target) { ok -> if (ok) editing = null else sheetError = notCleared } },
            onDismiss = { editing = null },
            error = sheetError,
            taskDone = (target as? CellTarget.Action)
                ?.let { chart.actionAt(it.pillarPosition, it.position) }
                ?.takeIf { it.kind == ActionKind.TASK }
                ?.let { it.doneOn != null },
            onTaskDone = { done ->
                (target as? CellTarget.Action)?.let { chart.actionAt(it.pillarPosition, it.position) }?.let { action ->
                    viewModel.setTaskDone(action.id, done) { ok -> if (ok) editing = null else sheetError = notSaved }
                }
            },
        )
    }
}

/** The place [to] a swap from [from] lands on: the same kind of cell in the same block, or none. */
private fun swapPosition(from: CellTarget, to: CellTarget?): Int? = when {
    from is CellTarget.Pillar && to is CellTarget.Pillar && to != from -> to.position
    from is CellTarget.Action && to is CellTarget.Action && to.pillarPosition == from.pillarPosition && to != from -> to.position
    else -> null
}

/** The seven other places a cell can move to, with what is in each now. */
fun placesFor(chart: Ow64Chart, target: CellTarget): List<Pair<Int, String?>> = when (target) {
    is CellTarget.Pillar -> Ow64Grid.POSITIONS.filter { it != target.position }.map { it to chart.pillarAt(it)?.title }
    is CellTarget.Action -> Ow64Grid.POSITIONS.filter { it != target.position }.map { it to chart.actionAt(target.pillarPosition, it)?.title }
}

/** What a tap does, by where the person is (Phase 4a). */
private fun onCell(state: GoalUIState, cell: Ow64Cell, viewModel: GoalViewModel, onEditGoal: () -> Unit, edit: (CellTarget) -> Unit) {
    if (state.wholeGrid) {
        // In the whole grid a tap zooms to that cell's block.
        val block = Ow64Grid.AROUND.getOrNull(
            when (cell) {
                is Ow64Cell.Middle -> -1
                is Ow64Cell.Pillar -> if (cell.inCentre) -1 else cell.position
                is Ow64Cell.Action -> cell.pillarPosition
            },
        )
        viewModel.goTo(block?.let { Ow64Grid.pillarOfBlock(it) })
        return
    }
    when (cell) {
        is Ow64Cell.Middle -> onEditGoal()
        is Ow64Cell.Pillar -> if (cell.inCentre && cell.pillar != null) viewModel.goTo(cell.position) else edit(CellTarget.Pillar(cell.position))
        is Ow64Cell.Action -> edit(cell.target() ?: CellTarget.Pillar(cell.pillarPosition))
    }
}

@Composable
private fun GoalGridPage(
    state: GoalUIState,
    chart: Ow64Chart,
    swapFrom: CellTarget?,
    onCell: (Ow64Cell) -> Unit,
    onLongCell: (Ow64Cell) -> Unit,
    onEditGoal: () -> Unit,
    onBackToGoal: () -> Unit,
    onCancelSwap: () -> Unit,
    modifier: Modifier,
) {
    val handlers = CellHandlers(onCell = onCell, onLongCell = onLongCell)
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(MaterialTheme.spacing.screenMargin),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
    ) {
        GoalHeader(state, chart, onEditGoal)
        Text(stringResource(Res.string.grid_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (swapFrom != null) SwapBanner(chart, swapFrom, onCancelSwap)
        if (state.wholeGrid) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                // Each cell a touch target at the least; a narrow window scrolls sideways.
                val gaps = MaterialTheme.spacing.space25 * 8 + MaterialTheme.spacing.space50 * 2
                val cell = maxOf(MaterialTheme.spacing.space600, (maxWidth - gaps) / 9)
                WholeGridView(chart, handlers, swapFrom, cell)
            }
        } else {
            val block = state.pillar?.let { Ow64Grid.blockOf(it) } ?: Ow64Grid.MIDDLE
            BlockView(chart, block, handlers, swapFrom)
            if (state.pillar != null) {
                TextButton(onClick = onBackToGoal) { Text(stringResource(Res.string.grid_back_to_goal)) }
            }
        }
        if (state.showsRoutineHint) {
            Text(stringResource(Res.string.routine_hint, state.routines), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/**
 * The grid in a wide window (Phase 7): all 81 cells on the left, where a tap chooses a block, and
 * the chosen block on the right at a size to read and edit.
 */
@Composable
private fun GoalWidePage(
    state: GoalUIState,
    chart: Ow64Chart,
    paneWidth: androidx.compose.ui.unit.Dp,
    onWholeCell: (Ow64Cell) -> Unit,
    onBlockCell: (Ow64Cell) -> Unit,
    onEditGoal: () -> Unit,
    onBackToGoal: () -> Unit,
    modifier: Modifier,
) {
    val selected = state.pillar?.let { CellTarget.Pillar(it) }
    Row(modifier = modifier.padding(horizontal = MaterialTheme.spacing.screenMargin)) {
        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
        ) {
            GoalHeader(state, chart, onEditGoal)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val gaps = MaterialTheme.spacing.space25 * 8 + MaterialTheme.spacing.space50 * 2
                val cell = maxOf(MaterialTheme.spacing.space600, (maxWidth - gaps) / 9)
                WholeGridView(chart, CellHandlers(onCell = onWholeCell, onLongCell = {}), selected, cell)
            }
        }
        Spacer(modifier = Modifier.width(MaterialTheme.spacing.paneGap))
        Column(
            modifier = Modifier.width(paneWidth).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
        ) {
            Text(stringResource(Res.string.grid_help), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BlockView(chart, state.pillar?.let { Ow64Grid.blockOf(it) } ?: Ow64Grid.MIDDLE, CellHandlers(onCell = onBlockCell, onLongCell = {}), null)
            if (state.pillar != null) {
                TextButton(onClick = onBackToGoal) { Text(stringResource(Res.string.grid_back_to_goal)) }
            }
            if (state.showsRoutineHint) {
                Text(stringResource(Res.string.routine_hint, state.routines), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Grid or list (D17): one segmented button under the app bar. */
@Composable
private fun ViewToggle(view: GoalView, onView: (GoalView) -> Unit, modifier: Modifier = Modifier) {
    val options = listOf(GoalView.GRID to Res.string.view_grid, GoalView.LIST to Res.string.view_list)
    SingleChoiceSegmentedButtonRow(modifier = modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (option, label) ->
            SegmentedButton(
                selected = view == option,
                onClick = { onView(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {
                    Icon(if (option == GoalView.GRID) Icons.Default.GridView else Icons.AutoMirrored.Filled.List, contentDescription = Decorative)
                },
            ) { Text(stringResource(label)) }
        }
    }
}

/** Above the list: the deadline, and D16's prompts where they are empty, as buttons to fill. */
@Composable
private fun ListHeader(state: GoalUIState, chart: Ow64Chart, onEditGoal: () -> Unit) {
    state.card?.let { GoalDeadline(it) }
    if (chart.goal.serves == null) TextButton(onClick = onEditGoal) { Text(stringResource(Res.string.goal_page_add_serves)) }
    if (chart.goal.obstacles == null) TextButton(onClick = onEditGoal) { Text(stringResource(Res.string.goal_page_add_obstacles)) }
}

/** The goal, its deadline, how full the chart is, and D16's two prompts. */
@Composable
fun GoalHeader(state: GoalUIState, chart: Ow64Chart, onEditGoal: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.compactPadding)) {
        state.card?.let { GoalDeadline(it) }
        Text(
            stringResource(Res.string.goal_actions_filled, Ow64Grid.completeness(chart).actions),
            style = MaterialTheme.typography.bodyMedium,
        )
        val goal = chart.goal
        PromptLine(goal.serves, Res.string.goal_page_serves, Res.string.goal_page_add_serves, onEditGoal)
        PromptLine(goal.obstacles, Res.string.goal_page_obstacles, Res.string.goal_page_add_obstacles, onEditGoal)
    }
}

@Composable
private fun PromptLine(
    value: String?,
    filled: StringResource,
    empty: StringResource,
    onEditGoal: () -> Unit,
) {
    if (value != null) {
        Text(stringResource(filled, value), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
    } else {
        // D16: an empty prompt is shown as one to fill, not hidden.
        TextButton(onClick = onEditGoal) { Text(stringResource(empty)) }
    }
}

@Composable
private fun SwapBanner(chart: Ow64Chart, from: CellTarget, onCancel: () -> Unit) {
    val name = when (from) {
        is CellTarget.Pillar -> chart.pillarAt(from.position)?.title
        is CellTarget.Action -> chart.actionAt(from.pillarPosition, from.position)?.title
    }.orEmpty()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(Res.string.swap_hint, name), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onCancel) { Text(stringResource(Res.string.swap_cancel)) }
    }
}

/** The catalogue's words for a goal as text (Phase 8). */
@Composable
private fun goalTextWords(): GoalTextWords {
    val why = stringResource(Res.string.goal_page_why, "\u0000")
    val measure = stringResource(Res.string.goal_page_measure, "\u0000")
    val serves = stringResource(Res.string.goal_page_serves, "\u0000")
    val obstacles = stringResource(Res.string.goal_page_obstacles, "\u0000")
    val byDate = stringResource(Res.string.goal_by_date, "\u0000")
    val withKind = stringResource(Res.string.export_with_kind, "\u0000", "\u0001")
    return GoalTextWords(
        why = { why.replace("\u0000", it) },
        measure = { measure.replace("\u0000", it) },
        serves = { serves.replace("\u0000", it) },
        obstacles = { obstacles.replace("\u0000", it) },
        byDate = { byDate.replace("\u0000", it) },
        withKind = { title, kind -> withKind.replace("\u0000", title).replace("\u0001", kind) },
        task = stringResource(Res.string.kind_task),
        taskDone = stringResource(Res.string.kind_task_done),
        routine = stringResource(Res.string.kind_routine),
    )
}
