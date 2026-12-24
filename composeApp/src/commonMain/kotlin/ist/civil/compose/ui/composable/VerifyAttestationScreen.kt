package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.intl.Locale
import ist.civil.compose.assets.AssetLocale
import ist.civil.compose.assets.AttestationVerifier
import ist.civil.compose.extensions.hexToNpubHrp
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.asset_times_quantity
import ist.civil.compose.resources.asset_worth_about_on
import ist.civil.compose.resources.verify_record
import ist.civil.compose.resources.verify_record_hint
import ist.civil.compose.resources.verify_record_invalid
import ist.civil.compose.resources.verify_record_not_one
import ist.civil.compose.resources.verify_record_paste
import ist.civil.compose.resources.verify_record_signed_by
import ist.civil.compose.resources.verify_record_unreadable
import ist.civil.compose.resources.verify_record_valid
import ist.civil.compose.resources.verify_record_serial
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import org.jetbrains.compose.resources.stringResource

/**
 * Checking a signed asset record pasted in by hand (docs/asset-management.md, Phase 8): whether it
 * verifies, whose key signed it, and what it says. It is checked here and sent nowhere.
 *
 * One screen state, always loaded: there is nothing to load and nothing to fail but the record,
 * and that is what the screen reports.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerifyAttestationScreen(onNavigateBack: () -> Unit) {
    var pasted by remember { mutableStateOf("") }
    val result = remember(pasted) { pasted.takeIf { it.isNotBlank() }?.let { AttestationVerifier.check(it) } }
    val decimalSeparator = AssetLocale.decimalSeparatorFor(Locale.current.toLanguageTag())

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.verify_record)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .readableContent()
                .verticalScroll(rememberScrollState())
                .padding(MaterialTheme.spacing.screenMargin),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
        ) {
            Text(stringResource(Res.string.verify_record_hint), style = MaterialTheme.typography.bodyMedium)
            OutlinedTextField(
                value = pasted,
                onValueChange = { pasted = it },
                label = { Text(stringResource(Res.string.verify_record_paste)) },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
            when (result) {
                null -> Unit
                AttestationVerifier.Result.Unreadable -> Text(
                    stringResource(Res.string.verify_record_unreadable),
                    color = MaterialTheme.colorScheme.error,
                )
                AttestationVerifier.Result.NotAnAttestation -> Text(
                    stringResource(Res.string.verify_record_not_one),
                    color = MaterialTheme.colorScheme.error,
                )
                AttestationVerifier.Result.SignatureInvalid -> Text(
                    stringResource(Res.string.verify_record_invalid),
                    color = MaterialTheme.colorScheme.error,
                )
                is AttestationVerifier.Result.Valid -> {
                    Text(stringResource(Res.string.verify_record_valid), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(Res.string.verify_record_signed_by, result.pubKey.hexToNpubHrp()), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
                    Text(
                        if (result.quantity > 1) stringResource(Res.string.asset_times_quantity, result.name, result.quantity) else result.name,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    result.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    result.estimate?.let {
                        Text(stringResource(Res.string.asset_worth_about_on, it.display(decimalSeparator), result.estimatedOn))
                    }
                    result.serialNumber?.let { Text(stringResource(Res.string.verify_record_serial, it)) }
                }
            }
        }
    }
}
