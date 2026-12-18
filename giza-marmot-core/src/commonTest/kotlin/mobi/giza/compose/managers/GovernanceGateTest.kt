package mobi.giza.compose.managers

import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.marmot.appComponents.AdminPolicyV1
import com.vitorpamplona.marmot.appComponents.CurrentProfileGroupFactory
import com.vitorpamplona.marmot.appComponents.GroupProfileV1
import com.vitorpamplona.marmot.groups.MarmotGroupPolicy
import com.vitorpamplona.marmot.mip03GroupMessages.GroupEventEncryption
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.mls.messages.CommitResult
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import mobi.giza.compose.extensions.exporterSecret
import mobi.giza.compose.nostr.frost.GovernanceChange
import mobi.giza.compose.nostr.frost.GovernanceStatementEvent
import mobi.giza.compose.nostr.frost.OwnCommitEvent
import mobi.giza.compose.nostr.frost.copyEvent
import mobi.giza.compose.nostr.frost.copyGroupEvent
import mobi.giza.compose.nostr.frost.signedTestEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class GovernanceGateTest {
    private val proposer = KeyPair()
    private val proposerHex = proposer.pubKey.toHexKey()
    private val roomKey = KeyPair()
    private val roomId = roomKey.pubKey.toHexKey()
    private lateinit var proposerGroup: MlsGroup

    private suspend fun governedGroup(minimumAdmins: Int = 1): MlsGroup {
        val description = MarmotRoomIdentity.describe(
            GovernanceMarker.describe("${KeyedRoomPathParser.PATH_MARKER}m/9420/0/0", minimumAdmins),
            roomId,
        )
        proposerGroup = CurrentProfileGroupFactory.createGroup(
            signer = NostrSignerInternal(proposer),
            nostrGroupId = RandomInstance.bytes(32),
            relays = listOf("wss://relay.example"),
            profile = GroupProfileV1(name = "governed", description = description),
        )
        val observer = NostrSignerInternal(KeyPair())
        val observerBundle = CurrentProfileGroupFactory.createKeyPackage(observer)
        val founding = proposerGroup.addMember(observerBundle.keyPackage.toTlsBytes())
        return MlsGroup.processWelcome(founding.welcomeBytes!!, observerBundle, MarmotGroupPolicy)
    }

    private data class Staged(
        val group: MlsGroup,
        val result: CommitResult,
        val inner: GroupEvent,
        val change: GovernanceChange,
    )

    private suspend fun staged(
        group: MlsGroup,
        operation: (MlsGroup) -> Unit,
    ): Staged {
        val recorder = GovernanceGate.RecordingPolicy()
        val copy = MlsGroup.restore(proposerGroup.saveState(), recorder)
        operation(copy)
        val result = copy.commit()
        val seen = assertNotNull(recorder.seen)
        val change = assertNotNull(GovernanceChange.of(group.view(), seen.second))
        val inner = NostrSignerInternal(proposer).sign(
            GroupEvent.build(
                encryptedContentBase64 = GroupEventEncryption.encrypt(
                    result.framedCommitBytes,
                    result.preCommitExporterSecret,
                ),
                nostrGroupId = group.routingId(),
            ),
        )
        return Staged(copy, result, inner, change)
    }

    private suspend fun stagedAdd(group: MlsGroup): Staged {
        val joiner = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(KeyPair()))
        return staged(group) { it.proposeAdd(joiner.keyPackage.toTlsBytes()) }
    }

    private fun statement(
        staged: Staged,
        group: MlsGroup,
        change: GovernanceChange = staged.change,
        epoch: Long = group.epoch,
        about: String = roomId,
        signer: KeyPair = roomKey,
    ) = signedTestEvent(
        signer = signer,
        kind = GovernanceStatementEvent.KIND,
        tags = GovernanceStatementEvent.assembleTags(about, epoch, change, proposerHex),
        content = staged.inner.toJson(),
    )

    private fun ownCommit(staged: Staged, group: MlsGroup, signer: KeyPair = proposer, epoch: Long = group.epoch) =
        signedTestEvent(
            signer = signer,
            kind = OwnCommitEvent.KIND,
            tags = OwnCommitEvent.assembleTags(roomId, epoch),
            content = staged.inner.toJson(),
        )

    private fun refusal(result: Result<GroupEvent>): String = assertIs<IllegalStateException>(result.exceptionOrNull()).message!!

    @Test
    fun recordingPolicyCapturesProposalAndCommitterWithoutAdvancingOriginal() = runTest {
        val group = governedGroup()
        val epoch = group.epoch
        val staged = stagedAdd(group)
        val inspection = assertNotNull(GovernanceGate.inspect(group, staged.inner))

        assertEquals(epoch, group.epoch)
        assertEquals(epoch + 1, inspection.after.epoch)
        assertEquals(proposerHex, inspection.committer)
        assertEquals(staged.change, GovernanceChange.of(inspection.before, inspection.proposals))
    }

    @Test
    fun unsignedCommitIsDetectedAndCannotBeAdmittedAsAnEnvelope() = runTest {
        val group = governedGroup()
        val epoch = group.epoch
        val staged = stagedAdd(group)

        assertTrue(GovernanceGate.isBareCommit(staged.inner, listOf(group.exporterSecret())))
        assertFalse(GovernanceGate.isBareCommit(staged.inner, listOf(ByteArray(32))))
        assertFalse(GovernanceGate.isBareCommit(staged.inner, emptyList()))
        assertTrue(
            GovernanceGate.isValidFramedCommit(
                group.saveState(), staged.result.framedCommitBytes,
                staged.result.preCommitExporterSecret, staged.group.saveState(),
            ),
        )
        assertFalse(GovernanceGate.isValidFramedCommit(group.saveState(), staged.result.framedCommitBytes + byteArrayOf(0)))
        assertFalse(
            GovernanceGate.isValidFramedCommit(
                group.saveState(), staged.result.preCommitExporterSecret, staged.result.preCommitExporterSecret,
            ),
        )
        val bareAsEvent = Event(
            staged.inner.id, staged.inner.pubKey, staged.inner.createdAt, staged.inner.kind,
            staged.inner.tags, staged.inner.content, staged.inner.sig,
        )
        assertEquals("it carries no commit", refusal(GovernanceGate.admit(group, roomId, bareAsEvent)))
        assertEquals(epoch, group.epoch)
    }

    @Test
    fun exactRoomSignedStatementIsAcceptedAndReplayAtNextEpochIsRefused() = runTest {
        val group = governedGroup()
        val staged = stagedAdd(group)
        val signed = statement(staged, group)

        assertEquals(staged.inner.id, GovernanceGate.admit(group, roomId, signed).getOrThrow().id)
        val after = MlsGroup.restore(staged.group.saveState(), MarmotGroupPolicy)
        assertEquals(
            "it was signed for another moment in the group's history",
            refusal(GovernanceGate.admit(after, roomId, signed)),
        )
    }

    @Test
    fun forgedWrongSignerWrongRoomAndWrongEpochHaveAccurateRefusals() = runTest {
        val group = governedGroup()
        val staged = stagedAdd(group)
        val otherRoom = KeyPair().pubKey.toHexKey()

        assertEquals(
            "the group's signature is not on this change",
            refusal(GovernanceGate.admit(group, roomId, statement(staged, group, signer = KeyPair()))),
        )
        assertEquals(
            "it is for another group",
            refusal(GovernanceGate.admit(group, roomId, statement(staged, group, about = otherRoom))),
        )
        assertEquals(
            "it was signed for another moment in the group's history",
            refusal(GovernanceGate.admit(group, roomId, statement(staged, group, epoch = group.epoch + 1))),
        )
        assertEquals(
            "the group's signature is not on this change",
            refusal(GovernanceGate.admit(group, roomId, copyEvent(statement(staged, group), sig = "f".repeat(128)))),
        )
    }

    @Test
    fun statementCannotOmitOrAddEffects() = runTest {
        val group = governedGroup()
        val staged = stagedAdd(group)

        assertEquals(
            "it does not say what its commit does",
            refusal(GovernanceGate.admit(group, roomId, statement(staged, group, change = GovernanceChange()))),
        )
        assertEquals(
            "it does not say what its commit does",
            refusal(
                GovernanceGate.admit(
                    group,
                    roomId,
                    statement(staged, group, change = staged.change.copy(removes = setOf(proposerHex))),
                ),
            ),
        )
    }

    @Test
    fun ownKeyUpdateIsExemptButAnotherSignerCannotUseIt() = runTest {
        val group = governedGroup()
        val staged = staged(group) { }

        assertTrue(GovernanceGate.admit(group, roomId, ownCommit(staged, group)).isSuccess)
        assertEquals(
            "it was not sent by the member who made it",
            refusal(GovernanceGate.admit(group, roomId, ownCommit(staged, group, signer = KeyPair()))),
        )
    }

    @Test
    fun selfLeaveEnvelopeCannotBeAbusedForAddOrAdminModification() = runTest {
        val group = governedGroup()
        val add = stagedAdd(group)
        val otherMember = group.currentMemberIdentities().single { it != proposerHex }
        val adminChange = staged(group) {
            it.proposeAppDataUpdate(AdminPolicyV1.COMPONENT_ID, AdminPolicyV1.ofHex(listOf(proposerHex, otherMember)).encode())
        }

        assertEquals(
            "only the group can sign a change like this one",
            refusal(GovernanceGate.admit(group, roomId, ownCommit(add, group))),
        )
        assertEquals(
            "only the group can sign a change like this one",
            refusal(GovernanceGate.admit(group, roomId, ownCommit(adminChange, group))),
        )
    }

    @Test
    fun signedChangeCannotViolateAdminFloor() = runTest {
        val group = governedGroup(minimumAdmins = 2)
        val staged = staged(group) { }

        assertEquals(
            "it would leave fewer than 2 admins",
            refusal(GovernanceGate.admit(group, roomId, statement(staged, group))),
        )
    }

    @Test
    fun unsignedPreviewStillChecksStructureAndEffectsButAdmitRequiresSignature() = runTest {
        val group = governedGroup()
        val staged = stagedAdd(group)
        val forged = statement(staged, group, signer = KeyPair())

        assertTrue(GovernanceGate.check(group, roomId, forged, requireSignature = false).isSuccess)
        assertTrue(GovernanceGate.admit(group, roomId, forged).isFailure)
        assertEquals(
            "it does not say what its commit does",
            refusal(GovernanceGate.check(group, roomId, statement(staged, group, change = GovernanceChange()), requireSignature = false)),
        )
    }

    @Test
    fun malformedAndForeignEnvelopeKindsFailClosed() = runTest {
        val group = governedGroup()
        val staged = stagedAdd(group)
        val wrongKind = copyEvent(statement(staged, group), kind = OwnCommitEvent.KIND + 100)
        val malformed = copyEvent(statement(staged, group), content = "not-json")

        assertEquals("it is not a commit envelope", refusal(GovernanceGate.admit(group, roomId, wrongKind)))
        assertEquals("it carries no commit", refusal(GovernanceGate.admit(group, roomId, malformed)))
        assertNull(GovernanceGate.inspect(group, copyGroupEvent(staged.inner, content = "invalid-encrypted-content")))
    }
}
