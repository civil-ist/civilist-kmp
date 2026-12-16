package mobi.giza.compose.managers

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip09Deletions.DeletionRequestEvent
import kotlin.time.Instant
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.model.ChatReaction
import mobi.giza.compose.nostr.ChatReactions

/**
 * Inbound persistence for NIP-25 (`kind:7`) reactions and NIP-09 (`kind:5`) retractions
 * across both Marmot MLS rooms and NIP-17 rooms.
 */
object ChatReactionManager {

    /**
     * Records an inbound `kind:7` reaction into [ChatReaction] when valid and not already
     * retracted by an out-of-order `kind:5` deletion from the same author.
     *
     * Returns `true` if a reaction row was stored, `false` if ignored/skipped.
     */
    suspend fun recordInboundReaction(
        database: GizaDatabase,
        chatRoomId: String,
        eventId: HexKey,
        reactorPublicKey: HexKey,
        tags: Array<Array<String>>,
        content: String,
        createdAt: Instant,
        expiresAt: Instant? = null,
    ): Boolean {
        val normalizedEventId = ChatReactions.normalizeHexIdOrNull(eventId) ?: return false
        val normalizedReactor = ChatReactions.normalizeHexIdOrNull(reactorPublicKey) ?: return false
        val targetEventId = ChatReactions.extractTargetEventId(tags) ?: return false
        val normalizedEmoji = ChatReactions.normalizeContentOrNull(content) ?: return false

        // Guard against FK failures if the room is not persisted (e.g. standalone dispatch tests
        // or deliveries arriving before room creation).
        if (database.chatRoomDao().findChatRoomById(chatRoomId) == null) return false

        if (isAlreadyDeleted(database, chatRoomId, normalizedEventId, normalizedReactor)) {
            return false
        }

        database.chatReactionDao().upsert(
            ChatReaction(
                eventId = normalizedEventId,
                chatRoomId = chatRoomId,
                targetEventId = targetEventId,
                reactorPublicKey = normalizedReactor,
                emoji = normalizedEmoji,
                createdAt = createdAt,
                expiresAt = expiresAt,
            )
        )
        return true
    }

    /**
     * Applies an inbound `kind:5` deletion event, deleting only reactions in [chatRoomId]
     * authored by [senderPublicKey] (author-only enforcement).
     */
    suspend fun applyInboundDeletion(
        database: GizaDatabase,
        chatRoomId: String,
        senderPublicKey: HexKey,
        tags: Array<Array<String>>,
    ): Int {
        val normalizedSender = ChatReactions.normalizeHexIdOrNull(senderPublicKey) ?: return 0
        val deletedIds = ChatReactions.extractDeletedEventIds(tags)
        if (deletedIds.isEmpty()) return 0
        return database.chatReactionDao().deleteByEventIdsAndReactor(
            chatRoomId = chatRoomId,
            eventIds = deletedIds.toList(),
            reactorPublicKey = normalizedSender,
        )
    }

    private suspend fun isAlreadyDeleted(
        database: GizaDatabase,
        chatRoomId: String,
        reactionEventId: HexKey,
        reactorPublicKey: HexKey,
    ): Boolean {
        val marmotDeletions = database.marmotInnerEventDao()
            .getByChatRoomAndKinds(chatRoomId, listOf(DeletionRequestEvent.KIND))
        if (
            marmotDeletions.any { deletion ->
                deletion.publicKey.equals(reactorPublicKey, ignoreCase = true) &&
                    reactionEventId in ChatReactions.extractDeletedEventIds(deletion.tags)
            }
        ) {
            return true
        }

        val nip17Deletions = database.giftWrapPayloadDao()
            .getByChatRoomAndKinds(chatRoomId, listOf(DeletionRequestEvent.KIND))
        return nip17Deletions.any { deletion ->
            deletion.publicKey.equals(reactorPublicKey, ignoreCase = true) &&
                reactionEventId in ChatReactions.extractDeletedEventIds(deletion.tags)
        }
    }
}
