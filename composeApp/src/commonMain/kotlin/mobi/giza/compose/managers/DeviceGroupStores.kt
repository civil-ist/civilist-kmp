package mobi.giza.compose.managers

import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupOutbox
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupOutboxStore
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
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.RelayUrlNormalizer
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

/** Encrypted, room-independent stores for one account's hidden device group. */
class DeviceGroupStores(
    private val database: GizaDatabase,
    ownerPublicKey: String,
    private val active: () -> Boolean = { true },
) {
    private val owner = ownerPublicKey.lowercase()
    private val pendingWelcomeMutex = Mutex()
    private val pendingInboundWelcomeMutex = Mutex()
    private val outboxSaveMutex = Mutex()
    internal var resolveOutboxRelaysForGroup: (suspend (String) -> List<String>)? = null
    internal var beforeTrustSaveHookForTest: (() -> Unit)? = null
    internal var beforeWorkSaveHookForTest: (() -> Unit)? = null
    internal var beforeInboundWelcomeSaveHookForTest: (() -> Unit)? = null
    internal var beforeOutboxSaveHookForTest: (() -> Unit)? = null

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

    val work = object : DeviceGroupWorkStore {
        override suspend fun load(): DeviceGroupWork? = loadBlob(WORK)?.let { DeviceGroupWork.decode(it) }

        override suspend fun save(work: DeviceGroupWork) {
            beforeWorkSaveHookForTest?.invoke()
            saveBlob(WORK, work.encode())
        }
    }

    val outbox = object : DeviceGroupOutboxStore {
        override suspend fun load(): DeviceGroupOutbox? = loadBlob(OUTBOX)?.let { DeviceGroupOutbox.decode(it) }

        override suspend fun save(outbox: DeviceGroupOutbox) {
            outboxSaveMutex.withLock {
                checkActive()
                beforeOutboxSaveHookForTest?.invoke()
                val encodedOutbox = outbox.encode()
                val existingRelays = loadOutboxRelays()
                val nextRelays = LinkedHashMap<String, List<String>>()
                val resolvedByGroup = HashMap<String, List<String>>()
                for (entry in outbox.events) {
                    val eventId = entry.signedEvent.id.lowercase()
                    val preserved = existingRelays[eventId].orEmpty()
                    if (preserved.isNotEmpty()) {
                        nextRelays[eventId] = preserved
                    } else {
                        val normalizedGroup = entry.nostrGroupId.lowercase()
                        val resolved = resolvedByGroup.getOrPut(normalizedGroup) {
                            resolveOutboxRelaysForGroup
                                ?.invoke(entry.nostrGroupId)
                                .orEmpty()
                                .mapNotNull { RelayUrlNormalizer.normalizeOrNull(it)?.url }
                                .distinct()
                        }
                        if (resolved.isNotEmpty()) {
                            nextRelays[eventId] = resolved
                        }
                    }
                }
                database.withMonotonicStateAdvance {
                    val blobDao = database.marmotDeviceGroupBlobDao()
                    blobDao.upsert(MarmotDeviceGroupBlob(owner, OUTBOX, encodedOutbox))
                    if (nextRelays.isEmpty()) {
                        blobDao.deleteIgnoringOwnerCase(owner, OUTBOX_RELAYS)
                    } else {
                        blobDao.upsert(MarmotDeviceGroupBlob(owner, OUTBOX_RELAYS, encodeOutboxRelays(nextRelays)))
                    }
                }
            }
        }
    }

    suspend fun loadOutboxRelays(): Map<String, List<String>> =
        loadBlob(OUTBOX_RELAYS)?.let(::decodeOutboxRelays).orEmpty()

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
            TRUST to { DeviceGroupTrust.decode(it) },
            PRIVATE_KEY_PACKAGES to { PrivateKeyPackages.decode(it) },
            WORK to { DeviceGroupWork.decode(it) },
            OUTBOX to { DeviceGroupOutbox.decode(it) },
            OUTBOX_RELAYS to { decodeOutboxRelays(it) },
        )
        for ((name, validator) in knownValidators) {
            val blob = blobDao.get(owner, name) ?: continue
            validator(blob.bytes)
            if (blob.ownerPublicKey != owner) {
                legacyKnownBlobs += blob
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
        outboxStore = outbox,
    )

    companion object {
        private const val TRUST = "trust"
        private const val PRIVATE_KEY_PACKAGES = "private_key_packages"
        private const val WORK = "work"
        private const val KEY_PACKAGE_ROTATION = "key_package_rotation"
        private const val PENDING_LINK_WELCOMES = "pending_link_welcomes"
        private const val PENDING_INBOUND_LINK_WELCOMES = "pending_inbound_link_welcomes"
        private const val OUTBOX = "outbox"
        private const val OUTBOX_RELAYS = "outbox_relays"
        private const val RETAINED_EPOCHS_PREFIX = "retained_epochs:"
        private const val RETAINED_EPOCHS_PREFIX_END = "retained_epochs;"
        private const val ROTATION_SNAPSHOT_VERSION = 5
        private const val PENDING_WELCOMES_VERSION = 1
        private const val PENDING_INBOUND_LINK_WELCOMES_VERSION = 1
        private const val OUTBOX_RELAYS_VERSION = 1
        private const val MAX_PENDING_INBOUND_LINK_WELCOMES = 8
        private const val MAX_OUTBOX_RELAY_ENTRIES = 512
        private const val MAX_RELAYS_PER_OUTBOX_ENTRY = 64
        private const val RETAINED_EPOCHS_VERSION = 1
        private const val MAX_SNAPSHOT_ITEMS = 4096
        private const val MAX_RETAINED_EPOCHS = 64
        internal const val MAX_SNAPSHOT_BYTES = 4 * 1024 * 1024

        private fun retainedEpochsBlobName(groupId: String): String = "$RETAINED_EPOCHS_PREFIX${groupId.lowercase()}"

        internal fun validateConvergenceWindow(bytes: ByteArray) {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) { "Convergence window exceeds maximum size: ${bytes.size}" }
            val reader = TlsReader(bytes)
            try {
                val version = reader.readUint8()
                require(version in 1..4) { "Unsupported convergence window version: $version" }
                val stateCount = reader.readUint16()
                repeat(stateCount) {
                    MlsGroupState.decodeTls(reader.readOpaqueVarInt())
                }
                val commitCount = reader.readUint16()
                repeat(commitCount) {
                    reader.readUint64()
                    reader.readOpaqueVarInt()
                }
                if (version >= 2) {
                    val loserCount = reader.readUint16()
                    repeat(loserCount) {
                        reader.readOpaqueVarInt()
                    }
                }
                if (version >= 3) {
                    val deferredCount = reader.readUint16()
                    repeat(deferredCount) {
                        reader.readUint64()
                        reader.readOpaqueVarInt()
                    }
                }
                if (version >= 4) {
                    val ownCount = reader.readUint16()
                    repeat(ownCount) {
                        reader.readOpaqueVarInt()
                        MlsGroupState.decodeTls(reader.readOpaqueVarInt())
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

        private fun encodeOutboxRelays(relaysByEventId: Map<String, List<String>>): ByteArray {
            require(relaysByEventId.size <= MAX_OUTBOX_RELAY_ENTRIES) {
                "Too many outbox relay entries: ${relaysByEventId.size}"
            }
            val writer = TlsWriter()
            writer.putUint16(OUTBOX_RELAYS_VERSION)
            writer.putUint32(relaysByEventId.size.toLong())
            for ((eventId, relays) in relaysByEventId) {
                val normalized = relays.mapNotNull { RelayUrlNormalizer.normalizeOrNull(it)?.url }.distinct()
                require(normalized.size <= MAX_RELAYS_PER_OUTBOX_ENTRY) {
                    "Too many relays for outbox event ${eventId.take(8)}: ${normalized.size}"
                }
                writer.putOpaque2(eventId.lowercase().encodeToByteArray())
                writer.putUint16(normalized.size)
                for (relay in normalized) {
                    writer.putOpaque2(relay.encodeToByteArray())
                }
            }
            return writer.toByteArray().also {
                require(it.size <= MAX_SNAPSHOT_BYTES) {
                    "Outbox relays snapshot exceeds maximum size: ${it.size}"
                }
            }
        }

        internal fun decodeOutboxRelays(bytes: ByteArray): Map<String, List<String>> {
            require(bytes.size <= MAX_SNAPSHOT_BYTES) {
                "Outbox relays snapshot exceeds maximum size: ${bytes.size}"
            }
            val reader = TlsReader(bytes)
            require(reader.readUint16() == OUTBOX_RELAYS_VERSION) {
                "Unsupported outbox relays snapshot"
            }
            val entryCount = reader.readUint32().toInt()
            require(entryCount in 0..MAX_OUTBOX_RELAY_ENTRIES) {
                "Invalid outbox relay entry count: $entryCount"
            }
            val result = LinkedHashMap<String, List<String>>(entryCount)
            repeat(entryCount) {
                val eventId = reader.readOpaque2().decodeToString().lowercase()
                require(eventId.isNotEmpty()) { "Empty event id in outbox relays snapshot" }
                val relayCount = reader.readUint16()
                require(relayCount in 0..MAX_RELAYS_PER_OUTBOX_ENTRY) {
                    "Invalid relay count for outbox event ${eventId.take(8)}: $relayCount"
                }
                val relays = List(relayCount) {
                    val url = reader.readOpaque2().decodeToString()
                    requireNotNull(RelayUrlNormalizer.normalizeOrNull(url)?.url) {
                        "Invalid relay URL in outbox relays snapshot: $url"
                    }
                }
                result[eventId] = relays
            }
            require(!reader.hasRemaining) { "Trailing data in outbox relays snapshot" }
            return result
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
