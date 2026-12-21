package mobi.giza.compose.managers

import co.touchlab.kermit.Logger
import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.marmot.appComponents.DeviceEntryV1
import com.vitorpamplona.marmot.appComponents.DeviceRosterUpdateV1
import com.vitorpamplona.marmot.appComponents.DeviceRosterV1
import com.vitorpamplona.marmot.appComponents.DeviceStatusV1
import com.vitorpamplona.marmot.appComponents.DeviceTagV1
import com.vitorpamplona.marmot.appComponents.EncryptedMediaV2
import com.vitorpamplona.marmot.appComponents.RosterOperationV1
import com.vitorpamplona.marmot.client.MarmotIngestResult
import com.vitorpamplona.marmot.client.MarmotManager
import com.vitorpamplona.marmot.client.MarmotPublisher
import com.vitorpamplona.marmot.client.ingest
import com.vitorpamplona.marmot.client.ingestPqWelcome
import com.vitorpamplona.marmot.client.ingestWelcome
import com.vitorpamplona.marmot.features.accountSync.HistoryAttachmentKey
import com.vitorpamplona.marmot.features.accountSync.HistoryBundles
import com.vitorpamplona.marmot.features.accountSync.HistoryDelivery
import com.vitorpamplona.marmot.features.accountSync.HistoryEvent
import com.vitorpamplona.marmot.features.accountSync.HistoryKeys
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupTrust
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupWork
import com.vitorpamplona.marmot.features.deviceGroup.MarmotDeviceGroupKinds
import com.vitorpamplona.marmot.features.deviceGroup.MarmotDeviceGroupManager
import com.vitorpamplona.marmot.features.devicePairing.CancelReason
import com.vitorpamplona.marmot.features.devicePairing.ExistingDevicePairing
import com.vitorpamplona.marmot.features.devicePairing.NewDevicePairing
import com.vitorpamplona.marmot.features.devicePairing.PairingEndReason
import com.vitorpamplona.marmot.features.devicePairing.PairingError
import com.vitorpamplona.marmot.features.devicePairing.PairingException
import com.vitorpamplona.marmot.features.devicePairing.PairingMessage
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageUtils
import com.vitorpamplona.marmot.protocolCore.GroupLifecycleState
import com.vitorpamplona.mls.messages.KeyPackageBundle
import com.vitorpamplona.quartz.marmot.mip00KeyPackages.KeyPackageEvent
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.RelayUrlNormalizer
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import com.vitorpamplona.quartz.utils.TimeUtils
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.getPlatform
import mobi.giza.compose.nostr.DisappearingMessages
import mobi.giza.compose.nostr.KeyPackageByIdSync

/** Production-path pairing and hidden-event routing for one engine and one account. */
@OptIn(ExperimentalEncodingApi::class)
class DeviceGroupRouter(
    private val engine: MarmotEngine,
    private val database: GizaDatabase,
    private val publisher: MarmotPublisher,
    private val deviceStores: DeviceGroupStores? = null,
    private val defaultDeviceLabel: () -> String = { getPlatform().defaultDeviceLabel },
    private val clock: () -> Long = { TimeUtils.now() },
) {
    private val logger = Logger.withTag("DeviceGroupRouter")
    private val manager: MarmotManager = requireNotNull(engine.manager)
    private val groups = requireNotNull(manager.deviceGroups)
    private val mutex = Mutex()
    private var newDevice: NewDevicePairing? = null
    private var existing: ExistingDevicePairing? = null
    private val publications = mutableMapOf<HexKey, Publication>()
    private val pendingPairingWraps = mutableMapOf<Pair<HexKey, PairingPhase>, GiftWrapEvent>()
    private val incomingPrompts = linkedMapOf<HexKey, IncomingPrompt>()
    private val keyPackageFetchRequested = hashSetOf<HexKey>()
    private val pendingRemovalSlots = hashSetOf<HexKey>()
    private var newDevicePhase: NewDevicePairingPhase = NewDevicePairingPhase.Idle
    private var linkedSessionId: HexKey? = null
    private val _state = MutableStateFlow(DeviceGroupSnapshot(ownerPublicKey = manager.signer.pubKey))
    val state: StateFlow<DeviceGroupSnapshot> = _state.asStateFlow()

    internal var readStateHookForTest: (suspend () -> Unit)? = null
    internal var keyPackageFetchHookForTest: (suspend (HexKey) -> Unit)? = null
    internal var beforeRequestAdmissionHookForTest: (suspend () -> Unit)? = null
    internal var beforeHistoryImportHookForTest: (suspend (HexKey, List<Event>) -> Unit)?
        get() = engine.beforeHistoryImportHookForTest
        set(value) { engine.beforeHistoryImportHookForTest = value }
    private val transientIncompleteHistoryChats = linkedSetOf<HexKey>()

    internal fun currentClockSeconds(): Long = clock()

    private enum class PairingPhase {
        REQUEST,
        ANSWER,
        REVEAL,
        CONFIRM_EXISTING,
        CONFIRM_NEW,
    }

    private data class Publication(
        val keyPackageBytes: ByteArray,
        val newDeviceSlot: HexKey,
    )

    private data class IncomingPrompt(
        val sessionId: HexKey,
        val keyPackageEventId: HexKey,
        val keyPackageRef: HexKey,
        val requestedAt: Long,
        var slot: HexKey? = null,
        var approvedLabel: String? = null,
        var state: IncomingLinkRequestState = IncomingLinkRequestState.Preparing,
    )

    private suspend fun relays(): Set<NormalizedRelayUrl> {
        val config = manager.deviceGroupConfig
        val configured = config?.relays.orEmpty() + config?.relayProvider?.invoke().orEmpty()
        return configured.mapNotNull { RelayUrlNormalizer.normalizeOrNull(it) }.toSet()
    }

    private suspend fun existing(): ExistingDevicePairing =
        existing ?: ExistingDevicePairing(manager.signer.pubKey, groups.trust().ownSlot).also { existing = it }

    private suspend fun publishPreparedWrap(
        sessionId: HexKey,
        phase: PairingPhase,
        wrap: GiftWrapEvent,
        publishRelays: Set<NormalizedRelayUrl>,
        label: String,
    ): Boolean {
        val ack = try {
            publisher.publish(wrap, publishRelays)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.w("$label failed: ${t.message}", t)
            false
        }
        if (ack) {
            pendingPairingWraps.remove(sessionId to phase)
        } else {
            logger.w("$label was not acknowledged")
        }
        return ack
    }

    private suspend fun publishRetained(sessionId: HexKey, phase: PairingPhase, message: PairingMessage): Boolean {
        val key = sessionId to phase
        val wrap = pendingPairingWraps[key]
            ?: DeviceGroupDelivery.wrapPairing(message, manager.signer, clock()).also { pendingPairingWraps[key] = it }
        return publishPreparedWrap(sessionId, phase, wrap, relays(), "Pairing ${message.kind}")
    }

    private suspend fun retryRetained(sessionId: HexKey, phase: PairingPhase): Boolean {
        val key = sessionId to phase
        val wrap = pendingPairingWraps[key] ?: return true
        return publishPreparedWrap(sessionId, phase, wrap, relays(), "Pairing wrap ${wrap.id.take(8)}")
    }

    /** Publishes this device's KeyPackage and starts one internal, explicitly confirmed pairing session. */
    suspend fun startPairing(): HexKey {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val currentSession = newDevice
            if (currentSession != null && currentSession.endReason() == null && currentSession.linked() == null) {
                val existingKey = currentSession.sessionId to PairingPhase.REQUEST
                val existingWrap = pendingPairingWraps[existingKey]
                if (existingWrap != null) {
                    val publishRelays = relays()
                    check(engine.isActive) { "The profile's Marmot engine has been retired" }
                    beforeRequestAdmissionHookForTest?.invoke()
                    withContext(NonCancellable) {
                        val ack = engine.withAdmittedDeviceGroupPublish(
                            onAdmitted = {},
                            publish = {
                                publishPreparedWrap(
                                    currentSession.sessionId,
                                    PairingPhase.REQUEST,
                                    existingWrap,
                                    publishRelays,
                                    "Pairing ${currentSession.requestMessage.kind}",
                                )
                            },
                        )
                        if (newDevice === currentSession && newDevicePhase is NewDevicePairingPhase.WaitingForAnswer) {
                            newDevicePhase = NewDevicePairingPhase.WaitingForAnswer(
                                sessionId = currentSession.sessionId,
                                requestPendingAck = !ack,
                            )
                        }
                    }
                }
                if (engine.isActive) {
                    refreshSnapshotLocked()
                } else {
                    _state.value = _state.value.copy(
                        newDevicePairing = newDevicePhase,
                        readError = DeviceGroupReadError.ENGINE_RETIRED,
                    )
                }
                return@withLock currentSession.sessionId
            }
            val relaySet = relays()
            check(relaySet.isNotEmpty()) { "No device-group relays configured" }
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val keyPackage = manager.generateKeyPackageEvent(relays = relaySet.toList())
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            check(publisher.publish(keyPackage, relaySet)) { "The device KeyPackage was not acknowledged" }
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val bytes = Base64.decode(keyPackage.content)
            val ref = KeyPackageUtils.decodeKeyPackage(bytes).reference().toHexKey()
            val now = clock()
            val session = NewDevicePairing.start(manager.signer.pubKey, keyPackage.id, ref, now)
            // Build wrap before mutating session state so wrap-construction failures never stall newDevice.
            val requestWrap = DeviceGroupDelivery.wrapPairing(session.requestMessage, manager.signer, now)
            val publishRelays = relays()
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            beforeRequestAdmissionHookForTest?.invoke()
            // Engine admission lock linearizes session installation + REQUEST publication against
            // both cancelForWipe() and awaitDrained() across dispatchers before suspending in publish.
            withContext(NonCancellable) {
                val key = session.sessionId to PairingPhase.REQUEST
                val ack = engine.withAdmittedDeviceGroupPublish(
                    onAdmitted = {
                        pendingPairingWraps[key] = requestWrap
                        newDevice = session
                        linkedSessionId = null
                        newDevicePhase = NewDevicePairingPhase.WaitingForAnswer(
                            sessionId = session.sessionId,
                            requestPendingAck = true,
                        )
                        _state.value = _state.value.copy(newDevicePairing = newDevicePhase)
                    },
                    publish = {
                        publishPreparedWrap(
                            session.sessionId,
                            PairingPhase.REQUEST,
                            requestWrap,
                            publishRelays,
                            "Pairing ${session.requestMessage.kind}",
                        )
                    },
                )
                if (newDevice === session && newDevicePhase is NewDevicePairingPhase.WaitingForAnswer) {
                    newDevicePhase = NewDevicePairingPhase.WaitingForAnswer(
                        sessionId = session.sessionId,
                        requestPendingAck = !ack,
                    )
                }
                if (engine.isActive) {
                    refreshSnapshotLocked()
                } else {
                    _state.value = _state.value.copy(
                        newDevicePairing = newDevicePhase,
                        readError = DeviceGroupReadError.ENGINE_RETIRED,
                    )
                }
                session.sessionId
            }
        }
    }

    /** Answers a request only after its signed KeyPackage publication and decoded reference validate. */
    suspend fun answerPairing(sessionId: HexKey): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            answerPairingLocked(sessionId).also { refreshSnapshotLocked() }
        }
    }

    private suspend fun answerPairingLocked(sessionId: HexKey): Boolean {
        if ((sessionId to PairingPhase.ANSWER) in pendingPairingWraps) {
            return retryRetained(sessionId, PairingPhase.ANSWER)
        }
        val now = clock()
        val request = existing().liveRequests(now).firstOrNull { it.sessionId == sessionId } ?: return false
        if (request.answered) return true
        val prompt = incomingPrompts[sessionId]
        val row = database.marmotKeyPackageDao().getMarmotKeyPackageById(request.keyPackageEventId)
        val wire = database.nostrEventDao().getNostrEventById(request.keyPackageEventId)
        if (row == null || wire == null) {
            enqueueKeyPackageFetchIfNeeded(request.keyPackageEventId)
            return false
        }
        if (row.publicKey != manager.signer.pubKey ||
            wire.kind != KeyPackageEvent.KIND ||
            wire.pubKey != manager.signer.pubKey
        ) {
            cancelInvalidIncomingPromptLocked(sessionId, DeviceLinkEndReason.CANNOT_LINK)
            return false
        }
        val slot = wire.tags.firstOrNull { it.size >= 2 && it[0] == "d" }?.get(1)
        if (slot == null || slot.length != 64 || slot.any { !it.isDigit() && it !in 'a'..'f' }) {
            cancelInvalidIncomingPromptLocked(sessionId, DeviceLinkEndReason.CANNOT_LINK)
            return false
        }
        val decoded = runCatching { KeyPackageUtils.decodeKeyPackage(row.tlsEncodedMarmotKeyPackage) }.getOrNull()
        if (decoded == null || decoded.reference().toHexKey() != request.keyPackageRef) {
            cancelInvalidIncomingPromptLocked(sessionId, DeviceLinkEndReason.CANNOT_LINK)
            return false
        }
        val trust = groups.trust()
        val roster = groups.roster()
        if (slot == trust.ownSlot || roster?.device(slot) != null) {
            // Own request echo or device already in roster: remove without counting as competing.
            existing().cancel(sessionId)
            incomingPrompts.remove(sessionId)
            return false
        }
        prompt?.slot = slot
        return try {
            val answer = existing().answer(
                sessionId,
                ExistingDevicePairing.PublishedKeyPackage(request.keyPackageEventId, request.keyPackageRef),
                now,
            )
            publications[sessionId] = Publication(row.tlsEncodedMarmotKeyPackage, slot)
            publishRetained(sessionId, PairingPhase.ANSWER, answer)
        } catch (e: PairingException) {
            applyPairingExceptionToPromptLocked(sessionId, e, now)
            false
        }
    }

    private suspend fun enqueueKeyPackageFetchIfNeeded(keyPackageEventId: HexKey) {
        if (keyPackageEventId in keyPackageFetchRequested) return
        try {
            val targets = KeyPackageByIdSync.targetRelayUrlsFor(database, manager.signer.pubKey)
            if (targets.isEmpty()) return
            keyPackageFetchHookForTest?.invoke(keyPackageEventId)
            KeyPackageByIdSync.enqueueFetchById(
                database = database,
                keyPackageEventId = keyPackageEventId,
                authorPublicKey = manager.signer.pubKey,
                ownerPublicKey = manager.signer.pubKey,
            )
            keyPackageFetchRequested.add(keyPackageEventId)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.w("Failed to enqueue KeyPackage fetch ${keyPackageEventId.take(8)}: ${t.message}", t)
        }
    }

    private fun cancelInvalidIncomingPromptLocked(sessionId: HexKey, reason: DeviceLinkEndReason) {
        existing?.cancel(sessionId)
        incomingPrompts[sessionId]?.state = IncomingLinkRequestState.Ended(reason)
    }

    private fun applyPairingExceptionToPromptLocked(sessionId: HexKey, e: PairingException, now: Long) {
        val prompt = incomingPrompts[sessionId] ?: return
        prompt.state = when (e.error) {
            PairingError.COMPETING_REQUESTS -> IncomingLinkRequestState.CompetingRequests
            PairingError.RATE_LIMITED -> IncomingLinkRequestState.RateLimited(e.retryAt ?: now)
            PairingError.EXPIRED -> IncomingLinkRequestState.Ended(DeviceLinkEndReason.TIMED_OUT)
            PairingError.KEY_PACKAGE_MISMATCH -> IncomingLinkRequestState.Ended(DeviceLinkEndReason.CANNOT_LINK)
            PairingError.UNKNOWN_SESSION,
            PairingError.WRONG_STEP,
            PairingError.INVALID_GROUP_ID -> IncomingLinkRequestState.Ended(DeviceLinkEndReason.LINK_FAILED)
        }
    }

    /** Confirms the SAS match on the new device; idempotent on duplicate taps. */
    suspend fun confirmNewDevice(): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val session = newDevice ?: return@withLock false.also { refreshSnapshotLocked() }
            if ((session.sessionId to PairingPhase.REVEAL) in pendingPairingWraps) {
                if (!retryRetained(session.sessionId, PairingPhase.REVEAL)) {
                    refreshSnapshotLocked()
                    return@withLock false
                }
            }
            if ((session.sessionId to PairingPhase.CONFIRM_NEW) in pendingPairingWraps) {
                return@withLock retryRetained(session.sessionId, PairingPhase.CONFIRM_NEW).also { ack ->
                    if (ack) newDevicePhase = NewDevicePairingPhase.WaitingForWelcome(session.sessionId, confirmPendingAck = false)
                    refreshSnapshotLocked()
                }
            }
            if (newDevicePhase is NewDevicePairingPhase.WaitingForOtherDevice) {
                refreshSnapshotLocked()
                return@withLock false
            }
            if (newDevicePhase is NewDevicePairingPhase.WaitingForWelcome ||
                newDevicePhase is NewDevicePairingPhase.FinishingFirstCommit ||
                newDevicePhase is NewDevicePairingPhase.Linked
            ) {
                refreshSnapshotLocked()
                return@withLock true
            }
            val now = clock()
            try {
                when (val confirmation = session.confirmMatch(now)) {
                    NewDevicePairing.Confirmation.Waiting -> {
                        newDevicePhase = NewDevicePairingPhase.WaitingForOtherDevice(session.sessionId)
                        refreshSnapshotLocked()
                        false
                    }
                    is NewDevicePairing.Confirmation.Linked -> {
                        groups.recordLink(confirmation.link, now)
                        val ack = publishRetained(session.sessionId, PairingPhase.CONFIRM_NEW, confirmation.confirm)
                        newDevicePhase = NewDevicePairingPhase.WaitingForWelcome(session.sessionId, confirmPendingAck = !ack)
                        refreshSnapshotLocked()
                        ack
                    }
                }
            } catch (e: PairingException) {
                if (e.error == PairingError.EXPIRED) {
                    session.expire(now)?.let { cancel ->
                        val wrap = DeviceGroupDelivery.wrapPairing(cancel, manager.signer, now)
                        publisher.publish(wrap, relays())
                    }
                    groups.cancelLink(session.sessionId)
                    clearPendingInboundLinkWelcomesLocked()
                    newDevicePhase = NewDevicePairingPhase.Ended(session.sessionId, DeviceLinkEndReason.TIMED_OUT)
                    newDevice = null
                }
                refreshSnapshotLocked()
                false
            }
        }
    }

    /** Rejects a mismatched SAS code on the new device and sends Cancel(MISMATCHED_CODE). */
    suspend fun rejectNewDeviceSas(): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val session = newDevice ?: return@withLock false
            val now = clock()
            val cancel = try {
                session.rejectMatch(now)
            } catch (_: PairingException) {
                session.cancel()
            }
            pendingPairingWraps.keys.filter { it.first == session.sessionId }.forEach { pendingPairingWraps.remove(it) }
            groups.cancelLink(session.sessionId)
            clearPendingInboundLinkWelcomesLocked()
            val ack = cancel?.let {
                val wrap = DeviceGroupDelivery.wrapPairing(it, manager.signer, now)
                publisher.publish(wrap, relays())
            } ?: true
            newDevicePhase = NewDevicePairingPhase.Ended(session.sessionId, DeviceLinkEndReason.CODES_DIFFER)
            newDevice = null
            refreshSnapshotLocked()
            ack
        }
    }

    /** Cancels an active or persisted pending link on the new device. */
    suspend fun cancelNewDevicePairing(): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val session = newDevice
            val trustPending = groups.trust().pendingLink?.link
            val sessionId = session?.sessionId ?: trustPending?.sessionId
            var ack = true
            if (session != null) {
                pendingPairingWraps.keys.filter { it.first == session.sessionId }.forEach { pendingPairingWraps.remove(it) }
                val cancel = session.cancel()
                if (cancel != null) {
                    val wrap = DeviceGroupDelivery.wrapPairing(cancel, manager.signer, clock())
                    ack = publisher.publish(wrap, relays())
                }
                newDevice = null
            }
            if (sessionId != null) {
                groups.cancelLink(sessionId)
                clearPendingInboundLinkWelcomesLocked()
            }
            newDevicePhase = NewDevicePairingPhase.Ended(sessionId, DeviceLinkEndReason.CANCELLED)
            refreshSnapshotLocked()
            ack
        }
    }

    /** Resets a finished/failed new-device pairing UI state back to Idle. */
    suspend fun resetNewDevicePairingUi() {
        engine.ensureRestored()
        mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val current = newDevicePhase
            if (current is NewDevicePairingPhase.Ended || current is NewDevicePairingPhase.Linked) {
                newDevicePhase = NewDevicePairingPhase.Idle
                linkedSessionId = null
                refreshSnapshotLocked()
            }
        }
    }

    /** Confirms the SAS match on the existing device; idempotent on duplicate taps. */
    suspend fun confirmExistingDevice(
        sessionId: HexKey,
        label: String = defaultDeviceLabel(),
    ): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            if (!answerPairingLocked(sessionId)) {
                refreshSnapshotLocked()
                return@withLock false
            }
            if ((sessionId to PairingPhase.CONFIRM_EXISTING) in pendingPairingWraps) {
                return@withLock retryRetained(sessionId, PairingPhase.CONFIRM_EXISTING).also { ack ->
                    incomingPrompts[sessionId]?.state = IncomingLinkRequestState.WaitingForNewDeviceConfirm(confirmPendingAck = !ack)
                    refreshSnapshotLocked()
                }
            }
            val currentPrompt = incomingPrompts[sessionId]
            if (currentPrompt?.state is IncomingLinkRequestState.WaitingForNewDeviceConfirm ||
                currentPrompt?.state is IncomingLinkRequestState.WaitingForFirstCommit ||
                currentPrompt?.state is IncomingLinkRequestState.Linked
            ) {
                refreshSnapshotLocked()
                return@withLock true
            }
            val now = clock()
            val pairing = existing()
            if (pairing.competingRequests(now)) {
                markCompetingPromptsLocked(now)
                refreshSnapshotLocked()
                return@withLock false
            }
            if (!pairing.canOfferLink(sessionId, now)) {
                refreshSnapshotLocked()
                return@withLock false
            }
            val resolvedLabel = boundedDeviceLabel(label).ifBlank {
                boundedDeviceLabel(defaultDeviceLabel()).ifBlank { "Device" }
            }
            currentPrompt?.approvedLabel = resolvedLabel
            try {
                val (groupId, signatureKey) = groups.confirmTarget()
                val confirm = pairing.confirmLink(sessionId, groupId, signatureKey, now)
                val ack = publishRetained(sessionId, PairingPhase.CONFIRM_EXISTING, confirm)
                currentPrompt?.state = IncomingLinkRequestState.WaitingForNewDeviceConfirm(confirmPendingAck = !ack)
                refreshSnapshotLocked()
                ack
            } catch (e: PairingException) {
                applyPairingExceptionToPromptLocked(sessionId, e, now)
                refreshSnapshotLocked()
                false
            }
        }
    }

    /** Rejects an incoming pairing session due to SAS code mismatch on the existing device. */
    suspend fun rejectIncomingPairing(sessionId: HexKey): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val pairing = existing()
            val now = clock()
            pendingPairingWraps.keys.filter { it.first == sessionId }.forEach { pendingPairingWraps.remove(it) }
            val cancel = try {
                pairing.rejectLink(sessionId, now)
            } catch (_: PairingException) {
                pairing.cancel(sessionId)
            }
            val ack = cancel?.let {
                val wrap = DeviceGroupDelivery.wrapPairing(it, manager.signer, now)
                publisher.publish(wrap, relays())
            } ?: true
            incomingPrompts[sessionId]?.state = IncomingLinkRequestState.Ended(
                if (cancel?.reason == CancelReason.MISMATCHED_CODE) {
                    DeviceLinkEndReason.CODES_DIFFER
                } else {
                    DeviceLinkEndReason.CANCELLED
                },
            )
            reconcileLivePromptsAfterChangeLocked(now)
            refreshSnapshotLocked()
            ack
        }
    }

    /** Declines/dismisses an incoming pairing request on the existing device. */
    suspend fun declineIncomingPairing(sessionId: HexKey): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val pairing = existing()
            val now = clock()
            pendingPairingWraps.keys.filter { it.first == sessionId }.forEach { pendingPairingWraps.remove(it) }
            val cancel = pairing.cancel(sessionId)
            val ack = cancel?.let {
                val wrap = DeviceGroupDelivery.wrapPairing(it, manager.signer, now)
                publisher.publish(wrap, relays())
            } ?: true
            incomingPrompts[sessionId]?.state = IncomingLinkRequestState.Ended(DeviceLinkEndReason.DECLINED)
            reconcileLivePromptsAfterChangeLocked(now)
            refreshSnapshotLocked()
            ack
        }
    }

    /** Dismisses a finished or declined incoming pairing card from the UI list. */
    suspend fun dismissIncomingPrompt(sessionId: HexKey) {
        engine.ensureRestored()
        mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val state = incomingPrompts[sessionId]?.state
            if (state is IncomingLinkRequestState.Ended || state is IncomingLinkRequestState.Linked) {
                incomingPrompts.remove(sessionId)
                refreshSnapshotLocked()
            }
        }
    }

    /** Refreshes roster, link status, and pairing state; retains prior roster on read errors. */
    suspend fun refresh(): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            refreshSnapshotLocked()
        }
    }

    /** Periodic maintenance: expires timed-out sessions/links, retries pending wraps/Welcomes/first commit. */
    suspend fun tick() {
        engine.ensureRestored()
        mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val now = clock()
            // Retry retained outbound pairing wraps.
            pendingPairingWraps.keys.toList().forEach { (sessionId, phase) ->
                retryRetained(sessionId, phase)
            }
            newDevice?.let { session ->
                session.expire(now)?.let { cancel ->
                    pendingPairingWraps.keys.filter { it.first == session.sessionId }.forEach { pendingPairingWraps.remove(it) }
                    val wrap = DeviceGroupDelivery.wrapPairing(cancel, manager.signer, now)
                    if (!publisher.publish(wrap, relays())) logger.w("Pairing ${cancel.kind} was not acknowledged")
                    groups.cancelLink(session.sessionId)
                    clearPendingInboundLinkWelcomesLocked()
                    newDevicePhase = NewDevicePairingPhase.Ended(session.sessionId, DeviceLinkEndReason.TIMED_OUT)
                    newDevice = null
                } ?: run {
                    if (session.endReason() == PairingEndReason.Timeout) {
                        groups.cancelLink(session.sessionId)
                        clearPendingInboundLinkWelcomesLocked()
                        newDevicePhase = NewDevicePairingPhase.Ended(session.sessionId, DeviceLinkEndReason.TIMED_OUT)
                        newDevice = null
                    }
                }
            }
            val pairing = existing()
            pairing.expire(now).forEach { cancel ->
                pendingPairingWraps.keys.filter { it.first == cancel.sessionId }.forEach { pendingPairingWraps.remove(it) }
                val wrap = DeviceGroupDelivery.wrapPairing(cancel, manager.signer, now)
                if (!publisher.publish(wrap, relays())) logger.w("Pairing ${cancel.kind} was not acknowledged")
                incomingPrompts[cancel.sessionId]?.state = IncomingLinkRequestState.Ended(DeviceLinkEndReason.TIMED_OUT)
            }
            // ExistingDevicePairing.tick() ends unanswered Requested sessions silently without emitting Cancel.
            incomingPrompts.forEach { (sessionId, prompt) ->
                if (prompt.state !is IncomingLinkRequestState.Ended &&
                    prompt.state !is IncomingLinkRequestState.Linked &&
                    prompt.state !is IncomingLinkRequestState.WaitingForFirstCommit
                ) {
                    pairing.endReason(sessionId)?.let { reason ->
                        prompt.state = IncomingLinkRequestState.Ended(DeviceLinkEndReason.of(reason))
                    }
                }
            }
            reconcileLivePromptsAfterChangeLocked(now)
            // Retry answering any single live unanswered request (e.g. KeyPackage just arrived or competing cleared).
            if (!pairing.competingRequests(now)) {
                pairing.liveRequests(now).filter { !it.answered }.forEach { req ->
                    answerPairingLocked(req.sessionId)
                }
            }
            groups.trust().pendingLink?.let { pending ->
                if (now >= pending.waitUntil) {
                    groups.cancelLink(pending.link.sessionId)
                    clearPendingInboundLinkWelcomesLocked()
                    if (newDevicePhase is NewDevicePairingPhase.WaitingForWelcome ||
                        newDevicePhase is NewDevicePairingPhase.WaitingForOtherDevice
                    ) {
                        newDevicePhase = NewDevicePairingPhase.Ended(pending.link.sessionId, DeviceLinkEndReason.TIMED_OUT)
                    }
                }
            }
            groups.checkLinkDeadlines(now)?.let { staged ->
                groups.applyStaged(staged)
            }
            groups.deviceGroupNostrId()?.let { groupId ->
                manager.retryPendingPublishObligations(onlyGroupId = groupId)
            }
            flushPendingInboundLinkWelcomesLocked()
            flushPendingWelcomesLocked()
            completePendingFirstCommitLocked()
            var recoveryError = flushPendingHistoryDeliveriesLocked(now)
            recoveryError = deliverOwedHistoryLocked(now) || recoveryError
            recoveryError = flushPendingHistoryDeliveriesLocked(now) || recoveryError
            recoveryError = importPendingHistoryLocked(now) || recoveryError
            refreshSnapshotLocked(historyRecoveryError = recoveryError)
            if (_state.value.historyStatus.hasPendingWork) {
                engine.scheduleHistoryRecoveryPump()
            }
        }
    }

    /**
     * Engine-owned post-restore history recovery (called directly from [MarmotEngine.ensureRestored]
     * without re-entering `ensureRestored()`).
     */
    internal suspend fun recoverHistoryAfterRestore(): DeviceGroupHistoryStatus = mutex.withLock {
        check(engine.isActive) { "The profile's Marmot engine has been retired" }
        val now = clock()
        var recoveryError = flushPendingHistoryDeliveriesLocked(now)
        recoveryError = deliverOwedHistoryLocked(now) || recoveryError
        recoveryError = flushPendingHistoryDeliveriesLocked(now) || recoveryError
        recoveryError = importPendingHistoryLocked(now) || recoveryError
        val refreshed = refreshSnapshotLocked(historyRecoveryError = recoveryError)
        val status = _state.value.historyStatus
        if (!refreshed || recoveryError) status.copy(hasRecoveryError = true) else status
    }

    /** Explicitly drives owed history delivery, outbound retry, and kept-delivery import. */
    suspend fun syncHistory(): DeviceGroupHistoryStatus {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val now = clock()
            var recoveryError = flushPendingHistoryDeliveriesLocked(now)
            recoveryError = deliverOwedHistoryLocked(now) || recoveryError
            recoveryError = flushPendingHistoryDeliveriesLocked(now) || recoveryError
            recoveryError = importPendingHistoryLocked(now) || recoveryError
            val refreshed = refreshSnapshotLocked(historyRecoveryError = recoveryError)
            val status = _state.value.historyStatus
            val effective = if (!refreshed || recoveryError) status.copy(hasRecoveryError = true) else status
            if (effective.hasPendingWork) {
                engine.scheduleHistoryRecoveryPump()
            }
            effective
        }
    }

    /**
     * Returns the per-object `file_key` brought by imported history for [ciphertextSha256] in
     * [nostrGroupId], scoped strictly to that named object and chat, or null if none is held.
     */
    suspend fun importedAttachmentFileKey(
        nostrGroupId: HexKey,
        ciphertextSha256: HexKey,
    ): ByteArray? {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            if (deviceStores?.isWorkScrubbedUntilRelink() == true) return@withLock null
            groups.importedFileKey(nostrGroupId, ciphertextSha256.lowercase())
                ?: groups.importedFileKey(nostrGroupId.lowercase(), ciphertextSha256.lowercase())
                ?: deviceStores?.retainedOverflowAttachmentKey(nostrGroupId, ciphertextSha256)
                ?: deviceStores?.work?.load()?.attachmentKeys?.firstOrNull { key ->
                    key.chat.equals(nostrGroupId, ignoreCase = true) &&
                        key.ciphertextSha256.equals(ciphertextSha256, ignoreCase = true)
                }?.fileKey?.hexToByteArray()
        }
    }

    /** Renames a device in the roster; returns true when relay confirmed or label already matches. */
    suspend fun renameDevice(slot: HexKey, newLabel: String): Boolean {
        engine.ensureRestored()
        val trimmed = newLabel.trim()
        require(trimmed.isNotEmpty()) { "Device name cannot be blank" }
        require(trimmed.encodeToByteArray().size <= DeviceRosterV1.TEXT_MAX_BYTES) {
            "Device name exceeds ${DeviceRosterV1.TEXT_MAX_BYTES} UTF-8 bytes"
        }
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val nostrId = groups.deviceGroupNostrId() ?: error("No trusted device group")
            check(engine.gate.canPrepareLocalCommit(nostrId)) {
                "Another device-group change is waiting for relay confirmation"
            }
            val staged = groups.stageRename(slot, trimmed) ?: return@withLock true.also { refreshSnapshotLocked() }
            val applied = groups.applyStaged(staged)
            refreshSnapshotLocked()
            applied.event != null
        }
    }

    /** Toggles `keepWhileInactive` for [slot] via a roster update Commit. */
    suspend fun setKeepWhileInactive(slot: HexKey, keepWhileInactive: Boolean): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val nostrId = groups.deviceGroupNostrId() ?: error("No trusted device group")
            check(engine.gate.canPrepareLocalCommit(nostrId)) {
                "Another device-group change is waiting for relay confirmation"
            }
            val roster = checkNotNull(groups.roster()) { "Device roster is unavailable" }
            val entry = checkNotNull(roster.device(slot)) { "The roster does not list that device" }
            val nextSettings = if (keepWhileInactive) {
                entry.settings or DeviceEntryV1.KEEP_WHILE_INACTIVE
            } else {
                entry.settings and DeviceEntryV1.KEEP_WHILE_INACTIVE.inv()
            }
            if (nextSettings == entry.settings) {
                refreshSnapshotLocked()
                return@withLock true
            }
            val renameId = RandomInstance.bytes(DeviceRosterV1.RENAME_ID_SIZE).toHexKey()
            val updated = entry.copy(settings = nextSettings, renameId = renameId)
            val update = DeviceRosterUpdateV1.of(listOf(RosterOperationV1.SetDevice(updated))).encode()
            val staged = manager.groupManager.stageAppDataUpdate(nostrId, DeviceRosterV1.COMPONENT_ID, update)
            val applied = groups.applyStaged(MarmotDeviceGroupManager.Staged(nostrId, staged))
            refreshSnapshotLocked()
            applied.event != null
        }
    }

    /** Toggles `bringHistory` for [slot] via a roster update Commit. */
    suspend fun setBringHistory(slot: HexKey, bringHistory: Boolean): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val nostrId = groups.deviceGroupNostrId() ?: error("No trusted device group")
            check(engine.gate.canPrepareLocalCommit(nostrId)) {
                "Another device-group change is waiting for relay confirmation"
            }
            val roster = checkNotNull(groups.roster()) { "Device roster is unavailable" }
            val entry = checkNotNull(roster.device(slot)) { "The roster does not list that device" }
            val nextSettings = if (bringHistory) {
                entry.settings or DeviceEntryV1.BRING_HISTORY
            } else {
                entry.settings and DeviceEntryV1.BRING_HISTORY.inv()
            }
            if (nextSettings == entry.settings) {
                refreshSnapshotLocked()
                return@withLock true
            }
            val renameId = RandomInstance.bytes(DeviceRosterV1.RENAME_ID_SIZE).toHexKey()
            val updated = entry.copy(settings = nextSettings, renameId = renameId)
            val update = DeviceRosterUpdateV1.of(listOf(RosterOperationV1.SetDevice(updated))).encode()
            val staged = manager.groupManager.stageAppDataUpdate(nostrId, DeviceRosterV1.COMPONENT_ID, update)
            val applied = groups.applyStaged(MarmotDeviceGroupManager.Staged(nostrId, staged))
            refreshSnapshotLocked()
            applied.event != null
        }
    }

    /** Removes a sibling device from the device group (Phase 2: roster/device-group removal only). */
    suspend fun removeDevice(slot: HexKey): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val trust = groups.trust()
            check(slot != trust.ownSlot) { "Cannot remove this device from itself" }
            val nostrId = groups.deviceGroupNostrId() ?: error("No trusted device group")
            check(engine.gate.canPrepareLocalCommit(nostrId)) {
                "Another device-group change is waiting for relay confirmation"
            }
            pendingRemovalSlots += slot
            try {
                val staged = groups.stageRemoveDevice(slot, clock())
                val applied = groups.applyStaged(staged)
                if (applied.event != null) {
                    pendingRemovalSlots -= slot
                }
                refreshSnapshotLocked()
                applied.event != null
            } catch (t: Throwable) {
                pendingRemovalSlots -= slot
                refreshSnapshotLocked()
                throw t
            }
        }
    }

    /** Clears only this profile's local device-group link copy without disturbing other profiles. */
    suspend fun completeLocalUnlink(): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val stores = deviceStores
            if (stores != null) {
                stores.loadPendingLinkWelcomes().forEach { pending ->
                    stores.removePendingLinkWelcome(pending.eventId)
                }
                clearPendingInboundLinkWelcomesLocked()
                stores.clearWorkAndHistory()
            }
            groups.resetLocalCopy()
            transientIncompleteHistoryChats.clear()
            newDevice = null
            existing = null
            publications.clear()
            pendingPairingWraps.clear()
            incomingPrompts.clear()
            pendingRemovalSlots.clear()
            keyPackageFetchRequested.clear()
            linkedSessionId = null
            newDevicePhase = NewDevicePairingPhase.Idle
            refreshSnapshotLocked()
        }
    }

    /** Retries any durably retained inbound device-link Welcomes after engine startup. */
    suspend fun flushPendingInboundLinkWelcomes() = mutex.withLock {
        check(engine.isActive) { "The profile's Marmot engine has been retired" }
        flushPendingInboundLinkWelcomesLocked()
        refreshSnapshotLocked()
    }

    /** Retries any durably persisted device-link Welcomes whose Add commits have applied. */
    suspend fun flushPendingWelcomes() = mutex.withLock {
        check(engine.isActive) { "The profile's Marmot engine has been retired" }
        flushPendingWelcomesLocked()
        refreshSnapshotLocked()
    }

    /** Completes a pending post-Welcome first Commit if the device group is ready to stage it. */
    internal suspend fun completePendingFirstCommit() = mutex.withLock {
        check(engine.isActive) { "The profile's Marmot engine has been retired" }
        completePendingFirstCommitLocked()
        refreshSnapshotLocked()
    }

    /** Waits for any in-flight router operation to leave its critical section during retirement. */
    internal suspend fun awaitIdle() = mutex.withLock {}

    /** Handles pairing and a reserved device-link Welcome; ordinary wraps return false. */
    suspend fun onGiftWrap(wrap: GiftWrapEvent): Boolean =
        onGiftWrapOutcome(wrap) != DeviceGroupRouteOutcome.NOT_HIDDEN

    internal suspend fun onGiftWrapOutcome(wrap: GiftWrapEvent): DeviceGroupRouteOutcome {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            processGiftWrapLocked(wrap, fromPendingReplay = false).also { outcome ->
                if (outcome != DeviceGroupRouteOutcome.NOT_HIDDEN) {
                    refreshSnapshotLocked()
                }
            }
        }
    }

    private suspend fun processGiftWrapLocked(
        wrap: GiftWrapEvent,
        fromPendingReplay: Boolean,
    ): DeviceGroupRouteOutcome {
        DeviceGroupDelivery.unwrapPairing(wrap, manager.signer)?.let { received ->
            onPairing(received.message, received.createdAt)
            return DeviceGroupRouteOutcome.CONSUMED
        }
        return when (val unwrapped = DeviceGroupDelivery.unwrapWelcomeEnvelope(wrap, manager.signer)) {
            null -> DeviceGroupRouteOutcome.NOT_HIDDEN
            is DeviceGroupDelivery.UnwrappedWelcome.Legacy -> {
                val welcome = unwrapped.welcome
                val reserved = groups.isReservedForLink(welcome.keyPackageEventId())
                val confirmedGroup = welcome.nostrGroupId()?.let { groups.isOwnDeviceGroup(it) } == true
                if (!reserved && !confirmedGroup) return DeviceGroupRouteOutcome.NOT_HIDDEN
                val trust = groups.trust()
                val pending = if (reserved) trust.pendingLink else null
                val activeSessionId = newDevice?.sessionId ?: trust.pendingLink?.link?.sessionId
                val welcomeBytes = if (pending != null) {
                    runCatching { Base64.decode(welcome.welcomeBase64()) }.getOrNull()
                } else {
                    null
                }
                val bundle = pending?.let {
                    runCatching { it.link.keyPackageRef.hexToByteArray() }.getOrNull()
                        ?.let { refBytes -> manager.keyPackageRotationManager.findBundleByRef(refBytes) }
                }
                if (pending != null) cleanupOrphanedPendingLinkGroupLocked(pending)
                handleDeviceLinkWelcomeResultLocked(
                    result = manager.ingestWelcome(welcome),
                    activeSessionId = activeSessionId,
                    wrap = wrap,
                    pending = pending,
                    welcomeBytes = welcomeBytes,
                    bundle = bundle,
                    fromPendingReplay = fromPendingReplay,
                )
            }
            is DeviceGroupDelivery.UnwrappedWelcome.Pq -> {
                val (bundle, payload) = manager.inboundProcessor
                    .pqWelcomeTarget(unwrapped.rumor, manager.signer.pubKey)
                    .getOrNull() ?: return DeviceGroupRouteOutcome.NOT_HIDDEN
                val ref = bundle.keyPackage.reference()
                val refHex = ref.toHexKey()
                val eventId = manager.keyPackageRotationManager.eventIdForRef(ref)
                val trust = groups.trust()
                val reserved = eventId != null && groups.isReservedForLink(eventId)
                val alreadyLinked = trust.linkedKeyPackageRef == refHex || trust.move?.linkedKeyPackageRef == refHex
                if (!reserved && !alreadyLinked) return DeviceGroupRouteOutcome.NOT_HIDDEN
                if (alreadyLinked && !reserved) {
                    completePendingFirstCommitLocked()
                    if (trust.pendingLink == null) clearPendingInboundLinkWelcomesLocked()
                    DeviceGroupRouteOutcome.CONSUMED
                } else {
                    val pending = trust.pendingLink
                    val activeSessionId = newDevice?.sessionId ?: pending?.link?.sessionId
                    if (pending != null) cleanupOrphanedPendingLinkGroupLocked(pending)
                    handleDeviceLinkWelcomeResultLocked(
                        result = manager.ingestPqWelcome(unwrapped.rumor),
                        activeSessionId = activeSessionId,
                        wrap = wrap,
                        pending = pending,
                        welcomeBytes = payload.mlsWelcome,
                        bundle = bundle,
                        fromPendingReplay = fromPendingReplay,
                    )
                }
            }
        }
    }

    private suspend fun handleDeviceLinkWelcomeResultLocked(
        result: MarmotIngestResult,
        activeSessionId: HexKey?,
        wrap: GiftWrapEvent,
        pending: DeviceGroupTrust.PendingLink?,
        welcomeBytes: ByteArray?,
        bundle: KeyPackageBundle?,
        fromPendingReplay: Boolean,
    ): DeviceGroupRouteOutcome = when (result) {
        is MarmotIngestResult.JoinedGroup -> {
            newDevice = null
            linkedSessionId = activeSessionId
            newDevicePhase = NewDevicePairingPhase.FinishingFirstCommit(activeSessionId)
            completePendingFirstCommitLocked()
            clearPendingInboundLinkWelcomesLocked()
            DeviceGroupRouteOutcome.CONSUMED
        }
        is MarmotIngestResult.Failure -> {
            val canRetry = pending != null &&
                clock() < pending.waitUntil &&
                welcomeBytes != null &&
                bundle != null &&
                DeviceGroupRoutingGuard.isValidPendingLinkWelcome(welcomeBytes, bundle, pending.link)
            if (!canRetry || pending == null) {
                logger.w("Device-link Welcome failed closed: ${result.message}")
                DeviceGroupRouteOutcome.CONSUMED
            } else {
                cleanupOrphanedPendingLinkGroupLocked(pending)
                if (fromPendingReplay) {
                    logger.w("Retrying retained device-link Welcome later after failure: ${result.message}")
                    DeviceGroupRouteOutcome.DEFER_RETRY
                } else {
                    val stores = deviceStores
                    if (stores == null) {
                        logger.w("Deferring device-link Welcome without local store after retryable failure: ${result.message}")
                        DeviceGroupRouteOutcome.DEFER_RETRY
                    } else {
                        try {
                            stores.savePendingInboundLinkWelcome(
                                PendingInboundLinkWelcome(
                                    eventId = wrap.id,
                                    keyPackageRef = pending.link.keyPackageRef,
                                    expiresAt = pending.waitUntil,
                                    eventJson = wrap.toJson(),
                                ),
                            )
                            logger.w("Retained device-link Welcome ${wrap.id.take(8)}… after retryable failure: ${result.message}")
                            DeviceGroupRouteOutcome.CONSUMED
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                            throw e
                        } catch (t: Throwable) {
                            logger.w("Failed to retain device-link Welcome after retryable failure; deferring sync ack: ${t.message}", t)
                            DeviceGroupRouteOutcome.DEFER_RETRY
                        }
                    }
                }
            }
        }
        else -> {
            completePendingFirstCommitLocked()
            DeviceGroupRouteOutcome.CONSUMED
        }
    }

    /**
     * Rolls back an orphaned MLS group adopted by `joinLinkWelcome` when persisting trust (or
     * recovering after a crash between `adoptJoinedDeviceGroup` and `saveTrust`) left `pendingLink`
     * open and `trustedNostrGroupId` unset, so replay can re-adopt cleanly without hitting
     * `Group <nostrGroupId> already exists`.
     */
    private suspend fun cleanupOrphanedPendingLinkGroupLocked(pending: DeviceGroupTrust.PendingLink) {
        val trust = groups.trust()
        val protectedIds = setOfNotNull(
            trust.trustedNostrGroupId?.lowercase(),
            trust.move?.nostrGroupId?.lowercase(),
        )
        val targetMlsGroupId = pending.link.deviceGroupId.lowercase()
        for (nostrGroupId in manager.groupManager.activeGroupIds()) {
            if (nostrGroupId.lowercase() in protectedIds) continue
            val mlsGroupId = manager.groupManager.getGroup(nostrGroupId)?.groupId?.toHexKey()?.lowercase()
            if (mlsGroupId != targetMlsGroupId) continue
            val isOrdinaryRoom = database.chatRoomDao().exists(database.marmotRoutingDao().chatRoomIdFor(nostrGroupId))
            if (isOrdinaryRoom) continue
            runCatching {
                manager.groupManager.removeGroupState(nostrGroupId)
                manager.subscriptionManager.unsubscribeGroup(nostrGroupId)
            }.onFailure { t ->
                if (t is CancellationException) throw t
                if (t is mobi.giza.compose.security.DatabaseStateRollbackException) throw t
                logger.w("Failed to clean up orphaned partial-join device group ${nostrGroupId.take(8)}…: ${t.message}", t)
            }
        }
    }

    private suspend fun flushPendingInboundLinkWelcomesLocked() {
        val stores = deviceStores ?: return
        val pending = stores.loadPendingInboundLinkWelcomes()
        if (pending.isEmpty()) return
        val now = clock()
        for (entry in pending) {
            val trustPending = groups.trust().pendingLink
            if (trustPending == null || entry.keyPackageRef != trustPending.link.keyPackageRef || now >= entry.expiresAt) {
                stores.removePendingInboundLinkWelcome(entry.eventId)
                continue
            }
            val wrap = runCatching { Event.fromJson(entry.eventJson) as? GiftWrapEvent }.getOrNull()
            if (wrap == null) {
                stores.removePendingInboundLinkWelcome(entry.eventId)
                continue
            }
            val outcome = processGiftWrapLocked(wrap, fromPendingReplay = true)
            if (outcome != DeviceGroupRouteOutcome.DEFER_RETRY || groups.trust().pendingLink == null) {
                stores.removePendingInboundLinkWelcome(entry.eventId)
            }
        }
    }

    private suspend fun clearPendingInboundLinkWelcomesLocked() {
        val stores = deviceStores ?: return
        runCatching { stores.clearPendingInboundLinkWelcomes() }
            .onFailure { t ->
                if (t is CancellationException) throw t
                if (t is mobi.giza.compose.security.DatabaseStateRollbackException) throw t
                logger.w("Failed to clear pending inbound link Welcomes: ${t.message}", t)
            }
    }

    /** Handles hidden kind:445 traffic before ordinary indexing, with no generic-storage fallback. */
    suspend fun onGroupEvent(event: GroupEvent): Boolean {
        engine.ensureRestored()
        return mutex.withLock {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val groupId = event.groupId() ?: return@withLock false
            if (!groups.isOwnDeviceGroup(groupId)) return@withLock false
            // If an earlier work-store persistence failed, flush it durably BEFORE ingesting again
            // (so a duplicate kind:445 redelivery can never silently mark volatile work as processed).
            if (deviceStores?.hasPendingWorkSaveFailure() == true) {
                deviceStores.flushPendingWorkSaveIfNeeded()
            }
            deviceStores?.clearWorkSaveFailure()
            val ingestResult = manager.ingest(event)
            deviceStores?.consumeWorkSaveFailure()?.let { failure ->
                engine.scheduleHistoryRecoveryPump()
                throw failure
            }
            var recoveryError = false
            when (ingestResult) {
                is MarmotIngestResult.Failure -> logger.w("Hidden group event failed closed: ${ingestResult.message}")
                else -> {
                    val now = clock()
                    recoveryError = importPendingHistoryLocked(now) || recoveryError
                    recoveryError = flushPendingHistoryDeliveriesLocked(now) || recoveryError
                    recoveryError = deliverOwedHistoryLocked(now) || recoveryError
                    recoveryError = flushPendingHistoryDeliveriesLocked(now) || recoveryError
                }
            }
            refreshSnapshotLocked(historyRecoveryError = recoveryError)
            if (_state.value.historyStatus.hasPendingWork) {
                engine.scheduleHistoryRecoveryPump()
            }
            true
        }
    }

    private suspend fun onPairing(message: PairingMessage, createdAt: Long) {
        val now = clock()
        newDevice?.takeIf { it.sessionId == message.sessionId }?.let { session ->
            when (val event = session.receive(message, now)) {
                is NewDevicePairing.Event.Reveal -> {
                    val ack = publishRetained(session.sessionId, PairingPhase.REVEAL, event.reveal)
                    val emojis = session.code(now)?.map(SasEmojiSymbol::of).orEmpty()
                    newDevicePhase = NewDevicePairingPhase.Comparing(
                        sessionId = session.sessionId,
                        emojis = emojis,
                        otherDeviceConfirmed = false,
                        revealPendingAck = !ack,
                    )
                }
                NewDevicePairing.Event.PeerConfirmed -> {
                    val current = newDevicePhase
                    if (current is NewDevicePairingPhase.Comparing && current.sessionId == session.sessionId) {
                        newDevicePhase = current.copy(otherDeviceConfirmed = true)
                    }
                }
                is NewDevicePairing.Event.Linked -> {
                    groups.recordLink(event.link, now)
                    val ack = publishRetained(session.sessionId, PairingPhase.CONFIRM_NEW, event.confirm)
                    newDevicePhase = NewDevicePairingPhase.WaitingForWelcome(
                        sessionId = session.sessionId,
                        confirmPendingAck = !ack,
                    )
                }
                is NewDevicePairing.Event.Ended -> {
                    pendingPairingWraps.keys.filter { it.first == session.sessionId }.forEach { pendingPairingWraps.remove(it) }
                    groups.cancelLink(session.sessionId)
                    clearPendingInboundLinkWelcomesLocked()
                    event.cancel?.let { cancel ->
                        val wrap = DeviceGroupDelivery.wrapPairing(cancel, manager.signer, now)
                        if (!publisher.publish(wrap, relays())) logger.w("Pairing ${cancel.kind} was not acknowledged")
                    }
                    newDevicePhase = NewDevicePairingPhase.Ended(session.sessionId, DeviceLinkEndReason.of(event.reason))
                    newDevice = null
                }
                else -> Unit
            }
            return
        }
        val trust = groups.trust()
        if ((trust.unlinked || trust.pendingLink != null || newDevice != null) && message is PairingMessage.Request) {
            return
        }
        val pairing = existing()
        when (val event = pairing.receive(message, createdAt, now)) {
            is ExistingDevicePairing.Event.Requested -> {
                val request = message as PairingMessage.Request
                if (isOwnOrKnownDeviceRequestLocked(request)) {
                    pairing.cancel(event.sessionId)
                    return
                }
                incomingPrompts[event.sessionId] = IncomingPrompt(
                    sessionId = event.sessionId,
                    keyPackageEventId = request.keyPackageEventId,
                    keyPackageRef = request.keyPackageRef,
                    requestedAt = createdAt,
                    state = if (event.competing) {
                        IncomingLinkRequestState.CompetingRequests
                    } else {
                        IncomingLinkRequestState.Preparing
                    },
                )
                if (event.competing) {
                    markCompetingPromptsLocked(now)
                } else {
                    answerPairingLocked(event.sessionId)
                }
            }
            is ExistingDevicePairing.Event.CodeReady -> {
                val emojis = pairing.code(event.sessionId, now)?.map(SasEmojiSymbol::of)
                if (emojis != null) {
                    incomingPrompts[event.sessionId]?.state = IncomingLinkRequestState.Comparing(
                        emojis = emojis,
                        canApprove = pairing.canOfferLink(event.sessionId, now),
                    )
                }
            }
            is ExistingDevicePairing.Event.Linked -> {
                try {
                    approve(event)
                    incomingPrompts[event.link.sessionId]?.state = IncomingLinkRequestState.WaitingForFirstCommit
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    logger.w("Approving confirmed device link failed: ${t.message}", t)
                    incomingPrompts[event.link.sessionId]?.state =
                        IncomingLinkRequestState.Ended(DeviceLinkEndReason.LINK_FAILED)
                }
            }
            is ExistingDevicePairing.Event.Ended -> {
                pendingPairingWraps.keys.filter { it.first == event.sessionId }.forEach { pendingPairingWraps.remove(it) }
                event.cancel?.let { cancel ->
                    val wrap = DeviceGroupDelivery.wrapPairing(cancel, manager.signer, now)
                    if (!publisher.publish(wrap, relays())) logger.w("Pairing ${cancel.kind} was not acknowledged")
                }
                incomingPrompts[event.sessionId]?.state =
                    IncomingLinkRequestState.Ended(DeviceLinkEndReason.of(event.reason))
                reconcileLivePromptsAfterChangeLocked(now)
            }
            else -> Unit
        }
    }

    private suspend fun isOwnOrKnownDeviceRequestLocked(request: PairingMessage.Request): Boolean {
        val trust = groups.trust()
        if (trust.linkedKeyPackageRef == request.keyPackageRef) return true
        val refBytes = runCatching { request.keyPackageRef.hexToByteArray() }.getOrNull()
        if (refBytes != null && manager.keyPackageRotationManager.findBundleByRef(refBytes) != null) return true
        val wire = database.nostrEventDao().getNostrEventById(request.keyPackageEventId) ?: return false
        val slot = wire.tags.firstOrNull { it.size >= 2 && it[0] == "d" }?.get(1) ?: return false
        return slot == trust.ownSlot || groups.roster()?.device(slot) != null
    }

    private fun markCompetingPromptsLocked(now: Long) {
        val liveIds = existing?.liveRequests(now)?.map { it.sessionId }?.toSet().orEmpty()
        incomingPrompts.forEach { (id, prompt) ->
            if (id in liveIds &&
                prompt.state !is IncomingLinkRequestState.Ended &&
                prompt.state !is IncomingLinkRequestState.Linked &&
                prompt.state !is IncomingLinkRequestState.WaitingForFirstCommit
            ) {
                prompt.state = IncomingLinkRequestState.CompetingRequests
            }
        }
    }

    private fun reconcileLivePromptsAfterChangeLocked(now: Long) {
        val pairing = existing ?: return
        val competing = pairing.competingRequests(now)
        if (competing) {
            markCompetingPromptsLocked(now)
            return
        }
        val liveMap = pairing.liveRequests(now).associateBy { it.sessionId }
        incomingPrompts.forEach { (id, prompt) ->
            if (id !in liveMap) return@forEach
            when (prompt.state) {
                IncomingLinkRequestState.CompetingRequests -> {
                    val code = pairing.code(id, now)?.map(SasEmojiSymbol::of)
                    prompt.state = if (code != null) {
                        IncomingLinkRequestState.Comparing(code, pairing.canOfferLink(id, now))
                    } else if (liveMap[id]?.answered == true) {
                        IncomingLinkRequestState.Preparing
                    } else {
                        IncomingLinkRequestState.Preparing
                    }
                }
                is IncomingLinkRequestState.Comparing -> {
                    val code = pairing.code(id, now)?.map(SasEmojiSymbol::of)
                    if (code != null) {
                        prompt.state = IncomingLinkRequestState.Comparing(code, pairing.canOfferLink(id, now))
                    }
                }
                else -> Unit
            }
        }
    }

    private suspend fun approve(event: ExistingDevicePairing.Event.Linked) {
        val publication = publications[event.link.sessionId] ?: error("Confirmed link has no validated KeyPackage")
        val newDeviceSlot = publication.newDeviceSlot
        val prompt = incomingPrompts[event.link.sessionId]
        val newDeviceLabel = prompt?.approvedLabel
            ?: boundedDeviceLabel(defaultDeviceLabel()).ifBlank { "Device" }
        val ownDeviceLabel = boundedDeviceLabel(defaultDeviceLabel()).ifBlank { "Device" }
        val staged = groups.approve(
            link = event.link,
            keyPackageMessage = publication.keyPackageBytes,
            newDeviceSlot = newDeviceSlot,
            label = newDeviceLabel,
            now = clock(),
            ownLabel = ownDeviceLabel,
        )
        val epochBefore = manager.groupManager.getGroup(staged.nostrGroupId)?.epoch
        val minEpoch = if (staged.isFounding) 0L else (epochBefore ?: 0L) + 1L
        val keyPackageEventId = staged.linkKeyPackageEventId
        val relaySet = relays()
        val wrappedWelcome = if (staged.welcomeBytes != null && keyPackageEventId != null) {
            DeviceGroupDelivery.wrapWelcome(
                welcomeBytes = checkNotNull(staged.welcomeBytes),
                recipientPubKey = manager.signer.pubKey,
                keyPackageEventId = keyPackageEventId,
                relays = relaySet.toList(),
                nostrGroupId = staged.nostrGroupId,
                signer = manager.signer,
                createdAt = clock(),
            )
        } else {
            null
        }
        if (wrappedWelcome != null && deviceStores != null) {
            val expiresAt = DisappearingMessages.expirationOf(wrappedWelcome.giftWrapEvent.tags, clock()) ?: (clock() + 1)
            deviceStores.savePendingLinkWelcome(
                PendingLinkWelcome(
                    eventId = wrappedWelcome.giftWrapEvent.id,
                    nostrGroupId = staged.nostrGroupId,
                    minEpoch = minEpoch,
                    relays = relaySet.map { it.url },
                    expiresAt = expiresAt,
                    eventJson = wrappedWelcome.giftWrapEvent.toJson(),
                ),
            )
        }
        val applied = groups.applyStaged(staged)
        if (deviceStores != null) {
            flushPendingWelcomesLocked()
        } else if (applied.welcome != null && wrappedWelcome != null) {
            if (!publisher.publish(wrappedWelcome.giftWrapEvent, relaySet)) {
                logger.w("Device-link Welcome was not acknowledged")
            }
        }
    }

    private suspend fun flushPendingWelcomesLocked() {
        val stores = deviceStores ?: return
        val pending = stores.loadPendingLinkWelcomes()
        if (pending.isEmpty()) return
        val now = clock()
        for (entry in pending) {
            if (now >= entry.expiresAt) {
                stores.removePendingLinkWelcome(entry.eventId)
                continue
            }
            val group = manager.groupManager.getGroup(entry.nostrGroupId)
            if (group == null || group.epoch < entry.minEpoch) continue
            val targets = entry.relays.mapNotNull { RelayUrlNormalizer.normalizeOrNull(it) }.toSet().ifEmpty { relays() }
            val event = Event.fromJson(entry.eventJson)
            if (publisher.publish(event, targets)) {
                stores.removePendingLinkWelcome(entry.eventId)
            } else {
                logger.w("Device-link Welcome ${entry.eventId.take(8)} was not acknowledged")
            }
        }
    }

    private suspend fun completePendingFirstCommitLocked() {
        if (!groups.firstCommitDue()) return
        val groupId = groups.deviceGroupNostrId() ?: return
        if (!engine.gate.canPrepareLocalCommit(groupId)) return
        groups.applyStaged(groups.stageFirstCommit())
    }

    private sealed interface OwedBuildResult {
        data object Drop : OwedBuildResult
        data object Defer : OwedBuildResult
        data class Ready(
            val deliveries: List<PendingHistoryDelivery>,
            val truncated: Boolean,
        ) : OwedBuildResult
    }

    private suspend fun ownLeafTaggedLocked(): Boolean {
        val nostrId = groups.deviceGroupNostrId() ?: return false
        val group = manager.groupManager.getGroup(nostrId) ?: return false
        val view = group.view()
        val leaf = view.leafNode(view.myLeafIndex) ?: return false
        val roster = groups.roster() ?: return false
        return DeviceTagV1.read(leaf, roster, group.cipherSuite) == DeviceTagV1.Claim.Device(groups.trust().ownSlot)
    }

    private suspend fun buildDeliveriesForOwedLocked(
        owed: DeviceGroupWork.OwedHistory,
        roster: DeviceRosterV1,
        now: Long,
        relayUrls: List<String>,
        expiresAt: Long,
    ): OwedBuildResult {
        val deviceGroupId = groups.deviceGroupNostrId() ?: return OwedBuildResult.Defer
        val deviceGroup = manager.groupManager.getGroup(deviceGroupId) ?: return OwedBuildResult.Defer
        val suite = deviceGroup.cipherSuite
        val ownSlot = groups.trust().ownSlot
        val entry = roster.device(owed.slot)
        val historyKey = entry?.historyKey?.takeIf { HistoryKeys.fits(it, suite) }?.hexToByteArray()
        val group = manager.groupManager.getGroup(owed.chat)
        val chat = group?.groupId?.toHexKey()
        if (
            entry == null ||
            !entry.bringHistory ||
            historyKey == null ||
            chat == null ||
            !isValidHistoryChatId(chat)
        ) {
            return OwedBuildResult.Drop
        }
        return try {
            val epochs = manager.storedEpochs(owed.chat)
            val expiries = manager.messageExpiries(owed.chat)
            val events = manager.loadStoredMessages(owed.chat)
                .mapNotNull { json ->
                    val event = Event.fromJsonOrNull(json) ?: return@mapNotNull null
                    val epoch = epochs[event.id] ?: return@mapNotNull null
                    if (MarmotDeviceGroupKinds.isDeviceGroupKind(event.kind)) return@mapNotNull null
                    val expiry = expiries[event.id]
                    if (expiry != null && expiry <= now) return@mapNotNull null
                    val attKeys = attachmentKeysOfLocked(owed.chat, event)
                    HistoryEvent(
                        event = event,
                        epoch = epoch,
                        retention = expiry?.let { (it - event.createdAt).coerceAtLeast(1L) },
                        grant = null,
                        keys = attKeys,
                    )
                }
                .distinctBy { it.event.id }
                .sortedBy { it.position }

            val inline = if (events.isEmpty()) {
                emptyList()
            } else {
                HistoryBundles.split(chat, events, HistoryBundles.inlineMaxPlaintext(suite))
            }
            val uploader = groups.historyBlobUploader
            val outboundEvents = ArrayList<PendingHistoryDelivery>()
            val truncated: Boolean
            if (inline.size <= MarmotDeviceGroupManager.MAX_HISTORY_BUNDLES || uploader == null) {
                truncated = inline.size > MarmotDeviceGroupManager.MAX_HISTORY_BUNDLES
                for (plaintext in inline.takeLast(MarmotDeviceGroupManager.MAX_HISTORY_BUNDLES)) {
                    val (key, ciphertext) = HistoryBundles.encrypt(plaintext.encodeToByteArray())
                    val sealed = HistoryDelivery.seal(
                        historyKey,
                        ownSlot,
                        owed.slot,
                        chat,
                        key,
                        HistoryDelivery.hash(ciphertext),
                        suite,
                    )
                    val content = HistoryDelivery(ownSlot, owed.slot, chat, sealed, ciphertext, null).content()
                    if (content.encodeToByteArray().size > HistoryDelivery.MAX_CONTENT_BYTES) continue
                    outboundEvents += buildPendingHistoryDeliveryLocked(deviceGroupId, owed.chat, content, now, relayUrls, expiresAt)
                }
            } else {
                val blossomBundles = HistoryBundles.split(chat, events, MarmotDeviceGroupManager.BLOSSOM_BUNDLE_MAX_PLAINTEXT)
                truncated = blossomBundles.size > MarmotDeviceGroupManager.MAX_HISTORY_BUNDLES
                for (plaintext in blossomBundles.takeLast(MarmotDeviceGroupManager.MAX_HISTORY_BUNDLES)) {
                    val (key, ciphertext) = HistoryBundles.encrypt(plaintext.encodeToByteArray())
                    val hash = HistoryDelivery.hash(ciphertext)
                    val servers = try {
                        uploader(ciphertext)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                        throw e
                    } catch (t: Throwable) {
                        logger.w("Blossom history upload failed for ${owed.chat.take(8)}…: ${t.message}", t)
                        null
                    }?.filter { HistoryDelivery.isServerUrl(it) }
                        ?.distinct()
                        ?.take(HistoryDelivery.MAX_SERVERS)
                    if (servers.isNullOrEmpty()) return OwedBuildResult.Defer
                    val sealed = HistoryDelivery.seal(historyKey, ownSlot, owed.slot, chat, key, hash, suite)
                    val content = HistoryDelivery(ownSlot, owed.slot, chat, sealed, null, servers).content()
                    outboundEvents += buildPendingHistoryDeliveryLocked(deviceGroupId, owed.chat, content, now, relayUrls, expiresAt)
                }
            }
            OwedBuildResult.Ready(deliveries = outboundEvents, truncated = truncated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
            throw e
        } catch (t: Throwable) {
            logger.w("Building owed history for ${owed.chat.take(8)}… failed; leaving owed intact: ${t.message}", t)
            OwedBuildResult.Defer
        }
    }

    private suspend fun attachmentKeysOfLocked(
        nostrGroupId: HexKey,
        event: Event,
    ): List<HistoryAttachmentKey> {
        val references = HistoryBundles.mediaReferences(event)
        if (references.isEmpty()) return emptyList()
        val secret = manager.mediaSecretForMessage(nostrGroupId, event.id)
        return references.mapNotNull { reference ->
            val hash = reference.ciphertextSha256.toHexKey()
            val key = secret?.let { EncryptedMediaV2.fileKeyOf(it, reference) }
                ?: groups.importedFileKey(nostrGroupId, hash)
                ?: deviceStores?.retainedOverflowAttachmentKey(nostrGroupId, hash)
                ?: return@mapNotNull null
            HistoryAttachmentKey(hash, key.toHexKey())
        }
    }

    private suspend fun buildPendingHistoryDeliveryLocked(
        deviceGroupId: HexKey,
        chatNostrGroupId: HexKey,
        content: String,
        now: Long,
        relayUrls: List<String>,
        expiresAt: Long,
    ): PendingHistoryDelivery {
        val pubKey = manager.signer.pubKey.lowercase()
        val id = EventHasher.hashId(pubKey, now, HistoryDelivery.KIND, emptyArray(), content)
        val rumor = Event(
            id = id,
            pubKey = pubKey,
            createdAt = now,
            kind = HistoryDelivery.KIND,
            tags = emptyArray(),
            content = content,
            sig = "",
        )
        val outbound = manager.buildGroupMessage(deviceGroupId, rumor)
        return PendingHistoryDelivery(
            eventId = outbound.signedEvent.id,
            chatNostrGroupId = chatNostrGroupId,
            relays = relayUrls,
            expiresAt = expiresAt,
            eventJson = outbound.signedEvent.toJson(),
        )
    }

    private fun isValidHistoryChatId(chat: String): Boolean =
        chat.length in 2..512 &&
            chat.length % 2 == 0 &&
            chat.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    /**
     * Builds and atomically commits owed history one owed entry at a time against actual
     * remaining outbound queue capacity so >256-bundle multi-room backlogs drain in bounded
     * chunks without ever stalling, evicting, or losing owed entries on build errors/cancellation.
     *
     * Returns `true` if a transient failure occurred (signaling the recovery pump to retry).
     */
    private suspend fun deliverOwedHistoryLocked(now: Long): Boolean {
        val stores = deviceStores
        if (stores == null) {
            val targets = relays()
            val built = try {
                groups.historyDeliveries(now)
            } catch (e: CancellationException) {
                throw e
            } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                throw e
            } catch (t: Throwable) {
                logger.w("Building owed history deliveries failed: ${t.message}", t)
                return true
            }
            for (outbound in built) {
                if (!publisher.publish(outbound.signedEvent, targets)) {
                    logger.w("History delivery ${outbound.signedEvent.id.take(8)}… was not acknowledged")
                }
            }
            return false
        }

        if (stores.isWorkScrubbedUntilRelink()) return false
        try {
            stores.flushPendingWorkSaveIfNeeded()
        } catch (e: CancellationException) {
            throw e
        } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
            throw e
        } catch (t: Throwable) {
            logger.w("Flushing prior failed device-group work save failed: ${t.message}", t)
            return true
        }

        val owedList = try {
            stores.work.load()?.owed.orEmpty().filterNot { stores.isOwedConsumedInProcess(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
            throw e
        } catch (t: Throwable) {
            logger.w("Loading owed history failed: ${t.message}", t)
            return true
        }
        if (owedList.isEmpty()) return false

        val roster = groups.roster() ?: return false
        if (!ownLeafTaggedLocked()) return false

        val targets = relays()
        val relayUrls = targets.map { it.url }
        val expiresAt = now + HistoryDelivery.LIFETIME_SECS
        var hadTransientError = false

        for (owed in owedList) {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            if (now >= owed.owedAt + HistoryDelivery.LIFETIME_SECS) {
                try {
                    stores.commitOwedHistoryDeliveriesAtomically(owed, emptyList())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                    throw e
                } catch (t: Throwable) {
                    logger.w("Removing expired owed history failed: ${t.message}", t)
                    hadTransientError = true
                    break
                }
                continue
            }

            val capacity = try {
                stores.pendingHistoryCapacity()
            } catch (e: CancellationException) {
                throw e
            } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                throw e
            } catch (t: Throwable) {
                logger.w("Checking pending history capacity failed: ${t.message}", t)
                return true
            }
            val remainingSlots = DeviceGroupStores.MAX_PENDING_HISTORY_DELIVERIES - capacity.count
            val remainingBytes = DeviceGroupStores.MAX_PENDING_HISTORY_TOTAL_BYTES - capacity.totalBytes
            if (remainingSlots <= 0 || remainingBytes <= 0L) {
                logger.w("Pending history delivery queue is at capacity; deferring remaining owed history")
                break
            }

            when (val built = buildDeliveriesForOwedLocked(owed, roster, now, relayUrls, expiresAt)) {
                OwedBuildResult.Drop -> {
                    try {
                        stores.commitOwedHistoryDeliveriesAtomically(owed, emptyList())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                        throw e
                    } catch (t: Throwable) {
                        logger.w("Dropping ineligible owed history failed: ${t.message}", t)
                        hadTransientError = true
                        break
                    }
                }
                OwedBuildResult.Defer -> {
                    hadTransientError = true
                }
                is OwedBuildResult.Ready -> {
                    val encodedBytes = stores.estimatePendingHistoryDeliveriesBytes(built.deliveries)
                    if (built.deliveries.size > remainingSlots || encodedBytes > remainingBytes) {
                        logger.w(
                            "Remaining pending history queue capacity (slots=$remainingSlots, bytes=$remainingBytes) " +
                                "cannot fit ${built.deliveries.size} deliveries ($encodedBytes B) for ${owed.chat.take(8)}…; deferring",
                        )
                        break
                    }
                    try {
                        stores.commitOwedHistoryDeliveriesAtomically(owed, built.deliveries)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                        throw e
                    } catch (e: PendingHistoryCapacityException) {
                        logger.w("Pending history queue capacity reached during commit; deferring remaining owed: ${e.message}")
                        break
                    } catch (t: Throwable) {
                        logger.w("Atomic commit of owed history for ${owed.chat.take(8)}… failed: ${t.message}", t)
                        hadTransientError = true
                        break
                    }
                    val normalizedChat = owed.chat.lowercase()
                    if (built.truncated) {
                        transientIncompleteHistoryChats += normalizedChat
                    } else {
                        transientIncompleteHistoryChats -= normalizedChat
                    }
                    try {
                        stores.markHistoryIncomplete(normalizedChat, built.truncated)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                        throw e
                    } catch (t: Throwable) {
                        logger.w("Updating truncation flag for ${owed.chat.take(8)}… failed: ${t.message}", t)
                        hadTransientError = true
                    }
                }
            }
        }
        return hadTransientError
    }

    private suspend fun flushPendingHistoryDeliveriesLocked(now: Long): Boolean {
        val stores = deviceStores ?: return false
        val pending = try {
            stores.loadPendingHistoryDeliveries()
        } catch (e: CancellationException) {
            throw e
        } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
            throw e
        } catch (t: Throwable) {
            logger.w("Loading pending history deliveries failed: ${t.message}", t)
            return true
        }
        if (pending.isEmpty()) return false
        var hadTransientError = false
        for (entry in pending) {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            if (now >= entry.expiresAt) {
                try {
                    stores.removePendingHistoryDelivery(entry.eventId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                    throw e
                } catch (t: Throwable) {
                    logger.w("Removing expired pending history delivery failed: ${t.message}", t)
                    hadTransientError = true
                }
                continue
            }
            val targets = entry.relays.mapNotNull { RelayUrlNormalizer.normalizeOrNull(it) }.toSet().ifEmpty { relays() }
            val event = runCatching { Event.fromJson(entry.eventJson) }.getOrNull()
            if (event == null) {
                stores.removePendingHistoryDelivery(entry.eventId)
                continue
            }
            val ack = try {
                publisher.publish(event, targets)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logger.w("Publishing pending history delivery ${entry.eventId.take(8)}… failed: ${t.message}", t)
                hadTransientError = true
                false
            }
            if (ack) {
                try {
                    stores.removePendingHistoryDelivery(entry.eventId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                    throw e
                } catch (t: Throwable) {
                    logger.w("Removing acknowledged pending history delivery failed: ${t.message}", t)
                    hadTransientError = true
                }
            } else {
                logger.w("Pending history delivery ${entry.eventId.take(8)}… was not acknowledged")
            }
        }
        return hadTransientError
    }

    private suspend fun importPendingHistoryLocked(now: Long): Boolean {
        val stores = deviceStores
        if (stores?.isWorkScrubbedUntilRelink() == true) return false
        // Defer all kept & overflow imports whenever the roster is missing so transient
        // missing-roster states never prune recoverable history deliveries.
        val roster = groups.roster() ?: return false
        return try {
            groups.importKeptHistory(now, fetch = groups.historyBlobFetcher != null)
            groups.drainImportedHistory()
            importKeptOverflowDeliveriesLocked(now, roster)
        } catch (e: CancellationException) {
            throw e
        } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
            throw e
        } catch (t: Throwable) {
            logger.w("Importing kept history deliveries failed: ${t.message}", t)
            true
        }
    }

    private suspend fun importKeptOverflowDeliveriesLocked(
        now: Long,
        roster: DeviceRosterV1,
    ): Boolean {
        val stores = deviceStores ?: return false
        val overflow = stores.loadKeptHistoryOverflow()
        if (overflow.isEmpty()) return false
        val fetcher = groups.historyBlobFetcher
        var hadTransientError = false
        for (entry in overflow) {
            check(engine.isActive) { "The profile's Marmot engine has been retired" }
            val hashHex = entry.hash.toHexKey()
            val delivery = HistoryDelivery.parse(entry.content)
            if (delivery == null || now >= entry.readAt + HistoryDelivery.LIFETIME_SECS || roster.device(delivery.from) == null) {
                stores.removeKeptHistoryOverflow(hashHex)
                continue
            }
            val nostrId = manager.groupManager.activeGroupIds().firstOrNull { id ->
                manager.groupManager.getGroup(id)?.groupId?.toHexKey().equals(delivery.chat, ignoreCase = true)
            } ?: continue
            val ciphertext = delivery.bundle ?: if (fetcher != null) {
                var fetched: ByteArray? = null
                for (server in delivery.blossom.orEmpty()) {
                    val bytes = try {
                        fetcher(HistoryDelivery.blobUrl(server, entry.hash), MAX_OVERFLOW_BUNDLE_CIPHERTEXT)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                        throw e
                    } catch (t: Throwable) {
                        logger.w("Fetching overflow history blob from $server failed: ${t.message}", t)
                        null
                    }
                    if (bytes != null && bytes.size <= MAX_OVERFLOW_BUNDLE_CIPHERTEXT && HistoryDelivery.hash(bytes).contentEquals(entry.hash)) {
                        fetched = bytes
                        break
                    }
                }
                fetched
            } else {
                null
            } ?: continue
            if (!HistoryDelivery.hash(ciphertext).contentEquals(entry.hash)) {
                if (delivery.bundle != null) {
                    stores.removeKeptHistoryOverflow(hashHex)
                }
                continue
            }
            val plaintext = HistoryBundles.decrypt(ciphertext, entry.key)
            val bundle = plaintext?.let { HistoryBundles.parse(it.decodeToString(), delivery.chat, now) }
            if (bundle == null) {
                stores.removeKeptHistoryOverflow(hashHex)
                continue
            }
            try {
                check(engine.isActive) { "The profile's Marmot engine has been retired" }
                engine.beforeHistoryImportHookForTest?.invoke(nostrId, bundle.events.map { it.event })
                MarmotHistoryImporter.importBatch(
                    database = database,
                    ownerPublicKey = manager.signer.pubKey,
                    nostrGroupId = nostrId,
                    events = bundle.events.map { it.event },
                    importedAt = Instant.fromEpochSeconds(now),
                    retentionSeconds = manager.groupManager.getGroup(nostrId)?.retentionSeconds(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                throw e
            } catch (t: Throwable) {
                logger.w("Overflow history import deferred for ${nostrId.take(8)}…: ${t.message}", t)
                hadTransientError = true
                continue
            }
            bundle.events.forEach { item ->
                manager.persistDecryptedMessage(nostrId, item.event.toJson(), item.epoch)
            }
            val newAttachmentKeys = bundle.events.flatMap { item ->
                item.keys.map { k -> DeviceGroupWork.AttachmentKey(nostrId, k.ciphertextSha256, k.fileKey) }
            }
            if (newAttachmentKeys.isNotEmpty()) {
                stores.recordOverflowAttachmentKeys(newAttachmentKeys)
            }
            stores.removeKeptHistoryOverflow(hashHex)
        }
        return hadTransientError
    }

    private suspend fun computeHistoryStatusLocked(hadRecoveryError: Boolean = false): DeviceGroupHistoryStatus {
        val stores = deviceStores
        if (stores?.isWorkScrubbedUntilRelink() == true) {
            return DeviceGroupHistoryStatus(hasRecoveryError = hadRecoveryError)
        }
        var readFailed = hadRecoveryError
        val storedWork = if (stores == null) {
            null
        } else {
            try {
                stores.work.load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                throw e
            } catch (t: Throwable) {
                logger.w("Failed to read DEVICE_GROUP_WORK for history status: ${t.message}", t)
                readFailed = true
                null
            }
        }
        val overflowKept = if (stores == null) {
            emptyList()
        } else {
            try {
                stores.loadKeptHistoryOverflow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                throw e
            } catch (t: Throwable) {
                logger.w("Failed to read kept history overflow for history status: ${t.message}", t)
                readFailed = true
                emptyList()
            }
        }
        val pendingOutbound = if (stores == null) {
            0
        } else {
            try {
                stores.pendingHistoryCapacity().count
            } catch (e: CancellationException) {
                throw e
            } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                throw e
            } catch (t: Throwable) {
                logger.w("Failed to read pending history capacity for history status: ${t.message}", t)
                readFailed = true
                0
            }
        }
        val pendingWorkRetry = if (stores?.hasPendingWorkSaveFailure() == true) 1 else 0
        val incomplete = linkedSetOf<HexKey>()
        incomplete += transientIncompleteHistoryChats
        if (stores != null) {
            try {
                incomplete += stores.loadIncompleteHistoryGroups()
            } catch (e: CancellationException) {
                throw e
            } catch (e: mobi.giza.compose.security.DatabaseStateRollbackException) {
                throw e
            } catch (t: Throwable) {
                logger.w("Failed to read incomplete history groups: ${t.message}", t)
                readFailed = true
            }
        }
        if (groups.historyBlobFetcher == null) {
            val allKept = storedWork?.kept.orEmpty() + overflowKept
            for (kept in allKept) {
                val parsed = HistoryDelivery.parse(kept.content) ?: continue
                if (parsed.blossom != null) {
                    val matchedNostrId = manager.groupManager.activeGroupIds().firstOrNull { id ->
                        manager.groupManager.getGroup(id)?.groupId?.toHexKey().equals(parsed.chat, ignoreCase = true)
                    }
                    incomplete += (matchedNostrId ?: parsed.chat).lowercase()
                }
            }
        }
        val owedCount = if (stores != null && !readFailed) {
            storedWork?.owed?.count { !stores.isOwedConsumedInProcess(it) } ?: 0
        } else {
            maxOf(
                (groups.owedHistoryCount() - (stores?.consumedOwedCount() ?: 0)).coerceAtLeast(0),
                storedWork?.owed?.size ?: 0,
            )
        }
        val keptCount = if (stores != null && !readFailed) {
            (storedWork?.kept?.size ?: 0) + overflowKept.size
        } else {
            maxOf(groups.keptHistoryCount(), storedWork?.kept?.size ?: 0) + overflowKept.size
        }
        return DeviceGroupHistoryStatus(
            owedHistoryCount = owedCount,
            keptDeliveryCount = keptCount,
            pendingOutboundDeliveryCount = pendingOutbound.coerceAtLeast(pendingWorkRetry),
            incompleteHistoryChatIds = incomplete,
            hasRecoveryError = readFailed,
        )
    }

    companion object {
        private const val MAX_OVERFLOW_BUNDLE_CIPHERTEXT = 8L * 1024L * 1024L + 16L
    }

    private suspend fun refreshSnapshotLocked(historyRecoveryError: Boolean = false): Boolean {
        val previous = _state.value
        return try {
            readStateHookForTest?.invoke()
            val now = clock()
            val trust = groups.trust()
            val roster = groups.roster()
            val firstCommitDue = groups.firstCommitDue()
            val deviceGroupId = groups.deviceGroupNostrId()
            val lifecycle = deviceGroupId?.let { engine.gate.lifecycle(it) }
            if (trust.trustsDeviceGroup && !trust.unlinked && roster == null) {
                _state.value = previous.copy(
                    readError = DeviceGroupReadError.MISSING_ROSTER,
                    newDevicePairing = resolveNewDevicePhaseLocked(trust, deviceGroupId, firstCommitDue, lifecycle, now),
                    incomingRequests = resolveIncomingRequestsLocked(trust, emptySet(), now),
                    competingRequests = existing?.competingRequests(now) == true,
                )
                return false
            }

            val madeSlots = if (deviceGroupId != null) {
                groups.claims(deviceGroupId).mapNotNullTo(HashSet()) {
                    (it as? DeviceTagV1.Claim.Device)?.slot
                }
            } else {
                emptySet()
            }
            val decisions = trust.removalDecisions.mapTo(HashSet()) { it.slot }
            val items = mutableListOf<LinkedDeviceItem>()
            if (roster != null) {
                pendingRemovalSlots.retainAll { s -> roster.device(s) != null }
                for (entry in roster.devices) {
                    val lastActiveAt = groups.lastActivity(entry.slot)
                    val isOwn = entry.slot == trust.ownSlot
                    val isBeingRemoved = entry.status == DeviceStatusV1.LEAVING ||
                        entry.slot in decisions ||
                        entry.slot in pendingRemovalSlots
                    val isMade = entry.slot in madeSlots && entry.tagSignatureKey != null
                    val status = when {
                        isBeingRemoved -> DeviceRosterStatus.BEING_REMOVED
                        entry.status == DeviceStatusV1.MOVED -> DeviceRosterStatus.MOVED
                        !isMade -> DeviceRosterStatus.FINISHING_LINK
                        entry.status == DeviceStatusV1.INACTIVE -> DeviceRosterStatus.INACTIVE
                        else -> DeviceRosterStatus.ACTIVE
                    }
                    items += LinkedDeviceItem(
                        slot = entry.slot,
                        label = entry.label,
                        client = entry.client,
                        platform = entry.platform,
                        linkedAt = entry.linkedAt,
                        lastActiveAt = lastActiveAt,
                        status = status,
                        keepWhileInactive = entry.keepWhileInactive,
                        isThisDevice = isOwn,
                        canRemove = !isOwn && isMade && !isBeingRemoved,
                        bringHistory = entry.bringHistory,
                    )
                }
            }
            val thisDevice = items.firstOrNull { it.isThisDevice && it.status != DeviceRosterStatus.BEING_REMOVED }
            val beingRemoved = items.filter { it.status == DeviceRosterStatus.BEING_REMOVED }
            val others = items.filter { !it.isThisDevice && it.status != DeviceRosterStatus.BEING_REMOVED }

            val groupStable = deviceGroupId != null && lifecycle == GroupLifecycleState.STABLE
            val fullyLinked = trust.trustsDeviceGroup && !trust.unlinked && !firstCommitDue && groupStable

            val resolvedNewDevicePhase = resolveNewDevicePhaseLocked(trust, deviceGroupId, firstCommitDue, lifecycle, now)
            newDevicePhase = resolvedNewDevicePhase
            val historyStatus = computeHistoryStatusLocked(hadRecoveryError = historyRecoveryError)
            _state.value = DeviceGroupSnapshot(
                ownerPublicKey = manager.signer.pubKey,
                ownSlot = trust.ownSlot,
                isLinked = fullyLinked,
                isUnlinked = trust.unlinked,
                isFirstCommitPending = trust.trustsDeviceGroup && !trust.unlinked && (firstCommitDue || !groupStable),
                thisDevice = thisDevice,
                otherDevices = others,
                beingRemovedDevices = beingRemoved,
                newDevicePairing = resolvedNewDevicePhase,
                incomingRequests = resolveIncomingRequestsLocked(trust, madeSlots, now),
                competingRequests = existing?.competingRequests(now) == true,
                hasLoadedSuccessfully = true,
                readError = null,
                historyStatus = historyStatus,
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            logger.w("Device-group state read failed; retaining prior state: ${t.message}", t)
            _state.value = previous.copy(
                readError = if (engine.isActive) DeviceGroupReadError.STATE_READ_FAILED else DeviceGroupReadError.ENGINE_RETIRED,
            )
            false
        }
    }

    private fun resolveNewDevicePhaseLocked(
        trust: DeviceGroupTrust,
        deviceGroupId: HexKey?,
        firstCommitDue: Boolean,
        lifecycle: GroupLifecycleState?,
        now: Long,
    ): NewDevicePairingPhase {
        val current = newDevicePhase
        val groupStable = deviceGroupId != null && lifecycle == GroupLifecycleState.STABLE
        if (trust.trustsDeviceGroup && !trust.unlinked) {
            if (firstCommitDue || !groupStable) {
                return NewDevicePairingPhase.FinishingFirstCommit(
                    (current as? NewDevicePairingPhase.FinishingFirstCommit)?.sessionId ?: linkedSessionId,
                )
            }
            if (current is NewDevicePairingPhase.FinishingFirstCommit ||
                current is NewDevicePairingPhase.WaitingForWelcome ||
                current is NewDevicePairingPhase.Linked
            ) {
                val sid = when (current) {
                    is NewDevicePairingPhase.FinishingFirstCommit -> current.sessionId
                    is NewDevicePairingPhase.WaitingForWelcome -> current.sessionId
                    is NewDevicePairingPhase.Linked -> current.sessionId
                    else -> linkedSessionId
                }
                return NewDevicePairingPhase.Linked(sid)
            }
        }
        if (trust.pendingLink != null && current !is NewDevicePairingPhase.Ended) {
            val sid = trust.pendingLink!!.link.sessionId
            return NewDevicePairingPhase.WaitingForWelcome(
                sessionId = sid,
                confirmPendingAck = (sid to PairingPhase.CONFIRM_NEW) in pendingPairingWraps,
            )
        }
        val session = newDevice
        if (session != null && current is NewDevicePairingPhase.WaitingForAnswer && current.sessionId == session.sessionId) {
            return current.copy(requestPendingAck = (session.sessionId to PairingPhase.REQUEST) in pendingPairingWraps)
        }
        if (session != null && current is NewDevicePairingPhase.Comparing) {
            val emojis = session.code(now)?.map(SasEmojiSymbol::of) ?: current.emojis
            return current.copy(
                emojis = emojis,
                revealPendingAck = (session.sessionId to PairingPhase.REVEAL) in pendingPairingWraps,
            )
        }
        return current
    }

    private fun resolveIncomingRequestsLocked(
        trust: DeviceGroupTrust,
        madeSlots: Set<HexKey>,
        now: Long,
    ): List<IncomingLinkRequestItem> {
        val pairing = existing
        val competing = pairing?.competingRequests(now) == true
        return incomingPrompts.values.map { prompt ->
            val resolvedState = when (val state = prompt.state) {
                is IncomingLinkRequestState.WaitingForFirstCommit,
                is IncomingLinkRequestState.Linked -> {
                    val approval = prompt.slot?.let { s -> trust.approvals.firstOrNull { it.slot == s } }
                    when {
                        approval?.outcome == DeviceGroupTrust.Outcome.MADE ||
                            (prompt.slot != null && prompt.slot in madeSlots) -> IncomingLinkRequestState.Linked
                        approval?.outcome == DeviceGroupTrust.Outcome.FAILED ->
                            IncomingLinkRequestState.Ended(DeviceLinkEndReason.LINK_FAILED)
                        else -> IncomingLinkRequestState.WaitingForFirstCommit
                    }
                }
                is IncomingLinkRequestState.WaitingForNewDeviceConfirm ->
                    IncomingLinkRequestState.WaitingForNewDeviceConfirm(
                        confirmPendingAck = (prompt.sessionId to PairingPhase.CONFIRM_EXISTING) in pendingPairingWraps,
                    )
                is IncomingLinkRequestState.Comparing -> {
                    val emojis = pairing?.code(prompt.sessionId, now)?.map(SasEmojiSymbol::of) ?: state.emojis
                    val canApprove = !competing && (pairing?.canOfferLink(prompt.sessionId, now) == true)
                    if (competing) {
                        IncomingLinkRequestState.CompetingRequests
                    } else {
                        IncomingLinkRequestState.Comparing(emojis = emojis, canApprove = canApprove)
                    }
                }
                IncomingLinkRequestState.Preparing,
                IncomingLinkRequestState.CompetingRequests ->
                    if (competing) IncomingLinkRequestState.CompetingRequests else state
                else -> state
            }
            prompt.state = resolvedState
            IncomingLinkRequestItem(
                sessionId = prompt.sessionId,
                slot = prompt.slot,
                requestedAt = prompt.requestedAt,
                state = resolvedState,
            )
        }
    }

    private fun boundedDeviceLabel(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.encodeToByteArray().size <= DeviceRosterV1.TEXT_MAX_BYTES) return trimmed
        var end = trimmed.length
        while (end > 0) {
            var candidateEnd = end - 1
            if (candidateEnd > 0 && trimmed[candidateEnd - 1].isHighSurrogate()) {
                candidateEnd--
            }
            val candidate = trimmed.substring(0, candidateEnd)
            if (candidate.encodeToByteArray().size <= DeviceRosterV1.TEXT_MAX_BYTES) {
                return candidate.trimEnd()
            }
            end = candidateEnd
        }
        return ""
    }
}
