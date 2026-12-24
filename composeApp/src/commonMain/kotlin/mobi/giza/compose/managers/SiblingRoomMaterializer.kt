package mobi.giza.compose.managers

import co.touchlab.kermit.Logger
import com.vitorpamplona.marmot.appComponents.DeviceRosterRules
import com.vitorpamplona.marmot.groups.MarmotGroupPolicy
import com.vitorpamplona.marmot.groups.currentGroupState
import com.vitorpamplona.mls.codec.TlsReader
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.mls.group.MlsGroupState
import com.vitorpamplona.mls.group.OwnSenderRatchet
import com.vitorpamplona.mls.group.RetainedEpochSecrets
import com.vitorpamplona.quartz.marmot.mip00KeyPackages.KeyPackageEvent
import com.vitorpamplona.quartz.marmot.mip00KeyPackages.KeyPackageRelayListEvent
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.metadata.MetadataEvent
import com.vitorpamplona.quartz.nip17Dm.settings.DmRelayListEvent
import com.vitorpamplona.quartz.nip65RelayList.AdvertisedRelayListEvent
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.time.Clock
import kotlin.time.Instant
import mobi.giza.compose.database.GENESIS_AT
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.model.ChatRoom
import mobi.giza.compose.database.model.MarmotRetainedEpochSecret
import mobi.giza.compose.database.model.MarmotRouting
import mobi.giza.compose.database.model.MarmotSenderRatchet
import mobi.giza.compose.database.model.NegentropySynchronizeRequest
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.database.model.Participant
import mobi.giza.compose.database.model.Profile
import mobi.giza.compose.database.model.types.SynchronizationFilter
import mobi.giza.compose.extensions.toHex
import mobi.giza.compose.nostr.DmRelayRouting
import mobi.giza.compose.nostr.MemberProfileSync
import mobi.giza.compose.nostr.Relays

/**
 * Materializes a sibling-Welcome-joined current-profile chat room into Giza's ordinary room tables
 * before [RoutedMlsGroupStateStore] finishes persisting it, keeping ordinary rooms out of
 * [mobi.giza.compose.database.model.MarmotDeviceGroupState].
 */
object SiblingRoomMaterializer {
    /**
     * Propagates the Welcome's `created_at` across [RoutedMlsGroupStateStore.save] so delayed
     * Welcome ingestion does not discard valid messages sent between Add and Welcome processing.
     */
    internal class JoinTimestampContext(
        val joinedAt: Instant,
    ) : AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<JoinTimestampContext>
    }

    private val logger = Logger.withTag("SiblingRoomMaterializer")
    private const val SYNTHETIC_ANCHOR_KIND = -1
    private val SYNTHETIC_ANCHOR_PUBKEY = "0".repeat(64)

    internal fun isDeviceGroupMlsState(stateBytes: ByteArray): Boolean = runCatching {
        val state = MlsGroupState.decodeTls(stateBytes)
        DeviceRosterRules.rosterOf(state.groupContext.extensions) != null
    }.getOrDefault(false)

    suspend fun materialize(
        database: GizaDatabase,
        ownerPublicKey: String,
        routingId: String,
        stateBytes: ByteArray,
        joinedAt: Instant? = null,
    ): Boolean {
        val contextJoinedAt = joinedAt ?: coroutineContext[JoinTimestampContext]?.joinedAt
        return database.withMonotonicStateAdvance {
            materializeInCurrentTransaction(
                database = database,
                ownerPublicKey = ownerPublicKey,
                routingId = routingId,
                stateBytes = stateBytes,
                joinedAt = contextJoinedAt,
            ) != null
        }
    }

    internal suspend fun migrateMisfiledOrdinaryRoomInCurrentTransaction(
        database: GizaDatabase,
        ownerPublicKey: String,
        routingId: String,
        stateBytes: ByteArray,
        senderRatchet: ByteArray?,
        retainedEpochs: List<ByteArray>,
        joinedAt: Instant? = GENESIS_AT,
    ): Boolean {
        val normalizedOwner = ownerPublicKey.lowercase()
        val normalizedRoutingId = routingId.lowercase()
        val incomingState = MlsGroupState.decodeTls(stateBytes)
        val incomingGroup = MlsGroup.restore(incomingState, MarmotGroupPolicy)
        if (DeviceRosterRules.rosterOf(incomingGroup.view().extensions) != null) {
            return false
        }
        val currentState = incomingGroup.currentGroupState()
        if (currentState == null || !currentState.isCurrentProfile) {
            logger.w("Refusing misfiled room $normalizedRoutingId: not a current-profile group")
            return false
        }
        val actualRoutingId = incomingGroup.routingId().lowercase()
        if (actualRoutingId != normalizedRoutingId) {
            logger.w("Refusing misfiled room: routing id mismatch ($actualRoutingId vs $normalizedRoutingId)")
            return false
        }
        val roomId = incomingGroup.roomId()
        if (ConfederationFormation.isConfederation(database, roomId)) {
            logger.w("Refusing misfiled room $roomId: confederations have no chat room")
            return false
        }

        val validatedRatchet = senderRatchet?.let { ratchetBytes ->
            val record = requireNotNull(OwnSenderRatchet.decodeTlsOrNull(ratchetBytes)) {
                "Invalid misfiled ordinary sender ratchet for $normalizedRoutingId"
            }
            record to ratchetBytes
        }
        val decodedRetained = retainedEpochs.map { bytes ->
            RetainedEpochSecrets.decodeTls(TlsReader(bytes))
        }

        val existingRouting = database.marmotRoutingDao().findByRoutingId(normalizedRoutingId)
        if (existingRouting != null && !existingRouting.chatRoomId.equals(roomId, ignoreCase = true)) {
            logger.w("Refusing misfiled room $roomId: routing id $normalizedRoutingId already maps to ${existingRouting.chatRoomId}")
            return false
        }

        val existingRoom = database.chatRoomDao().getChatRoomByIdIncludingDeleted(roomId)
        if (existingRoom != null) {
            if (!existingRoom.userPublicKey.equals(normalizedOwner, ignoreCase = true)) {
                logger.w("Refusing misfiled room $roomId: owned by another profile")
                return false
            }
            if (existingRoom.deletedAt != null || existingRoom.leftGroupAt != null) {
                logger.w("Refusing misfiled room $roomId: existing room was left or deleted")
                return false
            }
            val conflictingActiveRouting = database.marmotRoutingDao()
                .findByChatRoomId(roomId)
                .firstOrNull { it.isActive && !it.routingId.equals(normalizedRoutingId, ignoreCase = true) }
            if (conflictingActiveRouting != null) {
                logger.w(
                    "Refusing misfiled room $roomId: active routing id ${conflictingActiveRouting.routingId} conflicts with misfiled $normalizedRoutingId",
                )
                return false
            }
            if (existingRoom.mlsGroupState != null) {
                val existingState = MlsGroupState.decodeTls(existingRoom.mlsGroupState.hexToByteArray())
                val existingRoutingId = MlsGroup.restore(existingState, MarmotGroupPolicy).routingId().lowercase()
                if (existingRoutingId != normalizedRoutingId) {
                    logger.w(
                        "Refusing misfiled room $roomId: active room routing id $existingRoutingId conflicts with misfiled $normalizedRoutingId",
                    )
                    return false
                }
                if (existingState.groupContext.epoch >= incomingState.groupContext.epoch) {
                    if (existingRouting == null) {
                        database.marmotRoutingDao().upsert(
                            MarmotRouting(
                                routingId = normalizedRoutingId,
                                chatRoomId = roomId,
                            ),
                        )
                    }
                    return true
                }
            }
        }

        val materializedRoomId = materializeInCurrentTransaction(
            database = database,
            ownerPublicKey = ownerPublicKey,
            routingId = routingId,
            stateBytes = stateBytes,
            joinedAt = joinedAt,
        ) ?: return false

        validatedRatchet?.let { (record, ratchetBytes) ->
            database.marmotSenderRatchetDao().upsert(
                MarmotSenderRatchet(
                    chatRoomId = materializedRoomId,
                    epoch = record.epoch,
                    leafIndex = record.leafIndex,
                    applicationGeneration = record.applicationGeneration,
                    record = ratchetBytes,
                ),
            )
        }

        if (decodedRetained.isNotEmpty()) {
            val retainedDao = database.marmotRetainedEpochSecretDao()
            retainedDao.deleteForChatRoomId(materializedRoomId)
            decodedRetained.forEach { secret ->
                retainedDao.insert(
                    MarmotRetainedEpochSecret(
                        chatRoomId = materializedRoomId,
                        epoch = secret.epoch,
                        senderDataSecret = secret.senderDataSecret,
                        encryptionSecret = secret.encryptionSecret,
                        leafCount = secret.leafCount,
                        exporterSecret = secret.exporterSecret,
                    ),
                )
            }
        }

        return true
    }

    internal suspend fun materializeInCurrentTransaction(
        database: GizaDatabase,
        ownerPublicKey: String,
        routingId: String,
        stateBytes: ByteArray,
        joinedAt: Instant? = null,
    ): String? {
        val normalizedOwner = ownerPublicKey.lowercase()
        val normalizedRoutingId = routingId.lowercase()
        val mlsState = MlsGroupState.decodeTls(stateBytes)
        val group = MlsGroup.restore(mlsState, MarmotGroupPolicy)
        if (DeviceRosterRules.rosterOf(group.view().extensions) != null) {
            return null
        }
        val currentState = group.currentGroupState()
        if (currentState == null || !currentState.isCurrentProfile) {
            logger.w("Refusing sibling room $normalizedRoutingId: not a current-profile group")
            return null
        }
        val actualRoutingId = group.routingId().lowercase()
        if (actualRoutingId != normalizedRoutingId) {
            logger.w("Refusing sibling room: routing id mismatch ($actualRoutingId vs $normalizedRoutingId)")
            return null
        }
        val roomId = group.roomId()
        if (ConfederationFormation.isConfederation(database, roomId)) {
            logger.w("Refusing sibling room $roomId: confederations have no chat room")
            return null
        }

        val existingRoom = database.chatRoomDao().getChatRoomByIdIncludingDeleted(roomId)
        if (existingRoom != null && !existingRoom.userPublicKey.equals(normalizedOwner, ignoreCase = true)) {
            logger.w("Refusing sibling room $roomId: owned by another profile")
            return null
        }
        coroutineContext[RoutedMlsGroupStateStore.WelcomeMaterializationContext]
            ?.recordBeforeSave(normalizedRoutingId, roomId, existingRoom)

        val now = Clock.System.now()
        val effectiveJoinedAt = (joinedAt ?: coroutineContext[JoinTimestampContext]?.joinedAt)
            ?.let { minOf(it, now) }
            ?: now

        val ownerProfile = database.profileDao().getProfileByPublicKey(normalizedOwner)
        val anchorContent = "giza:placeholder-profile-anchor:$normalizedOwner"
        val anchorEventId = EventHasher.hashId(
            pubKey = SYNTHETIC_ANCHOR_PUBKEY,
            createdAt = GENESIS_AT.epochSeconds,
            kind = SYNTHETIC_ANCHOR_KIND,
            tags = emptyArray(),
            content = anchorContent,
        )

        val relayHint = group.roomRelays().firstOrNull()
        val rawParticipants = Participant.fromMlsGroup(
            mlsGroup = group,
            nostrGroupId = roomId,
            relayHint = relayHint,
        )
        val deduplicatedParticipants = rawParticipants.distinctBy { it.participantPublicKey.lowercase() }
        val profileKeysToSync = linkedSetOf<String>()
        var anchorEnsured = false

        suspend fun ensureSyntheticAnchor() {
            if (anchorEnsured) return
            database.nostrEventDao().insert(
                NostrEvent(
                    id = anchorEventId,
                    pubKey = SYNTHETIC_ANCHOR_PUBKEY,
                    kind = SYNTHETIC_ANCHOR_KIND,
                    tags = emptyArray(),
                    content = anchorContent,
                    sig = "",
                    createdAt = GENESIS_AT,
                ),
            )
            anchorEnsured = true
        }

        if (ownerProfile == null) {
            ensureSyntheticAnchor()
            database.profileDao().insertPlaceholderProfile(
                Profile(
                    displayName = "LOADING...",
                    publicKey = normalizedOwner,
                    createdAt = GENESIS_AT,
                    nostrEventId = anchorEventId,
                ),
            )
        } else if (ownerProfile.createdAt == GENESIS_AT && ownerProfile.nostrEventId != anchorEventId) {
            ensureSyntheticAnchor()
            database.profileDao().reanchorPlaceholderProfile(
                publicKey = ownerProfile.publicKey,
                genesisAt = GENESIS_AT,
                anchorEventId = anchorEventId,
            )
        }

        if (existingRoom == null) {
            database.chatRoomDao().upsert(
                ChatRoom(
                    id = roomId,
                    userPublicKey = normalizedOwner,
                    subject = group.roomName()?.let(MarmotGroupName::bare),
                    description = group.roomDescription(),
                    initialGiftWrapPayloadId = null,
                    createdAt = effectiveJoinedAt,
                    joinedGroupAt = effectiveJoinedAt,
                    mlsGroupState = stateBytes.toHex(),
                ),
            )
        } else if (existingRoom.leftGroupAt != null || existingRoom.deletedAt != null) {
            database.chatRoomDao().upsert(
                existingRoom.copy(
                    subject = group.roomName()?.let(MarmotGroupName::bare),
                    description = group.roomDescription(),
                    joinedGroupAt = effectiveJoinedAt,
                    leftGroupAt = null,
                    deletedAt = null,
                    mlsGroupState = stateBytes.toHex(),
                    updatedAt = now,
                ),
            )
        } else {
            database.chatRoomDao().updateMlsGroupState(roomId, stateBytes.toHex())
        }

        database.marmotRoutingDao().upsert(
            MarmotRouting(
                routingId = normalizedRoutingId,
                chatRoomId = roomId,
            ),
        )

        val currentKeys = deduplicatedParticipants.mapTo(hashSetOf()) { it.participantPublicKey.lowercase() }
        // As for a commit applied: nobody departed gets a peer signal about this room's files.
        mobi.giza.compose.nostr.media.MembershipFence.shared.membersAre(roomId, currentKeys)
        val existingByKey = database.participantDao()
            .findParticipantsByChatRoomId(roomId)
            .groupBy { it.participantPublicKey.lowercase() }

        val participantsToUpsert = mutableListOf<Participant>()
        for ((existingKey, rows) in existingByKey) {
            if (existingKey !in currentKeys) {
                rows.filter { it.deletedAt == null }.forEach { departed ->
                    participantsToUpsert += departed.copy(
                        deletedAt = now,
                        updatedAt = now,
                    )
                }
            }
        }

        for (participant in deduplicatedParticipants) {
            val key = participant.participantPublicKey.lowercase()
            val existingProfile = database.profileDao().getProfileByPublicKey(participant.participantPublicKey)
            if (existingProfile == null || existingProfile.createdAt == GENESIS_AT) {
                if (existingProfile == null) {
                    ensureSyntheticAnchor()
                    database.profileDao().insertPlaceholderProfile(
                        Profile(
                            displayName = "LOADING...",
                            publicKey = participant.participantPublicKey,
                            createdAt = GENESIS_AT,
                            nostrEventId = anchorEventId,
                        ),
                    )
                } else if (existingProfile.nostrEventId != anchorEventId) {
                    ensureSyntheticAnchor()
                    database.profileDao().reanchorPlaceholderProfile(
                        publicKey = existingProfile.publicKey,
                        genesisAt = GENESIS_AT,
                        anchorEventId = anchorEventId,
                    )
                }
                profileKeysToSync += participant.participantPublicKey
            } else if (!key.equals(normalizedOwner, ignoreCase = true)) {
                val candidates = database.nostrEventDao().getNostrEventsByPublicKeyAndKind(
                    publicKey = key,
                    kind = DmRelayListEvent.KIND,
                )
                if (DmRelayRouting.extractVerifiedEvent(candidates, key) == null) {
                    profileKeysToSync += participant.participantPublicKey
                }
            }

            val rowsForKey = existingByKey[key].orEmpty()
            if (rowsForKey.none { it.deletedAt == null }) {
                val reusable = rowsForKey.maxByOrNull { it.updatedAt }
                if (reusable != null) {
                    participantsToUpsert += reusable.copy(
                        deletedAt = null,
                        relayHint = participant.relayHint,
                        joinedEpoch = participant.joinedEpoch,
                        updatedAt = now,
                    )
                } else {
                    participantsToUpsert += participant
                }
            }
        }

        if (participantsToUpsert.isNotEmpty()) {
            database.participantDao().upsert(participantsToUpsert)
        }
        AdminFlags.reconcile(database = database, chatRoomId = roomId, mlsGroup = group)
        GroupKeyStateManager.adopt(database = database, chatRoomId = roomId)

        if (profileKeysToSync.isNotEmpty()) {
            val relayUrls = (Relays.DefaultDMRelayList.map { it.url } + group.roomRelays())
                .distinct()
            profileKeysToSync.forEach { pubkey ->
                val filter = SynchronizationFilter(
                    authors = arrayOf(pubkey),
                    kinds = arrayOf(
                        MetadataEvent.KIND,
                        DmRelayListEvent.KIND,
                        KeyPackageEvent.KIND,
                        AdvertisedRelayListEvent.KIND,
                        KeyPackageRelayListEvent.KIND,
                    ),
                )
                database.negentropySynchronizeRequestDao().insert(
                    relayUrls.map { relayUrl ->
                        NegentropySynchronizeRequest(
                            id = NegentropySynchronizeRequest.computeId(relayUrl, filter),
                            purpose = "synchronization",
                            synchronizationFilter = filter,
                            relayURL = relayUrl,
                            level = 0,
                        )
                    },
                )
            }
            database.synchronizeNostrEventRequestDao().insert(
                MemberProfileSync.profileRequests(profileKeysToSync.toList()),
            )
        }

        return roomId
    }
}
