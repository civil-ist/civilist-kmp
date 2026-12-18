package mobi.giza.compose.bunker

import co.touchlab.kermit.Logger
import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.relay.client.INostrClient
import com.vitorpamplona.quartz.nip01Core.relay.client.NostrClient
import com.vitorpamplona.quartz.nip01Core.relay.client.accessories.publishAndConfirm
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.RelayUrlNormalizer
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nip46RemoteSigner.BunkerResponse
import com.vitorpamplona.quartz.nip46RemoteSigner.NostrConnectEvent
import com.vitorpamplona.quartz.nip46RemoteSigner.server.BunkerRequestProcessor
import com.vitorpamplona.quartz.nip46RemoteSigner.server.NostrConnectSignerService
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mobi.giza.compose.extensions.toHex
import mobi.giza.compose.network.RemoteMediaPolicy
import mobi.giza.compose.nostr.Relays
import mobi.giza.compose.repository.ChatRepository
import mobi.giza.compose.repository.FrostSigningRepository

/** Live state of a running NIP-46 bunker for one keyed Giza group room. */
data class ActiveGroupBunker(
    val chatRoomId: String,
    val groupSigningPubKey: HexKey,
    val transportPublicKey: HexKey,
    val bunkerUri: String,
    val relays: List<String>,
    val pairedClientCount: Int = 0,
    val connectedClients: List<PairedBunkerClient> = emptyList(),
    val pendingSessionIds: Set<String> = emptySet(),
    val lastStatus: String? = null,
) {
    /** Redacts the pairing secret in [bunkerUri] so accidental logging never leaks it. */
    override fun toString(): String =
        "ActiveGroupBunker(chatRoomId=${chatRoomId.take(12)}…, transportPublicKey=${transportPublicKey.take(12)}…, " +
            "bunkerUri=<redacted>, relays=$relays, pairedClientCount=$pairedClientCount, " +
            "pendingSessions=${pendingSessionIds.size}, lastStatus=$lastStatus)"
}

/**
 * Manages live NIP-46 bunker listeners for keyed Giza groups.
 *
 * Each running group bunker generates an isolated local transport keypair for NIP-44
 * `kind:24133` RPC wrapping while advertising the group's FROST derived signing key
 * (`m/9420/0/0`) as the NIP-46 `user-pubkey`. Incoming `sign_event` requests open real
 * FROST signing sessions that require explicit `t-of-n` admin approval inside Giza.
 *
 * Hardening controls (aligned with Regent's NIP-46 security review):
 * - Single-use rotating pairing secret rebuilt into `ActiveGroupBunker.bunkerUri` after each
 *   new client pairing; already-paired clients keep reconnecting via `"ack"`.
 * - Bounded request queue (`MAX_QUEUE`), bounded concurrent dispatch (`MAX_CONCURRENT_HANDLES`),
 *   freshness window (`MAX_REQUEST_AGE_SECONDS`), and bounded in-flight FROST ceremonies.
 * - Post-quorum revocation check before returning signed events over NIP-46.
 * - Strict `wss://` public-host relay validation (with explicit opt-in for local tests).
 */
class GroupBunkerManager(
    private val chatRepository: ChatRepository,
    private val frostSigningRepository: FrostSigningRepository,
    private val activeUserPublicKeyProvider: () -> HexKey?,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val allowInsecureRelaysForTest: Boolean = false,
    private val clientFactory: () -> INostrClient = {
        NostrClient(
            GroupBunkerWebsocketBuilder(scope),
            scope,
        )
    },
    private val publishConnectAck: suspend (INostrClient, Event, Set<NormalizedRelayUrl>) -> Boolean = { nostrClient, event, relays ->
        defaultPublishConnectAck(nostrClient, event, relays)
    },
) {
    private val logger = Logger.withTag(TAG)
    private val bunkerMutex = Mutex()

    private val client: INostrClient by lazy {
        GroupBunkerResponseClient(clientFactory()) { transportPublicKey ->
            runningBunkers.value.values.firstOrNull {
                it.responseGate.transportPublicKey == transportPublicKey
            }?.responseGate
        }.also { it.connect() }
    }

    private class ServiceJobRef(
        @Volatile var job: Job,
    )

    private data class RunningBunker(
        val transportPubKey: HexKey,
        val gatedTransportSigner: GroupBunkerTransportSigner,
        val processor: BunkerRequestProcessor,
        val authorizer: GroupBunkerAuthorizer,
        val responseGate: GroupBunkerResponseGate,
        val currentRelays: MutableStateFlow<Set<NormalizedRelayUrl>>,
        val serviceJobRef: ServiceJobRef,
        val pairedCollectorJob: Job,
        val active: ActiveGroupBunker,
    )

    private val runningBunkers = MutableStateFlow<Map<String, RunningBunker>>(emptyMap())

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    val activeBunkers: StateFlow<Map<String, ActiveGroupBunker>> =
        object : StateFlow<Map<String, ActiveGroupBunker>> {
            override val replayCache: List<Map<String, ActiveGroupBunker>>
                get() = listOf(value)

            override val value: Map<String, ActiveGroupBunker>
                get() = runningBunkers.value.mapValues { it.value.active }

            override suspend fun collect(collector: FlowCollector<Map<String, ActiveGroupBunker>>): Nothing {
                var hasEmitted = false
                var lastEmitted: Map<String, ActiveGroupBunker> = emptyMap()
                runningBunkers.collect { current ->
                    val mapped = current.mapValues { it.value.active }
                    if (!hasEmitted || mapped != lastEmitted) {
                        hasEmitted = true
                        lastEmitted = mapped
                        collector.emit(mapped)
                    }
                }
            }
        }

    /**
     * Starts a NIP-46 bunker listener for [chatRoomId] (whose room id is the group's
     * derived `m/9420/0/0` x-only signing pubkey). Idempotent if already running.
     */
    suspend fun startBunker(
        chatRoomId: String,
        relayUrls: List<String> = DEFAULT_BUNKER_RELAYS,
    ): Result<ActiveGroupBunker> {
        val userPublicKey = activeUserPublicKeyProvider()
            ?: return Result.failure(IllegalStateException("No active signing identity"))

        if (!frostSigningRepository.canSign(chatRoomId)) {
            return Result.failure(IllegalStateException("This group has no active FROST key to sign with"))
        }

        val normalizedRelays = validateBunkerRelays(
            relayUrls = relayUrls,
            allowInsecureForTest = allowInsecureRelaysForTest,
        ).getOrElse { return Result.failure(it) }

        return bunkerMutex.withLock {
            runningBunkers.value[chatRoomId]?.let { existing ->
                return@withLock Result.success(existing.active)
            }
            val started = startBunkerLocked(
                chatRoomId = chatRoomId,
                userPublicKey = userPublicKey,
                normalizedRelays = normalizedRelays,
            )
            Result.success(started.first.active)
        }
    }

    /**
     * Connects an external app via client-initiated `nostrconnect://` URI parsing and
     * approval. Starts the group bunker on [rawUri]'s validated relays if idle, or merges
     * them into the running bunker's relay set (capped at [MAX_BUNKER_RELAYS]) without
     * rotating the transport keypair, then sends the signed NIP-46 `connect` response.
     */
    suspend fun connectNostrConnect(
        chatRoomId: String,
        rawUri: String,
    ): Result<ActiveGroupBunker> {
        val parsed = GroupBunkerNostrConnectUri.parse(
            rawUri = rawUri,
            allowInsecureRelaysForTest = allowInsecureRelaysForTest,
        ).getOrElse { return Result.failure(it) }
        return connectNostrConnect(chatRoomId, parsed)
    }

    suspend fun connectNostrConnect(
        chatRoomId: String,
        uri: GroupBunkerNostrConnectUri,
    ): Result<ActiveGroupBunker> {
        val userPublicKey = activeUserPublicKeyProvider()
            ?: return Result.failure(IllegalStateException("No active signing identity"))

        if (!frostSigningRepository.canSign(chatRoomId)) {
            return Result.failure(IllegalStateException("This group has no active FROST key to sign with"))
        }

        val uriRelays = uri.relays.toSet()
        if (uriRelays.isEmpty() || uriRelays.size > MAX_BUNKER_RELAYS) {
            return Result.failure(IllegalArgumentException("At most $MAX_BUNKER_RELAYS bunker relays are allowed"))
        }

        lateinit var entry: RunningBunker
        var startedFresh = false
        lateinit var listeningDeferred: CompletableDeferred<Unit>
        var rollbackTarget: RunningBunker? = null
        var pairFailure: Throwable? = null
        bunkerMutex.withLock {
            val clientDetail = PairedBunkerClient(
                clientPubKey = uri.clientPubKey,
                name = uri.name,
                url = uri.url,
                relays = uriRelays.mapTo(linkedSetOf()) { it.url },
            )
            val existing = runningBunkers.value[chatRoomId]
            if (existing == null) {
                val (created, listening) = startBunkerLocked(
                    chatRoomId = chatRoomId,
                    userPublicKey = userPublicKey,
                    normalizedRelays = uriRelays,
                )
                entry = created
                startedFresh = true
                listeningDeferred = listening
                entry.authorizer.pairClientInitiated(clientDetail).onFailure { err ->
                    pairFailure = err
                    if (!entry.authorizer.hasPairedClients()) {
                        rollbackTarget = detachBunkerLocked(chatRoomId, entry.authorizer)
                    }
                }
            } else {
                val mergedRelays = (existing.currentRelays.value + uriRelays)
                if (mergedRelays.size > MAX_BUNKER_RELAYS) {
                    return Result.failure(
                        IllegalStateException("Adding this app would exceed the $MAX_BUNKER_RELAYS relay limit for this bunker"),
                    )
                }
                // Check capacity & pair BEFORE restarting serviceJob on mergedRelays so
                // maxPairedClients overflow never disrupts existing connections or relays.
                existing.authorizer.pairClientInitiated(clientDetail).onFailure { err ->
                    return Result.failure(err)
                }
                listeningDeferred = if (mergedRelays != existing.currentRelays.value) {
                    expandBunkerRelaysLocked(chatRoomId, existing, mergedRelays)
                } else {
                    CompletableDeferred<Unit>().apply { complete(Unit) }
                }
                entry = existing
            }
        }
        pairFailure?.let { err ->
            closeDetachedBunker(rollbackTarget)
            return Result.failure(err)
        }

        // Wait until the relay subscription is installed before sending the connect ack so fast
        // external apps do not race ahead with get_public_key/sign_event before Giza listens.
        val listeningReady = runCatching {
            withTimeout(LISTENING_WAIT_TIMEOUT_MS) { listeningDeferred.await() }
        }
        if (listeningReady.isFailure) {
            rollbackClientInitiatedPairing(chatRoomId, entry, uri.clientPubKey, startedFresh)
            return Result.failure(
                IllegalStateException("Group bunker did not start listening in time", listeningReady.exceptionOrNull()),
            )
        }

        val ackResult = uri.secret.ifBlank { BunkerRequestProcessor.ACK }
        val ackResponse = BunkerResponse(
            id = RandomInstance.bytes(16).toHex(),
            result = ackResult,
            error = null,
        )
        val wireEvent = runCatching {
            NostrConnectEvent.create(ackResponse, uri.clientPubKey, entry.gatedTransportSigner)
        }.getOrElse { err ->
            rollbackClientInitiatedPairing(chatRoomId, entry, uri.clientPubKey, startedFresh)
            return Result.failure(err)
        }

        if (
            entry.responseGate.isClosedOrRevoking() ||
            !entry.authorizer.isPaired(uri.clientPubKey) ||
            runningBunkers.value[chatRoomId]?.authorizer !== entry.authorizer
        ) {
            rollbackClientInitiatedPairing(chatRoomId, entry, uri.clientPubKey, startedFresh)
            return Result.failure(IllegalStateException("Group bunker stopped before sending connect confirmation"))
        }

        if (!client.isActive()) client.connect()
        val published = runCatching {
            publishConnectAck(client, wireEvent, uriRelays)
        }.getOrDefault(false)

        if (!published || entry.responseGate.isClosedOrRevoking() || !entry.authorizer.isPaired(uri.clientPubKey)) {
            rollbackClientInitiatedPairing(chatRoomId, entry, uri.clientPubKey, startedFresh)
            return Result.failure(IllegalStateException("Could not publish Nostr Connect confirmation to the requested relays"))
        }

        val label = uri.name ?: "${uri.clientPubKey.take(8)}…"
        val details = entry.authorizer.pairedClientDetails.value
        updateBunker(chatRoomId, entry.authorizer) { current ->
            current.copy(
                pairedClientCount = details.size,
                connectedClients = details,
                lastStatus = "Connected $label",
            )
        }
        return Result.success(runningBunkers.value[chatRoomId]?.active ?: entry.active)
    }

    private suspend fun rollbackClientInitiatedPairing(
        chatRoomId: String,
        entry: RunningBunker,
        clientPubKey: HexKey,
        startedFresh: Boolean,
    ) {
        var detached: RunningBunker? = null
        bunkerMutex.withLock {
            if (runningBunkers.value[chatRoomId]?.authorizer === entry.authorizer) {
                entry.authorizer.revokeClient(clientPubKey)
                val details = entry.authorizer.pairedClientDetails.value
                updateBunker(chatRoomId, entry.authorizer) { current ->
                    current.copy(
                        pairedClientCount = details.size,
                        connectedClients = details,
                    )
                }
                if (startedFresh && !entry.authorizer.hasPairedClients()) {
                    detached = detachBunkerLocked(chatRoomId, entry.authorizer)
                }
            }
        }
        closeDetachedBunker(detached)
    }

    private suspend fun startBunkerLocked(
        chatRoomId: String,
        userPublicKey: HexKey,
        normalizedRelays: Set<NormalizedRelayUrl>,
    ): Pair<RunningBunker, CompletableDeferred<Unit>> {
        val relayUrlStrings = normalizedRelays.map { it.url }
        val transportKeyPair = KeyPair()
        val transportSigner = NostrSignerInternal(transportKeyPair)
        val transportPubKey = transportKeyPair.pubKey.toHexKey()
        val initialSecret = RandomInstance.bytes(16).toHex()
        val bunkerUri = buildBunkerUri(
            transportPubKey = transportPubKey,
            relays = relayUrlStrings,
            secret = initialSecret,
        )
        val currentRelays = MutableStateFlow(normalizedRelays)

        lateinit var authorizer: GroupBunkerAuthorizer
        lateinit var groupSigner: FrostGroupNostrSigner
        lateinit var responseGate: GroupBunkerResponseGate
        authorizer = GroupBunkerAuthorizer(
            initialSecret = initialSecret,
            onClientRevoked = { revokedClient ->
                responseGate.revoke()
                if (revokedClient == null) groupSigner.abortAll() else groupSigner.abortClient(revokedClient)
            },
            onSecretRotated = { freshSecret ->
                val rotatedUri = buildBunkerUri(
                    transportPubKey = transportPubKey,
                    relays = currentRelays.value.map { it.url },
                    secret = freshSecret,
                )
                updateBunker(chatRoomId, authorizer) { current ->
                    current.copy(bunkerUri = rotatedUri)
                }
            },
        )
        responseGate = GroupBunkerResponseGate(
            transportPublicKey = transportPubKey,
            currentGeneration = authorizer::authorizationGeneration,
            onDenied = {
                updateBunker(chatRoomId, authorizer) { current ->
                    current.copy(lastStatus = "Blocked a revoked or stale signing response")
                }
            },
        )
        groupSigner = FrostGroupNostrSigner(
            groupSigningPubKey = chatRoomId,
            proposeExternalSigning = { createdAt, kind, tags, content ->
                val latestRoom = chatRepository.getChatRoomByIdentifier(chatRoomId)
                    ?: return@FrostGroupNostrSigner null
                frostSigningRepository.proposeExternalSigning(
                    localChatRoom = latestRoom,
                    userPublicKey = userPublicKey,
                    kind = kind,
                    tags = tags,
                    content = content,
                    createdAt = createdAt,
                )
            },
            observeSession = { sessionId -> frostSigningRepository.observeSessionById(sessionId) },
            loadSignedEvent = { sessionId ->
                val items = frostSigningRepository.getItems(sessionId)
                frostSigningRepository.signedEvents(items).firstOrNull()
            },
            abortExternalSigning = { sessionId, reason ->
                chatRepository.getChatRoomByIdentifier(chatRoomId)?.let { latestRoom ->
                    frostSigningRepository.abortExternalSigning(latestRoom, sessionId, reason)
                }
            },
            authorizeSignedResponse = { requesterPubKey ->
                if (requesterPubKey == null) {
                    throw IllegalStateException("Missing requester for signed response")
                }
                val correlation = authorizer.responseCorrelation()
                    ?: throw IllegalStateException("Missing NIP-46 request id for signed response")
                responseGate.authorizeReturn(correlation)
            },
            discardResponseCorrelation = { callerJob -> authorizer.discardResponseCorrelation(callerJob) },
            resolveRequester = { createdAt, kind, tags, content ->
                authorizer.consumePendingSignClient(
                    createdAt = createdAt,
                    kind = kind,
                    tags = tags,
                    content = content,
                )
            },
            isStillAuthorized = { requesterPubKey ->
                runningBunkers.value[chatRoomId]?.authorizer === authorizer &&
                    activeUserPublicKeyProvider() == userPublicKey &&
                    requesterPubKey != null &&
                    authorizer.isPaired(requesterPubKey)
            },
            onSessionCreated = { sessionId, kind ->
                updateBunker(chatRoomId, authorizer) { current ->
                    current.copy(
                        pendingSessionIds = current.pendingSessionIds + sessionId,
                        lastStatus = "Awaiting quorum approval for kind $kind",
                    )
                }
            },
            onSessionFinished = { sessionId, succeeded ->
                updateBunker(chatRoomId, authorizer) { current ->
                    current.copy(
                        pendingSessionIds = current.pendingSessionIds - sessionId,
                        lastStatus = if (succeeded) "Signed and returned via NIP-46" else "Request declined or timed out",
                    )
                }
            },
        )

        val gatedTransportSigner = GroupBunkerTransportSigner(
            delegate = transportSigner,
            gate = responseGate,
            responseCorrelation = { authorizer.responseCorrelation() },
            completeCorrelation = { correlation -> authorizer.completeResponse(correlation) },
        )
        val processor = BunkerRequestProcessor(
            signer = groupSigner,
            relays = { currentRelays.value },
            authorizer = authorizer,
        )

        val initial = ActiveGroupBunker(
            chatRoomId = chatRoomId,
            groupSigningPubKey = chatRoomId,
            transportPublicKey = transportPubKey,
            bunkerUri = bunkerUri,
            relays = relayUrlStrings,
            lastStatus = "Listening for NIP-46 clients",
        )

        val pairedJob = scope.launch {
            authorizer.pairedClientDetails.collect { details ->
                updateBunker(chatRoomId, authorizer) { current ->
                    current.copy(
                        pairedClientCount = details.size,
                        connectedClients = details,
                    )
                }
            }
        }

        val (serviceJob, listeningDeferred) = launchServiceJob(
            chatRoomId = chatRoomId,
            relays = normalizedRelays,
            gatedTransportSigner = gatedTransportSigner,
            processor = processor,
            authorizer = authorizer,
            responseGate = responseGate,
            pairedJob = pairedJob,
        )

        val entry = RunningBunker(
            transportPubKey = transportPubKey,
            gatedTransportSigner = gatedTransportSigner,
            processor = processor,
            authorizer = authorizer,
            responseGate = responseGate,
            currentRelays = currentRelays,
            serviceJobRef = ServiceJobRef(serviceJob),
            pairedCollectorJob = pairedJob,
            active = initial,
        )
        runningBunkers.update { it + (chatRoomId to entry) }
        serviceJob.start()
        logger.i("Started group NIP-46 bunker for room ${chatRoomId.take(12)} on ${normalizedRelays.size} relay(s)")
        return entry to listeningDeferred
    }

    private suspend fun expandBunkerRelaysLocked(
        chatRoomId: String,
        entry: RunningBunker,
        mergedRelays: Set<NormalizedRelayUrl>,
    ): CompletableDeferred<Unit> {
        val previousJob = entry.serviceJobRef.job
        entry.currentRelays.value = mergedRelays
        val relayStrings = mergedRelays.map { it.url }
        val updatedUri = buildBunkerUri(
            transportPubKey = entry.transportPubKey,
            relays = relayStrings,
            secret = entry.authorizer.currentPairingSecret(),
        )
        updateBunker(chatRoomId, entry.authorizer) { current ->
            current.copy(
                bunkerUri = updatedUri,
                relays = relayStrings,
            )
        }
        val (nextJob, listeningDeferred) = launchServiceJob(
            chatRoomId = chatRoomId,
            relays = mergedRelays,
            gatedTransportSigner = entry.gatedTransportSigner,
            processor = entry.processor,
            authorizer = entry.authorizer,
            responseGate = entry.responseGate,
            pairedJob = entry.pairedCollectorJob,
        )
        // Swap serviceJob BEFORE cancelling previousJob so previousJob's finally block sees
        // `isReplaced == true` and does not close responseGate or evict the bunker.
        entry.serviceJobRef.job = nextJob
        previousJob.cancelAndJoin()
        nextJob.start()
        return listeningDeferred
    }

    private fun launchServiceJob(
        chatRoomId: String,
        relays: Set<NormalizedRelayUrl>,
        gatedTransportSigner: GroupBunkerTransportSigner,
        processor: BunkerRequestProcessor,
        authorizer: GroupBunkerAuthorizer,
        responseGate: GroupBunkerResponseGate,
        pairedJob: Job,
    ): Pair<Job, CompletableDeferred<Unit>> {
        val listeningDeferred = CompletableDeferred<Unit>()
        lateinit var job: Job
        val service = NostrConnectSignerService(
            client = client,
            transportSigner = gatedTransportSigner,
            processor = processor,
            relays = relays,
            maxQueue = MAX_QUEUE,
            maxRequestAgeSeconds = MAX_REQUEST_AGE_SECONDS,
            maxConcurrentHandles = MAX_CONCURRENT_HANDLES,
            onServiced = { request, clientPubKey, _ ->
                val safeMethod = BunkerSanitizer.cleanBound(request.method, 32).ifEmpty { "request" }
                val safeClient = BunkerSanitizer.cleanBound(clientPubKey, 12)
                logger.i("Group bunker serviced '$safeMethod' from $safeClient for room ${chatRoomId.take(12)}")
                updateBunker(chatRoomId, authorizer) { current ->
                    current.copy(lastStatus = "Handled $safeMethod from ${safeClient.take(8)}…")
                }
            },
            onRequestSeenOn = { eventId, relay ->
                logger.d("Group bunker saw kind:24133 ${eventId.take(12)} on ${relay.url}")
            },
            onListening = { activeRelays ->
                logger.i("Group bunker listening on ${activeRelays.joinToString { it.url }}")
                listeningDeferred.complete(Unit)
                updateBunker(chatRoomId, authorizer) { current ->
                    current.copy(lastStatus = "Listening on ${activeRelays.size} relay(s)")
                }
            },
        )

        job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                service.run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                listeningDeferred.completeExceptionally(e)
                logger.e("Group bunker for ${chatRoomId.take(12)} stopped with error: ${e.message}", e)
                updateBunker(chatRoomId, authorizer) { it.copy(lastStatus = "Stopped: ${e.message ?: "error"}") }
            } finally {
                // Only clean up bunker state if THIS job is still the active service job (i.e. not
                // being intentionally replaced during dynamic relay expansion).
                val isReplaced = runningBunkers.value[chatRoomId]?.let { current ->
                    current.authorizer === authorizer && current.serviceJobRef.job !== job
                } ?: false
                if (!isReplaced) {
                    pairedJob.cancel()
                    try {
                        withContext(NonCancellable) {
                            responseGate.close()
                        }
                    } finally {
                        runningBunkers.update { map ->
                            if (map[chatRoomId]?.authorizer === authorizer) map - chatRoomId else map
                        }
                    }
                }
            }
        }
        return job to listeningDeferred
    }

    suspend fun revokeClient(chatRoomId: String, clientPubKey: HexKey) {
        val entry = bunkerMutex.withLock { runningBunkers.value[chatRoomId] } ?: return
        entry.authorizer.revokeClient(clientPubKey)
        val details = entry.authorizer.pairedClientDetails.value
        updateBunker(chatRoomId, entry.authorizer) { current ->
            current.copy(
                pairedClientCount = details.size,
                connectedClients = details,
                lastStatus = "Revoked app ${clientPubKey.take(8)}…",
            )
        }
    }

    suspend fun revokeAllClients(chatRoomId: String) {
        val entry = bunkerMutex.withLock { runningBunkers.value[chatRoomId] } ?: return
        entry.authorizer.revokeAll()
        updateBunker(chatRoomId, entry.authorizer) { current ->
            current.copy(
                pairedClientCount = 0,
                connectedClients = emptyList(),
                lastStatus = "Revoked all connected clients",
            )
        }
    }

    suspend fun stopBunker(chatRoomId: String) {
        val removed = bunkerMutex.withLock {
            detachBunkerLocked(chatRoomId, expectedAuthorizer = null)
        }
        closeDetachedBunker(removed)
        if (removed != null) {
            logger.i("Stopped group NIP-46 bunker for room ${chatRoomId.take(12)}")
        }
    }

    private fun detachBunkerLocked(
        chatRoomId: String,
        expectedAuthorizer: GroupBunkerAuthorizer?,
    ): RunningBunker? {
        var removed: RunningBunker? = null
        runningBunkers.update { map ->
            val current = map[chatRoomId]
            if (current == null || (expectedAuthorizer != null && current.authorizer !== expectedAuthorizer)) {
                map
            } else {
                removed = current
                map - chatRoomId
            }
        }
        return removed
    }

    private suspend fun closeDetachedBunker(target: RunningBunker?) {
        if (target == null) return
        target.responseGate.close()
        target.pairedCollectorJob.cancel()
        target.serviceJobRef.job.cancelAndJoin()
    }

    suspend fun stopAll() {
        val previous = bunkerMutex.withLock {
            runningBunkers.getAndUpdate { emptyMap() }
        }
        previous.values.forEach {
            it.responseGate.close()
            it.pairedCollectorJob.cancel()
            it.serviceJobRef.job.cancel()
        }
    }

    private fun updateBunker(
        chatRoomId: String,
        expectedAuthorizer: GroupBunkerAuthorizer,
        transform: (ActiveGroupBunker) -> ActiveGroupBunker,
    ) {
        runningBunkers.update { map ->
            val current = map[chatRoomId]
            if (current == null || current.authorizer !== expectedAuthorizer) {
                map
            } else {
                map + (chatRoomId to current.copy(active = transform(current.active)))
            }
        }
    }

    companion object {
        private const val TAG = "GroupBunkerManager"

        const val MAX_BUNKER_RELAYS = 5
        const val MAX_QUEUE = 64
        const val MAX_CONCURRENT_HANDLES = 16
        const val MAX_REQUEST_AGE_SECONDS = 60L
        private const val LISTENING_WAIT_TIMEOUT_MS = 5_000L
        private const val CONNECT_ACK_TIMEOUT_SECONDS = 5L
        private const val CONNECT_ACK_ATTEMPTS = 2
        private const val CONNECT_ACK_RETRY_DELAY_MS = 250L

        internal suspend fun defaultPublishConnectAck(
            nostrClient: INostrClient,
            event: Event,
            relays: Set<NormalizedRelayUrl>,
        ): Boolean {
            repeat(CONNECT_ACK_ATTEMPTS) { attempt ->
                val confirmed = nostrClient.publishAndConfirm(
                    event = event,
                    relayList = relays,
                    timeoutInSeconds = CONNECT_ACK_TIMEOUT_SECONDS,
                    untilFirstAccept = true,
                )
                if (confirmed) return true
                if (attempt + 1 < CONNECT_ACK_ATTEMPTS) {
                    delay(CONNECT_ACK_RETRY_DELAY_MS)
                }
            }
            return false
        }

        val DEFAULT_BUNKER_RELAYS: List<String> = listOf(
            "wss://relay.twentyone.ist",
            Relays.ephemeral.url,
            Relays.ditto.url,
        ).distinct()

        /**
         * Validates and normalizes NIP-46 bunker relay URLs.
         *
         * Unless [allowInsecureForTest] is true:
         * - Refuses plaintext `ws://` relays.
         * - Caps the list at [MAX_BUNKER_RELAYS].
         * - Refuses `localhost`, `.local`, and non-public literal IPv4/IPv6 addresses so
         *   the bunker cannot be pointed at local-network or cloud-metadata endpoints.
         */
        fun validateBunkerRelays(
            relayUrls: List<String>,
            allowInsecureForTest: Boolean = false,
        ): Result<Set<NormalizedRelayUrl>> {
            if (relayUrls.size > MAX_BUNKER_RELAYS) {
                return Result.failure(
                    IllegalArgumentException("At most $MAX_BUNKER_RELAYS bunker relays are allowed"),
                )
            }
            val normalized = linkedSetOf<NormalizedRelayUrl>()
            for (raw in relayUrls) {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) continue
                if (!allowInsecureForTest && !trimmed.startsWith("wss://", ignoreCase = true)) {
                    return Result.failure(
                        IllegalArgumentException("Refusing non-wss bunker relay: $trimmed"),
                    )
                }
                val parsed = RelayUrlNormalizer.normalizeOrNull(trimmed)
                    ?: return Result.failure(
                        IllegalArgumentException("Invalid bunker relay URL: $trimmed"),
                    )
                if (!allowInsecureForTest) {
                    if (!parsed.url.startsWith("wss://", ignoreCase = true)) {
                        return Result.failure(
                            IllegalArgumentException("Refusing non-wss bunker relay: ${parsed.url}"),
                        )
                    }
                    val host = extractHost(parsed.url)
                        ?: return Result.failure(
                            IllegalArgumentException("Bunker relay URL has no host: ${parsed.url}"),
                        )
                    if (!isPublicRelayHost(host)) {
                        return Result.failure(
                            IllegalArgumentException("Refusing non-public bunker relay host: $host"),
                        )
                    }
                }
                normalized += parsed
            }
            if (normalized.isEmpty()) {
                return Result.failure(
                    IllegalArgumentException("At least one valid wss:// bunker relay is required"),
                )
            }
            return Result.success(normalized)
        }

        internal fun extractHost(normalizedUrl: String): String? {
            val withoutScheme = normalizedUrl.substringAfter("://", missingDelimiterValue = "")
            if (withoutScheme.isEmpty()) return null
            val authority = withoutScheme.substringBefore('/').substringBefore('?').substringBefore('#')
            // Reject embedded userinfo (`user@host`) as SSRF defense in depth.
            if ('@' in authority) return null
            return if (authority.startsWith("[")) {
                val end = authority.indexOf(']')
                if (end <= 1) null else authority.substring(1, end).lowercase()
            } else {
                authority.substringBefore(':').lowercase().takeIf { it.isNotEmpty() }
            }
        }

        internal fun isPublicRelayHost(rawHost: String): Boolean =
            !RemoteMediaPolicy.isDisallowedLocalOrPrivateHost(rawHost)

        fun buildBunkerUri(
            transportPubKey: HexKey,
            relays: List<String>,
            secret: String,
        ): String {
            val params = buildList {
                relays.forEach { relay ->
                    add("relay=${percentEncode(relay)}")
                }
                if (secret.isNotBlank()) {
                    add("secret=${percentEncode(secret)}")
                }
            }
            return "bunker://$transportPubKey?${params.joinToString("&")}"
        }

        private fun percentEncode(value: String): String = buildString(value.length) {
            for (b in value.encodeToByteArray()) {
                val c = b.toInt() and 0xFF
                val unreserved = (c in 'A'.code..'Z'.code) ||
                    (c in 'a'.code..'z'.code) ||
                    (c in '0'.code..'9'.code) ||
                    c == '-'.code || c == '_'.code || c == '.'.code || c == '~'.code
                if (unreserved) {
                    append(c.toChar())
                } else {
                    append('%')
                    append("0123456789ABCDEF"[c ushr 4])
                    append("0123456789ABCDEF"[c and 0x0F])
                }
            }
        }
    }
}
