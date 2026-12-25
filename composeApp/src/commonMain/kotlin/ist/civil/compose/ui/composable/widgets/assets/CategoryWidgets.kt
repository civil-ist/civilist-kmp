package ist.civil.compose.ui.composable.widgets.assets

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ist.civil.compose.assets.CategoryCount
import ist.civil.compose.assets.TreeRow
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.asset_count_direct_and_total
import ist.civil.compose.resources.asset_count_here
import ist.civil.compose.resources.asset_count_units
import ist.civil.compose.resources.asset_counts_described
import ist.civil.compose.resources.cancel
import ist.civil.compose.resources.category_pick_done
import ist.civil.compose.ui.theme.spacing
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/**
 * The deepest a category is indented (docs/asset-management.md, D9). Past it the indent would leave
 * no room for a name on a phone, so deeper categories sit at this depth with their path below.
 */
const val MAX_SHOWN_DEPTH = 4

/** How far in a category at [depth] is drawn. */
@Composable
fun indentFor(depth: Int) = MaterialTheme.spacing.containerPadding * minOf(depth, MAX_SHOWN_DEPTH)

/**
 * A category's counts in a line: *2 · 7*, with *· 9 items* where units differ from assets, and a
 * description that says the same in words (D15).
 */
@Composable
fun CategoryCountText(count: CategoryCount, modifier: Modifier = Modifier) {
    val described = stringResource(
        Res.string.asset_counts_described,
        pluralStringResource(Res.plurals.asset_count_here, count.direct, count.direct),
        count.total,
    )
    val units = if (count.units != count.total) pluralStringResource(Res.plurals.asset_count_units, count.units, count.units) else null
    Text(
        text = listOfNotNull(stringResource(Res.string.asset_count_direct_and_total, count.direct, count.total), units).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.semantics { contentDescription = listOfNotNull(described, units).joinToString(", ") },
    )
}

/**
 * A choice of one category, or of [noneLabel] for none -- the top level for a category, or
 * *Uncategorised* for an asset. [rows] is what may be chosen: the caller leaves out what may not,
 * such as a category's own subtree.
 */
@Composable
fun CategoryPickerDialog(
    title: String,
    noneLabel: String,
    rows: List<TreeRow>,
    selected: String?,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var choice by remember { mutableStateOf(selected) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                item {
                    PickerRow(noneLabel, depth = 0, chosen = choice == null) { choice = null }
                }
                items(rows, key = { it.node.id }) { row ->
                    PickerRow(row.node.name, row.depth, choice == row.node.id) { choice = row.node.id }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPick(choice) }) { Text(stringResource(Res.string.category_pick_done)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) }
        },
    )
}

@Composable
private fun PickerRow(name: String, depth: Int, chosen: Boolean, onChoose: () -> Unit) {
    ListItem(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = chosen, onClick = onChoose, role = Role.RadioButton)
            .minimumInteractiveComponentSize(),
        leadingContent = { RadioButton(selected = chosen, onClick = null) },
        headlineContent = { Text(name, modifier = Modifier.padding(start = indentFor(depth))) },
    )
}

/** A dialog with one name in it: adding or renaming a category or a label. */
@Composable
fun NameDialog(
    title: String,
    label: String,
    initial: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(label) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name.trim()) }, enabled = name.isNotBlank()) { Text(confirm) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(Res.string.cancel)) }
        },
    )
}
