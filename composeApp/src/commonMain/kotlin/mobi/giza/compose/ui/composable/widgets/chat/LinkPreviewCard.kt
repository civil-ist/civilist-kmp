package mobi.giza.compose.ui.composable.widgets.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mobi.giza.compose.resources.Res
import mobi.giza.compose.resources.link_preview_description
import mobi.giza.compose.resources.remove_link_preview
import kotlin.time.Instant
import mobi.giza.compose.database.model.ChatLinkPreview
import mobi.giza.compose.extensions.toFormattedDateString
import mobi.giza.compose.nostr.LinkPreviews
import mobi.giza.compose.ui.composable.widgets.Decorative
import mobi.giza.compose.ui.theme.spacing
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.jetbrains.compose.resources.stringResource

/**
 * A link preview under a chat message, or above the composer while one is being written.
 * docs/link-previews.md, Phase 4 and D9.
 *
 * The domain is the URL's own host, never anything the sender said (D5.4). Two layouts, as
 * Signal has: a wide image across the top when the picture is a banner, otherwise a small
 * square beside the text. The thumbnail is decoded from the bytes stored with the message;
 * nothing here touches the network.
 */
@Composable
internal fun LinkPreviewCard(
    url: String,
    title: String,
    description: String?,
    publishedAt: Long?,
    image: LinkPreviews.Image?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
) {
    val host = remember(url) { LinkPreviews.displayHost(url).orEmpty() }
    val bitmap: ImageBitmap? = remember(image) {
        image?.let { runCatching { it.bytes.decodeToImageBitmap() }.getOrNull() }
    }
    val wide = image != null && bitmap != null &&
        image.width >= WIDE_MIN_WIDTH_PX && image.width >= image.height * WIDE_MIN_ASPECT
    val date = remember(publishedAt) { publishedAt?.let { Instant.fromEpochSeconds(it).toFormattedDateString() } }
    val label = stringResource(Res.string.link_preview_description, title, host)
    val shape = MaterialTheme.shapes.medium

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clip(shape)
                    .minimumInteractiveComponentSize()
                    .clickable(onClick = onOpen)
                    .semantics(mergeDescendants = true) { contentDescription = label },
            ) {
                if (wide && bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = Decorative,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(image!!.width.toFloat() / image.height.toFloat()),
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(MaterialTheme.spacing.compactPadding),
                ) {
                    if (!wide && bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = Decorative,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(COMPACT_IMAGE_SIZE)
                                .clip(MaterialTheme.shapes.small),
                        )
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.space25),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        description?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = if (date != null) "$host · $date" else host,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(Res.string.remove_link_preview))
                }
            }
        }
    }
}

/** The card for a preview stored with a message. */
@Composable
internal fun LinkPreviewCard(preview: ChatLinkPreview, onOpen: () -> Unit, modifier: Modifier = Modifier) =
    LinkPreviewCard(
        url = preview.url,
        title = preview.title,
        description = preview.description,
        publishedAt = preview.publishedAt,
        image = preview.image,
        onOpen = onOpen,
        modifier = modifier,
    )

/** A banner: at least this wide in pixels, and at least this many times wider than tall. */
private const val WIDE_MIN_WIDTH_PX = 300
private const val WIDE_MIN_ASPECT = 1.6f

/** The compact layout's square, a dimension and not spacing. */
private val COMPACT_IMAGE_SIZE = 56.dp
