package mobi.giza.compose.nostr.media

import androidx.room3.immediateTransaction
import androidx.room3.useWriterConnection
import co.touchlab.kermit.Logger
import com.vitorpamplona.marmot.groups.currentGroupState
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.model.ChatAttachment

/**
 * Encrypts a queued message's files again when the group moved past the epoch they were
 * encrypted under before the message went out. docs/p2p-media-webtorrent.md, Phase 5's race.
 *
 * From the sender's own cleaned copy, under the epoch the group is in now: a new ciphertext, so a
 * new torrent, seeded, and a new Blossom copy on the same server when the first had one. The
 * message is queued again with the new `imeta` tags, which gives it a new id, and its chat line
 * and attachment rows move to that id in one transaction; the old row goes, so the old message is
 * never sent. Then what the old ciphertext left goes: its torrent, its file, and its Blossom copy.
 *
 * The new message is held to the new epoch as the first was, so a group that moves again is met
 * the same way. Nothing here sends anything: the outbound queue does.
 */
class AttachmentRekeyer(
    private val database: GizaDatabase,
    private val seeder: TorrentSeeder,
    private val directory: String,
    private val readFile: suspend (path: String) -> ByteArray?,
    private val writeFile: suspend (path: String, bytes: ByteArray) -> Unit,
    private val upload: (suspend (server: String, ciphertext: ByteArray, ciphertextSha256: ByteArray) -> BlossomUploader.Uploaded?)?,
    private val sweeper: AttachmentSweeper,
    private val groupFor: suspend (routingId: HexKey) -> MlsGroup?,
) {
    private val logger = Logger.withTag("AttachmentRekeyer")
    private val mutex = Mutex()

    /** Returns the id of the message queued in place of [innerEventId], or null when there was nothing to do. */
    suspend fun rekey(innerEventId: HexKey): HexKey? = mutex.withLock {
        val inner = database.marmotInnerEventDao().getById(innerEventId) ?: return@withLock null
        if (inner.marmotGroupEventId != null) return@withLock null
        val room = database.chatRoomDao().findChatRoomById(inner.chatRoomId) ?: return@withLock null
        val group = groupFor(room.routingId) ?: return@withLock null
        val (epoch, secret) = MediaSecrets.current(group)
        val old = database.chatAttachmentDao().getByMessage(innerEventId).filter { it.isOwn }.sortedBy { it.position }
        if (old.isEmpty() || old.all { it.epoch == epoch }) return@withLock null

        val imetaIndexes = inner.tags.indices.filter { i ->
            val tag = inner.tags[i]
            tag.isNotEmpty() && tag[0] == "imeta"
        }
        val tags = inner.tags.copyOf()
        val policy = group.currentGroupState().encryptedMedia
        val claimed = mutableListOf<String>()
        val replaced = old.map { attachment ->
            val plaintext = attachment.localPath?.let { readFile(it) }
                ?: error("the sender's own copy of ${attachment.filename} is gone, so it cannot be encrypted again")
            val encrypted = AttachmentCrypto.encryptForGroup(plaintext, secret, attachment.mediaType, attachment.filename)
            val torrent = Torrents.build(encrypted.ciphertext, encrypted.ciphertextSha256)
            "$directory/${torrent.name}".let { path ->
                claimed += path
                writeFile(path, encrypted.ciphertext)
            }

            // Where it goes is the group's policy now, not when it was first encrypted: the epoch
            // that moved may have turned peer-to-peer files off, or on (D6).
            val firstServer = attachment.blossomServer ?: attachment.blossomUrl?.let { AttachmentSweeper.serverOf(it, attachment.ciphertextSha256) }
            val plan = AttachmentPlans.forGroup(policy, firstServer ?: room.chatRoom.blossomServerUrl)
                ?: error("the group's media policy now allows neither peer-to-peer files nor a Blossom server")
            val uploaded = plan.blossomServer?.let { runCatching { upload?.invoke(it, encrypted.ciphertext, encrypted.ciphertextSha256) }.getOrNull() }
            val infoHash = if (plan.torrent) {
                seeder.seed(torrent.bytes, directory, listOfNotNull(uploaded?.url))
                torrent.infoHash
            } else {
                null
            }
            if (infoHash == null && uploaded == null) error("${attachment.filename} has nowhere to go under the new epoch")

            val index = imetaIndexes.getOrNull(attachment.position)
                ?: error("message ${innerEventId.take(8)}… has no imeta tag for attachment ${attachment.position}")
            tags[index] = encrypted.imetaTag(MediaLocators.forSending(infoHash, uploaded?.url), attachment.dim, attachment.thumbhash)
            attachment.copy(
                ciphertextSha256 = encrypted.ciphertextSha256.toHexKey(),
                nonceHex = encrypted.nonce.toHexKey(),
                infoHash = infoHash?.toHexKey(),
                torrentFile = if (infoHash != null) torrent.bytes else null,
                blossomUrl = uploaded?.url,
                blossomUploadKeyHex = uploaded?.uploadKeyHex,
                blossomServer = uploaded?.server,
                blossomFailed = plan.blossomServer != null && uploaded == null,
                epoch = epoch,
            )
        }

        val newId = EventHasher.hashId(
            pubKey = inner.publicKey,
            createdAt = inner.createdAt.epochSeconds,
            kind = inner.kind,
            tags = tags,
            content = inner.content,
        )
        val swapped = MediaFileClaims.holding(claimed) { swap(innerEventId, newId, tags, old, replaced) }
        finish(room, innerEventId, newId, epoch, swapped, old, replaced)
    }

    private suspend fun swap(
        innerEventId: HexKey,
        newId: HexKey,
        tags: Array<Array<String>>,
        old: List<ChatAttachment>,
        replaced: List<ChatAttachment>,
    ): Boolean = database.useWriterConnection { transactor ->
            transactor.immediateTransaction {
                // Sent while this was encrypting: the first one went out after all, in its own
                // epoch, and the new copies are what is left over.
                val current = database.marmotInnerEventDao().getById(innerEventId)
                if (current == null || current.marmotGroupEventId != null) return@immediateTransaction false
                database.marmotInnerEventDao().upsert(current.copy(id = newId, tags = tags))
                database.chatMessageDao().getChatMessagesByMarmotInnerEventId(innerEventId)?.let { line ->
                    database.chatMessageDao().upsert(line.copy(marmotInnerEventId = newId))
                }
                old.forEach { database.chatAttachmentDao().delete(it.messageEventId, it.position) }
                replaced.forEach { database.chatAttachmentDao().upsert(it.copy(messageEventId = newId)) }
                database.marmotInnerEventDao().deleteById(innerEventId)
                true
            }
        }

    private suspend fun finish(
        room: mobi.giza.compose.database.model.intermdiate.LocalChatRoom,
        innerEventId: HexKey,
        newId: HexKey,
        epoch: Long,
        swapped: Boolean,
        old: List<ChatAttachment>,
        replaced: List<ChatAttachment>,
    ): HexKey? {
        val members = room.localParticipants.map { it.participant.participantPublicKey }
        return if (swapped) {
            replaced.forEach { it.infoHash?.let { infoHash -> seeder.register(infoHash, room.chatRoom.userPublicKey, members) } }
            clearUp(old)
            logger.i { "Encrypted the files of ${innerEventId.take(8)}… again under epoch $epoch, as ${newId.take(8)}…" }
            newId
        } else {
            clearUp(replaced.map { it.copy(messageEventId = newId) })
            null
        }
    }

    /** What [gone] left that nothing else uses: its torrent, its ciphertext, its Blossom copy. Not the sender's own copy, which the message keeps. */
    private suspend fun clearUp(gone: List<ChatAttachment>) {
        try {
            sweeper.remove(gone.map { it.copy(localPath = null) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logger.w("Could not clear up after encrypting again: ${e.message}")
        }
    }
}
