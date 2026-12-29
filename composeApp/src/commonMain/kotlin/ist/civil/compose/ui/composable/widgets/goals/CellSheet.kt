package ist.civil.compose.ui.composable.widgets.goals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import ist.civil.app.resources.Res
import ist.civil.app.resources.clear_action_title
import ist.civil.app.resources.clear_actions
import ist.civil.app.resources.clear_body
import ist.civil.app.resources.clear_body_simple
import ist.civil.app.resources.clear_count_failed
import ist.civil.app.resources.clear_pillar_title
import ist.civil.app.resources.clear_ticks
import ist.civil.app.resources.day_fri
import ist.civil.app.resources.day_mon
import ist.civil.app.resources.day_sat
import ist.civil.app.resources.day_sun
import ist.civil.app.resources.day_thu
import ist.civil.app.resources.day_tue
import ist.civil.app.resources.day_wed
import ist.civil.app.resources.move_title
import ist.civil.app.resources.place_bottom
import ist.civil.app.resources.place_bottom_left
import ist.civil.app.resources.place_bottom_right
import ist.civil.app.resources.place_empty
import ist.civil.app.resources.place_left
import ist.civil.app.resources.place_right
import ist.civil.app.resources.place_top
import ist.civil.app.resources.place_top_left
import ist.civil.app.resources.place_top_right
import ist.civil.app.resources.place_with
import ist.civil.app.resources.sheet_action
import ist.civil.app.resources.sheet_cancel
import ist.civil.app.resources.sheet_clear
import ist.civil.app.resources.sheet_days
import ist.civil.app.resources.sheet_due
import ist.civil.app.resources.sheet_idea
import ist.civil.app.resources.sheet_mark_done
import ist.civil.app.resources.sheet_mark_not_done
import ist.civil.app.resources.sheet_move
import ist.civil.app.resources.sheet_no_days
import ist.civil.app.resources.sheet_pillar
import ist.civil.app.resources.sheet_problem_long
import ist.civil.app.resources.sheet_problem_text
import ist.civil.app.resources.sheet_routine
import ist.civil.app.resources.sheet_save
import ist.civil.app.resources.sheet_task
import ist.civil.app.resources.sheet_text_action
import ist.civil.app.resources.sheet_text_pillar
import ist.civil.app.resources.sheet_what_is_it
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.goals.CellDraft
import ist.civil.compose.goals.DraftProblem
import ist.civil.compose.goals.Weekdays
import ist.civil.compose.repository.ClearImpact
import ist.civil.compose.ui.view.model.CellTarget
import kotlinx.datetime.DayOfWeek
import mobi.giza.compose.ui.composable.widgets.dialogs.ModalBottomSheet
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** The eight places around a middle, by position (D6), for the move picker. */
val PLACE_NAMES: List<StringResource> = listOf(
    Res.string.place_top_left, Res.string.place_top, Res.string.place_top_right, Res.string.place_left,
    Res.string.place_right, Res.string.place_bottom_left, Res.string.place_bottom, Res.string.place_bottom_right,
)

private val DAY_NAMES: Map<DayOfWeek, StringResource> = mapOf(
    DayOfWeek.MONDAY to Res.string.day_mon,
    DayOfWeek.TUESDAY to Res.string.day_tue,
    DayOfWeek.WEDNESDAY to Res.string.day_wed,
    DayOfWeek.THURSDAY to Res.string.day_thu,
    DayOfWeek.FRIDAY to Res.string.day_fri,
    DayOfWeek.SATURDAY to Res.string.day_sat,
    DayOfWeek.SUNDAY to Res.string.day_sun,
)

/**
 * The cell sheet (Phase 4a), the same from the grid and the list: the text, and for an action what
 * it is -- an idea, a task with a due date, or a routine with its days (D7, D8). **Move to…** and
 * **Clear** for a filled cell. The draft is the caller's, so it outlives the sheet; while [pending]
 * the sheet takes no edits and no second write, so what lands is what the person sees.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EditCellSheet(
    target: CellTarget,
    draft: CellDraft,
    onDraft: (CellDraft) -> Unit,
    filled: Boolean,
    /** For each of the other places, its name and what is there now (null when empty). */
    places: List<Pair<Int, String?>>,
    onSave: (CellDraft) -> Unit,
    onMove: (Int) -> Unit,
    /** Null when it could not be counted: then the cell cannot be cleared (D10). */
    impact: suspend () -> ClearImpact?,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
    /** Why the last write failed; the draft stays as typed. */
    error: String? = null,
    /** A write of this sheet is in flight. */
    pending: Boolean = false,
    /** For a saved task: whether it is done. Null for anything else. */
    taskDone: Boolean? = null,
    onTaskDone: (Boolean) -> Unit = {},
) {
    val editable = !pending
    var moving by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val isAction = target is CellTarget.Action
    val problems = draft.problems()

    ModalBottomSheet(onDismiss = onDismiss, skipPartiallyExpanded = true) {
        Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap)) {
            Text(
                stringResource(if (isAction) Res.string.sheet_action else Res.string.sheet_pillar),
                style = MaterialTheme.typography.titleMedium,
            )
            val textProblem = when {
                DraftProblem.TITLE_TOO_LONG in problems -> Res.string.sheet_problem_long
                DraftProblem.TITLE_MISSING in problems && draft.text.isNotEmpty() -> Res.string.sheet_problem_text
                else -> null
            }
            OutlinedTextField(
                value = draft.text,
                onValueChange = { onDraft(draft.copy(text = it)) },
                enabled = editable,
                label = { Text(stringResource(if (isAction) Res.string.sheet_text_action else Res.string.sheet_text_pillar)) },
                isError = textProblem != null,
                supportingText = textProblem?.let { { Text(stringResource(it)) } },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isAction) {
                Text(stringResource(Res.string.sheet_what_is_it), style = MaterialTheme.typography.titleSmall)
                val kinds = listOf(ActionKind.IDEA to Res.string.sheet_idea, ActionKind.TASK to Res.string.sheet_task, ActionKind.ROUTINE to Res.string.sheet_routine)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    kinds.forEachIndexed { index, (kind, label) ->
                        SegmentedButton(
                            selected = draft.kind == kind,
                            onClick = { onDraft(draft.copy(kind = kind)) },
                            enabled = editable,
                            shape = SegmentedButtonDefaults.itemShape(index, kinds.size),
                        ) {
                            // One word each, so three fit a phone's width beside the selected check
                            // mark; one line, whatever the language makes of them.
                            Text(stringResource(label), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                when (draft.kind) {
                    ActionKind.TASK -> {
                        GoalDateField(
                            label = stringResource(Res.string.sheet_due),
                            date = draft.dueOn,
                            enabled = editable,
                            onDate = { onDraft(draft.copy(dueOn = it)) },
                        )
                        // A task with no due date never reaches the check sheet: it is done here.
                        if (taskDone != null) {
                            TextButton(onClick = { onTaskDone(!taskDone) }, enabled = editable) {
                                Text(stringResource(if (taskDone) Res.string.sheet_mark_not_done else Res.string.sheet_mark_done))
                            }
                        }
                    }
                    ActionKind.ROUTINE -> {
                        Text(stringResource(Res.string.sheet_days), style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap)) {
                            Weekdays.WEEK.forEach { day ->
                                FilterChip(
                                    selected = Weekdays.includes(draft.weekdays, day),
                                    onClick = { onDraft(draft.copy(weekdays = Weekdays.toggle(draft.weekdays, day))) },
                                    enabled = editable,
                                    label = { Text(stringResource(DAY_NAMES.getValue(day))) },
                                )
                            }
                        }
                        if (DraftProblem.NO_WEEKDAYS in problems) {
                            Text(stringResource(Res.string.sheet_no_days), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    ActionKind.IDEA -> Unit
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap), verticalAlignment = Alignment.CenterVertically) {
                if (filled) {
                    TextButton(onClick = { moving = true }, enabled = editable) { Text(stringResource(Res.string.sheet_move)) }
                    TextButton(onClick = { clearing = true }, enabled = editable) { Text(stringResource(Res.string.sheet_clear)) }
                }
                Row(modifier = Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                    Button(onClick = { onSave(draft) }, enabled = editable && draft.canSave) { Text(stringResource(Res.string.sheet_save)) }
                }
            }
        }
    }

    if (moving) {
        MoveToDialog(places = places, onMove = { moving = false; onMove(it) }, onDismiss = { moving = false })
    }
    if (clearing) {
        ClearDialog(isAction, impact, onConfirm = { clearing = false; onClear() }, onDismiss = { clearing = false })
    }
}

/** **Move to…**: the seven other places, each saying what is there now. */
@Composable
fun MoveToDialog(places: List<Pair<Int, String?>>, onMove: (Int) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.move_title)) },
        text = {
            Column(modifier = Modifier.selectableGroup()) {
                places.forEach { (position, occupant) ->
                    val place = stringResource(PLACE_NAMES[position])
                    val label = occupant?.let { stringResource(Res.string.place_with, place, it) } ?: stringResource(Res.string.place_empty, place)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(selected = false, role = Role.RadioButton, onClick = { onMove(position) })
                            .minimumInteractiveComponentSize(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
                    ) {
                        RadioButton(selected = false, onClick = null)
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.sheet_cancel)) } },
    )
}

/** D10: clearing says what will go, in numbers, before anything does. */
@Composable
fun ClearDialog(isAction: Boolean, impact: suspend () -> ClearImpact?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    var counted by remember { mutableStateOf<ClearImpact?>(null) }
    var countFailed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val result = impact()
        if (result == null) countFailed = true else counted = result
    }
    val body = if (countFailed) stringResource(Res.string.clear_count_failed) else counted?.let { c ->
        val actions = pluralStringResource(Res.plurals.clear_actions, c.actions, c.actions)
        val ticks = pluralStringResource(Res.plurals.clear_ticks, c.ticks, c.ticks)
        when {
            c.actions == 0 && c.ticks == 0 -> stringResource(Res.string.clear_body_simple)
            else -> stringResource(Res.string.clear_body, actions, ticks)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (isAction) Res.string.clear_action_title else Res.string.clear_pillar_title)) },
        text = { body?.let { Text(it) } },
        confirmButton = { TextButton(onClick = onConfirm, enabled = counted != null) { Text(stringResource(Res.string.sheet_clear)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(Res.string.sheet_cancel)) } },
    )
}
