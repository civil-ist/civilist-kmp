package mobi.giza.compose.nostr.media

import okio.Buffer

/**
 * Removes the metadata a photo carries about where, when and on what it was taken, before it is
 * encrypted and sent. docs/p2p-media-webtorrent.md, Phase 5.
 *
 * Only containers whose metadata sits in self-describing segments a parser can skip without
 * decoding the image: JPEG's APP1 (Exif, XMP) and APP13 (IPTC) segments and its comments, and
 * PNG's eXIf and text chunks. The pixels are never touched, so the file still decodes exactly as
 * before. Anything else, or a file that does not parse as what its media type says, is returned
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
            }
            at += 2 + length
        }
        return null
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
