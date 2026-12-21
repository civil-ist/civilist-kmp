package mobi.giza.compose.ui.view.model

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room3.Room
import com.vitorpamplona.marmot.MarmotWelcomeSender
import com.vitorpamplona.marmot.client.MarmotManager
import com.vitorpamplona.marmot.client.MarmotPublisher
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageUtils
import com.vitorpamplona.quartz.marmot.mip00KeyPackages.KeyPackageEvent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import com.vitorpamplona.quartz.utils.TimeUtils
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.PrivateKey
import fr.acinq.phoenix.utils.preferences.InternalPrefs
import fr.acinq.phoenix.utils.preferences.UserPrefs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.model.MarmotKeyPackage
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.database.model.Profile
import mobi.giza.compose.database.model.Relay
import mobi.giza.compose.database.model.SynchronizeNostrEventRequest
import mobi.giza.compose.database.model.types.SynchronizationFilter
import mobi.giza.compose.database.repository.DatabaseChatRepository
import mobi.giza.compose.database.repository.DatabaseNostrRepository
import mobi.giza.compose.identity.Identity
import mobi.giza.compose.identity.IdentityKind
import mobi.giza.compose.identity.toWalletId
import mobi.giza.compose.managers.DeviceGroupDelivery
import mobi.giza.compose.managers.DeviceGroupRouter
import mobi.giza.compose.managers.DeviceGroupStores
import mobi.giza.compose.managers.MarmotEngine
import mobi.giza.compose.network.sockets.NostrIncomingMessage
import mobi.giza.compose.network.sockets.NostrSocketClient
import mobi.giza.compose.network.sockets.NostrSocketClientFactory
import mobi.giza.compose.network.sockets.SocketConnectionClosedCallback
import mobi.giza.compose.network.sockets.SocketConnectionOpenedCallback
import mobi.giza.compose.network.sockets.SocketConnectionReopenedCallback
import mobi.giza.compose.repository.RelayRepository
import okio.Path.Companion.toPath
import org.junit.Rule
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalEncodingApi::class)
class DeviceGroupSyncRetryJvmTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val databases = mutableListOf<GizaDatabase>()
    private val vmJob = SupervisorJob()
    private val repoJob = SupervisorJob()
    private val vmScope = CoroutineScope(vmJob + Dispatchers.IO)
    private val repoScope = CoroutineScope(repoJob + Dispatchers.IO)

    @AfterTest
    fun tearDown() {
        vmJob.cancel()
        repoJob.cancel()
        runBlocking {
            vmJob.join()
            repoJob.join()
        }
        databases.forEach { it.close() }
    }

    private fun prefsStore(name: String) = PreferenceDataStoreFactory.createWithPath {
        temporaryFolder.newFolder().resolve("$name.preferences_pb").path.toPath()
    }

    private fun signingIdentity(key: KeyPair, name: String): Identity {
        val priv = PrivateKey(ByteVector32(checkNotNull(key.privKey)))
        return Identity.signing(
            id = priv.publicKey().xOnly().toWalletId(),
            kind = IdentityKind.NostrSecret,
            nostrPrivateKey = priv,
            userPrefs = UserPrefs(prefsStore("$name-user")),
            internalPrefs = InternalPrefs(prefsStore("$name-internal")),
        )
    }

    private class PendingLinkScenario(
        val account: KeyPair,
        val owner: String,
        val relay: NormalizedRelayUrl,
        val dbC: GizaDatabase,
        val routerC: DeviceGroupRouter,
        val storesC: DeviceGroupStores,
        val nostrEventC: NostrEvent,
    )

    private suspend fun setupPendingLinkScenario(relayUrl: String): PendingLinkScenario {
        val account = KeyPair()
        val accountSigner = NostrSignerInternal(account)
        val owner = account.pubKey.toHexKey()
        val relay = NormalizedRelayUrl(relayUrl)
        val now = TimeUtils.now()

        val dbA = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>()).also { databases += it }
        val aAcked = mutableListOf<Event>()
        var isActiveA: () -> Boolean = { true }
        val storesA = DeviceGroupStores(dbA, owner) { isActiveA() }
        lateinit var managerA: MarmotManager
        val engineA = MarmotEngine(
            database = dbA,
            deviceStores = storesA,
            managerFactory = { store, obligations ->
                MarmotManager(
                    signer = accountSigner,
                    store = store,
                    messageStore = null,
                    keyPackageStore = storesA.keyPackageRotation,
                    publisher = MarmotPublisher { event, _ ->
                        aAcked += event
                        true
                    },
                    publishObligationStore = obligations,
                    deviceGroupConfig = storesA.config(listOf(relay.url)),
                ).also { managerA = it }
            },
        ).also { created -> isActiveA = { created.isActive } }
        val routerA = DeviceGroupRouter(engineA, dbA, engineA.manager!!.publisher, storesA) { now }
        engineA.ensureRestored()

        val dbC = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>()).also { databases += it }
        val cAcked = mutableListOf<Event>()
        lateinit var storesC: DeviceGroupStores
        dbC.prepareMarmotEngineForIdentity(
            deviceGroupOwner = owner,
            identityToken = Any(),
            factory = { database ->
                var isActiveC: () -> Boolean = { true }
                val s = DeviceGroupStores(database, owner) { isActiveC() }.also { storesC = it }
                MarmotEngine(
                    database = database,
                    deviceStores = s,
                    managerFactory = { store, obligations ->
                        MarmotManager(
                            signer = accountSigner,
                            store = store,
                            messageStore = null,
                            keyPackageStore = s.keyPackageRotation,
                            publisher = MarmotPublisher { event, _ ->
                                cAcked += event
                                true
                            },
                            publishObligationStore = obligations,
                            deviceGroupConfig = s.config(listOf(relay.url)),
                        )
                    },
                ).also { created -> isActiveC = { created.isActive } }
            },
        )
        dbC.marmotEngine.ensureRestored()
        val routerC = assertNotNull(dbC.marmotEngine.deviceGroupRouter)

        val sessionIdC = routerC.startPairing()
        val linkKpEventC = cAcked.filterIsInstance<KeyPackageEvent>().last()
        val linkKeyPackageC = KeyPackageUtils.decodeKeyPackage(Base64.decode(linkKpEventC.content))
        val profileEventId = owner.take(32).padEnd(64, 'c')
        dbA.nostrEventDao().upsert(
            NostrEvent(id = profileEventId, pubKey = owner, kind = 0, tags = emptyArray(), content = "{}", sig = "0".repeat(128)),
        )
        dbA.profileDao().upsert(
            Profile(publicKey = owner, userName = "dev", nostrEventId = profileEventId),
        )
        dbA.nostrEventDao().upsert(
            NostrEvent(
                id = linkKpEventC.id,
                pubKey = linkKpEventC.pubKey,
                kind = linkKpEventC.kind,
                tags = linkKpEventC.tags,
                content = linkKpEventC.content,
                sig = linkKpEventC.sig,
                createdAt = Instant.fromEpochSeconds(linkKpEventC.createdAt),
            ),
        )
        dbA.marmotKeyPackageDao().upsert(
            MarmotKeyPackage(
                id = linkKpEventC.id,
                publicKey = owner,
                tlsEncodedMarmotKeyPackage = Base64.decode(linkKpEventC.content),
            ),
        )
        assertTrue(routerA.onGiftWrap(cAcked.last { it is GiftWrapEvent } as GiftWrapEvent))
        assertTrue(routerC.onGiftWrap(aAcked.last { it is GiftWrapEvent } as GiftWrapEvent))
        assertTrue(routerA.onGiftWrap(cAcked.last { it is GiftWrapEvent } as GiftWrapEvent))
        assertTrue(routerA.confirmExistingDevice(sessionIdC))
        assertTrue(routerC.onGiftWrap(aAcked.last { it is GiftWrapEvent } as GiftWrapEvent))
        assertTrue(routerC.confirmNewDevice())
        val aAcksBeforeCWelcome = aAcked.size
        assertTrue(routerA.onGiftWrap(cAcked.last { it is GiftWrapEvent } as GiftWrapEvent))
        val c444Wrap = aAcked.drop(aAcksBeforeCWelcome).last { it is GiftWrapEvent } as GiftWrapEvent
        val inner444C = assertNotNull(DeviceGroupDelivery.unwrapWelcome(c444Wrap, accountSigner))
        val groupId = assertNotNull(managerA.deviceGroups?.deviceGroupNostrId())
        val pqWrapC = MarmotWelcomeSender(accountSigner).wrapWelcomeBytes(
            welcomeBytes = Base64.decode(inner444C.welcomeBase64()),
            recipientPubKey = owner,
            keyPackageEventId = linkKpEventC.id,
            relays = listOf(relay),
            nostrGroupId = groupId,
            keyPackage = linkKeyPackageC,
        ).giftWrapEvent

        val nostrEventC = NostrEvent(
            id = pqWrapC.id,
            pubKey = pqWrapC.pubKey,
            kind = pqWrapC.kind,
            tags = pqWrapC.tags,
            content = pqWrapC.content,
            sig = pqWrapC.sig,
            createdAt = Instant.fromEpochSeconds(pqWrapC.createdAt),
        )
        return PendingLinkScenario(
            account = account,
            owner = owner,
            relay = relay,
            dbC = dbC,
            routerC = routerC,
            storesC = storesC,
            nostrEventC = nostrEventC,
        )
    }

    private class ReplayingSocketClient(
        override val socketUrl: String,
        private val emitScope: CoroutineScope,
        private val deliveredEvent: NostrEvent,
        private val targetSubIds: Set<String>,
        private val onOpened: SocketConnectionOpenedCallback? = null,
    ) : NostrSocketClient {
        private val _incomingMessages = MutableSharedFlow<NostrIncomingMessage>(extraBufferCapacity = 32)
        override val incomingMessages: SharedFlow<NostrIncomingMessage> = _incomingMessages.asSharedFlow()
        override var autoReconnect: Boolean = false
        val requestedSubIds = CopyOnWriteArrayList<String>()
        val requestedFiltersBySubId = ConcurrentHashMap<String, JsonArray>()

        override suspend fun close() = Unit
        override suspend fun ensureSocketConnectionOrThrow() {
            onOpened?.invoke(socketUrl)
        }

        override suspend fun sendMESSAGE(text: String, ensureSessionBeforeSend: Boolean) {
            val arr = runCatching { Json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return
            if (arr.getOrNull(0)?.jsonPrimitive?.content != "REQ") return
            val subId = arr.getOrNull(1)?.jsonPrimitive?.content ?: return
            requestedSubIds.add(subId)
            requestedFiltersBySubId[subId] = arr
            if (subId in targetSubIds || subId.startsWith("dg-retry:")) {
                emitScope.launch {
                    _incomingMessages.subscriptionCount.first { it > 0 }
                    delay(10)
                    _incomingMessages.emit(NostrIncomingMessage.EventMessage(subId, deliveredEvent))
                    _incomingMessages.emit(NostrIncomingMessage.EoseMessage(subId))
                }
            } else if (subId.startsWith("live-")) {
                emitScope.launch {
                    _incomingMessages.subscriptionCount.first { it > 0 }
                    delay(10)
                    _incomingMessages.emit(NostrIncomingMessage.EoseMessage(subId))
                }
            }
        }

        override suspend fun sendAUTH(signedEvent: JsonObject) = Unit
        override suspend fun sendCLOSE(subscriptionId: String) = Unit
        override suspend fun sendCOUNT(data: JsonObject): String = "unused"
        override suspend fun sendEVENT(signedEvent: JsonObject) = Unit
        override suspend fun sendREQ(subscriptionId: String, data: JsonObject) = Unit
    }

    private fun startSyncViewModel(
        scenario: PendingLinkScenario,
        name: String,
        initialReqId: String,
        retryDelay: (Int) -> kotlin.time.Duration = { 5.milliseconds },
        inMemoryRetryDelay: (Int) -> kotlin.time.Duration = { 200.milliseconds },
        clientsByUrl: ConcurrentHashMap<String, ReplayingSocketClient> = ConcurrentHashMap(),
    ): Pair<DatabaseNostrRepository, ConcurrentHashMap<String, ReplayingSocketClient>> {
        val identityC = signingIdentity(scenario.account, name)
        val activeIdentity = MutableStateFlow<Identity?>(identityC)
        val relayRepository = object : RelayRepository {
            override suspend fun observePublicKeyRelays(publicKey: String): Flow<List<Relay>> = flow {
                emit(listOf(Relay(publicKey = scenario.owner, type = "user", url = scenario.relay.url, read = true, write = true)))
            }
        }
        val socketFactory = object : NostrSocketClientFactory {
            override fun create(
                wssUrl: String,
                incomingCompressionEnabled: Boolean,
                onSocketConnectionOpened: SocketConnectionOpenedCallback?,
                onSocketConnectionClosed: SocketConnectionClosedCallback?,
                onSocketConnectionReopened: SocketConnectionReopenedCallback?,
            ): NostrSocketClient = ReplayingSocketClient(
                socketUrl = wssUrl,
                emitScope = vmScope,
                deliveredEvent = scenario.nostrEventC,
                targetSubIds = setOf(initialReqId),
                onOpened = onSocketConnectionOpened,
            ).also {
                clientsByUrl[wssUrl] = it
                onSocketConnectionOpened?.invoke(wssUrl)
            }
        }
        val nostrRepository = DatabaseNostrRepository(scenario.dbC, repoScope, activeIdentity).apply {
            deferredInMemoryRetryDelayForTest = inMemoryRetryDelay
        }
        val chatRepository = DatabaseChatRepository(scenario.dbC, repoScope, activeIdentity)
        SynchronizationViewModel(
            activeIdentityStateFlow = activeIdentity,
            nostrRepository = nostrRepository,
            chatRepository = chatRepository,
            relayRepository = relayRepository,
            scope = vmScope,
            nostrSocketClientFactory = socketFactory,
            deviceGroupRetryDelay = retryDelay,
        )
        return nostrRepository to clientsByUrl
    }

    @Test
    fun `deferRetry durably survives SynchronizationViewModel sent-to-EOSE completion and retries via pump`() = runBlocking {
        val scenario = setupPendingLinkScenario("wss://dg-sync-retry.invalid")
        scenario.storesC.beforeTrustSaveHookForTest = {
            scenario.storesC.beforeTrustSaveHookForTest = null
            error("transient sqlite write error")
        }
        scenario.storesC.beforeInboundWelcomeSaveHookForTest = {
            scenario.storesC.beforeInboundWelcomeSaveHookForTest = null
            error("disk full retaining inbound welcome")
        }

        val initialReqId = "initial-sync-pq-welcome"
        val (_, clientsByUrl) = startSyncViewModel(scenario, "device-c", initialReqId)

        scenario.dbC.synchronizeNostrEventRequestDao().insert(
            listOf(
                SynchronizeNostrEventRequest(
                    id = initialReqId,
                    purpose = "deviceGroupTest",
                    relayURL = scenario.relay.url,
                    level = 0,
                    synchronizationFilters = arrayOf(SynchronizationFilter(ids = arrayOf(scenario.nostrEventC.id))),
                    ownerPublicKey = scenario.owner,
                ),
            ),
        )

        withTimeout(15_000) {
            while (true) {
                val rows = scenario.dbC.synchronizeNostrEventRequestDao().getAll()
                val initialStatus = rows.singleOrNull { it.id == initialReqId }?.status
                val retryRow = rows.singleOrNull { it.id.startsWith("dg-retry:1:") }
                if (initialStatus == "complete" &&
                    retryRow?.status == "processed" &&
                    scenario.routerC.state.value.isLinked
                ) {
                    break
                }
                delay(25)
            }
        }

        val client = assertNotNull(clientsByUrl[scenario.relay.url])
        assertTrue(initialReqId in client.requestedSubIds)
        val retrySubId = scenario.dbC.synchronizeNostrEventRequestDao().getAll().single { it.id.startsWith("dg-retry:1:") }.id
        assertTrue(retrySubId in client.requestedSubIds)
        val retryFilterText = client.requestedFiltersBySubId[retrySubId].toString()
        assertTrue(scenario.nostrEventC.id in retryFilterText)
        assertEquals(null, scenario.dbC.nostrEventDao().getNostrEventById(scenario.nostrEventC.id))
        assertTrue(scenario.storesC.loadPendingInboundLinkWelcomes().isEmpty())
        assertTrue(scenario.dbC.synchronizeNostrEventRequestDao().getAll().none { it.status == "pending" })
    }

    @Test
    fun `retryRowInsertFailureDoesNotCompleteSentRequestOnEoseAndRecovers`() = runBlocking {
        // Case A: retry-row insert fails once while resetSentToPending succeeds on EOSE.
        val scenarioA = setupPendingLinkScenario("wss://dg-insert-fail-a.invalid")
        val initialReqIdA = "initial-sync-insert-fail-a"
        val (repoA, clientsA) = startSyncViewModel(scenarioA, "device-c-a", initialReqIdA)
        val completedStatusesObserved = CopyOnWriteArrayList<String>()

        scenarioA.storesC.beforeTrustSaveHookForTest = {
            scenarioA.storesC.beforeTrustSaveHookForTest = null
            error("transient sqlite write error")
        }
        scenarioA.storesC.beforeInboundWelcomeSaveHookForTest = {
            scenarioA.storesC.beforeInboundWelcomeSaveHookForTest = null
            error("disk full retaining inbound welcome")
        }
        repoA.beforeDeferredSyncInsertHookForTest = {
            repoA.beforeDeferredSyncInsertHookForTest = null
            error("sqlite full on dg-retry insert")
        }

        scenarioA.dbC.synchronizeNostrEventRequestDao().insert(
            listOf(
                SynchronizeNostrEventRequest(
                    id = initialReqIdA,
                    purpose = "deviceGroupTest",
                    relayURL = scenarioA.relay.url,
                    level = 0,
                    synchronizationFilters = arrayOf(SynchronizationFilter(ids = arrayOf(scenarioA.nostrEventC.id))),
                    ownerPublicKey = scenarioA.owner,
                ),
            ),
        )

        withTimeout(15_000) {
            while (true) {
                val rows = scenarioA.dbC.synchronizeNostrEventRequestDao().getAll()
                val req = rows.singleOrNull { it.id == initialReqIdA }
                req?.status?.let { completedStatusesObserved += it }
                if (req?.status == "processed" && scenarioA.routerC.state.value.isLinked) break
                delay(15)
            }
        }
        assertFalse("complete" in completedStatusesObserved)
        val clientA = assertNotNull(clientsA[scenarioA.relay.url])
        assertTrue(clientA.requestedSubIds.count { it == initialReqIdA } >= 2)

        // Case B: both retry-row insert AND EOSE resetSentToPending fail; request never becomes
        // complete and backed-off in-memory flusher recovers once storage clears.
        val scenarioB = setupPendingLinkScenario("wss://dg-insert-fail-b.invalid")
        val initialReqIdB = "initial-sync-insert-fail-b"
        val (repoB, _) = startSyncViewModel(
            scenario = scenarioB,
            name = "device-c-b",
            initialReqId = initialReqIdB,
            inMemoryRetryDelay = { 400.milliseconds },
        )
        scenarioB.storesC.beforeTrustSaveHookForTest = {
            error("transient sqlite write error")
        }
        scenarioB.storesC.beforeInboundWelcomeSaveHookForTest = {
            error("disk full retaining inbound welcome")
        }
        repoB.beforeDeferredSyncInsertHookForTest = {
            error("sqlite full on dg-retry insert")
        }
        repoB.beforeDeferredSyncResetHookForTest = {
            error("sqlite full on resetSentToPending")
        }

        scenarioB.dbC.synchronizeNostrEventRequestDao().insert(
            listOf(
                SynchronizeNostrEventRequest(
                    id = initialReqIdB,
                    purpose = "deviceGroupTest",
                    relayURL = scenarioB.relay.url,
                    level = 0,
                    synchronizationFilters = arrayOf(SynchronizationFilter(ids = arrayOf(scenarioB.nostrEventC.id))),
                    ownerPublicKey = scenarioB.owner,
                ),
            ),
        )

        // Wait until first EOSE has fired and storage is still failing: must NEVER be "complete".
        delay(150)
        val stuckStatus = scenarioB.dbC.synchronizeNostrEventRequestDao().getAll().single { it.id == initialReqIdB }.status
        assertEquals("sent", stuckStatus)
        assertFalse(scenarioB.routerC.state.value.isLinked)

        // Clear all failures; the backed-off in-memory recovery flusher completes linking.
        scenarioB.storesC.beforeTrustSaveHookForTest = null
        scenarioB.storesC.beforeInboundWelcomeSaveHookForTest = null
        repoB.beforeDeferredSyncInsertHookForTest = null
        repoB.beforeDeferredSyncResetHookForTest = null

        withTimeout(15_000) {
            while (true) {
                val status = scenarioB.dbC.synchronizeNostrEventRequestDao().getAll()
                    .singleOrNull { it.id == initialReqIdB }?.status
                if (scenarioB.routerC.state.value.isLinked && status == "processed") break
                delay(20)
            }
        }
        val finalRowB = scenarioB.dbC.synchronizeNostrEventRequestDao().getAll().single { it.id == initialReqIdB }
        assertEquals("processed", finalRowB.status)
        assertEquals(null, scenarioB.dbC.nostrEventDao().getNostrEventById(scenarioB.nostrEventC.id))
    }

    @Test
    fun `sixConsecutiveDeferredFailuresDoNotDropWelcomeAndLiveRedeliveryDeduplicates`() = runBlocking {
        val scenario = setupPendingLinkScenario("wss://dg-six-retries.invalid")
        val remainingFailures = AtomicInteger(6)
        scenario.storesC.beforeTrustSaveHookForTest = {
            if (remainingFailures.get() > 0) error("transient trust failure #${remainingFailures.get()}")
        }
        scenario.storesC.beforeInboundWelcomeSaveHookForTest = {
            if (remainingFailures.getAndDecrement() > 0) error("transient retention failure")
        }

        val observedBackoffAttempts = CopyOnWriteArrayList<Int>()
        val initialReqId = "initial-sync-six-failures"
        val (repo, _) = startSyncViewModel(
            scenario = scenario,
            name = "device-c-six",
            initialReqId = initialReqId,
            retryDelay = { attempt ->
                observedBackoffAttempts += attempt
                5.milliseconds
            },
        )

        scenario.dbC.synchronizeNostrEventRequestDao().insert(
            listOf(
                SynchronizeNostrEventRequest(
                    id = initialReqId,
                    purpose = "deviceGroupTest",
                    relayURL = scenario.relay.url,
                    level = 0,
                    synchronizationFilters = arrayOf(SynchronizationFilter(ids = arrayOf(scenario.nostrEventC.id))),
                    ownerPublicKey = scenario.owner,
                ),
            ),
        )

        withTimeout(15_000) {
            while (!scenario.routerC.state.value.isLinked) {
                delay(25)
            }
        }

        val rows = scenario.dbC.synchronizeNostrEventRequestDao().getAll()
        assertEquals(listOf(1, 2, 3, 4, 5, 6), observedBackoffAttempts.toList())
        assertTrue(rows.any { it.id.startsWith("dg-retry:6:${scenario.nostrEventC.id}:") && it.status == "processed" })
        assertTrue(rows.none { it.status == "pending" })

        // Verify repeated live-ingress DEFER_RETRY deduplicates to one active dg-retry row, and
        // requeueStaleDeviceGroupSyncRequests resurrects interrupted sent dg-retry rows only.
        val scenarioD = setupPendingLinkScenario("wss://dg-live-dedup.invalid")
        val repoScopeD = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repoD = DatabaseNostrRepository(scenarioD.dbC, repoScopeD, MutableStateFlow(null))
            scenarioD.storesC.beforeTrustSaveHookForTest = { error("trust outage") }
            scenarioD.storesC.beforeInboundWelcomeSaveHookForTest = { error("retention outage") }
            repeat(3) {
                repoD.saveNostrEvent(
                    nostrEvent = scenarioD.nostrEventC,
                    relayURL = scenarioD.relay.url,
                    synchronizationRelayURLs = listOf(scenarioD.relay.url),
                    level = 0,
                    activeKeyPair = scenarioD.account,
                )
            }
            val activeRetries = scenarioD.dbC.synchronizeNostrEventRequestDao().getAll()
                .filter { it.id.startsWith("dg-retry:1:${scenarioD.nostrEventC.id}:") }
            assertEquals(1, activeRetries.size)

            val retryRow = activeRetries.single()
            repoD.synchronizeNostrEventRequestProcessed(retryRow)
            scenarioD.dbC.synchronizeNostrEventRequestDao().insert(
                listOf(
                    SynchronizeNostrEventRequest(
                        id = "unrelated-sent-sync",
                        purpose = "profile",
                        status = "sent",
                        relayURL = scenarioD.relay.url,
                        level = 0,
                        synchronizationFilters = emptyArray(),
                        ownerPublicKey = scenarioD.owner,
                    ),
                ),
            )
            assertEquals(1, repoD.requeueStaleDeviceGroupSyncRequests())
            val afterReset = scenarioD.dbC.synchronizeNostrEventRequestDao().getAll()
            assertEquals("pending", afterReset.single { it.id == retryRow.id }.status)
            assertEquals("sent", afterReset.single { it.id == "unrelated-sent-sync" }.status)
        } finally {
            repoScopeD.cancel()
        }
    }
}
