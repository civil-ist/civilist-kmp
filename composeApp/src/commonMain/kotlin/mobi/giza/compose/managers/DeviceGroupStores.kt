package mobi.giza.compose.managers

import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupTrust
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupTrustStore
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupWork
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupWorkStore
import com.vitorpamplona.marmot.features.deviceGroup.MarmotDeviceGroupConfig
import com.vitorpamplona.marmot.features.deviceGroup.PrivateKeyPackageStore
import com.vitorpamplona.marmot.features.deviceGroup.PrivateKeyPackages
import com.vitorpamplona.marmot.groups.MlsGroupStateStore
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageBundleStore
import com.vitorpamplona.mls.codec.TlsReader
import com.vitorpamplona.mls.codec.TlsWriter
import com.vitorpamplona.mls.group.MlsGroupState
import com.vitorpamplona.mls.group.OwnSenderRatchet
import com.vitorpamplona.mls.group.RetainedEpochSecrets
import com.vitorpamplona.mls.messages.MlsKeyPackage
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.model.MarmotDeviceGroupBlob
import mobi.giza.compose.database.model.MarmotDeviceGroupRetainedEpoch
import mobi.giza.compose.database.model.MarmotDeviceGroupState

data class PendingLinkWelcome(
    val eventId: String,
    val nostrGroupId: String,
    val minEpoch: Long,
    val relays: List<String>,
    val expiresAt: Long,
    val eventJson: String,
)

data class PendingInboundLinkWelcome(
    val eventId: String,
    val keyPackageRef: String,
    val expiresAt: Long,
    val eventJson: String,
)

data class PendingHistoryDelivery(
    val eventId: String,
    val chatNostrGroupId: String,
    val relays: List<String>,
    val expiresAt: Long,
    val eventJson: String,
)

data class HistoryGroupMeta(
    val epochs: Map<String, Long> = emptyMap(),
    val expiries: Map<String, Long> = emptyMap(),
    val incomplete: Boolean = false,
)

/** Encrypted, room-independent stores for one account's hidden device group. */
class DeviceGroupStores(
    private val database: GizaDatabase,
    ownerPublicKey: String,
    private val active: () -> Boolean = { true },
) {
    private val owner = ownerPublicKey.lowercase()
    val ownerPublicKey: String get() = owner
    private val pendingWelcomeMutex = Mutex()
    private val pendingInboundWelcomeMutex = Mutex()
    private val pendingHistoryDeliveryMutex = Mutex()
    private val historyMetaMutex = Mutex()
    internal var beforeTrustSaveHookForTest: (() -> Unit)? = null
    internal var beforeInboundWelcomeSaveHookForTest: (() -> Unit)? = null
    internal var beforeWorkSaveHookForTest: (() -> Unit)? = null

    private fun checkActive() = check(active()) { "The profile's Marmot engine has been retired" }

    private suspend fun loadBlob(name: String): ByteArray? = database.marmotDeviceGroupBlobDao().get(owner, name)?.bytes

    private suspend fun saveBlob(name: String, bytes: ByteArray) {
        checkActive()
        database.withMonotonicStateAdvance {
            database.marmotDeviceGroupBlobDao().upsert(MarmotDeviceGroupBlob(owner, name, bytes))
        }
    }

    val mls = object : MlsGroupStateStore {
        override suspend fun save(nostrGroupId: String, state: ByteArray) {
            checkActive()
            val groupId = nostrGroupId.lowercase()
            database.withMonotonicStateAdvance {
                val dao = database.marmotDeviceGroupStateDao()
                dao.insertIfAbsent(MarmotDeviceGroupState(owner, groupId))
                dao.updateState(owner, groupId, state)
            }
        }

        override suspend fun load(nostrGroupId: String): ByteArray? =
            database.marmotDeviceGroupStateDao().get(owner, nostrGroupId.lowercase())?.state

        override suspend fun delete(nostrGroupId: String) {
            checkActive()
            val groupId = nostrGroupId.lowercase()
            database.withMonotonicStateAdvance(requireVerifiedScrubBeforeFinalize = true) {
                database.marmotDeviceGroupBlobDao().deleteIgnoringOwnerCase(owner, retainedEpochsBlobName(groupId))
                database.marmotDeviceGroupRetainedEpochDao().deleteIgnoringCase(owner, groupId)
                database.marmotDeviceGroupStateDao().deleteIgnoringCase(owner, groupId)
            }
        }

        override suspend fun listGroups(): List<String> = database.marmotDeviceGroupStateDao().listGroups(owner)

        override suspend fun saveRetainedEpochs(nostrGroupId: String, retainedSecrets: List<ByteArray>) {
            checkActive()
            val groupId = nostrGroupId.lowercase()
            val blobName = retainedEpochsBlobName(groupId)
            val encoded = if (retainedSecrets.isEmpty()) null else encodeRetainedEpochs(retainedSecrets)
            database.withMonotonicStateAdvance(
                requireVerifiedScrubBeforeFinalize = true,
                allowDeferredScrubInOuterTx = true,
            ) {
                val blobDao = database.marmotDeviceGroupBlobDao()
                if (encoded == null) {
                    blobDao.deleteIgnoringOwnerCase(owner, blobName)
                } else {
                    blobDao.upsert(MarmotDeviceGroupBlob(owner, blobName, encoded))
                }
                database.marmotDeviceGroupRetainedEpochDao().deleteIgnoringCase(owner, groupId)
            }
        }

        override suspend fun loadRetainedEpochs(nostrGroupId: String): List<ByteArray> {
            val groupId = nostrGroupId.lowercase()
            loadBlob(retainedEpochsBlobName(groupId))?.let { return decodeRetainedEpochs(it) }
            return database.marmotDeviceGroupRetainedEpochDao().get(owner, groupId).map { it.record }
        }

        override suspend fun saveSenderRatchet(nostrGroupId: String, state: ByteArray): Boolean {
            checkActive()
            if (OwnSenderRatchet.decodeTlsOrNull(state) == null) return false
            val groupId = nostrGroupId.lowercase()
            database.withMonotonicStateAdvance {
                val dao = database.marmotDeviceGroupStateDao()
                dao.insertIfAbsent(MarmotDeviceGroupState(owner, groupId))
                dao.updateSenderRatchet(owner, groupId, state)
            }
            return true
        }

        override suspend fun loadSenderRatchet(nostrGroupId: String): ByteArray? =
            database.marmotDeviceGroupStateDao().get(owner, nostrGroupId.lowercase())?.senderRatchet

        override suspend fun saveConvergenceWindow(nostrGroupId: String, window: ByteArray): Boolean {
            checkActive()
            if (runCatching { validateConvergenceWindow(window) }.isFailure) return false
            val groupId = nostrGroupId.lowercase()
            database.withMonotonicStateAdvance {
                val dao = database.marmotDeviceGroupStateDao()
                dao.insertIfAbsent(MarmotDeviceGroupState(owner, groupId))
                dao.updateConvergenceWindow(owner, groupId, window)
            }
            return true
        }

        override suspend fun loadConvergenceWindow(nostrGroupId: String): ByteArray? =
            database.marmotDeviceGroupStateDao().get(owner, nostrGroupId.lowercase())?.convergenceWindow
    }

    val trust = object : DeviceGroupTrustStore {
        override suspend fun load(): DeviceGroupTrust? = loadBlob(TRUST)?.let { DeviceGroupTrust.decode(it) }

        override suspend fun save(trust: DeviceGroupTrust) {
            beforeTrustSaveHookForTest?.invoke()
            saveBlob(TRUST, trust.encode())
        }
    }

    val privateKeyPackages = object : PrivateKeyPackageStore {
        override suspend fun load(): PrivateKeyPackages? = loadBlob(PRIVATE_KEY_PACKAGES)?.let { PrivateKeyPackages.decode(it) }

        override suspend fun save(keyPackages: PrivateKeyPackages) = saveBlob(PRIVATE_KEY_PACKAGES, keyPackages.encode())
    }

    val keyPackageRotation = object : KeyPackageBundleStore {
        override suspend fun save(snapshot: ByteArray) = saveBlob(KEY_PACKAGE_ROTATION, snapshot)

        override suspend fun load(): ByteArray? = loadBlob(KEY_PACKAGE_ROTATION)

        override suspend fun delete() {
            checkActive()
            database.withMonotonicStateAdvance(requireVerifiedScrubBeforeFinalize = true) {
                database.marmotDeviceGroupBlobDao().deleteIgnoringOwnerCase(owner, KEY_PACKAGE_ROTATION)
            }
        }
    }

    val work = object : DeviceGroupWorkStore {
        override suspend fun load(): DeviceGroupWork? = loadBlob(DEVICE_GROUP_WORK)?.let { DeviceGroupWork.decode(it) }

        override suspend fun save(work: DeviceGroupWork) {
            beforeWorkSaveHookForTest?.invoke()
            saveBlob(DEVICE_GROUP_WORK, work.encode())
        }
    }

    suspend fun loadPendingHistoryDeliveries(): List<PendingHistoryDelivery> =
        loadBlob(PENDING_HISTORY_DELIVERIES)?.let(::decodePendingHistoryDeliveries).orEmpty()

    suspend fun savePendingHistoryDeliveries(deliveries: List<PendingHistoryDelivery>) {
        if (deliveries.isEmpty()) return
        checkActive()
        pendingHistoryDeliveryMutex.withLock {
            checkActive()
            val normalized = deliveries.map {
                it.copy(
                    eventId = it.eventId.lowercase(),
                    chatNostrGroupId = it.chatNostrGroupId.lowercase(),
                )
            }
            val incomingIds = normalized.mapTo(HashSet()) { it.eventId }
            val merged = (
                loadPendingHistoryDeliveries().filterNot { it.eventId in incomingIds } + normalized
                ).takeLast(MAX_PENDING_HISTORY_DELIVERIES)
            saveBlob(PENDING_HISTORY_DELIVERIES, encodePendingHistoryDeliveries(merged))
        }
    }

    suspend fun removePendingHistoryDelivery(eventId: String) {
        checkActive()
        val target = eventId.lowercase()
        pendingHistoryDeliveryMutex.withLock {
            checkActive()
            val current = loadPendingHistoryDeliveries()
            val remaining = current.filterNot { it.eventId == target }
            if (remaining.size == current.size) return
            database.withMonotonicStateAdvance(requireVerifiedScrubBeforeFinalize = true) {
                val blobDao = database.marmotDeviceGroupBlobDao()
                if (remaining.isEmpty()) {
                    blobDao.deleteIgnoringOwnerCase(owner, PENDING_HISTORY_DELIVERIES)
                } else {
                    blobDao.upsert(
                        MarmotDeviceGroupBlob(
                            owner,
                            PENDING_HISTORY_DELIVERIES,
                            encodePendingHistoryDeliveries(remaining),
                        ),
                    )
                }
            }
        }
    }

    suspend fun loadHistoryGroupMeta(nostrGroupId: String): HistoryGroupMeta =
        loadBlob(historyMetaBlobName(nostrGroupId))?.let(::decodeHistoryGroupMeta) ?: HistoryGroupMeta()

    suspend fun loadIncompleteHistoryGroups(): Set<String> {
        val blobs = database.marmotDeviceGroupBlobDao().getByNameRange(owner, HISTORY_META_PREFIX, HISTORY_META_PREFIX_END)
        val result = linkedSetOf<String>()
        for (blob in blobs) {
            val groupId = blob.name.removePrefix(HISTORY_META_PREFIX).lowercase()
            if (groupId.isEmpty()) continue
            if (decodeHistoryGroupMeta(blob.bytes).incomplete) {
                result += groupId
            }
        }
        return result
    }

    suspend fun recordHistoryEventMeta(
        nostrGroupId: String,
        eventId: String,
        epoch: Long? = null,
        expiresAt: Long? = null,
    ) {
        if (epoch == null && expiresAt == null) return
        checkActive()
        val normalizedGroupId = nostrGroupId.lowercase()
        val normalizedEventId = eventId.lowercase()
        historyMetaMutex.withLock {
            checkActive()
            val current = loadHistoryGroupMeta(normalizedGroupId)
            val nextEpochs = if (epoch != null) {
                val updated = LinkedHashMap(current.epochs)
                updated.remove(normalizedEventId)
                updated[normalizedEventId] = epoch
                trimBoundedMap(updated, MAX_HISTORY_META_ENTRIES)
            } else {
                current.epochs
            }
            val nextExpiries = if (expiresAt != null) {
                val updated = LinkedHashMap(current.expiries)
                updated.remove(normalizedEventId)
                updated[normalizedEventId] = expiresAt
                trimBoundedMap(updated, MAX_HISTORY_META_ENTRIES)
            } else {
                current.expiries
            }
            if (nextEpochs == current.epochs && nextExpiries == current.expiries) return
            val encoded = encodeHistoryGroupMeta(current.copy(epochs = nextEpochs, expiries = nextExpiries))
            // Directly upsert through EncryptedMarmotDeviceGroupBlobDao (AEAD-encrypted) so
            // live room transactions that already hold a monotonic state-epoch advance do not nest.
            database.marmotDeviceGroupBlobDao().upsert(
                MarmotDeviceGroupBlob(owner, historyMetaBlobName(normalizedGroupId), encoded),
            )
        }
    }

    suspend fun markHistoryIncomplete(nostrGroupId: String, incomplete: Boolean) {
        checkActive()
        val normalizedGroupId = nostrGroupId.lowercase()
        historyMetaMutex.withLock {
            checkActive()
            val current = loadHistoryGroupMeta(normalizedGroupId)
            if (current.incomplete == incomplete) return
            val encoded = encodeHistoryGroupMeta(current.copy(incomplete = incomplete))
            database.marmotDeviceGroupBlobDao().upsert(
                MarmotDeviceGroupBlob(owner, historyMetaBlobName(normalizedGroupId), encoded),
            )
        }
    }

    suspend fun removeHistoryEventMeta(nostrGroupId: String, eventIds: Set<String>) {
        if (eventIds.isEmpty()) return
        checkActive()
        val normalizedGroupId = nostrGroupId.lowercase()
        val normalizedIds = eventIds.mapTo(HashSet()) { it.lowercase() }
        historyMetaMutex.withLock {
            checkActive()
            val current = loadHistoryGroupMeta(normalizedGroupId)
            val nextEpochs = current.epochs.filterKeys { it !in normalizedIds }
            val nextExpiries = current.expiries.filterKeys { it !in normalizedIds }
            if (nextEpochs.size == current.epochs.size && nextExpiries.size == current.expiries.size) return
            val blobName = historyMetaBlobName(normalizedGroupId)
            if (nextEpochs.isEmpty() && nextExpiries.isEmpty() && !current.incomplete) {
                database.marmotDeviceGroupBlobDao().delete(owner, blobName)
            } else {
                val encoded = encodeHistoryGroupMeta(current.copy(epochs = nextEpochs, expiries = nextExpiries))
                database.marmotDeviceGroupBlobDao().upsert(MarmotDeviceGroupBlob(owner, blobName, encoded))
            }
        }
    }

    suspend fun deleteHistoryGroupMeta(nostrGroupId: String) {
        checkActive()
        val normalizedGroupId = nostrGroupId.lowercase()
        historyMetaMutex.withLock {
            checkActive()
            database.marmotDeviceGroupBlobDao().delete(owner, historyMetaBlobName(normalizedGroupId))
        }
    }

    suspend fun clearWorkAndHistory() {
        checkActive()
        pendingHistoryDeliveryMutex.withLock {
            historyMetaMutex.withLock {
                checkActive()
                val historyBlobs = database.marmotDeviceGroupBlobDao()
                    .getByNameRange(owner, HISTORY_META_PREFIX, HISTORY_META_PREFIX_END)
                val hasWork = loadBlob(DEVICE_GROUP_WORK) != null
                val hasPending = loadBlob(PENDING_HISTORY_DELIVERIES) != null
                if (!hasWork && !hasPending && historyBlobs.isEmpty()) return
                database.withMonotonicStateAdvance(requireVerifiedScrubBeforeFinalize = true) {
                    val blobDao = database.marmotDeviceGroupBlobDao()
                    blobDao.deleteIgnoringOwnerCase(owner, DEVICE_GROUP_WORK)
                    blobDao.deleteIgnoringOwnerCase(owner, PENDING_HISTORY_DELIVERIES)
                    historyBlobs.forEach { blob ->
                        blobDao.deleteIgnoringOwnerCase(owner, blob.name)
                    }
                }
            }
        }
    }

    suspend fun loadPendingLinkWelcomes(): List<PendingLinkWelcome> =
        loadBlob(PENDING_LINK_WELCOMES)?.let(::decodePendingLinkWelcomes).orEmpty()

    suspend fun savePendingLinkWelcome(welcome: PendingLinkWelcome) {
        checkActive()
        val normalized = welcome.copy(nostrGroupId = welcome.nostrGroupId.lowercase())
        pendingWelcomeMutex.withLock {
            checkActive()
            val updated = loadPendingLinkWelcomes().filterNot { it.eventId == normalized.eventId } + normalized
            saveBlob(PENDING_LINK_WELCOMES, encodePendingLinkWelcomes(updated))
        }
    }

    suspend fun removePendingLinkWelcome(eventId: String) {
        checkActive()
        pendingWelcomeMutex.withLock {
            checkActive()
            val current = loadPendingLinkWelcomes()
            val remaining = current.filterNot { it.eventId == eventId }
            if (remaining.size == current.size) return
            database.withMonotonicStateAdvance(requireVerifiedScrubBeforeFinalize = true) {
                val blobDao = database.marmotDeviceGroupBlobDao()
                if (remaining.isEmpty()) {
                    blobDao.deleteIgnoringOwnerCase(owner, PENDING_LINK_WELCOMES)
                } else {
                    blobDao.upsert(
                        MarmotDeviceGroupBlob(owner, PENDING_LINK_WELCOMES, encodePendingLinkWelcomes(remaining)),
                    )
                }
            }
        }
    }

    suspend fun loadPendingInboundLinkWelcomes(): List<PendingInboundLinkWelcome> =
        loadBlob(PENDING_INBOUND_LINK_WELCOMES)?.let(::decodePendingInboundLinkWelcomes).orEmpty()

    suspend fun savePendingInboundLinkWelcome(welcome: PendingInboundLinkWelcome) {
        checkActive()
        val normalized = welcome.copy(
            eventId = welcome.eventId.lowercase(),
            keyPackageRef = welcome.keyPackageRef.lowercase(),
        )
        pendingInboundWelcomeMutex.withLock {
            checkActive()
            val updated = (
                loadPendingInboundLinkWelcomes()
                    .filter { it.keyPackageRef == normalized.keyPackageRef && it.eventId != normalized.eventId } +
                    normalized
                ).takeLast(MAX_PENDING_INBOUND_LINK_WELCOMES)
            beforeInboundWelcomeSaveHookForTest?.invoke()
            saveBlob(PENDING_INBOUND_LINK_WELCOMES, encodePendingInboundLinkWelcomes(updated))
        }
    }

    suspend fun removePendingInboundLinkWelcome(eventId: String) {
        checkActive()
        val target = eventId.lowercase()
        pendingInboundWelcomeMutex.withLock {
            checkActive()
            val current = loadPendingInboundLinkWelcomes()
            val remaining = current.filterNot { it.eventId == target }
            if (remaining.size == current.size) return
            database.withMonotonicStateAdvance(requireVerifiedScrubBeforeFinalize = true) {
                val blobDao = database.marmotDeviceGroupBlobDao()
                if (remaining.isEmpty()) {
                    blobDao.deleteIgnoringOwnerCase(owner, PENDING_INBOUND_LINK_WELCOMES)
                } else {
                    blobDao.upsert(
                        MarmotDeviceGroupBlob(owner, PENDING_INBOUND_LINK_WELCOMES, encodePendingInboundLinkWelcomes(remaining)),
                    )
                }
            }
        }
    }

    suspend fun clearPendingInboundLinkWelcomes() {
        checkActive()
        pendingInboundWelcomeMutex.withLock {
            checkActive()
            if (loadBlob(PENDING_INBOUND_LINK_WELCOMES) == null) return
            database.withMonotonicStateAdvance(requireVerifiedScrubBeforeFinalize = true) {
                database.marmotDeviceGroupBlobDao().deleteIgnoringOwnerCase(owner, PENDING_INBOUND_LINK_WELCOMES)
            }
        }
    }

    /** Decode every recovery record before startup can replace it with fresh state. */
    suspend fun preflightRecovery(allowCanonicalizationWrite: Boolean = true) {
        val blobDao = database.marmotDeviceGroupBlobDao()
        val legacyKnownBlobs = mutableListOf<MarmotDeviceGroupBlob>()
        val knownValidators: List<Pair<String, (ByteArray) -> Unit>> = listOf(
            KEY_PACKAGE_ROTATION to ::validateRotationSnapshot,
            PENDING_LINK_WELCOMES to { decodePendingLinkWelcomes(it) },
            PENDING_INBOUND_LINK_WELCOMES to { decodePendingInboundLinkWelcomes(it) },
            PENDING_HISTORY_DELIVERIES to { decodePendingHistoryDeliveries(it) },
            DEVICE_GROUP_WORK to { DeviceGroupWork.decode(it) },
            TRUST to { DeviceGroupTrust.decode(it) },
            PRIVATE_KEY_PACKAGES to { PrivateKeyPackages.decode(it) },
        )
        for ((name, validator) in knownValidators) {
            val blob = blobDao.get(owner, name) ?: continue
            validator(blob.bytes)
            if (blob.ownerPublicKey != owner) {
                legacyKnownBlobs += blob
            }
        }

        val historyMetaBlobs = blobDao.getByNameRange(owner, HISTORY_META_PREFIX, HISTORY_META_PREFIX_END)
        val seenHistoryMetaGroups = hashSetOf<String>()
        val nonCanonicalHistoryMetaBlobs = mutableListOf<MarmotDeviceGroupBlob>()
        for (blob in historyMetaBlobs) {
            val suffix = blob.name.removePrefix(HISTORY_META_PREFIX)
            require(suffix.isNotEmpty()) { "Missing group id in history metadata blob name" }
            val normalizedGroupId = suffix.lowercase()
            check(seenHistoryMetaGroups.add(normalizedGroupId)) {
                "Duplicate case-variant history metadata blobs for $normalizedGroupId"
            }
            decodeHistoryGroupMeta(blob.bytes)
            if (blob.ownerPublicKey != owner || suffix != normalizedGroupId) {
                nonCanonicalHistoryMetaBlobs += blob
            }
        }

        val retainedBlobs = blobDao.getByNameRange(owner, RETAINED_EPOCHS_PREFIX, RETAINED_EPOCHS_PREFIX_END)
        val seenRetainedBlobGroups = hashSetOf<String>()
        val nonCanonicalRetainedBlobs = mutableListOf<MarmotDeviceGroupBlob>()
        for (blob in retainedBlobs) {
            val suffix = blob.name.removePrefix(RETAINED_EPOCHS_PREFIX)
            require(suffix.isNotEmpty()) { "Missing group id in retained epochs blob name" }
            val normalizedGroupId = suffix.lowercase()
            check(seenRetainedBlobGroups.add(normalizedGroupId)) {
                "Duplicate case-variant retained epochs blobs for $normalizedGroupId"
            }
            decodeRetainedEpochs(blob.bytes)
            if (blob.ownerPublicKey != owner || suffix != normalizedGroupId) {
                nonCanonicalRetainedBlobs += blob
            }
        }

        val stateDao = database.marmotDeviceGroupStateDao()
        val seenStateGroups = hashSetOf<String>()
        val nonCanonicalStates = mutableListOf<MarmotDeviceGroupState>()
        for (row in stateDao.getByOwner(owner)) {
            val normalizedGroupId = row.nostrGroupId.lowercase()
            check(seenStateGroups.add(normalizedGroupId)) {
                "Duplicate case-variant device-group state rows for $normalizedGroupId"
            }
            row.state?.let { MlsGroupState.decodeTls(it) }
            row.senderRatchet?.let {
                requireNotNull(OwnSenderRatchet.decodeTlsOrNull(it)) {
                    "Invalid device-group sender ratchet for $normalizedGroupId"
                }
            }
            row.convergenceWindow?.let { validateConvergenceWindow(it) }
            if (row.ownerPublicKey != owner || row.nostrGroupId != normalizedGroupId) {
                nonCanonicalStates += row
            }
        }

        val retainedDao = database.marmotDeviceGroupRetainedEpochDao()
        val seenLegacyKeys = hashSetOf<Pair<String, Long>>()
        val allLegacyRetainedByGroup = linkedMapOf<String, MutableList<MarmotDeviceGroupRetainedEpoch>>()
        val groupsNeedingLegacyCanonicalization = hashSetOf<String>()
        for (retained in retainedDao.getByOwner(owner)) {
            val normalizedGroupId = retained.nostrGroupId.lowercase()
            check(seenLegacyKeys.add(normalizedGroupId to retained.epoch)) {
                "Duplicate case-variant device-group retained epoch ${retained.epoch} for $normalizedGroupId"
            }
            require(normalizedGroupId !in seenRetainedBlobGroups) {
                "Dual retained-epoch storage conflict for $normalizedGroupId"
            }
            val reader = TlsReader(retained.record)
            val decoded = RetainedEpochSecrets.decodeTls(reader)
            require(!reader.hasRemaining) {
                "Trailing data in device-group retained epoch ${retained.epoch} for $normalizedGroupId"
            }
            require(decoded.epoch == retained.epoch) {
                "Retained epoch mismatch for $normalizedGroupId: row=${retained.epoch} decoded=${decoded.epoch}"
            }
            allLegacyRetainedByGroup.getOrPut(normalizedGroupId) { mutableListOf() }.add(retained)
            if (retained.ownerPublicKey != owner || retained.nostrGroupId != normalizedGroupId) {
                groupsNeedingLegacyCanonicalization += normalizedGroupId
            }
        }

        if (
            allowCanonicalizationWrite && (
                legacyKnownBlobs.isNotEmpty() ||
                nonCanonicalHistoryMetaBlobs.isNotEmpty() ||
                nonCanonicalRetainedBlobs.isNotEmpty() ||
                nonCanonicalStates.isNotEmpty() ||
                groupsNeedingLegacyCanonicalization.isNotEmpty()
            )
        ) {
            checkActive()
            database.withMonotonicStateAdvance(requireVerifiedScrubBeforeFinalize = true) {
                legacyKnownBlobs.forEach { blob ->
                    blobDao.upsert(blob.copy(ownerPublicKey = owner))
                }
                nonCanonicalHistoryMetaBlobs.forEach { blob ->
                    val canonicalName = historyMetaBlobName(blob.name.removePrefix(HISTORY_META_PREFIX))
                    if (blob.name != canonicalName) {
                        blobDao.deleteIgnoringOwnerCase(owner, blob.name)
                    }
                    blobDao.upsert(MarmotDeviceGroupBlob(owner, canonicalName, blob.bytes))
                }
                nonCanonicalRetainedBlobs.forEach { blob ->
                    val canonicalName = retainedEpochsBlobName(blob.name.removePrefix(RETAINED_EPOCHS_PREFIX))
                    if (blob.name != canonicalName) {
                        blobDao.deleteIgnoringOwnerCase(owner, blob.name)
                    }
                    blobDao.upsert(MarmotDeviceGroupBlob(owner, canonicalName, blob.bytes))
                }
                nonCanonicalStates.forEach { row ->
                    stateDao.upsert(row.copy(ownerPublicKey = owner, nostrGroupId = row.nostrGroupId.lowercase()))
                }
                groupsNeedingLegacyCanonicalization.forEach { normalizedGroupId ->
                    retainedDao.deleteIgnoringCase(owner, normalizedGroupId)
                    allLegacyRetainedByGroup.getValue(normalizedGroupId).forEach { row ->
                        retainedDao.upsert(row.copy(ownerPublicKey = owner, nostrGroupId = normalizedGroupId))
                    }
                }
            }
        }
    }

    fun config(relays: List<String>, relayProvider: (suspend () -> List<String>)? = null) = MarmotDeviceGroupConfig(
        trustStore = trust,
        privateKeyPackageStore = privateKeyPackages,
        relays = relays,
        relayProvider = relayProvider,
        workStore = work,
    )

    companion object {
        private const val TRUST = "trust"
        private const val PRIVATE_KEY_PACKAGES = "private_key_packages"
        private const val KEY_PACKAGE_ROTATION = "key_package_rotation"
        private const val DEVICE_GROUP_WORK = "device_group_work"
        private const val PENDING_LINK_WELCOMES = "pending_link_welcomes"
        private const val PENDING_INBOUND_LINK_WELCOMES = "pending_inbound_link_welcomes"
        private const val PENDING_HISTORY_DELIVERIES = "pending_history_deliveries"
        private const val RETAINED_EPOCHS_PREFIX = "retained_epochs:"
        private const val RETAINED_EPOCHS_PREFIX_END = "retained_epochs;"
        private const val HISTORY_META_PREFIX = "history_meta:"
        private const val HISTORY_META_PREFIX_END = "history_meta;"
        private const val ROTATION_SNAPSHOT_VERSION = 5
        private const val PENDING_WELCOMES_VERSION = 1
        private const val PENDING_INBOUND_LINK_WELCOMES_VERSION = 1
        private const val PENDING_HISTORY_DELIVERIES_VERSION = 1
        private const val HISTORY_META_VERSION = 1
        private const val MAX_PENDING_INBOUND_LINK_WELCOMES = 8
        private const val MAX_PENDING_HISTORY_DELIVERIES = 256
        private const val MAX_HISTORY_META_ENTRIES = 16_384
        private const val RETAINED_EPOCHS_VERSION = 1
        private const val MAX_SNAPSHOT_ITEMS = 4096
        private const val MAX_RETAINED_EPOCHS = 64
        internal const val MAX_SNAPSHOT_BYTES = 4 * 1024 * 1024

        private fun retainedEpochsBlobName(groupId: String): String = "$RETAINED_EPOCHS_PREFIX${groupId.lowercase()}"

        private fun historyMetaBlobName(groupId: String): String = "$HISTORY_META_PREFIX${groupId.lowercase()}"

        private fun trimBoundedMap(map: LinkedHashMap<String, Long>, maxSize: Int): Map<String, Long> {
            while (map.size > maxSize) {
                val oldest = map.keys.firstOrNull() ?: break
                map.remove(oldest)
            }
            return map
        }

        private fun encodePendingHistoryDeliveries(entries: List<PendingHistoryDelivery>): ByteArray {
            require(entries.size <= MAX_PENDING_HISTORY_DELIVERIES) {
                "Too many pending history deliveries: ${entries.size}"
            }
            val writer = TlsWriter()
            writer.putUint16(PENDING_HISTORY_DELIVERIES_VERSION)
            writer.putUint32(entries.size.toLong())
            entries.forEach { entry ->
                writer.putOpaque2(entry.eventId.lowercase().encodeToByteArray())
                writer.putOpaque2(entry.chatNostrGroupId.lowercase().encodeToByteArray())
                require(entry.relays.size <= MAX_SNAPSHOT_ITEMS) { "Too many history delivery relays: ${entry.relays.size}" }
                writer.putUint32(entry.relays.size.toLong())
                entry.relays.forEach { relay -> writer.putOpaque2(relay.encodeToByteArray()) }
                writer.putUint64(entry.expiresAt)
                writer.putOpaque4(entry.eventJson.encodeToByteArray())
            }
            return writer.toByteArray().also {
                require(it.size <= MAX_SNAPSHOT_BYTES) {
                    "Pending history deliveries snapshot exceeds maximum size: ${it.size}"
                }
            }
        }

        private fun decodePendingHistoryDeliveries(bytes: ByteArray): List<PendingHistoryDelivery> {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) {
                "Pending history deliveries snapshot exceeds maximum size: ${bytes.size}"
            }
            val reader = TlsReader(bytes)
            require(reader.readUint16() == PENDING_HISTORY_DELIVERIES_VERSION) {
                "Unsupported pending history deliveries snapshot"
            }
            val count = reader.readUint32().toInt()
            require(count in 0..MAX_PENDING_HISTORY_DELIVERIES) {
                "Invalid pending history deliveries count: $count"
            }
            val entries = List(count) {
                val eventId = reader.readOpaque2().decodeToString().lowercase()
                val chatNostrGroupId = reader.readOpaque2().decodeToString().lowercase()
                val relayCount = reader.readUint32().toInt()
                require(relayCount in 0..MAX_SNAPSHOT_ITEMS) { "Invalid history delivery relay count: $relayCount" }
                val relays = List(relayCount) { reader.readOpaque2().decodeToString() }
                val expiresAt = reader.readUint64()
                val eventJson = reader.readOpaque4().decodeToString()
                require(Event.fromJson(eventJson) is GroupEvent) {
                    "Pending history delivery is not a GroupEvent"
                }
                PendingHistoryDelivery(
                    eventId = eventId,
                    chatNostrGroupId = chatNostrGroupId,
                    relays = relays,
                    expiresAt = expiresAt,
                    eventJson = eventJson,
                )
            }
            require(!reader.hasRemaining) { "Trailing data in pending history deliveries snapshot" }
            return entries
        }

        private fun encodeHistoryGroupMeta(meta: HistoryGroupMeta): ByteArray {
            require(meta.epochs.size <= MAX_HISTORY_META_ENTRIES) { "Too many history epoch entries: ${meta.epochs.size}" }
            require(meta.expiries.size <= MAX_HISTORY_META_ENTRIES) { "Too many history expiry entries: ${meta.expiries.size}" }
            val writer = TlsWriter()
            writer.putUint16(HISTORY_META_VERSION)
            writer.putUint8(if (meta.incomplete) 1 else 0)
            writer.putUint32(meta.epochs.size.toLong())
            meta.epochs.forEach { (id, epoch) ->
                writer.putOpaque2(id.lowercase().encodeToByteArray())
                writer.putUint64(epoch)
            }
            writer.putUint32(meta.expiries.size.toLong())
            meta.expiries.forEach { (id, expiresAt) ->
                writer.putOpaque2(id.lowercase().encodeToByteArray())
                writer.putUint64(expiresAt)
            }
            return writer.toByteArray().also {
                require(it.size <= MAX_SNAPSHOT_BYTES) {
                    "History metadata snapshot exceeds maximum size: ${it.size}"
                }
            }
        }

        private fun decodeHistoryGroupMeta(bytes: ByteArray): HistoryGroupMeta {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) {
                "History metadata snapshot exceeds maximum size: ${bytes.size}"
            }
            val reader = TlsReader(bytes)
            require(reader.readUint16() == HISTORY_META_VERSION) { "Unsupported history metadata snapshot" }
            val incompleteFlag = reader.readUint8()
            require(incompleteFlag == 0 || incompleteFlag == 1) { "Invalid history incomplete flag: $incompleteFlag" }
            val epochCount = reader.readUint32().toInt()
            require(epochCount in 0..MAX_HISTORY_META_ENTRIES) { "Invalid history epoch count: $epochCount" }
            val epochs = LinkedHashMap<String, Long>(epochCount)
            repeat(epochCount) {
                val id = reader.readOpaque2().decodeToString().lowercase()
                val epoch = reader.readUint64()
                epochs[id] = epoch
            }
            val expiryCount = reader.readUint32().toInt()
            require(expiryCount in 0..MAX_HISTORY_META_ENTRIES) { "Invalid history expiry count: $expiryCount" }
            val expiries = LinkedHashMap<String, Long>(expiryCount)
            repeat(expiryCount) {
                val id = reader.readOpaque2().decodeToString().lowercase()
                val expiresAt = reader.readUint64()
                expiries[id] = expiresAt
            }
            require(!reader.hasRemaining) { "Trailing data in history metadata snapshot" }
            return HistoryGroupMeta(
                epochs = epochs,
                expiries = expiries,
                incomplete = incompleteFlag == 1,
            )
        }

        internal fun validateConvergenceWindow(bytes: ByteArray) {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) { "Convergence window exceeds maximum size: ${bytes.size}" }
            val reader = TlsReader(bytes)
            try {
                val version = reader.readUint8()
                require(version == 1 || version == 2) { "Unsupported convergence window version: $version" }
                val stateCount = reader.readUint16()
                repeat(stateCount) {
                    MlsGroupState.decodeTls(reader.readOpaqueVarInt())
                }
                val commitCount = reader.readUint16()
                repeat(commitCount) {
                    reader.readUint64()
                    reader.readOpaqueVarInt()
                }
                if (version == 2) {
                    val loserCount = reader.readUint16()
                    repeat(loserCount) {
                        reader.readOpaqueVarInt()
                    }
                }
            } catch (err: IllegalArgumentException) {
                throw err
            } catch (err: Exception) {
                throw IllegalArgumentException("Malformed convergence window: ${err.message}", err)
            }
            require(!reader.hasRemaining) { "Trailing data in convergence window" }
        }

        private fun encodeRetainedEpochs(entries: List<ByteArray>): ByteArray {
            require(entries.size <= MAX_RETAINED_EPOCHS) { "Too many retained epochs: ${entries.size}" }
            val writer = TlsWriter()
            writer.putUint16(RETAINED_EPOCHS_VERSION)
            writer.putUint32(entries.size.toLong())
            entries.forEach { entry ->
                val entryReader = TlsReader(entry)
                val epoch = RetainedEpochSecrets.decodeTls(entryReader).epoch
                require(!entryReader.hasRemaining) { "Trailing data in device-group retained epoch $epoch" }
                writer.putOpaque4(entry)
            }
            return writer.toByteArray().also {
                require(it.size <= MAX_SNAPSHOT_BYTES) { "Retained epochs snapshot exceeds maximum size: ${it.size}" }
            }
        }

        private fun decodeRetainedEpochs(bytes: ByteArray): List<ByteArray> {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) { "Retained epochs snapshot exceeds maximum size: ${bytes.size}" }
            val reader = TlsReader(bytes)
            require(reader.readUint16() == RETAINED_EPOCHS_VERSION) { "Unsupported retained epochs snapshot" }
            val count = reader.readUint32().toInt()
            require(count in 0..MAX_RETAINED_EPOCHS) { "Invalid retained epochs count: $count" }
            val entries = List(count) {
                val entry = reader.readOpaque4()
                val entryReader = TlsReader(entry)
                val epoch = RetainedEpochSecrets.decodeTls(entryReader).epoch
                require(!entryReader.hasRemaining) { "Trailing data in device-group retained epoch $epoch" }
                entry
            }
            require(!reader.hasRemaining) { "Trailing data in retained epochs snapshot" }
            return entries
        }

        private fun encodePendingLinkWelcomes(entries: List<PendingLinkWelcome>): ByteArray {
            require(entries.size <= MAX_SNAPSHOT_ITEMS) { "Too many pending link Welcomes: ${entries.size}" }
            val writer = TlsWriter()
            writer.putUint16(PENDING_WELCOMES_VERSION)
            writer.putUint32(entries.size.toLong())
            entries.forEach { entry ->
                writer.putOpaque2(entry.eventId.encodeToByteArray())
                writer.putOpaque2(entry.nostrGroupId.lowercase().encodeToByteArray())
                writer.putUint64(entry.minEpoch)
                require(entry.relays.size <= MAX_SNAPSHOT_ITEMS) { "Too many Welcome relays: ${entry.relays.size}" }
                writer.putUint32(entry.relays.size.toLong())
                entry.relays.forEach { relay -> writer.putOpaque2(relay.encodeToByteArray()) }
                writer.putUint64(entry.expiresAt)
                writer.putOpaque4(entry.eventJson.encodeToByteArray())
            }
            return writer.toByteArray().also {
                require(it.size <= MAX_SNAPSHOT_BYTES) { "Pending Welcome snapshot exceeds maximum size: ${it.size}" }
            }
        }

        private fun decodePendingLinkWelcomes(bytes: ByteArray): List<PendingLinkWelcome> {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) { "Pending Welcome snapshot exceeds maximum size: ${bytes.size}" }
            val reader = TlsReader(bytes)
            require(reader.readUint16() == PENDING_WELCOMES_VERSION) { "Unsupported pending Welcome snapshot" }
            val count = reader.readUint32().toInt()
            require(count in 0..MAX_SNAPSHOT_ITEMS) { "Invalid pending Welcome count: $count" }
            val entries = List(count) {
                val eventId = reader.readOpaque2().decodeToString()
                val nostrGroupId = reader.readOpaque2().decodeToString().lowercase()
                val minEpoch = reader.readUint64()
                val relayCount = reader.readUint32().toInt()
                require(relayCount in 0..MAX_SNAPSHOT_ITEMS) { "Invalid Welcome relay count: $relayCount" }
                val relays = List(relayCount) { reader.readOpaque2().decodeToString() }
                val expiresAt = reader.readUint64()
                val eventJson = reader.readOpaque4().decodeToString()
                Event.fromJson(eventJson)
                PendingLinkWelcome(
                    eventId = eventId,
                    nostrGroupId = nostrGroupId,
                    minEpoch = minEpoch,
                    relays = relays,
                    expiresAt = expiresAt,
                    eventJson = eventJson,
                )
            }
            require(!reader.hasRemaining) { "Trailing data in pending Welcome snapshot" }
            return entries
        }

        private fun encodePendingInboundLinkWelcomes(entries: List<PendingInboundLinkWelcome>): ByteArray {
            require(entries.size <= MAX_PENDING_INBOUND_LINK_WELCOMES) {
                "Too many pending inbound link Welcomes: ${entries.size}"
            }
            val writer = TlsWriter()
            writer.putUint16(PENDING_INBOUND_LINK_WELCOMES_VERSION)
            writer.putUint32(entries.size.toLong())
            entries.forEach { entry ->
                writer.putOpaque2(entry.eventId.lowercase().encodeToByteArray())
                writer.putOpaque2(entry.keyPackageRef.lowercase().encodeToByteArray())
                writer.putUint64(entry.expiresAt)
                writer.putOpaque4(entry.eventJson.encodeToByteArray())
            }
            return writer.toByteArray().also {
                require(it.size <= MAX_SNAPSHOT_BYTES) {
                    "Pending inbound Welcome snapshot exceeds maximum size: ${it.size}"
                }
            }
        }

        private fun decodePendingInboundLinkWelcomes(bytes: ByteArray): List<PendingInboundLinkWelcome> {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) {
                "Pending inbound Welcome snapshot exceeds maximum size: ${bytes.size}"
            }
            val reader = TlsReader(bytes)
            require(reader.readUint16() == PENDING_INBOUND_LINK_WELCOMES_VERSION) {
                "Unsupported pending inbound Welcome snapshot"
            }
            val count = reader.readUint32().toInt()
            require(count in 0..MAX_PENDING_INBOUND_LINK_WELCOMES) {
                "Invalid pending inbound Welcome count: $count"
            }
            val entries = List(count) {
                val eventId = reader.readOpaque2().decodeToString().lowercase()
                val keyPackageRef = reader.readOpaque2().decodeToString().lowercase()
                val expiresAt = reader.readUint64()
                val eventJson = reader.readOpaque4().decodeToString()
                require(Event.fromJson(eventJson) is GiftWrapEvent) {
                    "Pending inbound Welcome is not a GiftWrapEvent"
                }
                PendingInboundLinkWelcome(
                    eventId = eventId,
                    keyPackageRef = keyPackageRef,
                    expiresAt = expiresAt,
                    eventJson = eventJson,
                )
            }
            require(!reader.hasRemaining) { "Trailing data in pending inbound Welcome snapshot" }
            return entries
        }

        internal fun validateRotationSnapshot(bytes: ByteArray) {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) { "KeyPackage snapshot exceeds maximum size: ${bytes.size}" }
            val reader = TlsReader(bytes)
            require(reader.readUint16() == ROTATION_SNAPSHOT_VERSION) { "Unsupported KeyPackage snapshot" }
            fun count(): Int = reader.readUint32().toInt().also { require(it in 0..MAX_SNAPSHOT_ITEMS) }

            repeat(count()) {
                reader.readOpaque2()
                val kpReader = TlsReader(reader.readOpaque4())
                MlsKeyPackage.decodeTls(kpReader)
                require(!kpReader.hasRemaining) { "Trailing data in KeyPackage entry" }
                repeat(3) { reader.readOpaque2() }
            }
            repeat(count()) { reader.readOpaque2() }
            repeat(count()) {
                reader.readOpaque2()
                reader.readOpaque2()
            }
            repeat(count()) {
                reader.readOpaque2()
                reader.readOpaque2()
            }
            repeat(count()) {
                reader.readOpaque2()
                val kpReader = TlsReader(reader.readOpaque4())
                MlsKeyPackage.decodeTls(kpReader)
                require(!kpReader.hasRemaining) { "Trailing data in KeyPackage entry" }
                repeat(3) { reader.readOpaque2() }
            }
            repeat(count()) {
                reader.readOpaque2()
                reader.readOpaque2()
                reader.readUint8()
                reader.readUint64()
            }
            // Optional trailing 0x8014 Welcome wrap-key table added in marmot-kmp 3.6.0 (v5).
            if (reader.hasRemaining) {
                repeat(count()) {
                    reader.readOpaque2()
                    reader.readOpaque2()
                }
            }
            require(!reader.hasRemaining) { "Trailing data in KeyPackage snapshot" }
        }
    }
}
