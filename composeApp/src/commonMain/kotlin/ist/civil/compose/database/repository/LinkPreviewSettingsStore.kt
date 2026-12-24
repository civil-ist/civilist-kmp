package ist.civil.compose.database.repository

import androidx.room3.withWriteTransaction
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.Kind
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import ist.civil.compose.database.CivilistDatabase
import ist.civil.compose.database.model.ChatPreferences
import ist.civil.compose.database.model.GiftWrapPayload
import ist.civil.compose.database.model.MarmotInnerEvent
import ist.civil.compose.nostr.LinkPreviews

/**
 * An identity's link preview setting and its one-time notice. docs/link-previews.md, D7.
 *
 * No row means the defaults: previews on, notice not yet answered. So an identity that upgrades
 * generates previews from the first link it types, the same as a new one.
 */
class LinkPreviewSettingsStore(private val database: CivilistDatabase) {

    fun observe(userPublicKey: HexKey): Flow<ChatPreferences> =
        database.chatPreferencesDao().observe(userPublicKey).map { it ?: ChatPreferences(userPublicKey) }

    suspend fun get(userPublicKey: HexKey): ChatPreferences =
        database.chatPreferencesDao().get(userPublicKey) ?: ChatPreferences(userPublicKey)

    suspend fun setGenerate(userPublicKey: HexKey, on: Boolean) {
        withContext(NonCancellable) {
            database.withWriteTransaction {
                database.chatPreferencesDao().setGenerate(userPublicKey, on)
                if (!on) {
                    stripAllQueuedLinkPreviewsInTx(userPublicKey)
                }
            }
        }
    }

    /** The notice was answered: with *Turn off* ([turnOff]) or with *OK*. Either way it is not shown again. */
    suspend fun answerNotice(userPublicKey: HexKey, turnOff: Boolean) {
        withContext(NonCancellable) {
            database.withWriteTransaction {
                database.chatPreferencesDao().answerNotice(userPublicKey, turnOff)
                if (turnOff) {
                    stripAllQueuedLinkPreviewsInTx(userPublicKey)
                }
            }
        }
    }

    internal suspend fun stripAllQueuedLinkPreviewsInTx(userPublicKey: HexKey) {
        database.giftWrapPayloadDao().getUnsealedByPublicKey(userPublicKey).forEach { payload ->
            if (hasPreviewTag(payload.tags)) {
                stripQueuedGiftWrapPayloadInTx(payload)
            }
        }
        database.marmotInnerEventDao().getUnprocessedByPublicKey(userPublicKey).forEach { inner ->
            if (hasPreviewTag(inner.tags)) {
                stripQueuedMarmotInnerEventInTx(inner)
            }
        }
    }

    internal suspend fun stripQueuedGiftWrapPayloadInTx(payload: GiftWrapPayload): GiftWrapPayload? {
        val current = database.giftWrapPayloadDao().getById(payload.id) ?: return null
        if (current.giftWrapSealId != null || !hasPreviewTag(current.tags)) return current
        val strippedTags = stripPreviewTags(current.tags)
        val newId = strippedRumorId(
            pubKey = current.publicKey,
            createdAt = current.createdAt.epochSeconds,
            kind = current.kind,
            tags = strippedTags,
            content = current.content,
        )
        if (newId == current.id) {
            val updated = current.copy(tags = strippedTags)
            database.giftWrapPayloadDao().upsert(updated)
            database.chatMessageDao().deleteLinkPreviewByGiftWrapPayloadId(current.id)
            return updated
        }
        val existingReplacement = database.giftWrapPayloadDao().getById(newId)
        val stripped = if (existingReplacement != null) {
            if (existingReplacement.giftWrapSealId == null && hasPreviewTag(existingReplacement.tags)) {
                existingReplacement.copy(tags = stripPreviewTags(existingReplacement.tags)).also {
                    database.giftWrapPayloadDao().upsert(it)
                }
            } else {
                existingReplacement
            }
        } else {
            current.copy(id = newId, tags = strippedTags).also {
                database.giftWrapPayloadDao().insert(it)
            }
        }
        database.chatMessageDao().rekeyGiftWrapPayloadId(oldId = current.id, newId = stripped.id)
        database.chatRoomDao().rekeyInitialGiftWrapPayloadId(oldId = current.id, newId = stripped.id)
        database.giftWrapPayloadDao().deleteUnsealedById(current.id)
        database.chatMessageDao().deleteLinkPreviewByGiftWrapPayloadId(stripped.id)
        return stripped
    }

    internal suspend fun stripQueuedMarmotInnerEventInTx(inner: MarmotInnerEvent): MarmotInnerEvent? {
        val current = database.marmotInnerEventDao().getById(inner.id) ?: return null
        if (current.marmotGroupEventId != null || current.deletedAt != null || !hasPreviewTag(current.tags)) {
            return current
        }
        val strippedTags = stripPreviewTags(current.tags)
        val newId = strippedRumorId(
            pubKey = current.publicKey,
            createdAt = current.createdAt.epochSeconds,
            kind = current.kind,
            tags = strippedTags,
            content = current.content,
        )
        if (newId == current.id) {
            val updated = current.copy(tags = strippedTags)
            database.marmotInnerEventDao().upsert(updated)
            database.chatMessageDao().deleteLinkPreviewByMarmotInnerEventId(current.id)
            return updated
        }
        val existingReplacement = database.marmotInnerEventDao().getById(newId)
        val stripped = if (existingReplacement != null) {
            if (existingReplacement.marmotGroupEventId == null &&
                existingReplacement.deletedAt == null &&
                hasPreviewTag(existingReplacement.tags)
            ) {
                existingReplacement.copy(tags = stripPreviewTags(existingReplacement.tags)).also {
                    database.marmotInnerEventDao().upsert(it)
                }
            } else {
                existingReplacement
            }
        } else {
            current.copy(id = newId, tags = strippedTags).also {
                database.marmotInnerEventDao().upsert(it)
            }
        }
        database.chatMessageDao().rekeyMarmotInnerEventId(oldId = current.id, newId = stripped.id)
        database.marmotInnerEventDao().deleteUnpublishedById(current.id)
        database.chatMessageDao().deleteLinkPreviewByMarmotInnerEventId(stripped.id)
        return stripped
    }

    companion object {
        internal fun hasPreviewTag(tags: Array<Array<String>>): Boolean =
            tags.any { it.firstOrNull() == LinkPreviews.TAG }

        internal fun stripPreviewTags(tags: Array<Array<String>>): Array<Array<String>> =
            tags.filterNot { it.firstOrNull() == LinkPreviews.TAG }.toTypedArray()

        internal fun strippedRumorId(
            pubKey: HexKey,
            createdAt: Long,
            kind: Kind,
            tags: Array<Array<String>>,
            content: String,
        ): HexKey = EventHasher.hashId(
            pubKey = pubKey,
            createdAt = createdAt,
            kind = kind,
            tags = tags,
            content = content,
        )
    }
}
