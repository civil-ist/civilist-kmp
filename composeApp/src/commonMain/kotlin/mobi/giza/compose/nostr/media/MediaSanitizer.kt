package mobi.giza.compose.nostr.media

import okio.Buffer

/**
 * Removes the metadata a photo carries about where, when and on what it was taken, before it is
 * encrypted and sent. docs/p2p-media-webtorrent.md, Phase 5.
 *
 * Only containers whose metadata sits in self-describing segments a parser can skip without
 * decoding the image: JPEG's APP1 (Exif, XMP) and APP13 (IPTC) segments and its comments, and
 * PNG's eXIf and text chunks. The pixels are never touched, so the file still decodes exactly as
 * before.
 *
 * One Exif field is kept: a JPEG's orientation. A phone stores a portrait photo sideways and says
 * which way up it goes, and a photo without that is shown on its side. It says nothing about where
 * or when, so a JPEG whose Exif names a turn or a mirror gets, in its place, a minimal Exif that
 * holds that and nothing else. Anything else, or a file that does not parse as what its media type says, is returned
 * unchanged: a sender would rather send a file than lose it to a parser's doubt, and the
 * encryption does not depend on it.
 */
object MediaSanitizer {

    fun stripMetadata(bytes: ByteArray, mediaType: String): ByteArray = when (mediaType.lowercase()) {
        "image/jpeg", "image/jpg" -> runCatching { stripJpeg(bytes) }.getOrNull() ?: bytes
        "image/png" -> runCatching { stripPng(bytes) }.getOrNull() ?: bytes
        else -> bytes
    }

    // --- JPEG -----------------------------------------------------------------------------

    private const val MARKER = 0xFF
    private const val SOI = 0xD8
    private const val SOS = 0xDA
    private const val EOI = 0xD9
    private const val APP1 = 0xE1
    private const val APP13 = 0xED
    private const val COM = 0xFE

    /** Copies every segment up to the scan but the ones that carry metadata, then the rest as is. */
    private fun stripJpeg(bytes: ByteArray): ByteArray? {
        if (bytes.size < 4 || u(bytes, 0) != MARKER || u(bytes, 1) != SOI) return null
        val out = Buffer().write(bytes, 0, 2)
        var at = 2
        while (at + 4 <= bytes.size) {
            if (u(bytes, at) != MARKER) return null
            val marker = u(bytes, at + 1)
            if (marker == SOS || marker == EOI) {
                // The scan and everything after it is entropy-coded image data: copy as is.
                out.write(bytes, at, bytes.size - at)
                return out.readByteArray()
            }
            val length = (u(bytes, at + 2) shl 8) or u(bytes, at + 3)
            if (length < 2 || at + 2 + length > bytes.size) return null
            if (marker != APP1 && marker != APP13 && marker != COM) {
                out.write(bytes, at, 2 + length)
            } else if (marker == APP1) {
                exifOrientation(bytes, at + 4, length - 2)?.takeIf { it != 1 }?.let { out.write(orientationOnlyExif(it)) }
            }
            at += 2 + length
        }
        return null
    }

    /** Exif's orientation tag, and the values it can take: 1 upright, 2 to 8 a turn, a mirror, or both. */
    private const val ORIENTATION_TAG = 0x0112
    private val EXIF_HEADER = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0) // "Exif\0\0"

    /**
     * A JPEG's Exif orientation, 1 to 8, or 1 when it names none: what a decoder that honours it
     * turns the stored pixels by to show them upright.
     */
    fun jpegOrientation(bytes: ByteArray): Int = runCatching {
        if (bytes.size < 4 || u(bytes, 0) != MARKER || u(bytes, 1) != SOI) return 1
        var at = 2
        while (at + 4 <= bytes.size) {
            if (u(bytes, at) != MARKER) return 1
            val marker = u(bytes, at + 1)
            if (marker == SOS || marker == EOI) return 1
            val length = (u(bytes, at + 2) shl 8) or u(bytes, at + 3)
            if (marker == APP1) exifOrientation(bytes, at + 4, length - 2)?.let { return it }
            at += 2 + length
        }
        1
    }.getOrDefault(1)

    /** The orientation in the Exif segment at [start], [length] bytes long, or null when it is not Exif or names none. */
    private fun exifOrientation(bytes: ByteArray, start: Int, length: Int): Int? = runCatching {
        if (length < 14 || !bytes.copyOfRange(start, start + 6).contentEquals(EXIF_HEADER)) return null
        val tiff = start + 6
        val end = start + length
        val littleEndian = when {
            u(bytes, tiff) == 0x49 && u(bytes, tiff + 1) == 0x49 -> true
            u(bytes, tiff) == 0x4D && u(bytes, tiff + 1) == 0x4D -> false
            else -> return null
        }
        fun u16(at: Int): Int {
            require(at + 2 <= end)
            return if (littleEndian) u(bytes, at) or (u(bytes, at + 1) shl 8) else (u(bytes, at) shl 8) or u(bytes, at + 1)
        }
        fun u32(at: Int): Long {
            require(at + 4 <= end)
            val a = u(bytes, at).toLong(); val b = u(bytes, at + 1).toLong(); val c = u(bytes, at + 2).toLong(); val d = u(bytes, at + 3).toLong()
            return if (littleEndian) a or (b shl 8) or (c shl 16) or (d shl 24) else (a shl 24) or (b shl 16) or (c shl 8) or d
        }
        if (u16(tiff + 2) != 42) return null
        val ifd = tiff + u32(tiff + 4).toInt()
        val entries = u16(ifd)
        for (i in 0 until entries) {
            val entry = ifd + 2 + i * 12
            if (u16(entry) == ORIENTATION_TAG) {
                return u16(entry + 8).takeIf { it in 1..8 && u16(entry + 2) == 3 }
            }
        }
        null
    }.getOrNull()

    /** An APP1 segment whose Exif holds one field, the orientation: big-endian TIFF, one IFD, one entry. */
    private fun orientationOnlyExif(orientation: Int): ByteArray {
        val tiff = byteArrayOf(
            0x4D, 0x4D, 0x00, 0x2A, // "MM", 42
            0x00, 0x00, 0x00, 0x08, // IFD0 at 8
            0x00, 0x01, // one entry
            0x01, 0x12, 0x00, 0x03, 0x00, 0x00, 0x00, 0x01, // Orientation, SHORT, count 1
            0x00, orientation.toByte(), 0x00, 0x00, // its value, padded to four bytes
            0x00, 0x00, 0x00, 0x00, // no next IFD
        )
        val payload = EXIF_HEADER + tiff
        val length = payload.size + 2
        return byteArrayOf(MARKER.toByte(), APP1.toByte(), (length shr 8).toByte(), length.toByte()) + payload
    }

    // --- PNG ------------------------------------------------------------------------------

    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
    private val PNG_METADATA = setOf("eXIf", "tEXt", "iTXt", "zTXt", "tIME")

    /** Copies every chunk but the metadata ones; a chunk's CRC covers only itself, so none changes. */
    private fun stripPng(bytes: ByteArray): ByteArray? {
        if (bytes.size < 8 || !bytes.copyOfRange(0, 8).contentEquals(PNG_SIGNATURE)) return null
        val out = Buffer().write(bytes, 0, 8)
        var at = 8
        while (at + 12 <= bytes.size) {
            val length = (u(bytes, at) shl 24) or (u(bytes, at + 1) shl 16) or (u(bytes, at + 2) shl 8) or u(bytes, at + 3)
            if (length < 0 || at + 12 + length > bytes.size) return null
            val type = bytes.copyOfRange(at + 4, at + 8).decodeToString()
            if (type !in PNG_METADATA) out.write(bytes, at, 12 + length)
            at += 12 + length
            if (type == "IEND") return out.readByteArray()
        }
        return null
    }

    private fun u(bytes: ByteArray, index: Int) = bytes[index].toInt() and 0xff
}
