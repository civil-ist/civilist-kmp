package mobi.giza.compose.nostr.media

import co.touchlab.kermit.Logger
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import mobi.giza.compose.database.dao.ChatAttachmentDao
import mobi.giza.compose.database.model.ChatAttachment

/**
 * Ends what an attachment leaves behind when its time is up. docs/p2p-media-webtorrent.md, D9 and
 * Phase 7.
 *
 * Three things end an attachment, checked in this order:
 *
 * - **The message expired**: everything goes. The torrent stops and its ciphertext is deleted, the
 *   decrypted file is deleted, a Blossom copy this device put up is deleted with the key that put
 *   it there (the server named in the attachment, never the chat's current setting), and the row
 *   goes. A copy someone else uploaded is theirs to delete.
 * - **Its room was deleted** from this device by hand: the same, through [remove], which the
 *   delete path also calls straight away. This pass is for a delete the app did not live to
 *   finish.
 * - **The seeding cap passed**, for a message that lives on: the torrent stops and its ciphertext
 *   is deleted, and the file stays for as long as its message does.
 *
 * [stopTorrent] is null when no engine is running, which is when nothing is being seeded anyway.
 * A Blossom server that refuses or cannot be reached is not retried here: its copy is ciphertext,
 * and the next sweep has nothing left to point at it.
 */
class AttachmentSweeper(
    private val attachments: ChatAttachmentDao,
    /** Where the engine keeps ciphertext; null before an engine has run, when there is none to delete. */
    private val directory: String?,
    private val deleteFile: suspend (path: String) -> Unit,
    private val deleteBlossom: (suspend (server: String, ciphertextSha256Hex: String, uploadKeyHex: String) -> Boolean)?,
    private val stopTorrent: (suspend (infoHashHex: String) -> Unit)?,
    /**
     * The files in a directory and when each was last written, in epoch milliseconds; null where
     * the sweeper is not to look for files no row names.
     */
    private val listFiles: (suspend (directory: String) -> List<Pair<String, Long>>)? = null,
) {
    private val logger = Logger.withTag("AttachmentSweeper")

    data class Swept(
        val expired: Int = 0,
        val stoppedSeeding: Int = 0,
        val blossomDeleted: Int = 0,
        val deletedWithRoom: Int = 0,
        val orphansDeleted: Int = 0,
    ) {
        val isEmpty: Boolean get() = expired == 0 && stoppedSeeding == 0 && deletedWithRoom == 0 && orphansDeleted == 0
    }

    /** What [remove] did: Blossom copies deleted, and rows kept to be tried again. */
    data class Removal(val blossomDeleted: Int, val kept: Int)

    suspend fun sweep(now: Instant): Swept {
        val expired = attachments.getMessageExpired(now)
        fun key(a: ChatAttachment) = a.messageEventId to a.position
        val expiredKeys = expired.map(::key).toSet()
        val inDeletedRooms = attachments.getInDeletedRooms().filter { key(it) !in expiredKeys }
        val goingKeys = expiredKeys + inDeletedRooms.map(::key)
        // Begun before, and kept for their Blossom copy: tried again.
        val retried = attachments.getRemovalStarted().filter { key(it) !in goingKeys }
        val removal = remove(expired + inDeletedRooms + retried, now)

        val removedKeys = goingKeys + retried.map(::key)
        val stopped = attachments.getSeedingEnded(now).filter { key(it) !in removedKeys }
        stopped.forEach { attachment ->
            attachments.stopSeeding(attachment.messageEventId, attachment.position)
            val stillSeeded = attachment.infoHash?.let { infoHash ->
                attachments.getByInfoHash(infoHash).any { other -> other.seedingEndsAt?.let { it > now } == true }
            } == true
            if (!stillSeeded) stopAndClear(attachment)
        }

        val orphans = sweepOrphans(now)
        val swept = Swept(
            expired = expired.size,
            stoppedSeeding = stopped.size,
            blossomDeleted = removal.blossomDeleted,
            deletedWithRoom = inDeletedRooms.size,
            orphansDeleted = orphans,
        )
        if (!swept.isEmpty) {
            logger.i {
                "Swept ${swept.expired} expired attachment(s) and ${swept.deletedWithRoom} in deleted rooms, " +
                    "stopped seeding ${swept.stoppedSeeding}, deleted ${swept.orphansDeleted} file(s) no row named"
            }
        }
        return swept
    }

    /**
     * Everything [gone] leaves behind, as when a message expires. Each is marked as going first,
     * so its files stop counting as used. Then whatever no other attachment still uses goes: the
     * torrent, the ciphertext, the decrypted file, the same file sent in two chats sharing a path,
     * and a file being written for an attachment not yet recorded left alone ([MediaFileClaims]).
     * Then this device's Blossom copy is deleted, with its key, from the server it was put on.
     *
     * The row goes last, and only once every file of its own is gone and its Blossom copy too.
     * A file that would not delete keeps the row, so the next sweep tries again; a server that
     * refuses keeps it for [BLOSSOM_RETRY_SECONDS] from when the removal began, and then lets go.
     */
    suspend fun remove(gone: List<ChatAttachment>, now: Instant = kotlin.time.Clock.System.now()): Removal {
        var blossomDeleted = 0
        var kept = 0
        for (attachment in gone) {
            attachments.markRemovalStarted(attachment.messageEventId, attachment.position, now)
            val started = attachment.removalStartedAt ?: now
            val filesGone = try {
                deleteOwnFiles(attachment)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logger.w("Could not delete the files of $attachment; trying again later: ${e.message}")
                false
            }

            var blossomGone = true
            if (attachment.isOwn && attachment.blossomUrl != null && attachment.blossomUploadKeyHex != null && deleteBlossom != null) {
                val server = attachment.blossomServer ?: serverOf(attachment.blossomUrl, attachment.ciphertextSha256)
                val deleted = try {
                    deleteBlossom(server, attachment.ciphertextSha256, attachment.blossomUploadKeyHex)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    false
                }
                if (deleted) {
                    blossomDeleted += 1
                } else {
                    blossomGone = (now - started).inWholeSeconds >= BLOSSOM_RETRY_SECONDS
                    if (blossomGone) logger.w("Gave up deleting the Blossom copy of $attachment on $server")
                }
            }

            if (filesGone && blossomGone) {
                attachments.delete(attachment.messageEventId, attachment.position)
            } else {
                kept += 1
            }
        }
        return Removal(blossomDeleted, kept)
    }

    /** The torrent and files [attachment] has that no other attachment, not itself going, uses. Throws when one will not delete. */
    private suspend fun deleteOwnFiles(attachment: ChatAttachment) {
        val id = attachment.messageEventId
        val position = attachment.position
        attachment.infoHash?.let { infoHash ->
            if (attachments.countOthersByInfoHash(infoHash, id, position) == 0) stopTorrent?.invoke(infoHash)
        }
        directory?.let { dir ->
            val ciphertext = "$dir/${attachment.ciphertextSha256}"
            if (attachments.countOthersByCiphertext(attachment.ciphertextSha256, id, position) == 0 && !MediaFileClaims.isClaimed(ciphertext)) {
                deleteFile(ciphertext)
            }
        }
        attachment.localPath?.let { path ->
            if (attachments.countOthersByLocalPath(path, id, position) == 0 && !MediaFileClaims.isClaimed(path)) deleteFile(path)
        }
    }

    /**
     * Files under [directory] that no attachment names, unclaimed and last written over
     * [ORPHAN_AGE_SECONDS] ago: what a send or a fetch that stopped part way, or a crash, left. Only
     * names an attachment's file could have, a hash, are looked at.
     */
    private suspend fun sweepOrphans(now: Instant): Int {
        val list = listFiles ?: return 0
        val dir = directory ?: return 0
        var deleted = 0
        val candidates = runCatching { list(dir) + list("$dir/$PLAINTEXT_DIRECTORY") }.getOrDefault(emptyList())
        for ((path, modifiedMillis) in candidates) {
            val name = path.substringAfterLast('/')
            if (name.length != 64 || !name.all { it in '0'..'9' || it in 'a'..'f' }) continue
            if (now.toEpochMilliseconds() - modifiedMillis < ORPHAN_AGE_SECONDS * 1000) continue
            if (MediaFileClaims.isClaimed(path)) continue
            val named = if (path.startsWith("$dir/$PLAINTEXT_DIRECTORY/")) {
                attachments.countByLocalPath(path) > 0
            } else {
                attachments.countByCiphertext(name) > 0
            }
            if (!named && runCatching { deleteFile(path) }.isSuccess) deleted += 1
        }
        return deleted
    }

    /** Stops the torrent, if any, and deletes its ciphertext, which is all a torrent keeps on disk. */
    private suspend fun stopAndClear(attachment: ChatAttachment) {
        attachment.infoHash?.let { infoHash -> runCatching { stopTorrent?.invoke(infoHash) } }
        directory?.let { dir ->
            val ciphertext = "$dir/${attachment.ciphertextSha256}"
            if (!MediaFileClaims.isClaimed(ciphertext)) runCatching { deleteFile(ciphertext) }
        }
    }

    companion object {
        /** How long a Blossom server that refuses a delete is asked again. */
        const val BLOSSOM_RETRY_SECONDS: Long = 7 * 24 * 3600

        /** How old a file no row names has to be before it goes: older than any send or fetch takes. */
        const val ORPHAN_AGE_SECONDS: Long = 3600

        /** Where decrypted files are kept, under the ciphertext's directory. */
        const val PLAINTEXT_DIRECTORY = "files"

        /**
         * The server a Blossom URL lives on: the URL without its last path segment when that segment
         * is the blob's hash (BUD-01's `<server>/<sha256>`, perhaps with an extension), else its origin.
         */
        internal fun serverOf(blobUrl: String, ciphertextSha256Hex: String): String {
            val path = blobUrl.substringAfter("://").substringAfter('/', "")
            val last = path.substringAfterLast('/')
            return if (last.substringBefore('.').equals(ciphertextSha256Hex, ignoreCase = true)) {
                blobUrl.removeSuffix("/$last")
            } else {
                blobUrl.substringBefore("://") + "://" + blobUrl.substringAfter("://").substringBefore('/')
            }
        }
    }
}
