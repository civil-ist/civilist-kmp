package ist.civil.compose.ui.composable.widgets.assets

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import ist.civil.compose.assets.AttestationStatus
import ist.civil.compose.assets.Money
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.asset_status_changed
import ist.civil.compose.resources.asset_status_mismatch
import ist.civil.compose.resources.asset_status_not_signed
import ist.civil.compose.resources.asset_status_signed
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.theme.spacing
import kotlinx.datetime.LocalDate
import org.jetbrains.compose.resources.stringResource

/** The colour a status is shown in: a role, never a literal. */
@Composable
fun AttestationStatus.color(): Color = when (this) {
    AttestationStatus.Signed -> MaterialTheme.colorScheme.primary
    AttestationStatus.ChangedSinceSigned -> MaterialTheme.colorScheme.tertiary
    AttestationStatus.NotSigned -> MaterialTheme.colorScheme.onSurfaceVariant
    AttestationStatus.SignatureDoesNotMatch -> MaterialTheme.colorScheme.error
}

@Composable
fun AttestationStatus.label(): String = stringResource(
    when (this) {
        AttestationStatus.Signed -> Res.string.asset_status_signed
        AttestationStatus.ChangedSinceSigned -> Res.string.asset_status_changed
        AttestationStatus.NotSigned -> Res.string.asset_status_not_signed
        AttestationStatus.SignatureDoesNotMatch -> Res.string.asset_status_mismatch
    }
)

/**
 * Where an asset's signature stands, as an icon and words. The words say everything the icon
 * does, so the icon is decorative.
 */
@Composable
fun AttestationBadge(status: AttestationStatus, modifier: Modifier = Modifier) {
    val color = status.color()
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.relatedGap),
    ) {
        Icon(
            imageVector = when (status) {
                AttestationStatus.Signed -> Icons.Default.Verified
                AttestationStatus.ChangedSinceSigned -> Icons.Default.Update
                AttestationStatus.NotSigned -> Icons.Default.Draw
                AttestationStatus.SignatureDoesNotMatch -> Icons.Default.ErrorOutline
            },
            contentDescription = Decorative,
            tint = color,
            modifier = Modifier.size(18.dp),
        )
        Text(status.label(), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

/** An amount for a person to read, with their decimal separator. */
fun Money.shown(decimalSeparator: Char): String = display(decimalSeparator)

/** A date for a person to read. ISO order is unambiguous in every locale the app speaks. */
fun LocalDate.shown(): String = toString()
