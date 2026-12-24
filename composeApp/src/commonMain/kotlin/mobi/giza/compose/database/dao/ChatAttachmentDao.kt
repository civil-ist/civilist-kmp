package mobi.giza.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Upsert
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import mobi.giza.compose.database.model.ChatAttachment

/** Files attached to chat messages. docs/p2p-media-webtorrent.md, Phase 2. */
@Dao
interface ChatAttachmentDao {

    @Query("SELECT * FROM ChatAttachment WHERE chatRoomId = :chatRoomId ORDER BY sentAt ASC, messageEventId ASC, position ASC")
    fun observeByChatRoomId(chatRoomId: String): Flow<List<ChatAttachment>>

    /** Attachments in [state], oldest first: the pending ones are what the runtime fetches (D10). */
    @Query("SELECT * FROM ChatAttachment WHERE state = :state ORDER BY sentAt ASC")
    fun observeByState(state: ChatAttachment.State): Flow<List<ChatAttachment>>

    /** Those that found no source, asked for again: a sender who was offline may be back (D13). */
    @Query("UPDATE ChatAttachment SET state = 'PENDING' WHERE state = 'UNAVAILABLE'")
    suspend fun requeueUnavailable(): Int

    @Query("SELECT * FROM ChatAttachment WHERE messageEventId = :messageEventId ORDER BY position ASC")
    suspend fun getByMessage(messageEventId: HexKey): List<ChatAttachment>

    /** Every attachment a torrent serves: one, normally, but a resend of the same ciphertext shares it. */
    @Query("SELECT * FROM ChatAttachment WHERE infoHash = :infoHash")
    suspend fun getByInfoHash(infoHash: String): List<ChatAttachment>

    /** What this device should still be seeding at [now] (D9). */
    @Query("SELECT * FROM ChatAttachment WHERE infoHash IS NOT NULL AND seedingEndsAt > :now AND (isOwn = 1 OR state = 'AVAILABLE')")
    suspend fun getSeeding(now: Instant): List<ChatAttachment>

    /** Attachments whose seeding has ended, for the sweeper to stop and clear (D9). */
    @Query("SELECT * FROM ChatAttachment WHERE seedingEndsAt IS NOT NULL AND seedingEndsAt <= :now")
    suspend fun getSeedingEnded(now: Instant): List<ChatAttachment>

    /** Attachments whose message has expired: everything of theirs goes (D9). */
    @Query("SELECT * FROM ChatAttachment WHERE messageExpiresAt IS NOT NULL AND messageExpiresAt <= :now")
    suspend fun getMessageExpired(now: Instant): List<ChatAttachment>

    @Query("DELETE FROM ChatAttachment WHERE messageEventId = :messageEventId AND position = :position")
    suspend fun delete(messageEventId: HexKey, position: Int)

    @Upsert
    suspend fun upsert(attachment: ChatAttachment)

    /**
     * Records an arriving attachment unless one is already there: the sender's own row, written
     * when it sent the file, holds its torrent and must not be replaced by the echo of its message.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(attachment: ChatAttachment)

    @Query("UPDATE ChatAttachment SET state = :state, localPath = :localPath WHERE messageEventId = :messageEventId AND position = :position")
    suspend fun setState(messageEventId: HexKey, position: Int, state: ChatAttachment.State, localPath: String?)

    @Query("UPDATE ChatAttachment SET seedingEndsAt = NULL WHERE messageEventId = :messageEventId AND position = :position")
    suspend fun stopSeeding(messageEventId: HexKey, position: Int)

    @Query("DELETE FROM ChatAttachment WHERE messageEventId = :messageEventId")
    suspend fun deleteByMessage(messageEventId: HexKey): Int
}
