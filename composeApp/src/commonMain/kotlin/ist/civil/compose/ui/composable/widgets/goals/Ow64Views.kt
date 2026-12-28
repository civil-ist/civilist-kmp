package ist.civil.compose.ui.composable.widgets.goals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ist.civil.app.resources.Res
import ist.civil.app.resources.add_action
import ist.civil.app.resources.add_pillar
import ist.civil.app.resources.cell_action
import ist.civil.app.resources.cell_action_empty
import ist.civil.app.resources.cell_goal
import ist.civil.app.resources.cell_needs_pillar
import ist.civil.app.resources.cell_pillar
import ist.civil.app.resources.cell_pillar_empty
import ist.civil.app.resources.kind_idea
import ist.civil.app.resources.kind_routine
import ist.civil.app.resources.kind_task
import ist.civil.app.resources.kind_task_done
import ist.civil.app.resources.pillar_filled
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.goals.Ow64Cell
import ist.civil.compose.goals.Ow64Chart
import ist.civil.compose.goals.Ow64Grid
import ist.civil.compose.ui.view.model.CellTarget
import mobi.giza.compose.ui.composable.widgets.Decorative
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.stringResource

/** How a cell answers a tap and a long press. */
class CellHandlers(
    /** The centre block's pillar or a block's middle: zoom to it (or edit it when zoomed in). */
    val onCell: (Ow64Cell) -> Unit,
    /** Long press: the start, or the end, of a swap within one block. */
    val onLongCell: (Ow64Cell) -> Unit,
)

/** The words a screen reader reads for an action's kind, and the cell's own words. */
@Composable
fun GoalAction.kindWords(): String = stringResource(
    when (kind) {
        ActionKind.IDEA -> Res.string.kind_idea
        ActionKind.TASK -> if (doneOn != null) Res.string.kind_task_done else Res.string.kind_task
        ActionKind.ROUTINE -> Res.string.kind_routine
    },
)

/** The mark beside an action for what it is (D7): nothing for an idea. The description says it. */
@Composable
fun KindMark(action: GoalAction, size: Dp) {
    val icon = when (action.kind) {
        ActionKind.IDEA -> return
        ActionKind.TASK -> if (action.doneOn != null) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank
        ActionKind.ROUTINE -> Icons.Default.Repeat
    }
    Icon(icon, contentDescription = Decorative, modifier = Modifier.size(size))
}

/** What a screen reader says for [cell] (Phase 4a, *Semantics*). */
@Composable
fun Ow64Cell.described(): String = when (this) {
    is Ow64Cell.Middle -> stringResource(Res.string.cell_goal, goal.title)
    is Ow64Cell.Pillar -> pillar?.let { stringResource(Res.string.cell_pillar, position + 1, it.title, filledActions) }
        ?: stringResource(Res.string.cell_pillar_empty, position + 1)
    is Ow64Cell.Action -> when {
        pillar == null -> stringResource(Res.string.cell_needs_pillar)
        action == null -> stringResource(Res.string.cell_action_empty, position + 1, pillar.title)
        else -> stringResource(Res.string.cell_action, position + 1, pillar.title, action.title, action.kindWords())
    }
}

/** The sheet target a cell edits; the goal itself is edited by its form, and has none. */
fun Ow64Cell.target(): CellTarget? = when (this) {
    is Ow64Cell.Middle -> null
    is Ow64Cell.Pillar -> CellTarget.Pillar(position)
    is Ow64Cell.Action -> if (pillar == null) null else CellTarget.Action(pillarPosition, position)
}

/**
 * One cell, its colour from its role (goal: primary container; pillar: secondary container; action:
 * surface with an outline), never a written colour. [compact] is the whole grid's small type.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Ow64CellView(cell: Ow64Cell, handlers: CellHandlers, compact: Boolean, selected: Boolean, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (cell) {
        is Ow64Cell.Middle -> scheme.primaryContainer to scheme.onPrimaryContainer
        is Ow64Cell.Pillar -> scheme.secondaryContainer to scheme.onSecondaryContainer
        is Ow64Cell.Action -> scheme.surface to scheme.onSurface
    }
    val border = when {
        selected -> BorderStroke(2.dp, scheme.primary)
        cell is Ow64Cell.Action -> BorderStroke(1.dp, scheme.outlineVariant)
        else -> null
    }
    val description = cell.described()
    val style: TextStyle = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge
    Surface(
        color = container,
        contentColor = content,
        border = border,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .aspectRatio(1f)
            .combinedClickable(
                onClick = { handlers.onCell(cell) },
                onLongClick = { handlers.onLongCell(cell) },
            )
            .minimumInteractiveComponentSize()
            .clearAndSetSemantics { contentDescription = description },
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize().padding(MaterialTheme.spacing.space25)) {
            CellText(cell, style, compact)
        }
    }
}

@Composable
private fun CellText(cell: Ow64Cell, style: TextStyle, compact: Boolean) {
    val lines = if (compact) 3 else 4
    when (cell) {
        is Ow64Cell.Middle -> Text(cell.goal.title, style = style, textAlign = TextAlign.Center, maxLines = lines, overflow = TextOverflow.Ellipsis)
        is Ow64Cell.Pillar -> {
            val text = cell.pillar?.let {
                if (cell.inCentre && !compact) stringResource(Res.string.pillar_filled, it.title, cell.filledActions) else it.title
            } ?: stringResource(Res.string.add_pillar)
            Text(text, style = style, textAlign = TextAlign.Center, maxLines = lines, overflow = TextOverflow.Ellipsis)
        }
        is Ow64Cell.Action -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val action = cell.action
            when {
                action != null -> {
                    if (!compact) KindMark(action, MaterialTheme.spacing.space200)
                    Text(action.title, style = style, textAlign = TextAlign.Center, maxLines = lines, overflow = TextOverflow.Ellipsis)
                }
                cell.pillar != null && !compact -> Text(
                    stringResource(Res.string.add_action),
                    style = style,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** A 3 × 3 block: the centre block, or a pillar's, readable on a phone. */
@Composable
fun BlockView(chart: Ow64Chart, block: Int, handlers: CellHandlers, selected: CellTarget?, modifier: Modifier = Modifier) {
    val cells = Ow64Grid.block(chart, block)
    Column(
        modifier = modifier.fillMaxWidth().semantics { collectionInfo = CollectionInfo(rowCount = 3, columnCount = 3) },
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.space50),
    ) {
        for (r in 0..2) {
            Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.space50)) {
                for (c in 0..2) {
                    val cell = cells[r * 3 + c]
                    Ow64CellView(
                        cell = cell,
                        handlers = handlers,
                        compact = false,
                        selected = selected != null && cell.target() == selected,
                        modifier = Modifier.weight(1f).semantics {
                            collectionItemInfo = CollectionItemInfo(rowIndex = r, rowSpan = 1, columnIndex = c, columnSpan = 1)
                        },
                    )
                }
            }
        }
    }
}

/**
 * All 81 cells (Phase 4a, *Whole grid*): small, for the picture of it. It scrolls sideways where the
 * window is too narrow for 81 cells of a touch target each.
 */
@Composable
fun WholeGridView(chart: Ow64Chart, handlers: CellHandlers, selected: CellTarget?, cellSize: Dp, modifier: Modifier = Modifier) {
    val cells = Ow64Grid.cells(chart)
    Box(modifier = modifier.horizontalScroll(rememberScrollState())) {
        Column(
            modifier = Modifier.semantics { collectionInfo = CollectionInfo(rowCount = 9, columnCount = 9) },
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.space25),
        ) {
            for (r in 0..8) {
                Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.space25)) {
                    for (c in 0..8) {
                        val cell = cells[r * 9 + c]
                        // A block's edge is wider than a cell's, so the nine blocks read as blocks.
                        if (c == 3 || c == 6) Box(modifier = Modifier.width(MaterialTheme.spacing.space50))
                        Ow64CellView(
                            cell = cell,
                            handlers = handlers,
                            compact = true,
                            selected = selected != null && cell.target() == selected,
                            modifier = Modifier.size(cellSize).semantics {
                                collectionItemInfo = CollectionItemInfo(rowIndex = r, rowSpan = 1, columnIndex = c, columnSpan = 1)
                            },
                        )
                    }
                }
                if (r == 2 || r == 5) Box(modifier = Modifier.size(MaterialTheme.spacing.space50))
            }
        }
    }
}
