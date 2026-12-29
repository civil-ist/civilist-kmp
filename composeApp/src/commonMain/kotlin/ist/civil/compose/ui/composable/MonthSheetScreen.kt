package ist.civil.compose.ui.composable

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewmodel.compose.viewModel
import ist.civil.app.resources.Res
import ist.civil.app.resources.month_apr
import ist.civil.app.resources.month_aug
import ist.civil.app.resources.month_dec
import ist.civil.app.resources.month_empty
import ist.civil.app.resources.month_error
import ist.civil.app.resources.month_feb
import ist.civil.app.resources.month_jan
import ist.civil.app.resources.month_jul
import ist.civil.app.resources.month_jun
import ist.civil.app.resources.month_label
import ist.civil.app.resources.month_mar
import ist.civil.app.resources.month_may
import ist.civil.app.resources.month_next
import ist.civil.app.resources.month_nov
import ist.civil.app.resources.month_oct
import ist.civil.app.resources.month_previous
import ist.civil.app.resources.month_rate
import ist.civil.app.resources.month_row
import ist.civil.app.resources.month_sep
import ist.civil.app.resources.month_streak
import ist.civil.app.resources.month_title
import ist.civil.compose.goals.MonthRow
import ist.civil.compose.goals.MonthSheet
import ist.civil.compose.goals.SheetMark
import ist.civil.compose.repository.GoalRepository
import ist.civil.compose.ui.view.model.MonthSheetUIState
import ist.civil.compose.ui.view.model.MonthSheetViewModel
import kotlinx.datetime.Month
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

private val MONTH_NAMES: Map<Month, StringResource> = mapOf(
    Month.JANUARY to Res.string.month_jan, Month.FEBRUARY to Res.string.month_feb, Month.MARCH to Res.string.month_mar,
    Month.APRIL to Res.string.month_apr, Month.MAY to Res.string.month_may, Month.JUNE to Res.string.month_jun,
    Month.JULY to Res.string.month_jul, Month.AUGUST to Res.string.month_aug, Month.SEPTEMBER to Res.string.month_sep,
    Month.OCTOBER to Res.string.month_oct, Month.NOVEMBER to Res.string.month_nov, Month.DECEMBER to Res.string.month_dec,
)

/**
 * The month sheet (docs/harada-method.md, Phase 5): one row per routine, one column per day -- a
 * tick, a blank, or a dash where it was not scheduled -- and each row's rate and streak. The names
 * stay put while the days scroll sideways.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MonthSheetScreen(repository: GoalRepository, onNavigateBack: () -> Unit) {
    val viewModel: MonthSheetViewModel = viewModel(factory = MonthSheetViewModel.factory(repository))
    LaunchedEffect(true) { viewModel.initiate() }
    val uiState by viewModel.state.collectAsState()

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.month_title)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
            )
        },
    ) { padding ->
        ScreenStateTransition(uiState) { state ->
            when (state) {
                MonthSheetUIState.Loading -> LoadingDataIndicator(modifier = Modifier.fillMaxSize().padding(padding).readableContent())
                is MonthSheetUIState.Error -> ErrorState(
                    message = stringResource(Res.string.month_error),
                    onRetry = viewModel::reload,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
                is MonthSheetUIState.Loaded -> Column(
                    modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(MaterialTheme.spacing.screenMargin),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = viewModel::previousMonth) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = stringResource(Res.string.month_previous))
                        }
                        Text(
                            stringResource(Res.string.month_label, stringResource(MONTH_NAMES.getValue(state.sheet.month)), state.sheet.year),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f).semantics { heading() },
                        )
                        IconButton(onClick = viewModel::nextMonth, enabled = state.canGoForward) {
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = stringResource(Res.string.month_next))
                        }
                    }
                    if (state.sheet.rows.isEmpty()) {
                        EmptyState(message = stringResource(Res.string.month_empty), icon = Icons.Default.CalendarMonth)
                    } else {
                        SheetTable(state.sheet)
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetTable(sheet: MonthSheet) {
    val cell = MaterialTheme.spacing.space400
    val nameWidth = MaterialTheme.spacing.space900 * 2
    // Open on today, a few days in from the left edge, rather than on the 1st.
    val daysScroll = rememberScrollState()
    val todayIndex = sheet.todayIndex
    val cellPx = with(LocalDensity.current) { cell.roundToPx() }
    // Today's column moves at midnight, and the sheet follows it.
    LaunchedEffect(sheet.year, sheet.month, todayIndex) {
        daysScroll.scrollTo(if (todayIndex == null) 0 else ((todayIndex - 3).coerceAtLeast(0)) * cellPx)
    }
    Row {
        // The names, pinned.
        Column(modifier = Modifier.width(nameWidth)) {
            Box(modifier = Modifier.height(cell))
            sheet.rows.forEach { row ->
                Text(
                    row.action.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.height(cell).fillMaxWidth().clearAndSetSemantics { },
                )
            }
        }
        // The days, the rate and the streak, scrolling sideways.
        Column(modifier = Modifier.horizontalScroll(daysScroll)) {
            Row(modifier = Modifier.clearAndSetSemantics { }) {
                (1..sheet.days).forEach { d ->
                    Text(d.toString(), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, modifier = Modifier.size(cell))
                }
            }
            sheet.rows.forEach { row -> SheetRow(row, cell) }
        }
    }
}

/** One routine's month: read as a sentence, since 31 marks are noise to a screen reader. */
@Composable
private fun SheetRow(row: MonthRow, cell: androidx.compose.ui.unit.Dp) {
    val description = stringResource(Res.string.month_row, row.action.title, row.rate.done, row.rate.scheduled, row.streak)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clearAndSetSemantics { contentDescription = description }) {
        row.marks.forEach { mark ->
            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(cell)) {
                when (mark) {
                    SheetMark.TICK -> Icon(Icons.Default.Check, contentDescription = Decorative, tint = MaterialTheme.colorScheme.primary)
                    SheetMark.BLANK -> Text("·", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.error)
                    SheetMark.OFF -> Text("–", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    SheetMark.FUTURE -> Unit
                }
            }
        }
        Text(
            stringResource(Res.string.month_rate, row.rate.done, row.rate.scheduled),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = MaterialTheme.spacing.relatedGap),
        )
        Text(stringResource(Res.string.month_streak, row.streak), style = MaterialTheme.typography.labelMedium)
    }
}
