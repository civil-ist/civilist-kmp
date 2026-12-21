package ist.civil.compose.managers

import com.vitorpamplona.marmot.GroupEventResult
import com.vitorpamplona.marmot.MarmotInboundProcessor
import com.vitorpamplona.marmot.appComponents.CurrentProfileGroupFactory
import com.vitorpamplona.marmot.appComponents.GroupProfileV1
import com.vitorpamplona.marmot.foundation.appEvents.MarmotAppEvent
import com.vitorpamplona.marmot.groups.MarmotGroupPolicy
import com.vitorpamplona.marmot.groups.MlsGroupManager
import com.vitorpamplona.marmot.groups.MlsGroupStateStore
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageRotationManager
import com.vitorpamplona.marmot.mip03GroupMessages.GroupEventEncryption
import com.vitorpamplona.marmot.protocolCore.ConvergenceAdmission
import com.vitorpamplona.marmot.protocolCore.ConvergencePolicy
import com.vitorpamplona.marmot.protocolCore.MarmotConvergenceEngine
import com.vitorpamplona.mls.framing.ContentType
import com.vitorpamplona.mls.framing.MlsMessage
import com.vitorpamplona.mls.framing.PrivateMessage
import com.vitorpamplona.mls.framing.WireFormat
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.mls.group.MlsGroupState
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nipC7Chats.ChatEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import ist.civil.compose.extensions.exporterSecret

class RetainedEpochAppGuardTest {
    @Test
    fun validCurrentApplicationSucceedsAndRedeliveryIsDuplicate() = runTest {
        val harness = TestHarness()
        val joined = harness.join(1)
        val event = applicationEvent(joined, "authentic current application")

        val delivered = assertIs<GroupEventResult.ApplicationMessage>(process(harness, joined, event))
        assertEquals(joined.routingId, delivered.groupId)
        assertEquals(joined.authorGroup.epoch, delivered.epoch)
        assertTrue(delivered.innerEventJson.contains("authentic current application"))

        val duplicate = assertIs<GroupEventResult.Duplicate>(process(harness, joined, event))
        assertEquals(joined.routingId, duplicate.groupId)
    }

    @Test
    fun verifiedFormerEpochApplicationsAreAcceptedUnderPriorAndCurrentOuterKeys() = runTest {
        val harness = TestHarness()
        val joined = harness.join(2)
        val priorAuthor = MlsGroup.restore(joined.authorGroup.saveState(), MarmotGroupPolicy)
        val commit = joined.authorGroup.addMember(newKeyPackageBytes())
        val commitEvent = groupEvent(joined.routingId, commit.framedCommitBytes, commit.preCommitExporterSecret)

        assertIs<GroupEventResult.CommitProcessed>(process(harness, joined, commitEvent))
        val currentOuterKey = assertNotNull(harness.manager.getGroup(joined.routingId)).exporterSecret()
        val priorOuterKey = priorAuthor.exporterSecret()

        listOf(priorOuterKey, currentOuterKey).forEachIndexed { index, outerKey ->
            val staleEvent = applicationEvent(
                joined = joined,
                text = "verified former application $index",
                sendingGroup = priorAuthor,
                outerKey = outerKey,
            )
            val delivered = assertIs<GroupEventResult.ApplicationMessage>(process(harness, joined, staleEvent))
            assertTrue(delivered.innerEventJson.contains("verified former application $index"))
        }
    }

    @Test
    fun concurrentCommitsForSameGroupAreSerialized() = runTest {
        val store = InMemoryMlsStateStore()
        val harness = TestHarness(store)
        val joined = harness.join(3)
        val firstCommit = joined.authorGroup.addMember(newKeyPackageBytes())
        val secondCommit = joined.authorGroup.addMember(newKeyPackageBytes())
        val firstEvent = groupEvent(joined.routingId, firstCommit.framedCommitBytes, firstCommit.preCommitExporterSecret)
        val secondEvent = groupEvent(joined.routingId, secondCommit.framedCommitBytes, secondCommit.preCommitExporterSecret)
        val firstSaveStarted = CompletableDeferred<Unit>()
        val releaseFirstSave = CompletableDeferred<Unit>()
        var armedSaves = 0
        store.beforeSave = { groupId, _ ->
            if (groupId == joined.routingId) {
                armedSaves += 1
                if (armedSaves == 1) {
                    firstSaveStarted.complete(Unit)
                    releaseFirstSave.await()
                }
            }
        }

        val first = async(start = CoroutineStart.UNDISPATCHED) { process(harness, joined, firstEvent) }
        assertTrue(firstSaveStarted.isCompleted)
        val second = async(start = CoroutineStart.UNDISPATCHED) { process(harness, joined, secondEvent) }

        assertEquals(1, armedSaves)
        assertFalse(second.isCompleted)
        releaseFirstSave.complete(Unit)

        assertIs<GroupEventResult.CommitProcessed>(first.await())
        assertIs<GroupEventResult.CommitProcessed>(second.await())
        assertEquals(2, armedSaves)
        assertEquals(joined.authorGroup.epoch, harness.manager.getGroup(joined.routingId)?.epoch)
    }

    @Test
    fun callbackDrivenAdvanceBetweenSnapshotAndInboundFailsClosed() = runTest {
        var armed = false
        var clockReads = 0
        var advancement: Deferred<Unit>? = null
        lateinit var harness: TestHarness
        lateinit var joined: JoinedGroup
        lateinit var advancedState: MlsGroupState
        harness = TestHarness(
            nowMs = {
                if (!armed) {
                    0L
                } else {
                    val read = clockReads++
                    if (read == 1) {
                        advancement = this@runTest.async(start = CoroutineStart.UNDISPATCHED) {
                            harness.manager.installState(joined.routingId, advancedState)
                        }
                    }
                    1L
                }
            },
        )
        joined = harness.join(4)
        val originalState = assertNotNull(harness.manager.snapshot(joined.routingId))
        val commit = joined.authorGroup.addMember(newKeyPackageBytes())
        advancedState = MlsGroup.restore(originalState, MarmotGroupPolicy)
            .apply { processMessage(commit.framedCommitBytes) }
            .saveState()
        assertEquals(
            ConvergenceAdmission.ADMITTED,
            harness.convergence.offerDivergent(joined.routingId, commit.framedCommitBytes, originalState.groupContext.epoch),
        )
        assertNotNull(harness.inbound.openConvergencePasses()[joined.routingId])
        val futureApplication = applicationEvent(joined, "application from concurrently installed epoch")
        armed = true

        val error = assertIs<GroupEventResult.Error>(process(harness, joined, futureApplication))

        assertEquals(RetainedEpochAppGuard.REJECTION_REASON, error.message)
        assertNotNull(advancement).await()
        assertTrue(clockReads >= 2)
        assertEquals(advancedState.groupContext.epoch, harness.manager.getGroup(joined.routingId)?.epoch)
        assertTrue(
            assertNotNull(harness.manager.getGroup(joined.routingId))
                .exporterSecret()
                .contentEquals(joined.authorGroup.exporterSecret()),
        )
    }

    @Test
    fun exceptionAfterSuccessfulProbeLeavesSnapshotUntouchedAndReleasesLock() = runTest {
        var armed = false
        var failInboundSettlement = true
        var clockReads = 0
        val harness = TestHarness(
            nowMs = {
                if (!armed) {
                    0L
                } else {
                    val read = clockReads++
                    if (read == 1 && failInboundSettlement) {
                        throw IllegalStateException("stop before inbound decryption")
                    }
                    1L
                }
            },
        )
        val joined = harness.join(5)
        val originalState = assertNotNull(harness.manager.snapshot(joined.routingId))
        val divergentCommit = MlsGroup.restore(joined.authorGroup.saveState(), MarmotGroupPolicy)
            .addMember(newKeyPackageBytes())
        assertEquals(
            ConvergenceAdmission.ADMITTED,
            harness.convergence.offerDivergent(
                joined.routingId,
                divergentCommit.framedCommitBytes,
                originalState.groupContext.epoch,
            ),
        )
        val event = applicationEvent(joined, "retry after settlement failure")
        armed = true

        val thrown = assertFailsWith<IllegalStateException> { process(harness, joined, event) }
        assertEquals("stop before inbound decryption", thrown.message)
        val stateAfterFailure = assertNotNull(harness.manager.snapshot(joined.routingId))
        assertTrue(originalState.encodeTls().contentEquals(stateAfterFailure.encodeTls()))

        failInboundSettlement = false
        val delivered = assertIs<GroupEventResult.ApplicationMessage>(process(harness, joined, event))
        assertTrue(delivered.innerEventJson.contains("retry after settlement failure"))
    }

    @Test
    fun persistenceFailureInOneGroupDoesNotBlockAnotherGroup() = runTest {
        val store = InMemoryMlsStateStore()
        val harness = TestHarness(store)
        val failing = harness.join(6)
        val independent = harness.join(7)
        val commit = failing.authorGroup.addMember(newKeyPackageBytes())
        val commitEvent = groupEvent(failing.routingId, commit.framedCommitBytes, commit.preCommitExporterSecret)
        val independentEvent = applicationEvent(independent, "independent group remains usable")
        store.beforeSave = { groupId, _ ->
            if (groupId == failing.routingId) throw IllegalStateException("injected persistence failure")
        }

        assertIs<GroupEventResult.Error>(process(harness, failing, commitEvent))
        val delivered = assertIs<GroupEventResult.ApplicationMessage>(process(harness, independent, independentEvent))
        assertEquals(independent.routingId, delivered.groupId)
        assertTrue(delivered.innerEventJson.contains("independent group remains usable"))
    }

    @Test
    fun decodePrivateApplicationOrNullHandlesMalformedAndNonApplicationMessages() {
        val applicationBytes = privateMessageBytes(ContentType.APPLICATION)
        val decoded = assertNotNull(RetainedEpochAppGuard.decodePrivateApplicationOrNull(applicationBytes))
        assertEquals(ContentType.APPLICATION, decoded.contentType)
        assertEquals(9L, decoded.epoch)

        listOf(ContentType.COMMIT, ContentType.PROPOSAL).forEach { contentType ->
            assertNull(RetainedEpochAppGuard.decodePrivateApplicationOrNull(privateMessageBytes(contentType)))
        }
        val publicMessage = MlsMessage(
            version = MlsMessage.MLS_VERSION_10,
            wireFormat = WireFormat.PUBLIC_MESSAGE,
            payload = applicationBytes,
        ).toTlsBytes()
        assertNull(RetainedEpochAppGuard.decodePrivateApplicationOrNull(publicMessage))
        assertNull(RetainedEpochAppGuard.decodePrivateApplicationOrNull(ByteArray(0)))
        assertNull(RetainedEpochAppGuard.decodePrivateApplicationOrNull(byteArrayOf(1, 2, 3)))
        val malformedPrivatePayload = MlsMessage(
            version = MlsMessage.MLS_VERSION_10,
            wireFormat = WireFormat.PRIVATE_MESSAGE,
            payload = byteArrayOf(4, 5, 6),
        ).toTlsBytes()
        assertNull(RetainedEpochAppGuard.decodePrivateApplicationOrNull(malformedPrivatePayload))
    }

    private suspend fun process(harness: TestHarness, joined: JoinedGroup, event: GroupEvent): GroupEventResult =
        RetainedEpochAppGuard.processGroupEventVerified(harness.manager, harness.inbound, event)

    private suspend fun newKeyPackageBytes(): ByteArray =
        CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(KeyPair())).keyPackage.toTlsBytes()

    private suspend fun applicationEvent(
        joined: JoinedGroup,
        text: String,
        sendingGroup: MlsGroup = joined.authorGroup,
        outerKey: ByteArray = sendingGroup.exporterSecret(),
    ): GroupEvent {
        val payload = MarmotAppEvent.build(
            pubKey = joined.author.pubKey,
            kind = ChatEvent.KIND,
            content = text,
            createdAt = 1_700_000_000L,
        ).encodeToPayload()
        return groupEvent(joined.routingId, sendingGroup.encrypt(payload), outerKey)
    }

    private suspend fun groupEvent(routingId: String, mlsBytes: ByteArray, outerKey: ByteArray): GroupEvent {
        val encrypted = GroupEventEncryption.encrypt(mlsBytes, outerKey)
        return NostrSignerInternal(KeyPair()).sign(GroupEvent.build(encrypted, routingId))
    }

    private fun privateMessageBytes(contentType: ContentType): ByteArray {
        val privateMessage = PrivateMessage(
            groupId = byteArrayOf(1, 2),
            epoch = 9L,
            contentType = contentType,
            authenticatedData = ByteArray(0),
            encryptedSenderData = byteArrayOf(3),
            ciphertext = byteArrayOf(4),
        )
        return MlsMessage(
            version = MlsMessage.MLS_VERSION_10,
            wireFormat = WireFormat.PRIVATE_MESSAGE,
            payload = privateMessage.toTlsBytes(),
        ).toTlsBytes()
    }

    private data class JoinedGroup(
        val routingId: String,
        val author: NostrSignerInternal,
        val authorGroup: MlsGroup,
    )

    private class TestHarness(
        val store: InMemoryMlsStateStore = InMemoryMlsStateStore(),
        nowMs: () -> Long = { 0L },
    ) {
        val manager = MlsGroupManager(store)
        val convergence = MarmotConvergenceEngine(manager, ConvergencePolicy.V1, nowMs)
        val inbound = MarmotInboundProcessor(manager, KeyPackageRotationManager(), convergence)

        suspend fun join(id: Int): JoinedGroup {
            val routingBytes = ByteArray(32) { id.toByte() }
            val routingId = routingBytes.toHexKey()
            val author = NostrSignerInternal(KeyPair())
            val observer = NostrSignerInternal(KeyPair())
            val authorGroup = CurrentProfileGroupFactory.createGroup(
                signer = author,
                nostrGroupId = routingBytes,
                relays = listOf("wss://relay.example"),
                profile = GroupProfileV1(name = "guard-$id", description = ""),
            )
            val observerBundle = CurrentProfileGroupFactory.createKeyPackage(observer)
            val founding = authorGroup.addMembers(listOf(observerBundle.keyPackage.toTlsBytes()))
            val observerGroup = MlsGroup.processWelcome(
                assertNotNull(founding.welcomeBytes),
                observerBundle,
                MarmotGroupPolicy,
            )
            manager.adoptGroup(routingId, observerGroup)
            inbound.trackGroup(routingId)
            return JoinedGroup(routingId, author, authorGroup)
        }
    }

    private class InMemoryMlsStateStore : MlsGroupStateStore {
        private val states = mutableMapOf<String, ByteArray>()
        private val retained = mutableMapOf<String, List<ByteArray>>()
        var beforeSave: suspend (String, ByteArray) -> Unit = { _, _ -> }

        override suspend fun save(nostrGroupId: String, state: ByteArray) {
            beforeSave(nostrGroupId, state)
            states[nostrGroupId] = state.copyOf()
        }

        override suspend fun load(nostrGroupId: String): ByteArray? = states[nostrGroupId]?.copyOf()

        override suspend fun delete(nostrGroupId: String) {
            states.remove(nostrGroupId)
            retained.remove(nostrGroupId)
        }

        override suspend fun listGroups(): List<String> = states.keys.toList()

        override suspend fun saveRetainedEpochs(nostrGroupId: String, retainedSecrets: List<ByteArray>) {
            retained[nostrGroupId] = retainedSecrets.map { it.copyOf() }
        }

        override suspend fun loadRetainedEpochs(nostrGroupId: String): List<ByteArray> =
            retained[nostrGroupId].orEmpty().map { it.copyOf() }
    }
}
