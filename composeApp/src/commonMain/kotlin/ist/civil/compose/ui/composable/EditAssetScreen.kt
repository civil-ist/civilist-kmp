package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.intl.Locale
import androidx.lifecycle.viewmodel.compose.viewModel
import ist.civil.compose.assets.AssetAttestor
import ist.civil.compose.assets.AssetLocale
import ist.civil.compose.assets.Currencies
import ist.civil.compose.assets.CustomField
import ist.civil.compose.assets.DraftProblem
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.add_asset
import ist.civil.compose.resources.asset_add_field
import ist.civil.compose.resources.asset_choose_date
import ist.civil.compose.resources.asset_clear_date
import ist.civil.compose.resources.asset_could_not_save
import ist.civil.compose.resources.asset_currency
import ist.civil.compose.resources.asset_date_ok
import ist.civil.compose.resources.asset_description
import ist.civil.compose.resources.asset_estimated_on
import ist.civil.compose.resources.asset_estimated_value
import ist.civil.compose.resources.asset_field_name
import ist.civil.compose.resources.asset_field_value
import ist.civil.compose.resources.asset_manufacturer
import ist.civil.compose.resources.asset_model
import ist.civil.compose.resources.asset_not_found
import ist.civil.compose.resources.asset_problem_amount
import ist.civil.compose.resources.asset_problem_estimate_missing
import ist.civil.compose.resources.asset_problem_future
import ist.civil.compose.resources.asset_problem_name
import ist.civil.compose.resources.asset_problem_quantity
import ist.civil.compose.resources.asset_purchase_price
import ist.civil.compose.resources.asset_purchased_from
import ist.civil.compose.resources.asset_purchased_on
import ist.civil.compose.resources.asset_quantity
import ist.civil.compose.resources.asset_remote_signer_disclosure
import ist.civil.compose.resources.asset_remove_field
import ist.civil.compose.resources.asset_save_and_sign
import ist.civil.compose.resources.asset_save_without_signing
import ist.civil.compose.resources.asset_saved
import ist.civil.compose.resources.asset_saved_and_signed
import ist.civil.compose.resources.asset_saved_not_signed
import ist.civil.compose.resources.asset_serial_number
import ist.civil.compose.resources.asset_what_it_is
import ist.civil.compose.resources.asset_what_it_is_worth
import ist.civil.compose.resources.asset_where_it_came_from
import ist.civil.compose.resources.cancel
import ist.civil.compose.resources.asset_labels
import ist.civil.compose.resources.category_save
import ist.civil.compose.resources.label_name
import ist.civil.compose.resources.new_label
import ist.civil.compose.ui.composable.widgets.assets.NameDialog
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import ist.civil.compose.resources.asset_category
import ist.civil.compose.resources.asset_choose_category
import ist.civil.compose.resources.assets_uncategorised
import ist.civil.compose.ui.composable.widgets.assets.CategoryPickerDialog
import ist.civil.compose.resources.edit_asset
import ist.civil.compose.resources.name
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.composable.widgets.EmptyState
import ist.civil.compose.ui.composable.widgets.LoadingDataIndicator
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.composable.widgets.ScreenStateTransition
import ist.civil.compose.ui.composable.widgets.rememberNotifier
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.ui.view.model.EditAssetUIState
import ist.civil.compose.ui.view.model.EditAssetViewModel
import ist.civil.compose.ui.view.model.SaveOutcome
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.stringResource

/**
 * Adding or editing an asset (docs/asset-management.md, Phase 4), in three groups so the form is
 * not a wall: what it is, what it is worth, and where it came from. **Save and sign** is the
 * primary action; saving without signing is allowed, and the asset then says **Not signed**.
 *
 * [onSaved] is given the asset's id once it is saved, whether or not the signer signed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditAssetScreen(
    assetId: String?,
    assetRepository: AssetRepository,
    attestor: AssetAttestor,
    isRemoteSigner: () -> Boolean,
    onSaved: (assetId: String) -> Unit,
    onNavigateBack: () -> Unit,
    initialCategoryId: String? = null,
) {
    val decimalSeparator = AssetLocale.decimalSeparatorFor(Locale.current.toLanguageTag())
    val viewModel: EditAssetViewModel = viewModel(
        key = "edit-asset-${assetId ?: "new"}",
        factory = EditAssetViewModel.factory(assetId, assetRepository, attestor, decimalSeparator, isRemoteSigner),
    )
    LaunchedEffect(assetId) {
        if (viewModel.uiState == EditAssetUIState.Loading) viewModel.initiate(initialCategoryId)
    }

    val notify = rememberNotifier(rememberCoroutineScope())
    val savedMessage = stringResource(Res.string.asset_saved)
    val savedAndSignedMessage = stringResource(Res.string.asset_saved_and_signed)
    val savedNotSignedTemplate = stringResource(Res.string.asset_saved_not_signed, "%s")
    val couldNotSaveTemplate = stringResource(Res.string.asset_could_not_save, "%s")
    val onOutcome: (SaveOutcome) -> Unit = { outcome ->
        when (outcome) {
            is SaveOutcome.Saved -> {
                notify(if (outcome.signed) savedAndSignedMessage else savedMessage)
                onSaved(outcome.assetId)
            }
            is SaveOutcome.SavedNotSigned -> {
                notify(savedNotSignedTemplate.replace("%s", outcome.reason))
                onSaved(outcome.assetId)
            }
            is SaveOutcome.Failed -> notify(couldNotSaveTemplate.replace("%s", outcome.reason))
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (assetId == null) Res.string.add_asset else Res.string.edit_asset)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
            )
        },
    ) { padding ->
        ScreenStateTransition(viewModel.uiState) { uiState ->
            when (val state = uiState) {
                EditAssetUIState.Loading -> LoadingDataIndicator(
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                EditAssetUIState.Missing -> EmptyState(
                    message = stringResource(Res.string.asset_not_found),
                    icon = Icons.Default.SearchOff,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )

                is EditAssetUIState.Editing -> AssetForm(
                    state = state,
                    update = viewModel::update,
                    onSave = { sign -> viewModel.save(sign, onOutcome) },
                    onCreateLabel = viewModel::createLabel,
                    modifier = Modifier.fillMaxSize().padding(padding).readableContent(),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AssetForm(
    state: EditAssetUIState.Editing,
    update: ((ist.civil.compose.assets.AssetDraft, LocalDate) -> ist.civil.compose.assets.AssetDraft) -> Unit,
    onSave: (sign: Boolean) -> Unit,
    onCreateLabel: (String) -> Unit,
    modifier: Modifier,
) {
    val draft = state.draft
    val problems = state.problems
    var purchaseOpen by remember { mutableStateOf(draft.purchaseAmount.isNotBlank() || draft.purchasedOn != null || draft.purchasedFrom.isNotBlank()) }

    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .imePadding()
            .padding(MaterialTheme.spacing.screenMargin),
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
    ) {
        // What it is.
        Text(stringResource(Res.string.asset_what_it_is), style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = draft.name,
            onValueChange = { v -> update { d, _ -> d.copy(name = v) } },
            enabled = !state.saving,
            label = { Text(stringResource(Res.string.name)) },
            isError = DraftProblem.NameMissing in problems && draft.name.isNotEmpty(),
            supportingText = if (DraftProblem.NameMissing in problems && draft.name.isNotEmpty()) {
                { Text(stringResource(Res.string.asset_problem_name)) }
            } else null,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.quantity,
            onValueChange = { v -> update { d, _ -> d.copy(quantity = v.filter { it.isDigit() }) } },
            enabled = !state.saving,
            label = { Text(stringResource(Res.string.asset_quantity)) },
            isError = DraftProblem.QuantityInvalid in problems,
            supportingText = if (DraftProblem.QuantityInvalid in problems) {
                { Text(stringResource(Res.string.asset_problem_quantity)) }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.description,
            onValueChange = { v -> update { d, _ -> d.copy(description = v) } },
            enabled = !state.saving,
            label = { Text(stringResource(Res.string.asset_description)) },
            minLines = 2,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.manufacturer,
            onValueChange = { v -> update { d, _ -> d.copy(manufacturer = v) } },
            enabled = !state.saving,
            label = { Text(stringResource(Res.string.asset_manufacturer)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.model,
            onValueChange = { v -> update { d, _ -> d.copy(model = v) } },
            enabled = !state.saving,
            label = { Text(stringResource(Res.string.asset_model)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = draft.serialNumber,
            onValueChange = { v -> update { d, _ -> d.copy(serialNumber = v) } },
            enabled = !state.saving,
            label = { Text(stringResource(Res.string.asset_serial_number)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        draft.customFields.forEachIndexed { index, field ->
            CustomFieldRow(
                field = field,
                enabled = !state.saving,
                onChange = { changed -> update { d, _ -> d.copy(customFields = d.customFields.toMutableList().also { it[index] = changed }) } },
                onRemove = { update { d, _ -> d.copy(customFields = d.customFields.toMutableList().also { it.removeAt(index) }) } },
            )
        }
        TextButton(
            onClick = { update { d, _ -> d.copy(customFields = d.customFields + CustomField("", "")) } },
            enabled = !state.saving,
        ) {
            Icon(Icons.Default.Add, contentDescription = Decorative)
            Text(stringResource(Res.string.asset_add_field), modifier = Modifier.padding(start = MaterialTheme.spacing.relatedGap))
        }

        CategoryField(state) { categoryId -> update { d, _ -> d.copy(categoryId = categoryId) } }
        LabelField(
            state = state,
            onToggle = { id -> update { d, _ -> d.copy(labelIds = if (id in d.labelIds) d.labelIds - id else d.labelIds + id) } },
            onCreate = onCreateLabel,
        )

        // What it is worth.
        Text(
            stringResource(Res.string.asset_what_it_is_worth),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = MaterialTheme.spacing.sectionGap),
        )
        AmountRow(
            label = stringResource(Res.string.asset_estimated_value),
            amount = draft.estimateAmount,
            currency = draft.estimateCurrency,
            enabled = !state.saving,
            invalid = DraftProblem.EstimateInvalid in problems,
            onAmount = { v -> update { d, today -> d.withEstimateAmount(v, today) } },
            onCurrency = { c -> update { d, today -> d.withEstimateCurrency(c, today) } },
        )
        DateField(
            label = stringResource(Res.string.asset_estimated_on),
            date = draft.estimatedOn,
            enabled = !state.saving,
            inFuture = DraftProblem.EstimateInFuture in problems,
            onDate = { date -> update { d, _ -> d.withEstimatedOn(date) } },
        )

        // Where it came from.
        TextButton(
            onClick = { purchaseOpen = !purchaseOpen },
            modifier = Modifier.padding(top = MaterialTheme.spacing.sectionGap),
        ) {
            Text(stringResource(Res.string.asset_where_it_came_from), style = MaterialTheme.typography.titleSmall)
            Icon(if (purchaseOpen) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = Decorative)
        }
        if (purchaseOpen) {
            AmountRow(
                label = stringResource(Res.string.asset_purchase_price),
                amount = draft.purchaseAmount,
                currency = draft.purchaseCurrency,
                enabled = !state.saving,
                invalid = DraftProblem.PurchaseInvalid in problems,
                onAmount = { v -> update { d, _ -> d.copy(purchaseAmount = v) } },
                onCurrency = { c -> update { d, _ -> d.copy(purchaseCurrency = c) } },
            )
            DateField(
                label = stringResource(Res.string.asset_purchased_on),
                date = draft.purchasedOn,
                enabled = !state.saving,
                inFuture = DraftProblem.PurchaseInFuture in problems,
                onDate = { date -> update { d, _ -> d.copy(purchasedOn = date) } },
            )
            OutlinedTextField(
                value = draft.purchasedFrom,
                onValueChange = { v -> update { d, _ -> d.copy(purchasedFrom = v) } },
                enabled = !state.saving,
                label = { Text(stringResource(Res.string.asset_purchased_from)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // Saving.
        if (DraftProblem.EstimateMissing in problems) {
            Text(
                stringResource(Res.string.asset_problem_estimate_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = MaterialTheme.spacing.sectionGap),
            )
        }
        if (state.remoteSigner) {
            Text(
                stringResource(Res.string.asset_remote_signer_disclosure),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = { onSave(true) }, enabled = state.canSign) {
                Text(stringResource(Res.string.asset_save_and_sign))
            }
            TextButton(onClick = { onSave(false) }, enabled = state.canSave) {
                Text(stringResource(Res.string.asset_save_without_signing))
            }
        }
    }
}

@Composable
private fun CategoryField(state: EditAssetUIState.Editing, onPick: (String?) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    val chosen = state.categories.firstOrNull { it.node.id == state.draft.categoryId }
    Row(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(Res.string.asset_category), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(chosen?.node?.name ?: stringResource(Res.string.assets_uncategorised), style = MaterialTheme.typography.bodyLarge)
        }
        TextButton(onClick = { picking = true }, enabled = !state.saving) { Text(stringResource(Res.string.asset_choose_category)) }
    }
    if (picking) {
        CategoryPickerDialog(
            title = stringResource(Res.string.asset_choose_category),
            noneLabel = stringResource(Res.string.assets_uncategorised),
            rows = state.categories,
            selected = state.draft.categoryId,
            onPick = { picking = false; onPick(it) },
            onDismiss = { picking = false },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LabelField(state: EditAssetUIState.Editing, onToggle: (String) -> Unit, onCreate: (String) -> Unit) {
    var creating by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap)) {
        Text(stringResource(Res.string.asset_labels), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        ) {
            state.labels.forEach { label ->
                val chosen = label.id in state.draft.labelIds
                FilterChip(
                    selected = chosen,
                    enabled = !state.saving,
                    onClick = { onToggle(label.id) },
                    label = { Text(label.name) },
                    leadingIcon = if (chosen) {
                        { Icon(Icons.Default.Check, contentDescription = Decorative) }
                    } else null,
                )
            }
            AssistChip(
                onClick = { creating = true },
                enabled = !state.saving,
                label = { Text(stringResource(Res.string.new_label)) },
                leadingIcon = { Icon(Icons.Default.Add, contentDescription = Decorative) },
            )
        }
    }
    if (creating) {
        NameDialog(
            title = stringResource(Res.string.new_label),
            label = stringResource(Res.string.label_name),
            initial = "",
            confirm = stringResource(Res.string.category_save),
            onConfirm = { creating = false; onCreate(it) },
            onDismiss = { creating = false },
        )
    }
}

@Composable
private fun CustomFieldRow(field: CustomField, enabled: Boolean, onChange: (CustomField) -> Unit, onRemove: () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = field.name,
            onValueChange = { onChange(field.copy(name = it)) },
            enabled = enabled,
            label = { Text(stringResource(Res.string.asset_field_name)) },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        OutlinedTextField(
            value = field.value,
            onValueChange = { onChange(field.copy(value = it)) },
            enabled = enabled,
            label = { Text(stringResource(Res.string.asset_field_value)) },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = onRemove, enabled = enabled) {
            Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.asset_remove_field, field.name))
        }
    }
}

@Composable
private fun AmountRow(
    label: String,
    amount: String,
    currency: String,
    enabled: Boolean,
    invalid: Boolean,
    onAmount: (String) -> Unit,
    onCurrency: (String) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        verticalAlignment = Alignment.Top,
    ) {
        OutlinedTextField(
            value = amount,
            onValueChange = onAmount,
            enabled = enabled,
            label = { Text(label) },
            isError = invalid,
            supportingText = if (invalid) {
                { Text(stringResource(Res.string.asset_problem_amount, currency)) }
            } else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        CurrencyPicker(currency, enabled, onCurrency)
    }
}

@Composable
private fun CurrencyPicker(currency: String, enabled: Boolean, onCurrency: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier = Modifier.padding(top = MaterialTheme.spacing.space100)) {
        OutlinedButton(onClick = { open = true }, enabled = enabled) {
            Text(currency)
            Icon(Icons.Default.ArrowDropDown, contentDescription = stringResource(Res.string.asset_currency))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Currencies.codes.forEach { code ->
                DropdownMenuItem(
                    text = { Text(code) },
                    onClick = {
                        open = false
                        onCurrency(code)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateField(label: String, date: LocalDate?, enabled: Boolean, inFuture: Boolean, onDate: (LocalDate?) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    Row(
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(date?.toString() ?: "—", style = MaterialTheme.typography.bodyLarge)
            if (inFuture) {
                Text(
                    stringResource(Res.string.asset_problem_future),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        TextButton(onClick = { picking = true }, enabled = enabled) { Text(stringResource(Res.string.asset_choose_date)) }
        if (date != null) {
            TextButton(onClick = { onDate(null) }, enabled = enabled) { Text(stringResource(Res.string.asset_clear_date)) }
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
                }) { Text(stringResource(Res.string.asset_date_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { picking = false }) { Text(stringResource(Res.string.cancel)) }
            },
        ) {
            DatePicker(state = pickerState)
        }
    }
}
