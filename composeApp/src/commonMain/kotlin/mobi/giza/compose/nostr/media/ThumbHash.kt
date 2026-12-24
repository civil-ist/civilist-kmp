package mobi.giza.compose.nostr.media

import kotlin.io.encoding.Base64
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * ThumbHash's decoder: a few dozen bytes that stand for an image, drawn as a small blurred picture
 * while the image itself is fetched. docs/p2p-media-webtorrent.md, D13.
 *
 * A port of the reference `thumbHashToRGBA` (Evan Wallace's thumbhash, MIT), kept to it exactly:
 * `ThumbHashTest` pins its output against the reference's for the same hashes. Two details are
 * JavaScript's and matter for that: `Math.round` rounds a half up, and a pixel is truncated into
 * its byte, not rounded.
 */
object ThumbHash {
    /** A decoded preview: [width] by [height] pixels, four bytes each, RGBA, not premultiplied. */
    class Image(val width: Int, val height: Int, val rgba: ByteArray)

    /** The most a hash can say: a header and the coefficients of its largest layout. */
    private const val MAX_BYTES = 25

    /**
     * [text] as it travels in an `imeta` tag, decoded, or null when it is none. The spec leaves the
     * encoding open; base64 is what is sent, with or without padding, and hex is accepted too.
     */
    fun decode(text: String): Image? {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > 2 * MAX_BYTES) return null
        val bytes = runCatching { Base64.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(trimmed) }.getOrNull()
            ?: Torrents.hexToBytes(trimmed)
            ?: return null
        return toRgba(bytes)
    }

    /** The width over the height the hash was made from, roughly: what to reserve before anything is drawn. */
    fun approximateAspectRatio(hash: ByteArray): Float {
        val header = hash[3].u()
        val hasAlpha = hash[2].u() and 0x80 != 0
        val isLandscape = hash[4].u() and 0x80 != 0
        val lx = if (isLandscape) (if (hasAlpha) 5 else 7) else header and 7
        val ly = if (isLandscape) header and 7 else (if (hasAlpha) 5 else 7)
        return lx.toFloat() / ly
    }

    /** [hash] drawn, at most 32 pixels on its longer side; null when it is too short to be one. */
    fun toRgba(hash: ByteArray): Image? = runCatching { decodeOrThrow(hash) }.getOrNull()

    private fun decodeOrThrow(hash: ByteArray): Image {
        require(hash.size >= 5)
        val header24 = hash[0].u() or (hash[1].u() shl 8) or (hash[2].u() shl 16)
        val header16 = hash[3].u() or (hash[4].u() shl 8)
        val lDc = (header24 and 63) / 63.0
        val pDc = ((header24 shr 6) and 63) / 31.5 - 1
        val qDc = ((header24 shr 12) and 63) / 31.5 - 1
        val lScale = ((header24 shr 18) and 31) / 31.0
        val hasAlpha = (header24 shr 23) != 0
        val pScale = ((header16 shr 3) and 63) / 63.0
        val qScale = ((header16 shr 9) and 63) / 63.0
        val isLandscape = (header16 shr 15) != 0
        val lx = max(3, if (isLandscape) (if (hasAlpha) 5 else 7) else header16 and 7)
        val ly = max(3, if (isLandscape) header16 and 7 else (if (hasAlpha) 5 else 7))
        val aDc = if (hasAlpha) (hash[5].u() and 15) / 15.0 else 1.0
        val aScale = if (hasAlpha) (hash[5].u() shr 4) / 15.0 else 0.0

        // The varying factors, saturation boosted by 1.25 to make up for quantization.
        val acStart = if (hasAlpha) 6 else 5
        var acIndex = 0
        fun channel(nx: Int, ny: Int, scale: Double): DoubleArray {
            val ac = ArrayList<Double>()
            for (cy in 0 until ny) {
                var cx = if (cy > 0) 0 else 1
                while (cx * ny < nx * (ny - cy)) {
                    val nibble = (hash[acStart + (acIndex shr 1)].u() shr ((acIndex and 1) shl 2)) and 15
                    ac += (nibble / 7.5 - 1) * scale
                    acIndex++
                    cx++
                }
            }
            return ac.toDoubleArray()
        }
        val lAc = channel(lx, ly, lScale)
        val pAc = channel(3, 3, pScale * 1.25)
        val qAc = channel(3, 3, qScale * 1.25)
        val aAc = if (hasAlpha) channel(5, 5, aScale) else DoubleArray(0)

        val ratio = approximateAspectRatio(hash).toDouble()
        val w = roundHalfUp(if (ratio > 1) 32.0 else 32 * ratio)
        val h = roundHalfUp(if (ratio > 1) 32 / ratio else 32.0)
        val rgba = ByteArray(w * h * 4)
        val fx = DoubleArray(max(lx, if (hasAlpha) 5 else 3))
        val fy = DoubleArray(max(ly, if (hasAlpha) 5 else 3))
        var i = 0
        for (y in 0 until h) {
            for (x in 0 until w) {
                var l = lDc
                var p = pDc
                var q = qDc
                var a = aDc
                for (cx in fx.indices) fx[cx] = cos(PI / w * (x + 0.5) * cx)
                for (cy in fy.indices) fy[cy] = cos(PI / h * (y + 0.5) * cy)

                var j = 0
                for (cy in 0 until ly) {
                    val fy2 = fy[cy] * 2
                    var cx = if (cy > 0) 0 else 1
                    while (cx * ly < lx * (ly - cy)) {
                        l += lAc[j] * fx[cx] * fy2
                        cx++
                        j++
                    }
                }
                j = 0
                for (cy in 0 until 3) {
                    val fy2 = fy[cy] * 2
                    var cx = if (cy > 0) 0 else 1
                    while (cx < 3 - cy) {
                        val f = fx[cx] * fy2
                        p += pAc[j] * f
                        q += qAc[j] * f
                        cx++
                        j++
                    }
                }
                if (hasAlpha) {
                    j = 0
                    for (cy in 0 until 5) {
                        val fy2 = fy[cy] * 2
                        var cx = if (cy > 0) 0 else 1
                        while (cx < 5 - cy) {
                            a += aAc[j] * fx[cx] * fy2
                            cx++
                            j++
                        }
                    }
                }

                val b = l - 2.0 / 3 * p
                val r = (3 * l - b + q) / 2
                val g = r - q
                rgba[i] = channelByte(r)
                rgba[i + 1] = channelByte(g)
                rgba[i + 2] = channelByte(b)
                rgba[i + 3] = channelByte(a)
                i += 4
            }
        }
        return Image(w, h, rgba)
    }

    private fun Byte.u(): Int = toInt() and 0xFF

    /** JavaScript's `Math.round`: a half goes up. */
    private fun roundHalfUp(value: Double): Int = floor(value + 0.5).toInt()

    /** As the reference stores it: clamped to the byte, then truncated into it. */
    private fun channelByte(value: Double): Byte = max(0.0, 255 * min(1.0, value)).toInt().toByte()
}
