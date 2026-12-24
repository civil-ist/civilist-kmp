package mobi.giza.compose.nostr.media

import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

/**
 * What a picture says about itself before it is fetched: `dim`, its size, and `thumbhash`, the
 * blurred preview a receiver draws meanwhile. docs/p2p-media-webtorrent.md, D13.
 */
data class ImageHints(val dim: String, val thumbhash: String)

object ImageHintsOf {
    /**
     * [bytes]' hints when they are a picture this platform decodes, and null otherwise: the file
     * then goes without them, as it would from a client that makes none. Decoded off the main
     * thread, scaled to fit [ThumbHash.MAX_ENCODE_SIDE] with smoothing, and hashed from that.
     */
    suspend fun of(bytes: ByteArray, mediaType: String): ImageHints? {
        if (!mediaType.startsWith("image/")) return null
        return withContext(Dispatchers.Default) {
            try {
                hintsOf(bytes.decodeToImageBitmap())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Not a picture this platform reads, or one too large to hold: no hints.
                null
            }
        }
    }

    internal fun hintsOf(image: ImageBitmap): ImageHints? {
        if (image.width <= 0 || image.height <= 0) return null
        val scale = ThumbHash.MAX_ENCODE_SIDE.toFloat() / max(image.width, image.height)
        val small = if (scale >= 1f) {
            image
        } else {
            val width = max(1, (image.width * scale).roundToInt())
            val height = max(1, (image.height * scale).roundToInt())
            ImageBitmap(width, height).also { target ->
                Canvas(target).drawImageRect(
                    image = image,
                    srcSize = IntSize(image.width, image.height),
                    dstOffset = IntOffset.Zero,
                    dstSize = IntSize(width, height),
                    paint = Paint().apply { filterQuality = FilterQuality.High },
                )
            }
        }
        val argb = IntArray(small.width * small.height)
        small.readPixels(argb)
        val rgba = ByteArray(argb.size * 4)
        argb.forEachIndexed { i, pixel ->
            rgba[i * 4] = (pixel shr 16).toByte()
            rgba[i * 4 + 1] = (pixel shr 8).toByte()
            rgba[i * 4 + 2] = pixel.toByte()
            rgba[i * 4 + 3] = (pixel ushr 24).toByte()
        }
        return ImageHints(
            dim = "${image.width}x${image.height}",
            thumbhash = ThumbHash.toText(ThumbHash.encode(small.width, small.height, rgba)),
        )
    }
}
