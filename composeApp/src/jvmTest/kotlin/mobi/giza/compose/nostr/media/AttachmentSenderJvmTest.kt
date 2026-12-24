package mobi.giza.compose.nostr.media

import com.vitorpamplona.crypto.sha2.sha256
import com.vitorpamplona.marmot.appComponents.BlobStoreEndpointV2
import com.vitorpamplona.marmot.appComponents.EncryptedMediaPolicyV2
import com.vitorpamplona.marmot.appComponents.EncryptedMediaV2
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.Kind
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.dao.ChatAttachmentDao
import mobi.giza.compose.database.model.ChatAttachment
import mobi.giza.compose.database.model.ChatRoom
import mobi.giza.compose.database.model.Participant
import mobi.giza.compose.database.model.intermdiate.LocalChatRoom
import mobi.giza.compose.database.model.intermdiate.LocalParticipant
import mobi.giza.compose.repository.ChatRepository

/** docs/p2p-media-webtorrent.md, Phase 5: one file, from a person's choice to a queued message. */
class AttachmentSenderJvmTest {

    private val me = "a".repeat(64)
    private val them = "b".repeat(64)
    private val photo = Random(9).nextBytes(50_000)
    private val mediaSecret = ByteArray(32) { 7 }
    private val sentAt = Instant.fromEpochSeconds(1_800_000_000)

    private class Seeder : TorrentSeeder {
        val seeded = mutableListOf<Pair<ByteArray, List<String>>>()
        val registered = mutableListOf<Triple<String, HexKey, Collection<HexKey>>>()
        override suspend fun register(infoHashHex: String, sender: HexKey, members: Collection<HexKey>) {
            registered += Triple(infoHashHex, sender, members)
        }
        override suspend fun seed(torrentFile: ByteArray, directory: String, webSeeds: List<String>): String {
            seeded += torrentFile to webSeeds
            return ""
        }
    }

    private class Queued(val text: String, val kind: Kind, val tags: Array<Array<String>>)

    /** Queues the message, and records its attachments into [attachments] as the repository does, in one go. */
    private class Chat(val attachments: Attachments = Attachments()) : ChatRepository by ChatRepository.NO_OP_CHAT_REPOSITORY {
        val queued = mutableListOf<Queued>()
        override suspend fun sendAttachmentMessage(
            text: String,
            localChatRoom: LocalChatRoom,
            messageType: Kind,
            extraTags: Array<Array<String>>,
            attachments: List<ChatAttachment>,
        ): HexKey {
            val id = "e".repeat(64)
            queued += Queued(text, messageType, extraTags)
            attachments.forEach { this.attachments.upsert(it.copy(messageEventId = id)) }
            return id
        }
    }

    private class Attachments : ChatAttachmentDao {
        val rows = mutableListOf<ChatAttachment>()
        override fun observeByChatRoomId(chatRoomId: String): Flow<List<ChatAttachment>> = emptyFlow()
        override fun observeByState(state: ChatAttachment.State): Flow<List<ChatAttachment>> = emptyFlow()
        override suspend fun requeueUnavailable() = 0
        override suspend fun getByChatRoomId(chatRoomId: String) = rows.filter { it.chatRoomId == chatRoomId }
        override suspend fun getInDeletedRooms() = emptyList<ChatAttachment>()
        override suspend fun countByCiphertext(ciphertextSha256: String) = rows.count { it.ciphertextSha256 == ciphertextSha256 }
        override suspend fun countByLocalPath(localPath: String) = rows.count { it.localPath == localPath }
        override suspend fun getByMessage(messageEventId: HexKey) = rows.filter { it.messageEventId == messageEventId }
        override suspend fun getByInfoHash(infoHash: String) = rows.filter { it.infoHash == infoHash }
        override suspend fun getSeeding(now: Instant) = rows
        override suspend fun getSeedingEnded(now: Instant) = rows
        override suspend fun getMessageExpired(now: Instant) = rows
        override suspend fun delete(messageEventId: HexKey, position: Int) = Unit
        override suspend fun upsert(attachment: ChatAttachment) { rows += attachment }
        override suspend fun insertIfAbsent(attachment: ChatAttachment) { if (rows.none { it.messageEventId == attachment.messageEventId && it.position == attachment.position }) rows += attachment }
        override suspend fun setState(messageEventId: HexKey, position: Int, state: ChatAttachment.State, localPath: String?) = Unit
        override suspend fun stopSeeding(messageEventId: HexKey, position: Int) = Unit
        override suspend fun deleteByMessage(messageEventId: HexKey) = 0
    }

    private fun room(blossom: String? = null) = LocalChatRoom(
        chatRoom = ChatRoom(id = "c".repeat(64), userPublicKey = me, subject = null, description = null, mlsGroupState = null, blossomServerUrl = blossom),
        localParticipants = listOf(me, them).map { LocalParticipant(Participant(participantPublicKey = it, chatRoomId = "c".repeat(64), relayHint = null), null) },
    )

    private fun policy(vararg kinds: String) = EncryptedMediaPolicyV2(
        allowedLocatorKinds = kinds.toList(),
        defaultBlobEndpoints = listOf(BlobStoreEndpointV2(MediaLocators.BLOSSOM_V1, "https://blossom.example/")),
    )

    private val written = mutableMapOf<String, ByteArray>()
    private fun sender(seeder: Seeder, chat: Chat, hints: ImageHints? = null) =
        AttachmentSender(
            seeder, "/media", { path, bytes -> written[path] = bytes }, uploader = null, chat, now = { sentAt },
            describeImage = hints?.let { h -> { _, mediaType -> h.takeIf { mediaType.startsWith("image/") } } },
        )

    private val hints = ImageHints(dim = "400x240", thumbhash = "3wcKPJpwd4dweHh3d3eAgAj4dw==")

    @Test
    fun `a picture goes with its size and preview, in the imeta tag and on the row`() = runBlocking {
        val attachments = Attachments(); val chat = Chat(attachments)
        sender(Seeder(), chat, hints).send(
            room(), OutgoingFile(photo, "photo.png", "image/png"), "",
            mediaSecret, policy(MediaLocators.WEBTORRENT_V1, MediaLocators.BLOSSOM_V1), messageExpiresAt = null,
        )

        val reference = EncryptedMediaV2.parseImetaTag(chat.queued.single().tags.single())
        assertEquals(hints.dim, reference.dim)
        assertEquals(hints.thumbhash, reference.thumbhash)
        val row = attachments.rows.single()
        assertEquals(hints.dim, row.dim)
        assertEquals(hints.thumbhash, row.thumbhash)
    }

    @Test
    fun `a picture in a NIP-17 room goes with dim and thumbhash tags the receiver reads`() = runBlocking {
        val attachments = Attachments(); val chat = Chat(attachments)
        sender(Seeder(), chat, hints).send(room(), OutgoingFile(photo, "photo.png", "image/png"), "", null, null, null)

        val queued = chat.queued.single()
        val received = assertNotNull(AttachmentRecords.fromFileMessage("f".repeat(64), "c".repeat(64), queued.text, queued.tags, sentAt))
        assertEquals(hints.dim, received.dim)
        assertEquals(hints.thumbhash, received.thumbhash)
    }

    @Test
    fun `what is not a picture goes without hints`() = runBlocking {
        val attachments = Attachments(); val chat = Chat(attachments)
        sender(Seeder(), chat, hints).send(room(), OutgoingFile(photo, "notes.bin", "application/octet-stream"), "", null, null, null)

        assertEquals(null, attachments.rows.single().thumbhash)
        assertTrue(chat.queued.single().tags.none { it[0] == "thumbhash" || it[0] == "dim" })
    }

    @Test
    fun `in a Marmot group that allows it, the file goes as a torrent in an imeta tag, and opens again`() = runBlocking {
        val seeder = Seeder(); val attachments = Attachments(); val chat = Chat(attachments)
        val id = sender(seeder, chat).send(
            room(), OutgoingFile(photo, "photo.bin", "application/octet-stream"), "look",
            mediaSecret, policy(MediaLocators.WEBTORRENT_V1, MediaLocators.BLOSSOM_V1), messageExpiresAt = null,
        )

        val queued = chat.queued.single()
        assertEquals(9, queued.kind)
        assertEquals("look", queued.text)
        val reference = EncryptedMediaV2.parseImetaTag(queued.tags.single())
        val infoHash = assertNotNull(MediaLocators.infoHashOf(reference))
        assertEquals(listOf(MediaLocators.WEBTORRENT_V1), reference.locators.map { it.kind })

        val ciphertext = assertNotNull(written["/media/${reference.ciphertextSha256.toHexKey()}"])
        assertContentEquals(photo, AttachmentCrypto.decryptForGroup(ciphertext, mediaSecret, reference))
        assertEquals(Torrents.build(ciphertext, sha256(ciphertext)).infoHashHex, infoHash.toHexKey())
        assertEquals(Triple(infoHash.toHexKey(), me, listOf(me, them)), seeder.registered.single())

        val row = attachments.rows.single()
        assertEquals(id, row.messageEventId)
        assertEquals(ChatAttachment.Scheme.ENCRYPTED_MEDIA_V2, row.scheme)
        assertEquals(sentAt.epochSeconds + MediaLifetimes.SEEDING_CAP_SECONDS, row.seedingEndsAt?.epochSeconds)
        assertContentEquals(photo, written[row.localPath])
    }

    @Test
    fun `in a NIP-17 room the file goes as kind 15, with its own key and the magnet`() = runBlocking {
        val attachments = Attachments(); val chat = Chat(attachments)
        val expires = Instant.fromEpochSeconds(sentAt.epochSeconds + 3_600)
        sender(Seeder(), chat).send(room(), OutgoingFile(photo, "photo.bin", "application/octet-stream"), "", null, null, expires)

        val queued = chat.queued.single()
        assertEquals(15, queued.kind)
        assertTrue(queued.text.startsWith("magnet:?xt=urn:btih:"))
        fun tag(name: String) = queued.tags.firstOrNull { it[0] == name }?.get(1)
        assertEquals(queued.text, tag("magnet"))
        val ciphertext = assertNotNull(written["/media/${tag("x")}"])
        val key = assertNotNull(Torrents.hexToBytes(assertNotNull(tag("decryption-key"))))
        val nonce = assertNotNull(Torrents.hexToBytes(assertNotNull(tag("decryption-nonce"))))
        assertContentEquals(photo, AttachmentCrypto.decryptForNip17(ciphertext, key, nonce, sha256(photo)))
        assertEquals(expires, attachments.rows.single().seedingEndsAt)
    }

    @Test
    fun `a group that allows only Blossom needs an upload, and a failed one sends nothing`() = runBlocking {
        val chat = Chat()
        assertFailsWith<AttachmentSender.CannotSend> {
            sender(Seeder(), chat).send(room(), OutgoingFile(photo, "p", "application/octet-stream"), "", mediaSecret, policy(MediaLocators.BLOSSOM_V1), null)
        }
        assertTrue(chat.queued.isEmpty())
    }

    @Test
    fun `the plan follows the group's policy and the chat's server`() {
        val both = policy(MediaLocators.WEBTORRENT_V1, MediaLocators.BLOSSOM_V1)
        assertEquals(AttachmentPlan(true, null), AttachmentPlans.forGroup(both, chatServer = null))
        assertEquals(AttachmentPlan(true, "https://mine.example"), AttachmentPlans.forGroup(both, "https://mine.example"))
        assertEquals(AttachmentPlan(false, "https://blossom.example/"), AttachmentPlans.forGroup(policy(MediaLocators.BLOSSOM_V1), null))
        assertNull(AttachmentPlans.forGroup(null, null))
        assertEquals(AttachmentPlan(true, "https://mine.example"), AttachmentPlans.forNip17("https://mine.example"))
    }
}
