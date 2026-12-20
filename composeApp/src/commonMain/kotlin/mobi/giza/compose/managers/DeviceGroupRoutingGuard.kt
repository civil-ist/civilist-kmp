package mobi.giza.compose.managers

import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageBundleStore
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageRotationManager
import com.vitorpamplona.marmot.mip02Welcome.MarmotPqWelcomeV1
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.signers.NostrSigner
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import mobi.giza.compose.database.GizaDatabase

/** Read-only hidden-traffic classification while an owner-scoped engine is absent or retired. */
object DeviceGroupRoutingGuard {
    suspend fun hasHiddenState(database: GizaDatabase, owner: String): Boolean =
        database.marmotDeviceGroupStateDao().listGroups(owner).isNotEmpty() || DeviceGroupStores(database, owner).trust.load() != null

    suspend fun isHiddenGroup(database: GizaDatabase, owner: String, groupId: String): Boolean {
        if (database.marmotDeviceGroupStateDao().get(owner, groupId) != null) return true
        val trust = DeviceGroupStores(database, owner).trust.load() ?: return false
        return groupId == trust.trustedNostrGroupId ||
            groupId == trust.move?.nostrGroupId ||
            groupId == trust.movedFrom?.nostrGroupId
    }

    @OptIn(ExperimentalEncodingApi::class)
    suspend fun isHiddenWrap(database: GizaDatabase, owner: String, wrap: GiftWrapEvent, signer: NostrSigner): Boolean {
        if (DeviceGroupDelivery.unwrapPairing(wrap, signer) != null) return true
        return when (val unwrapped = DeviceGroupDelivery.unwrapWelcomeEnvelope(wrap, signer)) {
            null -> false
            is DeviceGroupDelivery.UnwrappedWelcome.Legacy -> {
                val welcome = unwrapped.welcome
                val groupId = welcome.nostrGroupId()
                if (groupId != null && isHiddenGroup(database, owner, groupId)) return true
                val trust = DeviceGroupStores(database, owner).trust.load() ?: return false
                if (trust.pendingLink?.link?.keyPackageEventId == welcome.keyPackageEventId()) return true
                groupId != null && (
                    groupId == trust.trustedNostrGroupId ||
                        groupId == trust.move?.nostrGroupId ||
                        groupId == trust.movedFrom?.nostrGroupId
                    )
            }
            is DeviceGroupDelivery.UnwrappedWelcome.Pq -> {
                val stores = DeviceGroupStores(database, owner)
                val trust = stores.trust.load() ?: return false
                val expectedRefs = buildSet {
                    trust.pendingLink?.link?.keyPackageRef?.let(::add)
                    trust.linkedKeyPackageRef?.let(::add)
                    trust.move?.linkedKeyPackageRef?.let(::add)
                }
                if (expectedRefs.isEmpty()) return false
                // Read-only view: KeyPackageRotationManager pruning during candidate lookup must never persist writes here.
                val readOnlyStore = object : KeyPackageBundleStore {
                    override suspend fun load(): ByteArray? = stores.keyPackageRotation.load()
                    override suspend fun save(bytes: ByteArray) = Unit
                    override suspend fun delete() = Unit
                }
                val rotation = KeyPackageRotationManager(readOnlyStore)
                if (runCatching { rotation.restoreFromStore() }.isFailure) return false
                val content = unwrapped.rumor.content
                val envelope = try {
                    val bytes = Base64.Default.decode(content)
                    require(Base64.Default.encode(bytes) == content)
                    MarmotPqWelcomeV1.parse(bytes)
                } catch (_: IllegalArgumentException) {
                    return false
                }
                val recipientPubKey = runCatching { signer.pubKey.hexToByteArray() }.getOrNull()
                    ?.takeIf { it.size == 32 } ?: return false
                val candidates = rotation.welcomeWrapCandidates()
                try {
                    candidates.any { (bundle, candidate) ->
                        val refHex = bundle.keyPackage.reference().toHexKey()
                        if (refHex !in expectedRefs) return@any false
                        val plain = MarmotPqWelcomeV1.tryOpen(envelope, recipientPubKey, candidate)
                        if (plain != null) {
                            plain.fill(0)
                            true
                        } else {
                            false
                        }
                    }
                } finally {
                    candidates.forEach { it.second.wrapPrivateKey.fill(0) }
                }
            }
        }
    }
}
