package ist.civil.compose.database.repository

import androidx.room3.withWriteTransaction
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.Kind
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import ist.civil.compose.database.CivilistDatabase
import ist.civil.compose.database.model.ChatPreferences
import ist.civil.compose.database.model.GiftWrapPayload
import ist.civil.compose.database.model.MarmotDeviceGroupBlob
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
            database.linkPreviewDispatchRegistry.withSettingsTransition {
                if (!on) {
                    database.linkPreviewDispatchRegistry.runOptOut(userPublicKey) {
                        database.withWriteTransaction {
                            database.chatPreferencesDao().setGenerate(userPublicKey, false)
                            stripAllQueuedLinkPreviewsInTx(userPublicKey)
                            revokeUnfinishedPreviewBroadcastsInTx(userPublicKey)
                        }
                    }
                } else {
                    database.withWriteTransaction {
                        database.chatPreferencesDao().setGenerate(userPublicKey, true)
                    }
                }
            }
        }
    }

    /** The notice was answered: with *Turn off* ([turnOff]) or with *OK*. Either way it is not shown again. */
    suspend fun answerNotice(userPublicKey: HexKey, turnOff: Boolean) {
        withContext(NonCancellable) {
            database.linkPreviewDispatchRegistry.withSettingsTransition {
                if (turnOff) {
                    database.linkPreviewDispatchRegistry.runOptOut(userPublicKey) {
                        database.withWriteTransaction {
                            database.chatPreferencesDao().answerNotice(userPublicKey, true)
                            stripAllQueuedLinkPreviewsInTx(userPublicKey)
                            revokeUnfinishedPreviewBroadcastsInTx(userPublicKey)
                        }
                    }
                } else {
                    database.withWriteTransaction {
                        database.chatPreferencesDao().answerNotice(userPublicKey, false)
                    }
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

    internal suspend fun revokeUnfinishedPreviewBroadcastsInTx(userPublicKey: HexKey) {
        val marmotEventIds = database.marmotInnerEventDao()
            .getPublishedWithUnfinishedBroadcasts(userPublicKey)
            .filter { hasPreviewTag(it.tags) }
            .mapNotNull { it.marmotGroupEventId }
        val sealedPayloadIds = database.giftWrapPayloadDao()
            .getSealedWithUnfinishedBroadcasts(userPublicKey)
            .filter { hasPreviewTag(it.tags) }
            .map { it.id }
        val nip17EventIds = if (sealedPayloadIds.isEmpty()) {
            emptyList()
        } else {
            sealedPayloadIds.chunked(500).flatMap { chunk ->
                database.giftWrapPayloadDao().getWrapNostrEventIdsByPayloadIds(chunk)
            }
        }
        (marmotEventIds + nip17EventIds)
            .distinct()
            .chunked(500)
            .forEach { chunk ->
                database.broadcastNostrEventRequestDao().deleteUnfinishedByNostrEventIds(chunk)
            }
    }

    internal suspend fun lookupStrippedReplacementIdInTx(
        scope: String,
        userPublicKey: HexKey,
        oldId: HexKey,
    ): HexKey? = database.marmotDeviceGroupBlobDao()
        .get(userPublicKey.lowercase(), rekeyBlobName(scope, oldId))
        ?.bytes
        ?.decodeToString()

    private suspend fun recordStrippedReplacementIdInTx(
        scope: String,
        userPublicKey: HexKey,
        oldId: HexKey,
        newId: HexKey,
    ) {
        database.marmotDeviceGroupBlobDao().upsert(
            MarmotDeviceGroupBlob(
                ownerPublicKey = userPublicKey.lowercase(),
                name = rekeyBlobName(scope, oldId),
                bytes = newId.encodeToByteArray(),
            ),
        )
    }

    internal suspend fun stripQueuedGiftWrapPayloadInTx(payload: GiftWrapPayload): GiftWrapPayload? {
        val current = database.giftWrapPayloadDao().getById(payload.id) ?: return null
        if (current.giftWrapSealId != null || !hasPreviewTag(current.tags)) return current
        val strippedTags = stripPreviewTags(current.tags)
        // Always step strictly off the original second before probing so a later identical plain
        // send at `current.createdAt` never computes the same natural rumor id and merges/overwrites.
        var candidateCreatedAt = current.createdAt.epochSeconds - 1L
        var candidateId = strippedRumorId(current.publicKey, candidateCreatedAt, current.kind, strippedTags, current.content)
        while (candidateId == current.id || database.giftWrapPayloadDao().getById(candidateId) != null) {
            candidateCreatedAt -= 1L
            candidateId = strippedRumorId(current.publicKey, candidateCreatedAt, current.kind, strippedTags, current.content)
        }
        val stripped = current.copy(
            id = candidateId,
            createdAt = Instant.fromEpochSeconds(candidateCreatedAt),
            tags = strippedTags,
        )
        database.giftWrapPayloadDao().insert(stripped)
        recordStrippedReplacementIdInTx(SCOPE_NIP17, current.publicKey, current.id, stripped.id)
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
        var candidateCreatedAt = current.createdAt.epochSeconds - 1L
        var candidateId = strippedRumorId(current.publicKey, candidateCreatedAt, current.kind, strippedTags, current.content)
        while (candidateId == current.id || database.marmotInnerEventDao().getById(candidateId) != null) {
            candidateCreatedAt -= 1L
            candidateId = strippedRumorId(current.publicKey, candidateCreatedAt, current.kind, strippedTags, current.content)
        }
        val stripped = current.copy(
            id = candidateId,
            createdAt = Instant.fromEpochSeconds(candidateCreatedAt),
            tags = strippedTags,
        )
        database.marmotInnerEventDao().upsert(stripped)
        recordStrippedReplacementIdInTx(SCOPE_MARMOT, current.publicKey, current.id, stripped.id)
        database.chatMessageDao().rekeyMarmotInnerEventId(oldId = current.id, newId = stripped.id)
        database.marmotInnerEventDao().deleteUnpublishedById(current.id)
        database.chatMessageDao().deleteLinkPreviewByMarmotInnerEventId(stripped.id)
        return stripped
    }

    companion object {
        internal const val SCOPE_NIP17 = "nip17"
        internal const val SCOPE_MARMOT = "marmot"

        private fun rekeyBlobName(scope: String, oldId: HexKey): String =
            "link_preview_rekey:$scope:${oldId.lowercase()}"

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
