package mobi.giza.compose.nostr.media

import androidx.room3.Room
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.model.ChatAttachment
import mobi.giza.compose.database.model.ChatRoom
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.database.model.Profile

/** docs/p2p-media-webtorrent.md, D9 and Phase 7: what goes when, against the real table. */
class AttachmentSweeperJvmTest {

    private val db: GizaDatabase = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())

    @AfterTest
    fun closeDb() = db.close()

    private val me = "a".repeat(64)
    private val roomId = "c".repeat(64)
    private val now = Instant.fromEpochSeconds(1_800_100_000)

    private val deleted = mutableListOf<String>()
    private val blossomDeletes = mutableListOf<Triple<String, String, String>>()
    private val stopped = mutableListOf<String>()

    private fun sweeper(withEngine: Boolean = true) = AttachmentSweeper(
        attachments = db.chatAttachmentDao(),
        directory = "/media",
        deleteFile = { deleted += it },
        deleteBlossom = { server, hash, key -> blossomDeletes += Triple(server, hash, key); true },
        stopTorrent = if (withEngine) { infoHash -> stopped += infoHash } else null,
    )

    private suspend fun room() {
        val profileEvent = NostrEvent(id = "d".repeat(64), pubKey = me, kind = 0, tags = emptyArray(), content = "{}", sig = "0".repeat(128), createdAt = Instant.fromEpochSeconds(1))
        db.nostrEventDao().insert(profileEvent)
        db.profileDao().insertPlaceholderProfile(Profile(publicKey = me, nostrEventId = profileEvent.id))
        db.chatRoomDao().upsert(ChatRoom(id = roomId, userPublicKey = me, subject = null, description = null, mlsGroupState = null))
    }

    private fun attachment(id: Char, own: Boolean, expires: Instant?, seedingEnds: Instant?, blossom: Boolean = true) = ChatAttachment(
        messageEventId = id.toString().repeat(64), position = 0, chatRoomId = roomId, isOwn = own,
        scheme = ChatAttachment.Scheme.NIP17_AES_GCM, mediaType = "image/jpeg", filename = "f",
        plaintextSha256 = "1".repeat(64), ciphertextSha256 = id.toString().repeat(64), nonceHex = "00",
        infoHash = id.toString().repeat(40),
        blossomUrl = if (blossom) "https://blossom.example/${id.toString().repeat(64)}.bin" else null,
        blossomUploadKeyHex = if (blossom && own) "9".repeat(64) else null,
        localPath = "/media/files/$id", state = ChatAttachment.State.AVAILABLE,
        seedingEndsAt = seedingEnds, messageExpiresAt = expires,
    )

    @Test
    fun `an expired message takes its torrent, files, own Blossom copy and row with it`() = runBlocking {
        room()
        val dao = db.chatAttachmentDao()
        dao.upsert(attachment('e', own = true, expires = now, seedingEnds = now))
        dao.upsert(attachment('f', own = false, expires = now - kotlin.time.Duration.parse("1h"), seedingEnds = null))

        val swept = sweeper().sweep(now)

        assertEquals(2, swept.expired)
        assertEquals(0, swept.stoppedSeeding)
        assertTrue(dao.getByMessage("e".repeat(64)).isEmpty() && dao.getByMessage("f".repeat(64)).isEmpty())
        assertTrue(deleted.containsAll(listOf("/media/${"e".repeat(64)}", "/media/files/e", "/media/files/f")))
        assertEquals(setOf("e".repeat(40), "f".repeat(40)), stopped.toSet())
        // Only the copy this device uploaded, on the server its URL names.
        assertEquals(listOf(Triple("https://blossom.example", "e".repeat(64), "9".repeat(64))), blossomDeletes)
    }

    @Test
    fun `past the seeding cap the torrent stops, and the file stays with its message`() = runBlocking {
        room()
        val dao = db.chatAttachmentDao()
        dao.upsert(attachment('g', own = true, expires = null, seedingEnds = now))
        dao.upsert(attachment('h', own = true, expires = now + kotlin.time.Duration.parse("1d"), seedingEnds = now + kotlin.time.Duration.parse("1h")))

        val swept = sweeper(withEngine = false).sweep(now)

        assertEquals(AttachmentSweeper.Swept(expired = 0, stoppedSeeding = 1), swept)
        val kept = dao.getByMessage("g".repeat(64)).single()
        assertNull(kept.seedingEndsAt)
        assertEquals("/media/files/g", kept.localPath)
        assertEquals(listOf("/media/${"g".repeat(64)}"), deleted)
        assertTrue(dao.getByMessage("h".repeat(64)).single().seedingEndsAt != null, "not due yet")
    }

    @Test
    fun `the server is the blob URL without its hash`() {
        val hash = "a".repeat(64)
        assertEquals("https://b.example", AttachmentSweeper.serverOf("https://b.example/$hash", hash))
        assertEquals("https://b.example/prefix", AttachmentSweeper.serverOf("https://b.example/prefix/$hash.jpg", hash))
        assertEquals("https://cdn.example", AttachmentSweeper.serverOf("https://cdn.example/x/y", hash))
    }
}
