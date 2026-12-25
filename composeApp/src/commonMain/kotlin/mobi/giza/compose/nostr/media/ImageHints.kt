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
                // Skia, on desktop and iOS, turns a JPEG upright as it decodes it; Android's
                // decoder hands over the pixels as stored, so the turn is still to make.
                val orientation = if (decodedImagesAreUpright) 1 else MediaSanitizer.jpegOrientation(bytes)
                hintsOf(bytes.decodeToImageBitmap(), orientation)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Not a picture this platform reads, or one too large to hold: no hints.
                null
            }
        }
    }

    /**
     * [image]'s hints, once turned by [orientation], Exif's 1 to 8: the size and preview of the
     * photo as it is shown, not as it is stored.
     */
    internal fun hintsOf(image: ImageBitmap, orientation: Int = 1): ImageHints? {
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
        val upright = Orientation.apply(rgba, small.width, small.height, orientation)
        val turned = orientation in 5..8
        return ImageHints(
            dim = if (turned) "${image.height}x${image.width}" else "${image.width}x${image.height}",
            thumbhash = ThumbHash.toText(ThumbHash.encode(upright.width, upright.height, upright.rgba)),
        )
    }
}

/** Whether this platform's image decoder turns a JPEG by its Exif orientation as it decodes it. */
internal expect val decodedImagesAreUpright: Boolean

/** Exif's eight orientations, applied to RGBA pixels: what turns the stored image into the one shown. */
object Orientation {
    class Pixels(val width: Int, val height: Int, val rgba: ByteArray)

    /**
     * [rgba], [width] by [height], turned by [orientation]: 2 mirrored, 3 turned half round, 4
     * flipped, 5 transposed, 6 turned a quarter clockwise, 7 transversed, 8 a quarter anticlockwise.
     * 5 to 8 swap the sides. Anything else is left as it is.
     */
    fun apply(rgba: ByteArray, width: Int, height: Int, orientation: Int): Pixels {
        if (orientation !in 2..8) return Pixels(width, height, rgba)
        val swaps = orientation >= 5
        val outW = if (swaps) height else width
        val outH = if (swaps) width else height
        val out = ByteArray(rgba.size)
        for (y in 0 until outH) {
            for (x in 0 until outW) {
                val (sx, sy) = when (orientation) {
                    2 -> (width - 1 - x) to y
                    3 -> (width - 1 - x) to (height - 1 - y)
                    4 -> x to (height - 1 - y)
                    5 -> y to x
                    6 -> y to (height - 1 - x)
                    7 -> (width - 1 - y) to (height - 1 - x)
                    else -> (width - 1 - y) to x
                }
                rgba.copyInto(out, (y * outW + x) * 4, (sy * width + sx) * 4, (sy * width + sx) * 4 + 4)
            }
        }
        return Pixels(outW, outH, out)
    }
}
