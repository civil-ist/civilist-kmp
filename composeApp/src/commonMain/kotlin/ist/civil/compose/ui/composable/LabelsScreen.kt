package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.add_label
import ist.civil.compose.resources.cancel
import ist.civil.compose.resources.category_assets_count
import ist.civil.compose.resources.category_delete
import ist.civil.compose.resources.category_rename
import ist.civil.compose.resources.category_save
import ist.civil.compose.resources.label_actions
import ist.civil.compose.resources.label_delete_explained
import ist.civil.compose.resources.label_delete_question
import ist.civil.compose.resources.label_name
import ist.civil.compose.resources.labels
import ist.civil.compose.resources.labels_empty
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.composable.widgets.EmptyState
import ist.civil.compose.ui.composable.widgets.ErrorState
import ist.civil.compose.ui.composable.widgets.LoadingDataIndicator
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.composable.widgets.ScreenStateTransition
import ist.civil.compose.ui.composable.widgets.assets.NameDialog
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.ui.view.model.LabelRow
import ist.civil.compose.ui.view.model.LabelsUIState
import ist.civil.compose.ui.view.model.LabelsViewModel
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

private sealed interface LabelDialog {
    data object Add : LabelDialog
    data class Rename(val row: LabelRow) : LabelDialog
    data class Delete(val row: LabelRow) : LabelDialog
}

/**
 * A person's labels (docs/asset-management.md, Phase 6), each with how many assets carry it.
 * Deleting a label takes it off those assets and does nothing else to them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LabelsScreen(
    assetRepository: AssetRepository,
    onNavigateBack: () -> Unit,
    initialUIState: LabelsUIState = LabelsUIState.Loading,
) {
    val viewModel: LabelsViewModel = viewModel(factory = LabelsViewModel.factory(assetRepository, initialUIState))
    LaunchedEffect(true) {
        if (initialUIState == LabelsUIState.Loading) viewModel.initiate()
    }
    var dialog by remember { mutableStateOf<LabelDialog?>(null) }
    val close = { dialog = null }

    when (val d = dialog) {
        null -> Unit
        LabelDialog.Add -> NameDialog(
            title = stringResource(Res.string.add_label),
            label = stringResource(Res.string.label_name),
            initial = "",
            confirm = stringResource(Res.string.category_save),
            onConfirm = { viewModel.create(it); close() },
            onDismiss = close,
        )
        is LabelDialog.Rename -> NameDialog(
            title = stringResource(Res.string.category_rename),
            label = stringResource(Res.string.label_name),
            initial = d.row.label.name,
            confirm = stringResource(Res.string.category_save),
            onConfirm = { viewModel.rename(d.row.label.id, it); close() },
            onDismiss = close,
        )
        is LabelDialog.Delete -> AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(Res.string.label_delete_question, d.row.label.name)) },
            text = {
                Text(
                    stringResource(
                        Res.string.label_delete_explained,
                        pluralStringResource(Res.plurals.category_assets_count, d.row.count, d.row.count),
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.delete(d.row.label.id); close() }) {
                    Text(stringResource(Res.string.category_delete))
                }
            },
            dismissButton = { TextButton(onClick = close) { Text(stringResource(Res.string.cancel)) } },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.labels)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { dialog = LabelDialog.Add },
                icon = { Icon(Icons.Default.Add, contentDescription = Decorative) },
                text = { Text(stringResource(Res.string.add_label)) },
            )
        },
    ) { padding ->
        ScreenStateTransition(viewModel.uiState) { uiState ->
            when (val state = uiState) {
                LabelsUIState.Loading -> LoadingDataIndicator(
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is LabelsUIState.Error -> ErrorState(
                    message = state.message,
                    onRetry = viewModel::reload,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is LabelsUIState.Loaded -> if (state.rows.isEmpty()) {
                    EmptyState(
                        message = stringResource(Res.string.labels_empty),
                        icon = Icons.AutoMirrored.Filled.Label,
                        modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                        contentPadding = PaddingValues(vertical = MaterialTheme.spacing.compactPadding),
                    ) {
                        items(state.rows, key = { it.label.id }) { row ->
                            LabelListRow(row) { dialog = it }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LabelListRow(row: LabelRow, onAction: (LabelDialog) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        headlineContent = { Text(row.label.name) },
        supportingContent = {
            Text(
                pluralStringResource(Res.plurals.category_assets_count, row.count, row.count),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingContent = {
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.label_actions, row.label.name))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.category_rename)) },
                        onClick = { menu = false; onAction(LabelDialog.Rename(row)) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.category_delete)) },
                        onClick = { menu = false; onAction(LabelDialog.Delete(row)) },
                    )
                }
            }
        },
    )
}
