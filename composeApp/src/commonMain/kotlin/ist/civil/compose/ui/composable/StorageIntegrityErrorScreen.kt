package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.storage_integrity_error_body_decryption
import ist.civil.compose.resources.storage_integrity_error_body_key
import ist.civil.compose.resources.storage_integrity_error_body_rollback
import ist.civil.compose.resources.storage_integrity_error_details_label
import ist.civil.compose.resources.storage_integrity_error_guidance
import ist.civil.compose.resources.storage_integrity_error_title_decryption
import ist.civil.compose.resources.storage_integrity_error_title_key
import ist.civil.compose.resources.storage_integrity_error_title_rollback
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.theme.ConformancePreviews
import ist.civil.compose.ui.theme.CivilistTheme
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.ui.view.state.StorageIntegrityFailure
import ist.civil.compose.ui.view.state.StorageIntegrityFailureKind
import org.jetbrains.compose.resources.stringResource

/**
 * Fail-closed startup error screen shown when local database epoch, key, or AEAD integrity
 * verification refuses to open `aux.db`. Offers no retry or continue bypass so mismatched
 * storage cannot be used to reuse FROST nonces or pre-removal MLS state.
 */
@Composable
fun StorageIntegrityErrorScreen(
    failure: StorageIntegrityFailure,
    modifier: Modifier = Modifier,
) {
    val titleRes = when (failure.kind) {
        StorageIntegrityFailureKind.STATE_ROLLBACK -> Res.string.storage_integrity_error_title_rollback
        StorageIntegrityFailureKind.KEY_UNAVAILABLE -> Res.string.storage_integrity_error_title_key
        StorageIntegrityFailureKind.DECRYPTION_FAILED -> Res.string.storage_integrity_error_title_decryption
    }
    val bodyRes = when (failure.kind) {
        StorageIntegrityFailureKind.STATE_ROLLBACK -> Res.string.storage_integrity_error_body_rollback
        StorageIntegrityFailureKind.KEY_UNAVAILABLE -> Res.string.storage_integrity_error_body_key
        StorageIntegrityFailureKind.DECRYPTION_FAILED -> Res.string.storage_integrity_error_body_decryption
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .readableContent()
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(MaterialTheme.spacing.screenMargin),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.sectionGap, Alignment.CenterVertically),
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = Decorative,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(MaterialTheme.spacing.space500),
            )
            Text(
                text = stringResource(titleRes),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = stringResource(bodyRes),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(Res.string.storage_integrity_error_guidance),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            failure.detail?.let { detail ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(MaterialTheme.spacing.space200),
                        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.space100),
                    ) {
                        Text(
                            text = stringResource(Res.string.storage_integrity_error_details_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SelectionContainer {
                            Text(
                                text = detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@ConformancePreviews
@Composable
private fun StorageIntegrityErrorScreenPreview() {
    CivilistTheme {
        StorageIntegrityErrorScreen(
            failure = StorageIntegrityFailure(
                kind = StorageIntegrityFailureKind.STATE_ROLLBACK,
                detail = "Live MLS/FROST database state rollback or divergence detected: dbEpoch=642, platformEpoch=643",
            ),
        )
    }
}
