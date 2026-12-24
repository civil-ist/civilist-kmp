package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewmodel.compose.viewModel
import ist.civil.compose.assets.AssetLocale
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.add_asset
import ist.civil.compose.resources.asset_no_estimate
import ist.civil.compose.resources.asset_times_quantity
import ist.civil.compose.resources.assets
import ist.civil.compose.resources.assets_empty
import ist.civil.compose.resources.assets_none_match
import ist.civil.compose.ui.composable.navigation.routes.AssetRoute
import ist.civil.compose.ui.composable.navigation.routes.EditAssetRoute
import ist.civil.compose.ui.composable.navigation.routes.Route
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.composable.widgets.EmptyState
import ist.civil.compose.ui.composable.widgets.ErrorState
import ist.civil.compose.ui.composable.widgets.LoadingDataIndicator
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.composable.widgets.ScreenStateTransition
import ist.civil.compose.ui.composable.widgets.assets.AttestationBadge
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.ui.view.model.AssetsViewModel
import ist.civil.compose.ui.view.state.AssetRow
import ist.civil.compose.ui.view.state.AssetsUIState
import ist.civil.compose.ui.view.state.CategoryFilter
import ist.civil.compose.assets.AssetAttestor
import ist.civil.compose.resources.assets_pick_one
import ist.civil.compose.ui.theme.breakpoint
import ist.civil.compose.ui.theme.listPaneWidthFor
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import ist.civil.compose.resources.labels
import ist.civil.compose.resources.labels_filter_clear
import ist.civil.compose.resources.label_with_count
import ist.civil.compose.ui.composable.navigation.routes.LabelsRoute
import ist.civil.compose.ui.composable.navigation.routes.VerifyAttestationRoute
import ist.civil.compose.resources.verify_record
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import ist.civil.compose.assets.CategoryCount
import ist.civil.compose.resources.assets_all
import ist.civil.compose.resources.assets_uncategorised
import ist.civil.compose.resources.categories
import ist.civil.compose.ui.composable.navigation.routes.CategoriesRoute
import ist.civil.compose.ui.composable.widgets.assets.CategoryCountText
import ist.civil.compose.ui.composable.widgets.assets.indentFor
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.filled.Category
import androidx.compose.material3.IconButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import org.jetbrains.compose.resources.stringResource

/**
 * A person's register of what they own (docs/asset-management.md, Phase 4): every asset, with
 * its value and where its signature stands.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssetsScreen(
    activeUserPublicKey: String,
    assetRepository: AssetRepository,
    attestor: AssetAttestor,
    onNavigateToRoute: (Route) -> Unit,
    onNavigateBack: () -> Unit,
    initialUIState: AssetsUIState = AssetsUIState.Loading,
) {
    val viewModel: AssetsViewModel = viewModel(
        factory = AssetsViewModel.factory(assetRepository = assetRepository, initialUIState = initialUIState),
    )
    LaunchedEffect(true) {
        if (initialUIState == AssetsUIState.Loading) viewModel.initiate()
    }
    val decimalSeparator = AssetLocale.decimalSeparatorFor(Locale.current.toLanguageTag())

    // From Expanded up the list keeps a fixed width and the asset fills the rest; below, an asset
    // is a route. docs/asset-management.md, Phase 7.
    val listPaneWidth = listPaneWidthFor(MaterialTheme.breakpoint)
    var selectedAssetId by rememberSaveable { mutableStateOf<String?>(null) }
    val openAsset: (String) -> Unit = { id ->
        if (listPaneWidth != null) selectedAssetId = id else onNavigateToRoute(AssetRoute(activeUserPublicKey, id))
    }

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.assets)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
                actions = {
                    IconButton(onClick = { onNavigateToRoute(CategoriesRoute(activeUserPublicKey)) }) {
                        Icon(Icons.Default.Category, contentDescription = stringResource(Res.string.categories))
                    }
                    IconButton(onClick = { onNavigateToRoute(LabelsRoute(activeUserPublicKey)) }) {
                        Icon(Icons.AutoMirrored.Filled.Label, contentDescription = stringResource(Res.string.labels))
                    }
                    IconButton(onClick = { onNavigateToRoute(VerifyAttestationRoute) }) {
                        Icon(Icons.Default.FactCheck, contentDescription = stringResource(Res.string.verify_record))
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    // A new asset starts in the category the list is showing.
                    val filter = (viewModel.uiState as? AssetsUIState.Loaded)?.filter
                    onNavigateToRoute(EditAssetRoute(activeUserPublicKey, assetId = null, categoryId = (filter as? CategoryFilter.In)?.categoryId))
                },
                icon = { Icon(Icons.Default.Add, contentDescription = Decorative) },
                text = { Text(stringResource(Res.string.add_asset)) },
            )
        },
    ) { padding ->
        ScreenStateTransition(viewModel.uiState) { uiState ->
            when (val state = uiState) {
                AssetsUIState.Loading -> LoadingDataIndicator(
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is AssetsUIState.Error -> ErrorState(
                    message = state.message,
                    onRetry = viewModel::reload,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is AssetsUIState.Loaded -> when {
                    state.isEmpty -> EmptyState(
                        message = stringResource(Res.string.assets_empty),
                        icon = Icons.Default.Inventory2,
                        modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                    )

                    listPaneWidth != null -> Row(modifier = Modifier.padding(padding).fillMaxSize()) {
                        AssetList(state, viewModel, decimalSeparator, openAsset, Modifier.width(listPaneWidth).fillMaxHeight())
                        Spacer(modifier = Modifier.width(MaterialTheme.spacing.paneGap))
                        Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                            val assetId = selectedAssetId?.takeIf { id -> state.register.asset(id) != null }
                            if (assetId == null) {
                                EmptyState(message = stringResource(Res.string.assets_pick_one), icon = Icons.Default.Inventory2)
                            } else {
                                // The list beside it is the way back, so the pane has no back button.
                                AssetScreen(
                                    activeUserPublicKey = activeUserPublicKey,
                                    assetId = assetId,
                                    assetRepository = assetRepository,
                                    attestor = attestor,
                                    onNavigateToRoute = onNavigateToRoute,
                                    onNavigateBack = null,
                                )
                            }
                        }
                    }

                    else -> AssetList(state, viewModel, decimalSeparator, openAsset, Modifier.fillMaxSize().padding(padding).readableContent())
                }
            }
        }
    }
}

@Composable
private fun AssetList(
    state: AssetsUIState.Loaded,
    viewModel: AssetsViewModel,
    decimalSeparator: Char,
    openAsset: (String) -> Unit,
    modifier: Modifier,
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(MaterialTheme.spacing.screenMargin),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
    ) {
        item { CategoryFilters(state, viewModel::selectCategory) }
        item { LabelFilters(state, viewModel::toggleLabel, viewModel::clearLabels) }
        if (state.assets.isEmpty()) {
            item {
                Text(
                    text = stringResource(Res.string.assets_none_match),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(state.assets, key = { it.asset.id }) { row ->
            AssetCard(row, decimalSeparator) { openAsset(row.asset.id) }
        }
    }
}

/**
 * The tree as a filter (docs/asset-management.md, Phase 5): every category with its counts, the
 * whole register above it and *Uncategorised* below. Choosing one narrows the list to it and
 * everything under it.
 */
@Composable
private fun CategoryFilters(state: AssetsUIState.Loaded, onSelect: (CategoryFilter) -> Unit) {
    if (state.categories.isEmpty()) return
    Card {
        Column(modifier = Modifier.padding(vertical = MaterialTheme.spacing.compactPadding)) {
            FilterRow(
                name = stringResource(Res.string.assets_all),
                depth = 0,
                count = CategoryCount(state.register.assets.size, state.register.assets.size, state.register.assets.sumOf { it.quantity }),
                selected = state.filter == CategoryFilter.All,
            ) { onSelect(CategoryFilter.All) }
            state.categories.forEach { row ->
                FilterRow(
                    name = row.row.node.name,
                    depth = row.row.depth + 1,
                    count = row.count,
                    selected = state.filter == CategoryFilter.In(row.row.node.id),
                ) { onSelect(CategoryFilter.In(row.row.node.id)) }
            }
            FilterRow(
                name = stringResource(Res.string.assets_uncategorised),
                depth = 0,
                count = state.uncategorised,
                selected = state.filter == CategoryFilter.Uncategorised,
            ) { onSelect(CategoryFilter.Uncategorised) }
        }
    }
}

/**
 * The labels as a filter (docs/asset-management.md, Phase 6). Several chosen mean *all of them*,
 * which narrows the list, and combine with the chosen category.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LabelFilters(state: AssetsUIState.Loaded, onToggle: (String) -> Unit, onClear: () -> Unit) {
    if (state.labels.isEmpty()) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
    ) {
        state.labels.forEach { label ->
            val chosen = label.id in state.selectedLabels
            FilterChip(
                selected = chosen,
                onClick = { onToggle(label.id) },
                label = { Text(stringResource(Res.string.label_with_count, label.name, state.labelCounts[label.id] ?: 0)) },
                leadingIcon = if (chosen) {
                    { Icon(Icons.Default.Check, contentDescription = Decorative) }
                } else null,
            )
        }
        if (state.selectedLabels.isNotEmpty()) {
            TextButton(onClick = onClear) { Text(stringResource(Res.string.labels_filter_clear)) }
        }
    }
}

@Composable
private fun FilterRow(name: String, depth: Int, count: CategoryCount, selected: Boolean, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier
            .selectable(selected = selected, onClick = onClick, role = Role.Tab)
            .minimumInteractiveComponentSize(),
        colors = ListItemDefaults.colors(
            containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            headlineColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
        ),
        headlineContent = { Text(name, modifier = Modifier.padding(start = indentFor(depth)), maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = { CategoryCountText(count) },
    )
}

/** One asset in the list: its name, how many, what it is worth, its labels and its signature. */
@Composable
internal fun AssetCard(row: AssetRow, decimalSeparator: Char, onClick: () -> Unit) {
    val asset = row.asset
    Card(onClick = onClick) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = {
                Text(
                    text = if (asset.quantity > 1) stringResource(Res.string.asset_times_quantity, asset.name, asset.quantity) else asset.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap)) {
                    Text(asset.estimate?.display(decimalSeparator) ?: stringResource(Res.string.asset_no_estimate))
                    if (row.labels.isNotEmpty()) {
                        Text(
                            text = row.labels.joinToString(" · ") { it.name },
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    AttestationBadge(row.status)
                }
            },
            trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = Decorative) },
        )
    }
}
