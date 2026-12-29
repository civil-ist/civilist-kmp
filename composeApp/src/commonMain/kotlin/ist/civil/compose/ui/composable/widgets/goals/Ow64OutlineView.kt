package ist.civil.compose.ui.composable.widgets.goals

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import ist.civil.app.resources.Res
import ist.civil.app.resources.add_action
import ist.civil.app.resources.add_pillar
import ist.civil.app.resources.cell_action
import ist.civil.app.resources.cell_action_empty
import ist.civil.app.resources.cell_pillar
import ist.civil.app.resources.cell_pillar_empty
import ist.civil.app.resources.edit_pillar
import ist.civil.app.resources.goal_actions_filled
import ist.civil.app.resources.goal_page_measure
import ist.civil.app.resources.goal_page_obstacles
import ist.civil.app.resources.goal_page_serves
import ist.civil.app.resources.goal_page_why
import ist.civil.app.resources.outline_pillar_counts
import ist.civil.app.resources.outline_routines
import ist.civil.app.resources.state_collapsed
import ist.civil.app.resources.state_expanded
import ist.civil.compose.goals.Ow64Outline
import ist.civil.compose.goals.PillarNode
import ist.civil.compose.ui.view.model.CellTarget
import mobi.giza.compose.ui.composable.widgets.Decorative
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** The list's place in its rows: the goal is row 0, then each pillar and its open actions. */
fun Ow64Outline.rowOf(pillar: Int, open: Set<Int>): Int {
    var row = 1
    for (node in pillars) {
        if (node.position == pillar) return row
        row += 1 + if (node.position in open) node.actions.size else 0
    }
    return 0
}

/**
 * A goal's chart as a collapsible list (docs/harada-method.md, Phase 4b): the goal, always open, then
 * the eight pillars in order, each opening onto its eight actions. Empty slots stay (D19).
 */
@Composable
fun Ow64OutlineView(
    outline: Ow64Outline,
    open: Set<Int>,
    listState: LazyListState,
    onTogglePillar: (Int) -> Unit,
    onEdit: (CellTarget) -> Unit,
    header: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(state = listState, modifier = modifier, contentPadding = PaddingValues(bottom = MaterialTheme.spacing.screenMargin)) {
        item(key = "goal") {
            Column(modifier = Modifier.padding(MaterialTheme.spacing.screenMargin), verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.compactPadding)) {
                header()
                GoalRow(outline)
            }
        }
        for (node in outline.pillars) {
            item(key = "pillar-${node.position}") {
                PillarRow(node, node.position in open, onToggle = { onTogglePillar(node.position) }, onEdit = { onEdit(CellTarget.Pillar(node.position)) })
            }
            if (node.position in open && node.pillar != null) {
                items(node.actions, key = { "action-${node.position}-${it.position}" }) { slot ->
                    ActionRow(node, slot.position, onEdit = { onEdit(CellTarget.Action(node.position, slot.position)) })
                }
            }
        }
    }
}

/** The goal, with its completeness and its prompts folded to a line each. */
@Composable
private fun GoalRow(outline: Ow64Outline) {
    val goal = outline.goal
    Text(goal.title, style = MaterialTheme.typography.titleLarge)
    Text(stringResource(Res.string.goal_actions_filled, outline.completeness.actions), style = MaterialTheme.typography.bodyMedium)
    FoldedLine(goal.why, Res.string.goal_page_why)
    FoldedLine(goal.measure, Res.string.goal_page_measure)
    FoldedLine(goal.serves, Res.string.goal_page_serves)
    FoldedLine(goal.obstacles, Res.string.goal_page_obstacles)
}

@Composable
private fun FoldedLine(value: String?, format: StringResource) {
    value ?: return
    Text(
        stringResource(format, value),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * A pillar: its whole surface opens and closes it, and the trailing button edits it. An empty slot
 * is an *Add pillar* row that opens the sheet, with nothing under it.
 */
@Composable
private fun PillarRow(node: PillarNode, isOpen: Boolean, onToggle: () -> Unit, onEdit: () -> Unit) {
    val pillar = node.pillar
    val description = pillar?.let { stringResource(Res.string.cell_pillar, node.position + 1, it.title, node.filled) }
        ?: stringResource(Res.string.cell_pillar_empty, node.position + 1)
    val state = stringResource(if (isOpen) Res.string.state_expanded else Res.string.state_collapsed)
    Column {
        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = if (pillar == null) onEdit else onToggle)
                .minimumInteractiveComponentSize()
                .padding(horizontal = MaterialTheme.spacing.screenMargin)
                .semantics(mergeDescendants = true) {
                    heading()
                    role = Role.Button
                    contentDescription = description
                    if (pillar != null) stateDescription = state
                },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        ) {
            if (pillar != null) {
                Icon(if (isOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = Decorative)
                Text(pillar.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(
                    stringResource(Res.string.outline_pillar_counts, node.filled, pluralStringResource(Res.plurals.outline_routines, node.routines, node.routines)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(Res.string.edit_pillar, pillar.title))
                }
            } else {
                Text(
                    stringResource(Res.string.add_pillar),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** An action, indented under its pillar, with the same mark as in the grid; empty is *Add action*. */
@Composable
private fun ActionRow(node: PillarNode, position: Int, onEdit: () -> Unit) {
    val pillar = node.pillar ?: return
    val action = node.actions[position].action
    val description = action?.let { stringResource(Res.string.cell_action, position + 1, pillar.title, it.title, it.kindWords()) }
        ?: stringResource(Res.string.cell_action_empty, position + 1, pillar.title)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit)
            .minimumInteractiveComponentSize()
            .padding(start = MaterialTheme.spacing.space700, end = MaterialTheme.spacing.screenMargin)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
    ) {
        if (action != null) {
            Text(action.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            KindMark(action, MaterialTheme.spacing.space250)
        } else {
            Text(
                stringResource(Res.string.add_action),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
