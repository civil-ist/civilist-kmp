package mobi.giza.compose.managers

import co.touchlab.kermit.Logger
import com.vitorpamplona.marmot.client.MarmotIngestResult
import com.vitorpamplona.marmot.client.MarmotManager
import com.vitorpamplona.marmot.client.MarmotPublisher
import com.vitorpamplona.marmot.client.ingest
import com.vitorpamplona.marmot.client.ingestWelcome
import com.vitorpamplona.marmot.features.devicePairing.ExistingDevicePairing
import com.vitorpamplona.marmot.features.devicePairing.NewDevicePairing
import com.vitorpamplona.marmot.features.devicePairing.PairingMessage
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageUtils
import com.vitorpamplona.quartz.marmot.mip00KeyPackages.KeyPackageEvent
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.RelayUrlNormalizer
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import com.vitorpamplona.quartz.utils.TimeUtils
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import mobi.giza.compose.database.GizaDatabase

/** Production-path pairing and hidden-event routing for one engine and one account. */
@OptIn(ExperimentalEncodingApi::class)
class DeviceGroupRouter(
    private val engine: MarmotEngine,
    private val database: GizaDatabase,
    private val publisher: MarmotPublisher,
    private val clock: () -> Long = { TimeUtils.now() },
) {
    private val logger = Logger.withTag("DeviceGroupRouter")
    private val manager: MarmotManager = requireNotNull(engine.manager)
    private val groups = requireNotNull(manager.deviceGroups)
    private val mutex = Mutex()
    private var newDevice: NewDevicePairing? = null
    private var existing: ExistingDevicePairing? = null
    private val publications = mutableMapOf<HexKey, Publication>()

    private data class Publication(
        val keyPackageBytes: ByteArray,
        val newDeviceSlot: HexKey,
    )

    private suspend fun relays(): Set<NormalizedRelayUrl> {
        val config = manager.deviceGroupConfig
        val configured = config?.relays.orEmpty() + config?.relayProvider?.invoke().orEmpty()
        return configured.mapNotNull { RelayUrlNormalizer.normalizeOrNull(it) }.toSet()
    }

    private suspend fun existing(): ExistingDevicePairing =
        existing ?: ExistingDevicePairing(manager.signer.pubKey, groups.trust().ownSlot).also { existing = it }

    private suspend fun publish(message: PairingMessage) {
        val wrap = DeviceGroupDelivery.wrapPairing(message, manager.signer, clock())
        if (!publisher.publish(wrap, relays())) logger.w("Pairing ${message.kind} was not acknowledged")
    }

    /** Publishes this device's KeyPackage and starts one internal, explicitly confirmed pairing session. */
    suspend fun startPairing(): HexKey = mutex.withLock {
        engine.ensureRestored()
        val relaySet = relays()
        check(relaySet.isNotEmpty()) { "No device-group relays configured" }
        val keyPackage = manager.generateKeyPackageEvent(relays = relaySet.toList())
        check(publisher.publish(keyPackage, relaySet)) { "The device KeyPackage was not acknowledged" }
        val bytes = Base64.decode(keyPackage.content)
        val ref = KeyPackageUtils.decodeKeyPackage(bytes).reference().toHexKey()
        val session = NewDevicePairing.start(manager.signer.pubKey, keyPackage.id, ref, clock())
        newDevice = session
        publish(session.requestMessage)
        session.sessionId
    }

    /** Answers a request only after its signed KeyPackage publication and decoded reference validate. */
    suspend fun answerPairing(sessionId: HexKey): Boolean = mutex.withLock { answerPairingLocked(sessionId) }

    private suspend fun answerPairingLocked(sessionId: HexKey): Boolean {
        engine.ensureRestored()
        val request = existing().liveRequests(clock()).firstOrNull { it.sessionId == sessionId } ?: return false
        if (request.answered) return true
        val row = database.marmotKeyPackageDao().getMarmotKeyPackageById(request.keyPackageEventId) ?: return false
        if (row.publicKey != manager.signer.pubKey) return false
        val wire = database.nostrEventDao().getNostrEventById(request.keyPackageEventId) ?: return false
        if (wire.kind != KeyPackageEvent.KIND || wire.pubKey != manager.signer.pubKey) return false
        val slot = wire.tags.firstOrNull { it.size >= 2 && it[0] == "d" }?.get(1) ?: return false
        if (slot.length != 64 || slot.any { !it.isDigit() && it !in 'a'..'f' }) return false
        val decoded = KeyPackageUtils.decodeKeyPackage(row.tlsEncodedMarmotKeyPackage)
        if (decoded.reference().toHexKey() != request.keyPackageRef) return false
        val answer = existing().answer(
            sessionId,
            ExistingDevicePairing.PublishedKeyPackage(request.keyPackageEventId, request.keyPackageRef),
            clock(),
        )
        publications[sessionId] = Publication(row.tlsEncodedMarmotKeyPackage, slot)
        publish(answer)
        return true
    }

    /** Internal dogfood confirmation replacing the future Devices UI's SAS comparison. */
    suspend fun confirmNewDevice(): Boolean = mutex.withLock {
        val session = newDevice ?: return@withLock false
        when (val confirmation = session.confirmMatch(clock())) {
            NewDevicePairing.Confirmation.Waiting -> false
            is NewDevicePairing.Confirmation.Linked -> {
                groups.recordLink(confirmation.link, clock())
                publish(confirmation.confirm)
                true
            }
        }
    }

    /** Internal dogfood confirmation for the existing device's matching SAS. */
    suspend fun confirmExistingDevice(sessionId: HexKey): Boolean = mutex.withLock {
        if (!answerPairingLocked(sessionId)) return@withLock false
        val (groupId, signatureKey) = groups.confirmTarget()
        publish(existing().confirmLink(sessionId, groupId, signatureKey, clock()))
        true
    }

    /** Handles pairing and a reserved device-link Welcome; ordinary wraps return false. */
    suspend fun onGiftWrap(wrap: GiftWrapEvent): Boolean = mutex.withLock {
        engine.ensureRestored()
        DeviceGroupDelivery.unwrapPairing(wrap, manager.signer)?.let { received ->
            onPairing(received.message, received.createdAt)
            return@withLock true
        }
        val welcome = DeviceGroupDelivery.unwrapWelcome(wrap, manager.signer) ?: return@withLock false
        val reserved = groups.isReservedForLink(welcome.keyPackageEventId())
        val confirmedGroup = welcome.nostrGroupId()?.let { groups.isOwnDeviceGroup(it) } == true
        if (!reserved && !confirmedGroup) return@withLock false
        when (val result = manager.ingestWelcome(welcome)) {
            is MarmotIngestResult.JoinedGroup -> {
                if (groups.firstCommitDue()) groups.applyStaged(groups.stageFirstCommit())
            }
            is MarmotIngestResult.Failure -> logger.w("Device-link Welcome failed closed: ${result.message}")
            else -> Unit
        }
        true
    }

    /** Handles hidden kind:445 traffic before ordinary indexing, with no generic-storage fallback. */
    suspend fun onGroupEvent(event: GroupEvent): Boolean = mutex.withLock {
        engine.ensureRestored()
        val groupId = event.groupId() ?: return@withLock false
        if (!groups.isOwnDeviceGroup(groupId)) return@withLock false
        when (val result = manager.ingest(event)) {
            is MarmotIngestResult.Failure -> logger.w("Hidden group event failed closed: ${result.message}")
            else -> Unit
        }
        true
    }

    private suspend fun onPairing(message: PairingMessage, createdAt: Long) {
        newDevice?.takeIf { it.sessionId == message.sessionId }?.let { session ->
            when (val event = session.receive(message, clock())) {
                is NewDevicePairing.Event.Reveal -> publish(event.reveal)
                is NewDevicePairing.Event.Linked -> {
                    groups.recordLink(event.link, clock())
                    publish(event.confirm)
                }
                is NewDevicePairing.Event.Ended -> {
                    groups.cancelLink(session.sessionId)
                    event.cancel?.let { publish(it) }
                }
                else -> Unit
            }
            return
        }
        when (val event = existing().receive(message, createdAt, clock())) {
            is ExistingDevicePairing.Event.Requested -> answerPairingLocked(event.sessionId)
            is ExistingDevicePairing.Event.Linked -> approve(event)
            is ExistingDevicePairing.Event.Ended -> event.cancel?.let { publish(it) }
            else -> Unit
        }
    }

    private suspend fun approve(event: ExistingDevicePairing.Event.Linked) {
        val publication = publications[event.link.sessionId] ?: error("Confirmed link has no validated KeyPackage")
        val newDeviceSlot = publication.newDeviceSlot
        val staged = groups.approve(event.link, publication.keyPackageBytes, newDeviceSlot, "Device", clock())
        val applied = groups.applyStaged(staged)
        val keyPackageEventId = staged.linkKeyPackageEventId
        if (applied.welcome != null && keyPackageEventId != null) {
            val relaySet = relays()
            val welcome = DeviceGroupDelivery.wrapWelcome(
                welcomeBytes = checkNotNull(staged.welcomeBytes),
                recipientPubKey = manager.signer.pubKey,
                keyPackageEventId = keyPackageEventId,
                relays = relaySet.toList(),
                nostrGroupId = staged.nostrGroupId,
                signer = manager.signer,
                createdAt = clock(),
            )
            if (!publisher.publish(welcome.giftWrapEvent, relaySet)) logger.w("Device-link Welcome was not acknowledged")
        }
    }
}
