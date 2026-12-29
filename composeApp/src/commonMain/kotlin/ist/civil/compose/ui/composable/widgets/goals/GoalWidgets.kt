package ist.civil.compose.ui.composable.widgets.goals

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import ist.civil.app.resources.Res
import ist.civil.app.resources.goal_actions_filled
import ist.civil.app.resources.goal_archive
import ist.civil.app.resources.goal_by_date
import ist.civil.app.resources.goal_cancel
import ist.civil.app.resources.goal_choose_date
import ist.civil.app.resources.goal_clear_date
import ist.civil.app.resources.goal_date_ok
import ist.civil.app.resources.goal_days_left
import ist.civil.app.resources.goal_deadline
import ist.civil.app.resources.goal_delete
import ist.civil.app.resources.goal_delete_body
import ist.civil.app.resources.goal_delete_title
import ist.civil.app.resources.goal_focus
import ist.civil.app.resources.goal_make_focus
import ist.civil.app.resources.goal_mark_achieved
import ist.civil.app.resources.goal_more
import ist.civil.app.resources.goal_no_date
import ist.civil.app.resources.goal_overdue
import ist.civil.app.resources.goal_restore
import ist.civil.app.resources.goal_week_rate
import ist.civil.app.resources.goals_section_hide
import ist.civil.app.resources.goals_section_show
import ist.civil.app.resources.journal_write_today
import ist.civil.app.resources.journal_written
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.ui.view.state.GoalCard
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import mobi.giza.compose.ui.composable.widgets.Decorative
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** What the person can do to a goal from its card or its page (docs/harada-method.md, D1, D10). */
class GoalActions(
    val makeFocus: (String) -> Unit,
    val markAchieved: (String) -> Unit,
    val archive: (String) -> Unit,
    val restore: (String) -> Unit,
    val delete: (String) -> Unit,
)

/** The goal's target date and how long is left, or that it is overdue. */
@Composable
fun GoalDeadline(card: GoalCard) {
    val target = card.targetDate ?: return
    val days = card.daysLeft ?: return
    val left = if (card.overdue) {
        stringResource(Res.string.goal_overdue)
    } else {
        pluralStringResource(Res.plurals.goal_days_left, days, days)
    }
    val text = stringResource(Res.string.goal_deadline, left, stringResource(Res.string.goal_by_date, target.toString()))
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (card.overdue) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** One goal in the list: its title, deadline, how full its grid is, and this week's routines. */
@Composable
fun GoalCardView(card: GoalCard, actions: GoalActions, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val colors = if (card.goal.isFocus) {
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    } else {
        CardDefaults.cardColors()
    }
    Card(onClick = onOpen, colors = colors, modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(MaterialTheme.spacing.containerPadding),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.compactPadding)) {
                if (card.goal.isFocus) {
                    AssistChip(onClick = onOpen, label = { Text(stringResource(Res.string.goal_focus)) })
                }
                Text(card.goal.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                GoalDeadline(card)
                Text(
                    stringResource(Res.string.goal_actions_filled, card.completeness.actions),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (card.weekRate.scheduled > 0) {
                    Text(
                        stringResource(Res.string.goal_week_rate, card.weekRate.done, card.weekRate.scheduled),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            GoalMenu(card.goal.id, card.goal.status, card.goal.isFocus, actions)
        }
    }
}

/** The goal's overflow menu, with D10's confirmation before a delete. */
@Composable
fun GoalMenu(goalId: String, status: GoalStatus, isFocus: Boolean, actions: GoalActions, extra: @Composable (dismiss: () -> Unit) -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.goal_more))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            extra { open = false }
            if (status == GoalStatus.ACTIVE && !isFocus) {
                DropdownMenuItem(text = { Text(stringResource(Res.string.goal_make_focus)) }, onClick = { open = false; actions.makeFocus(goalId) })
            }
            if (status == GoalStatus.ACTIVE) {
                DropdownMenuItem(text = { Text(stringResource(Res.string.goal_mark_achieved)) }, onClick = { open = false; actions.markAchieved(goalId) })
                DropdownMenuItem(text = { Text(stringResource(Res.string.goal_archive)) }, onClick = { open = false; actions.archive(goalId) })
            } else {
                DropdownMenuItem(text = { Text(stringResource(Res.string.goal_restore)) }, onClick = { open = false; actions.restore(goalId) })
            }
            DropdownMenuItem(text = { Text(stringResource(Res.string.goal_delete)) }, onClick = { open = false; confirmingDelete = true })
        }
    }
    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(Res.string.goal_delete_title)) },
            text = { Text(stringResource(Res.string.goal_delete_body)) },
            confirmButton = {
                TextButton(onClick = { confirmingDelete = false; actions.delete(goalId) }) { Text(stringResource(Res.string.goal_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) { Text(stringResource(Res.string.goal_cancel)) }
            },
        )
    }
}

/** A heading that opens and closes the section under it. */
@Composable
fun SectionToggle(title: String, open: Boolean, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val action = stringResource(if (open) Res.string.goals_section_hide else Res.string.goals_section_show, title)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
            .minimumInteractiveComponentSize()
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = Decorative)
    }
}

/** A date with a picker and a clear button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoalDateField(label: String, date: LocalDate?, enabled: Boolean, onDate: (LocalDate?) -> Unit, modifier: Modifier = Modifier) {
    var picking by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(date?.toString() ?: stringResource(Res.string.goal_no_date), style = MaterialTheme.typography.bodyLarge)
        }
        TextButton(onClick = { picking = true }, enabled = enabled) { Text(stringResource(Res.string.goal_choose_date)) }
        if (date != null) {
            TextButton(onClick = { onDate(null) }, enabled = enabled) { Text(stringResource(Res.string.goal_clear_date)) }
        }
    }
    if (picking) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = date?.atStartOfDayIn(TimeZone.UTC)?.toEpochMilliseconds(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    pickerState.selectedDateMillis?.let { millis ->
                        onDate(Instant.fromEpochMilliseconds(millis).toLocalDateTime(TimeZone.UTC).date)
                    }
                }) { Text(stringResource(Res.string.goal_date_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { picking = false }) { Text(stringResource(Res.string.goal_cancel)) }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

/** *Write today's entry* or *Journal written* (Phase 6): opens the day's entry. */
@Composable
fun JournalChip(written: Boolean, onOpen: () -> Unit) {
    AssistChip(
        onClick = onOpen,
        label = { Text(stringResource(if (written) Res.string.journal_written else Res.string.journal_write_today)) },
    )
}
