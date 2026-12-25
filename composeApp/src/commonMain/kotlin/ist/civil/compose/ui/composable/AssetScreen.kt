package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.intl.Locale
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vitorpamplona.quartz.nip01Core.core.Event
import ist.civil.compose.assets.AssetAttestor
import ist.civil.compose.assets.AssetContent
import ist.civil.compose.assets.AssetLocale
import ist.civil.compose.assets.AttestationStatus
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.asset
import ist.civil.compose.resources.asset_bought_from
import ist.civil.compose.resources.asset_bought_on
import ist.civil.compose.resources.asset_delete
import ist.civil.compose.resources.asset_delete_explained
import ist.civil.compose.resources.asset_delete_question
import ist.civil.compose.resources.asset_deleted
import ist.civil.compose.resources.asset_edit
import ist.civil.compose.resources.asset_manufacturer
import ist.civil.compose.resources.asset_model
import ist.civil.compose.resources.asset_no_estimate
import ist.civil.compose.resources.asset_not_found
import ist.civil.compose.resources.asset_not_signed_reason
import ist.civil.compose.resources.asset_paid
import ist.civil.compose.resources.asset_paid_on
import ist.civil.compose.resources.asset_quantity
import ist.civil.compose.resources.asset_serial_number
import ist.civil.compose.resources.asset_sign
import ist.civil.compose.resources.asset_sign_again
import ist.civil.compose.resources.asset_signature_entry
import ist.civil.compose.resources.asset_signatures
import ist.civil.compose.resources.asset_signed
import ist.civil.compose.resources.asset_signing
import ist.civil.compose.resources.asset_status_mismatch_explained
import ist.civil.compose.resources.asset_worth_about
import ist.civil.compose.resources.asset_worth_about_on
import ist.civil.compose.resources.cancel
import ist.civil.compose.resources.assets_uncategorised
import ist.civil.compose.resources.move_to_category
import ist.civil.compose.resources.asset_copy_record
import ist.civil.compose.resources.asset_record_copied
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import ist.civil.compose.ui.composable.widgets.assets.CategoryPickerDialog
import androidx.compose.ui.Alignment
import ist.civil.compose.ui.composable.navigation.routes.EditAssetRoute
import ist.civil.compose.ui.composable.navigation.routes.Route
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.composable.widgets.EmptyState
import ist.civil.compose.ui.composable.widgets.LoadingDataIndicator
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.composable.widgets.ScreenStateTransition
import ist.civil.compose.ui.composable.widgets.assets.AttestationBadge
import ist.civil.compose.ui.composable.widgets.rememberNotifier
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.ui.view.model.AssetViewModel
import ist.civil.compose.ui.view.state.AssetUIState
import org.jetbrains.compose.resources.stringResource

/**
 * One asset (docs/asset-management.md, Phase 4): what it is, what it was paid and is worth, how it
 * is filed, and every signature it has had, newest first.
 *
 * [onNavigateBack] is null where the page is the detail pane of a wide window (Phase 7), where the
 * list beside it is the way back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssetScreen(
    activeUserPublicKey: String,
    assetId: String,
    assetRepository: AssetRepository,
    attestor: AssetAttestor,
    onNavigateToRoute: (Route) -> Unit,
    onNavigateBack: (() -> Unit)?,
    initialUIState: AssetUIState = AssetUIState.Loading,
) {
    val viewModel: AssetViewModel = viewModel(
        key = "asset-$assetId",
        factory = AssetViewModel.factory(assetId, assetRepository, attestor, initialUIState),
    )
    LaunchedEffect(assetId) {
        if (initialUIState == AssetUIState.Loading) viewModel.initiate()
    }
    val decimalSeparator = AssetLocale.decimalSeparatorFor(Locale.current.toLanguageTag())

    val notify = rememberNotifier(rememberCoroutineScope())
    val signedMessage = stringResource(Res.string.asset_signed)
    val deletedMessage = stringResource(Res.string.asset_deleted)
    val notSignedTemplate = stringResource(Res.string.asset_not_signed_reason, "%s")
    var confirmingDelete by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val copiedMessage = stringResource(Res.string.asset_record_copied)

    if (confirmingDelete) {
        AlertDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text(stringResource(Res.string.asset_delete_question)) },
            text = { Text(stringResource(Res.string.asset_delete_explained)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmingDelete = false
                    viewModel.delete {
                        notify(deletedMessage)
                        onNavigateBack?.invoke()
                    }
                }) { Text(stringResource(Res.string.asset_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) { Text(stringResource(Res.string.cancel)) }
            },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text((viewModel.uiState as? AssetUIState.Loaded)?.asset?.name ?: stringResource(Res.string.asset)) },
                navigationIcon = { onNavigateBack?.let { NavigateBackButton(it) } },
                actions = {
                    if (viewModel.uiState is AssetUIState.Loaded) {
                        IconButton(onClick = { onNavigateToRoute(EditAssetRoute(activeUserPublicKey, assetId)) }) {
                            Icon(Icons.Default.Edit, contentDescription = stringResource(Res.string.asset_edit))
                        }
                        IconButton(onClick = { confirmingDelete = true }) {
                            Icon(Icons.Default.Delete, contentDescription = stringResource(Res.string.asset_delete))
                        }
                    }
                },
            )
        },
    ) { padding ->
        ScreenStateTransition(viewModel.uiState) { uiState ->
            when (val state = uiState) {
                AssetUIState.Loading -> LoadingDataIndicator(
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                AssetUIState.Missing -> EmptyState(
                    message = stringResource(Res.string.asset_not_found),
                    icon = Icons.Default.SearchOff,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is AssetUIState.Loaded -> AssetDetail(
                    state = state,
                    decimalSeparator = decimalSeparator,
                    onSign = {
                        viewModel.sign { failure ->
                            notify(if (failure == null) signedMessage else notSignedTemplate.replace("%s", failure))
                        }
                    },
                    onMove = { moving = true },
                    onCopy = { json ->
                        clipboard.setText(AnnotatedString(json))
                        notify(copiedMessage)
                        ClipboardExpiry.clearLater(clipboard, json)
                    },
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
            }
        }
    }

    val loaded = viewModel.uiState as? AssetUIState.Loaded
    if (moving && loaded != null) {
        CategoryPickerDialog(
            title = stringResource(Res.string.move_to_category),
            noneLabel = stringResource(Res.string.assets_uncategorised),
            rows = loaded.categories,
            selected = loaded.asset.categoryId,
            onPick = { categoryId ->
                moving = false
                viewModel.moveTo(categoryId)
            },
            onDismiss = { moving = false },
        )
    }
}

@Composable
private fun AssetDetail(
    state: AssetUIState.Loaded,
    decimalSeparator: Char,
    onSign: () -> Unit,
    onMove: () -> Unit,
    onCopy: (String) -> Unit,
    modifier: Modifier,
) {
    val asset = state.asset
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(MaterialTheme.spacing.screenMargin),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
    ) {
        AttestationBadge(state.status)
        if (state.status == AttestationStatus.SignatureDoesNotMatch) {
            Text(
                text = stringResource(Res.string.asset_status_mismatch_explained),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }

        // What it is worth, and what was paid.
        val estimate = asset.estimate
        Text(
            text = when {
                estimate == null -> stringResource(Res.string.asset_no_estimate)
                asset.estimatedOn != null -> stringResource(Res.string.asset_worth_about_on, estimate.display(decimalSeparator), asset.estimatedOn.toString())
                else -> stringResource(Res.string.asset_worth_about, estimate.display(decimalSeparator))
            },
            style = MaterialTheme.typography.titleMedium,
        )
        asset.purchase?.let { paid ->
            Text(
                text = asset.purchasedOn?.let { stringResource(Res.string.asset_paid_on, paid.display(decimalSeparator), it.toString()) }
                    ?: stringResource(Res.string.asset_paid, paid.display(decimalSeparator)),
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        if (asset.purchase == null && asset.purchasedOn != null) {
            Text(stringResource(Res.string.asset_bought_on, asset.purchasedOn.toString()), style = MaterialTheme.typography.bodyLarge)
        }
        asset.purchasedFrom?.let { Text(stringResource(Res.string.asset_bought_from, it), style = MaterialTheme.typography.bodyMedium) }

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (state.path.isNotEmpty()) state.path.joinToString(" › ") else stringResource(Res.string.assets_uncategorised),
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onMove) { Text(stringResource(Res.string.move_to_category)) }
        }
        if (state.labels.isNotEmpty()) {
            Text(state.labels.joinToString(" · ") { it.name }, style = MaterialTheme.typography.labelLarge)
        }

        HorizontalDivider()

        // What it is.
        asset.description?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
        if (asset.quantity > 1) Field(stringResource(Res.string.asset_quantity), asset.quantity.toString())
        asset.manufacturer?.let { Field(stringResource(Res.string.asset_manufacturer), it) }
        asset.model?.let { Field(stringResource(Res.string.asset_model), it) }
        asset.serialNumber?.let { Field(stringResource(Res.string.asset_serial_number), it) }
        asset.customFields.forEach { Field(it.name, it.value) }

        HorizontalDivider()

        Row(horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap)) {
            val label = when {
                state.signing -> Res.string.asset_signing
                state.history.isEmpty() -> Res.string.asset_sign
                else -> Res.string.asset_sign_again
            }
            if (state.status == AttestationStatus.Signed) {
                OutlinedButton(onClick = onSign, enabled = asset.canSign && !state.signing) { Text(stringResource(label)) }
            } else {
                FilledTonalButton(onClick = onSign, enabled = asset.canSign && !state.signing) { Text(stringResource(label)) }
            }
        }
        if (!asset.canSign) {
            Text(
                text = stringResource(Res.string.asset_no_estimate),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (state.history.isNotEmpty()) {
            Text(stringResource(Res.string.asset_signatures), style = MaterialTheme.typography.titleSmall)
            state.history.forEach { attestation ->
                val worth = runCatching { AssetContent.estimateOf(Event.fromJson(attestation.signedEventJson).content) }.getOrNull()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(
                            Res.string.asset_signature_entry,
                            worth?.display(decimalSeparator) ?: "—",
                            attestation.signedAt.toString().substringBefore('T'),
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    // The one way an attestation leaves this app: by the person's hand, onto a
                    // clipboard that clears itself (docs/asset-management.md, Phase 8).
                    IconButton(onClick = { onCopy(attestation.signedEventJson) }) {
                        Icon(Icons.Default.ContentCopy, contentDescription = stringResource(Res.string.asset_copy_record))
                    }
                }
            }
        }
    }
}

@Composable
private fun Field(name: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}
