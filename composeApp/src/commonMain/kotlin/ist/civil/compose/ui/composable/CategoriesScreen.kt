package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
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
import ist.civil.compose.resources.add_category
import ist.civil.compose.resources.add_sub_category
import ist.civil.compose.resources.assets_uncategorised
import ist.civil.compose.resources.cancel
import ist.civil.compose.resources.categories
import ist.civil.compose.resources.categories_empty
import ist.civil.compose.resources.category_actions
import ist.civil.compose.resources.category_assets_count
import ist.civil.compose.resources.category_delete
import ist.civil.compose.resources.category_delete_moves
import ist.civil.compose.resources.category_delete_no_asset_deleted
import ist.civil.compose.resources.category_delete_question
import ist.civil.compose.resources.category_move
import ist.civil.compose.resources.category_move_title
import ist.civil.compose.resources.category_name
import ist.civil.compose.resources.category_rename
import ist.civil.compose.resources.category_save
import ist.civil.compose.resources.category_subcategories_count
import ist.civil.compose.resources.category_top_level
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.composable.widgets.EmptyState
import ist.civil.compose.ui.composable.widgets.ErrorState
import ist.civil.compose.ui.composable.widgets.LoadingDataIndicator
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.composable.widgets.ScreenStateTransition
import ist.civil.compose.ui.composable.widgets.assets.CategoryCountText
import ist.civil.compose.ui.composable.widgets.assets.CategoryPickerDialog
import ist.civil.compose.ui.composable.widgets.assets.MAX_SHOWN_DEPTH
import ist.civil.compose.ui.composable.widgets.assets.NameDialog
import ist.civil.compose.ui.composable.widgets.assets.indentFor
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.ui.view.model.CategoriesUIState
import ist.civil.compose.ui.view.model.CategoriesViewModel
import ist.civil.compose.ui.view.state.CategoryRow
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource

/** What a dialog on the categories screen is doing. */
private sealed interface CategoryDialog {
    data class Add(val parentId: String?) : CategoryDialog
    data class Rename(val row: CategoryRow) : CategoryDialog
    data class Move(val row: CategoryRow) : CategoryDialog
    data class Delete(val row: CategoryRow) : CategoryDialog
}

/**
 * A person's categories (docs/asset-management.md, Phase 5): the tree with each category's
 * counts, and adding, renaming, moving and deleting. Deleting never deletes an asset (D10), and a
 * category is never offered a place under itself.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CategoriesScreen(
    assetRepository: AssetRepository,
    onNavigateBack: () -> Unit,
    initialUIState: CategoriesUIState = CategoriesUIState.Loading,
) {
    val viewModel: CategoriesViewModel = viewModel(
        factory = CategoriesViewModel.factory(assetRepository, initialUIState),
    )
    LaunchedEffect(true) {
        if (initialUIState == CategoriesUIState.Loading) viewModel.initiate()
    }
    var dialog by remember { mutableStateOf<CategoryDialog?>(null) }

    (viewModel.uiState as? CategoriesUIState.Loaded)?.let { loaded ->
        CategoryDialogs(dialog, loaded, viewModel) { dialog = null }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.categories)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = { dialog = CategoryDialog.Add(parentId = null) },
                icon = { Icon(Icons.Default.Add, contentDescription = Decorative) },
                text = { Text(stringResource(Res.string.add_category)) },
            )
        },
    ) { padding ->
        ScreenStateTransition(viewModel.uiState) { uiState ->
            when (val state = uiState) {
                CategoriesUIState.Loading -> LoadingDataIndicator(
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is CategoriesUIState.Error -> ErrorState(
                    message = state.message,
                    onRetry = viewModel::reload,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is CategoriesUIState.Loaded -> if (state.rows.isEmpty()) {
                    EmptyState(
                        message = stringResource(Res.string.categories_empty),
                        icon = Icons.Default.Category,
                        modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                        contentPadding = PaddingValues(vertical = MaterialTheme.spacing.compactPadding),
                    ) {
                        items(state.rows, key = { it.row.node.id }) { row ->
                            CategoryListRow(
                                row = row,
                                path = if (row.row.depth > MAX_SHOWN_DEPTH) state.tree.pathOf(row.row.node.id) else null,
                                onAction = { action -> dialog = action },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryListRow(row: CategoryRow, path: List<String>?, onAction: (CategoryDialog) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    ListItem(
        modifier = Modifier.padding(start = indentFor(row.row.depth)),
        headlineContent = { Text(row.row.node.name) },
        supportingContent = {
            Column {
                path?.let { Text(it.dropLast(1).joinToString(" › "), style = MaterialTheme.typography.bodySmall) }
                CategoryCountText(row.count)
            }
        },
        trailingContent = {
            Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(Res.string.category_actions, row.row.node.name))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.add_sub_category)) },
                        onClick = { menu = false; onAction(CategoryDialog.Add(row.row.node.id)) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.category_rename)) },
                        onClick = { menu = false; onAction(CategoryDialog.Rename(row)) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.category_move)) },
                        onClick = { menu = false; onAction(CategoryDialog.Move(row)) },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(Res.string.category_delete)) },
                        onClick = { menu = false; onAction(CategoryDialog.Delete(row)) },
                    )
                }
            }
        },
    )
}

@Composable
private fun CategoryDialogs(
    dialog: CategoryDialog?,
    state: CategoriesUIState.Loaded,
    viewModel: CategoriesViewModel,
    close: () -> Unit,
) {
    when (dialog) {
        null -> Unit
        is CategoryDialog.Add -> NameDialog(
            title = stringResource(if (dialog.parentId == null) Res.string.add_category else Res.string.add_sub_category),
            label = stringResource(Res.string.category_name),
            initial = "",
            confirm = stringResource(Res.string.category_save),
            onConfirm = { name -> viewModel.create(name, dialog.parentId); close() },
            onDismiss = close,
        )

        is CategoryDialog.Rename -> NameDialog(
            title = stringResource(Res.string.category_rename),
            label = stringResource(Res.string.category_name),
            initial = dialog.row.row.node.name,
            confirm = stringResource(Res.string.category_save),
            onConfirm = { name -> viewModel.rename(dialog.row.row.node.id, name); close() },
            onDismiss = close,
        )

        is CategoryDialog.Move -> CategoryPickerDialog(
            title = stringResource(Res.string.category_move_title, dialog.row.row.node.name),
            noneLabel = stringResource(Res.string.category_top_level),
            rows = state.moveTargets(dialog.row.row.node.id),
            selected = state.tree.parentOf(dialog.row.row.node.id),
            onPick = { parent -> viewModel.move(dialog.row.row.node.id, parent); close() },
            onDismiss = close,
        )

        is CategoryDialog.Delete -> {
            val plan = state.deletePlan(dialog.row.row.node.id)
            val destination = state.nameOf(plan?.movesTo)
            AlertDialog(
                onDismissRequest = close,
                title = { Text(stringResource(Res.string.category_delete_question, dialog.row.row.node.name)) },
                text = {
                    Column {
                        if (plan != null && plan.assetsMoved > 0) {
                            Text(
                                stringResource(
                                    Res.string.category_delete_moves,
                                    pluralStringResource(Res.plurals.category_assets_count, plan.assetsMoved, plan.assetsMoved),
                                    destination ?: stringResource(Res.string.assets_uncategorised),
                                )
                            )
                        }
                        if (plan != null && plan.subCategoriesMoved > 0) {
                            Text(
                                stringResource(
                                    Res.string.category_delete_moves,
                                    pluralStringResource(Res.plurals.category_subcategories_count, plan.subCategoriesMoved, plan.subCategoriesMoved),
                                    destination ?: stringResource(Res.string.category_top_level),
                                )
                            )
                        }
                        Text(stringResource(Res.string.category_delete_no_asset_deleted))
                    }
                },
                confirmButton = {
                    TextButton(onClick = { viewModel.delete(dialog.row.row.node.id); close() }) {
                        Text(stringResource(Res.string.category_delete))
                    }
                },
                dismissButton = { TextButton(onClick = close) { Text(stringResource(Res.string.cancel)) } },
            )
        }
    }
}
