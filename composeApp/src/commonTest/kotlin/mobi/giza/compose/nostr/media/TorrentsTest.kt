package mobi.giza.compose.nostr.media

import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.crypto.sha2.sha256
import fr.acinq.bitcoin.crypto.Digest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** docs/p2p-media-webtorrent.md, D3: the torrent of a ciphertext, and its magnet URI. */
class TorrentsTest {

    /** 40 000 bytes: three 16 KiB pieces, the last one short. */
    private val ciphertext = ByteArray(40_000) { (it % 251).toByte() }

    @Test
    fun `bencode sorts dictionary keys as raw bytes and round trips`() {
        val encoded = Bencode.encode(mapOf("b" to 1, "a" to "x", "piece length" to 2L, "pieces" to byteArrayOf(0, -1)))
        val prefix = "d1:a1:x1:bi1e12:piece lengthi2e6:pieces2:"
        assertContentEquals(prefix.encodeToByteArray() + byteArrayOf(0, -1) + "e".encodeToByteArray(), encoded)

        @Suppress("UNCHECKED_CAST")
        val decoded = Bencode.decode(encoded) as Map<String, Any>
        assertEquals(1L, decoded["b"])
        assertContentEquals(byteArrayOf(0, -1), decoded["pieces"] as ByteArray)
        assertEquals(listOf(1L, 2L), Bencode.decode(Bencode.encode(listOf(1, 2L))))
        assertFailsWith<IllegalArgumentException> { Bencode.decode("i1ei2e".encodeToByteArray()) }
    }

    @Test
    fun `piece length doubles until a file has at most a thousand pieces`() {
        assertEquals(16 * 1024, Torrents.pieceLengthFor(1))
        assertEquals(16 * 1024, Torrents.pieceLengthFor(16L * 1024 * 1024))
        assertEquals(32 * 1024, Torrents.pieceLengthFor(16L * 1024 * 1024 + 1))
        assertEquals(128 * 1024, Torrents.pieceLengthFor(100L * 1024 * 1024))
        assertFailsWith<IllegalArgumentException> { Torrents.pieceLengthFor(0) }
    }

    /**
     * The expected values were computed by a separate Python bencoder with hashlib, from the same
     * bytes, so this pins the infohash against a second implementation, not against itself.
     */
    @Test
    fun `the infohash matches an independent implementation`() {
        val hash = sha256(ciphertext)
        val torrent = Torrents.build(ciphertext, hash)

        assertEquals("8f272ca6d96caedf3d860ff34ed21868f04ce18a2f41686f513c3c989146ca79", torrent.name)
        assertEquals("458082d024862ce065419740b852280730623299", torrent.infoHashHex)
        assertEquals("0b5dd8b79524bf220b8faffcc8274369981aa789", Digest.sha1().hash(torrent.bytes).toHexKey())
        assertEquals(3, torrent.pieceCount)
        assertEquals(16 * 1024, torrent.pieceLength)
        assertEquals(40_000L, torrent.length)
    }

    @Test
    fun `the torrent is private, names no tracker and hides the filename`() {
        @Suppress("UNCHECKED_CAST")
        val file = Bencode.decode(Torrents.build(ciphertext, sha256(ciphertext)).bytes) as Map<String, Any>
        assertEquals(setOf("info"), file.keys)

        @Suppress("UNCHECKED_CAST")
        val info = file["info"] as Map<String, Any>
        assertEquals(1L, info["private"])
        assertEquals(sha256(ciphertext).toHexKey(), (info["name"] as ByteArray).decodeToString())
    }

    @Test
    fun `a magnet URI names only the infohash, and reads back`() {
        val torrent = Torrents.build(ciphertext, sha256(ciphertext))
        assertEquals("magnet:?xt=urn:btih:458082d024862ce065419740b852280730623299", torrent.magnetUri)
        assertContentEquals(torrent.infoHash, Torrents.infoHashOf(torrent.magnetUri))
        assertContentEquals(
            torrent.infoHash,
            Torrents.infoHashOf("magnet:?dn=x&xt=urn:btih:458082D024862CE065419740B852280730623299&tr=wss://t"),
        )
        assertNull(Torrents.infoHashOf("magnet:?xt=urn:btmh:1220" + "00".repeat(32)))
        assertNull(Torrents.infoHashOf("https://example.com/458082d024862ce065419740b852280730623299"))
        assertNull(Torrents.infoHashOf("magnet:?xt=urn:btih:458082d0"))
        assertTrue(Torrents.infoHashOf("magnet:?xt=urn:btih:" + "zz".repeat(20)) == null)
    }
}
