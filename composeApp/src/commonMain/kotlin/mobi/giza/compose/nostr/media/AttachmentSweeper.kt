package mobi.giza.compose.nostr.media

import co.touchlab.kermit.Logger
import kotlin.time.Instant
import mobi.giza.compose.database.dao.ChatAttachmentDao
import mobi.giza.compose.database.model.ChatAttachment

/**
 * Ends what an attachment leaves behind when its time is up. docs/p2p-media-webtorrent.md, D9 and
 * Phase 7.
 *
 * Two clocks, checked in this order:
 *
 * - **The message expired**: everything goes. The torrent stops and its ciphertext is deleted, the
 *   decrypted file is deleted, a Blossom copy this device put up is deleted with the key that put
 *   it there (the server named in the attachment, never the chat's current setting), and the row
 *   goes. A copy someone else uploaded is theirs to delete.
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
) {
    private val logger = Logger.withTag("AttachmentSweeper")

    data class Swept(val expired: Int = 0, val stoppedSeeding: Int = 0, val blossomDeleted: Int = 0) {
        val isEmpty: Boolean get() = expired == 0 && stoppedSeeding == 0
    }

    suspend fun sweep(now: Instant): Swept {
        var blossomDeleted = 0
        val expired = attachments.getMessageExpired(now)
        expired.forEach { attachment ->
            stopAndClear(attachment)
            attachment.localPath?.let { runCatching { deleteFile(it) } }
            if (attachment.isOwn && attachment.blossomUrl != null && attachment.blossomUploadKeyHex != null && deleteBlossom != null) {
                val server = serverOf(attachment.blossomUrl, attachment.ciphertextSha256)
                if (runCatching { deleteBlossom(server, attachment.ciphertextSha256, attachment.blossomUploadKeyHex) }.getOrDefault(false)) {
                    blossomDeleted += 1
                }
            }
            attachments.delete(attachment.messageEventId, attachment.position)
        }

        val expiredKeys = expired.map { it.messageEventId to it.position }.toSet()
        val stopped = attachments.getSeedingEnded(now).filter { (it.messageEventId to it.position) !in expiredKeys }
        stopped.forEach { attachment ->
            stopAndClear(attachment)
            attachments.stopSeeding(attachment.messageEventId, attachment.position)
        }

        val swept = Swept(expired = expired.size, stoppedSeeding = stopped.size, blossomDeleted = blossomDeleted)
        if (!swept.isEmpty) logger.i { "Swept ${swept.expired} expired attachment(s), stopped seeding ${swept.stoppedSeeding}" }
        return swept
    }

    /** Stops the torrent, if any, and deletes its ciphertext, which is all a torrent keeps on disk. */
    private suspend fun stopAndClear(attachment: ChatAttachment) {
        attachment.infoHash?.let { infoHash -> runCatching { stopTorrent?.invoke(infoHash) } }
        directory?.let { runCatching { deleteFile("$it/${attachment.ciphertextSha256}") } }
    }

    companion object {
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
