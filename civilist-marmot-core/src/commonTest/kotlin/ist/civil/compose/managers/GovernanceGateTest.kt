package ist.civil.compose.managers

import com.vitorpamplona.crypto.curve25519.Ed25519
import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.marmot.appComponents.AccountDevicesV1
import com.vitorpamplona.marmot.appComponents.AppComponentIds
import com.vitorpamplona.marmot.appComponents.AdminPolicyV1
import com.vitorpamplona.marmot.appComponents.CurrentProfileGroupFactory
import com.vitorpamplona.marmot.appComponents.GroupProfileV1
import com.vitorpamplona.marmot.appComponents.GroupLifecycleV1
import com.vitorpamplona.marmot.appComponents.accountIdentityProof.AccountIdentityProofV2
import com.vitorpamplona.marmot.groups.MarmotCapabilities
import com.vitorpamplona.marmot.groups.MarmotGroupPolicy
import com.vitorpamplona.marmot.groups.MlsGroupManager
import com.vitorpamplona.marmot.groups.MlsGroupStateStore
import com.vitorpamplona.marmot.groups.currentAdminIdentities
import com.vitorpamplona.marmot.mip01Groups.MlsCiphersuite
import com.vitorpamplona.marmot.mip03GroupMessages.GroupEventEncryption
import com.vitorpamplona.mls.components.AppDataDictionary
import com.vitorpamplona.mls.components.ComponentData
import com.vitorpamplona.mls.components.ComponentsList
import com.vitorpamplona.mls.group.GroupView
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.mls.group.MlsGroupPolicy
import com.vitorpamplona.mls.group.PendingProposal
import com.vitorpamplona.mls.messages.CommitResult
import com.vitorpamplona.mls.messages.Proposal
import com.vitorpamplona.mls.tree.Credential
import com.vitorpamplona.mls.tree.Extension
import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import ist.civil.compose.extensions.exporterSecret
import ist.civil.compose.nostr.frost.GovernanceChange
import ist.civil.compose.nostr.frost.GovernanceStatementEvent
import ist.civil.compose.nostr.frost.OwnCommitEvent
import ist.civil.compose.nostr.frost.copyEvent
import ist.civil.compose.nostr.frost.copyGroupEvent
import ist.civil.compose.nostr.frost.signedTestEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class GovernanceGateTest {
    private class MemoryStore : MlsGroupStateStore {
        private val states = mutableMapOf<String, ByteArray>()
        override suspend fun save(nostrGroupId: String, state: ByteArray) { states[nostrGroupId] = state }
        override suspend fun load(nostrGroupId: String): ByteArray? = states[nostrGroupId]
        override suspend fun delete(nostrGroupId: String) { states.remove(nostrGroupId) }
        override suspend fun listGroups(): List<String> = states.keys.toList()
        override suspend fun saveRetainedEpochs(nostrGroupId: String, retainedSecrets: List<ByteArray>) = Unit
        override suspend fun loadRetainedEpochs(nostrGroupId: String): List<ByteArray> = emptyList()
    }

    private val proposer = KeyPair()
    private val observer = KeyPair()
    private val proposerHex = proposer.pubKey.toHexKey()
    private val roomKey = KeyPair()
    private val roomId = roomKey.pubKey.toHexKey()
    private lateinit var proposerGroup: MlsGroup

    private suspend fun governedGroup(minimumAdmins: Int = 1, accountDevices: Boolean = false): MlsGroup {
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
        val observerSigner = NostrSignerInternal(observer)
        val observerBundle = CurrentProfileGroupFactory.createKeyPackage(observerSigner)
        val founding = if (accountDevices) {
            val manager = MlsGroupManager(MemoryStore())
            manager.adoptGroup(proposerGroup.routingId(), proposerGroup)
            val secondAccountLeaf = CurrentProfileGroupFactory.createKeyPackage(observerSigner)
            manager.stageFoundingAdd(
                proposerGroup.routingId(),
                listOf(observerBundle.keyPackage.toTlsBytes(), secondAccountLeaf.keyPackage.toTlsBytes()),
                requireAccountDevices = true,
            )
        } else {
            null
        }
        if (founding != null) proposerGroup = MlsGroup.restore(founding.pendingState, MarmotGroupPolicy)
        val welcomeBytes = founding?.result?.welcomeBytes ?: proposerGroup.addMember(observerBundle.keyPackage.toTlsBytes()).welcomeBytes!!
        return MlsGroup.processWelcome(welcomeBytes, observerBundle, MarmotGroupPolicy)
    }

    private data class Staged(
        val group: MlsGroup,
        val result: CommitResult,
        val inner: GroupEvent,
        val change: GovernanceChange,
    )

    private suspend fun stagedFrom(
        sourceGroup: MlsGroup,
        signer: KeyPair,
        permissive: Boolean = false,
        operation: (MlsGroup) -> Unit,
    ): Staged {
        val recorder = GovernanceGate.RecordingPolicy()
        val policy = if (permissive) {
            object : MlsGroupPolicy by recorder {
                override fun authorizeProposal(group: GroupView, proposal: PendingProposal) = Unit

                override fun authorizeSelfRemove(group: GroupView) = Unit

                override fun authorizeCommit(group: GroupView, proposals: List<PendingProposal>, committerLeafIndex: Int) {
                    recorder.seen = Triple(group, proposals, committerLeafIndex)
                }

                override fun validateResultingState(
                    parentExtensions: List<Extension>,
                    proposals: List<PendingProposal>,
                    committerLeafIndex: Int,
                    resulting: GroupView,
                ) = Unit
            }
        } else {
            recorder
        }
        val copy = MlsGroup.restore(sourceGroup.saveState(), policy)
        operation(copy)
        val result = copy.commit()
        val seen = assertNotNull(recorder.seen)
        val change = assertNotNull(GovernanceChange.of(sourceGroup.view(), seen.second))
        val inner = NostrSignerInternal(signer).sign(
            GroupEvent.build(
                encryptedContentBase64 = GroupEventEncryption.encrypt(
                    result.framedCommitBytes,
                    result.preCommitExporterSecret,
                ),
                nostrGroupId = sourceGroup.routingId(),
            ),
        )
        return Staged(copy, result, inner, change)
    }

    private suspend fun staged(
        group: MlsGroup,
        permissive: Boolean = false,
        operation: (MlsGroup) -> Unit,
    ): Staged {
        val recorder = GovernanceGate.RecordingPolicy()
        val policy = if (permissive) {
            object : MlsGroupPolicy by recorder {
                override fun authorizeProposal(group: GroupView, proposal: PendingProposal) = Unit

                override fun authorizeSelfRemove(group: GroupView) = Unit

                override fun authorizeCommit(group: GroupView, proposals: List<PendingProposal>, committerLeafIndex: Int) {
                    recorder.seen = Triple(group, proposals, committerLeafIndex)
                }

                override fun validateResultingState(
                    parentExtensions: List<Extension>,
                    proposals: List<PendingProposal>,
                    committerLeafIndex: Int,
                    resulting: GroupView,
                ) = Unit
            }
        } else {
            recorder
        }
        val copy = MlsGroup.restore(proposerGroup.saveState(), policy)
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
                nostrGroupId = proposerGroup.routingId(),
            ),
        )
        return Staged(copy, result, inner, change)
    }

    private suspend fun stagedAdd(group: MlsGroup): Staged {
        val joiner = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(KeyPair()))
        return staged(group) { it.proposeAdd(joiner.keyPackage.toTlsBytes()) }
    }

    private suspend fun keyPackageClaiming(account: String, proofBy: com.vitorpamplona.quartz.nip01Core.signers.NostrSigner) = run {
        val leafKeys = Ed25519.generateKeyPair()
        val entries = listOf(
            ComponentData(ComponentsList.APP_COMPONENTS_ID, ComponentsList.encode(CurrentProfileGroupFactory.SUPPORTED_COMPONENTS)),
            ComponentData(ComponentsList.SAFE_AAD_ID, ComponentsList.encode(emptyList())),
            ComponentData(AppComponentIds.ACCOUNT_IDENTITY_PROOF_V2, AccountIdentityProofV2.create(proofBy, MlsCiphersuite.DEFAULT, leafKeys.publicKey).encode()),
        )
        MlsGroup.createKeyPackage(
            identity = account.hexToByteArray(),
            policy = MarmotGroupPolicy,
            leafSignatureKeyPair = leafKeys,
            leafExtensions = listOf(AppDataDictionary(entries).toExtension()),
            capabilities = MarmotCapabilities.currentProfileLeaf(),
        )
    }

    private suspend fun stagedSameAccountAdd(group: MlsGroup, permissive: Boolean = false): Staged {
        val device = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(observer))
        val policy = if (permissive) {
            val recorder = GovernanceGate.RecordingPolicy()
            object : MlsGroupPolicy by recorder {
                override fun authorizeCommit(group: GroupView, proposals: List<PendingProposal>, committerLeafIndex: Int) {
                    recorder.seen = Triple(group, proposals, committerLeafIndex)
                }

                override fun validateResultingState(
                    parentExtensions: List<Extension>,
                    proposals: List<PendingProposal>,
                    committerLeafIndex: Int,
                    resulting: GroupView,
                ) = Unit
            }
        } else {
            MarmotGroupPolicy
        }
        val copy = MlsGroup.restore(group.saveState(), policy)
        val result = copy.addMember(device.keyPackage.toTlsBytes())
        val inner = NostrSignerInternal(observer).sign(
            GroupEvent.build(
                encryptedContentBase64 = GroupEventEncryption.encrypt(
                    result.framedCommitBytes,
                    result.preCommitExporterSecret,
                ),
                nostrGroupId = group.routingId(),
            ),
        )
        return Staged(copy, result, inner, GovernanceChange())
    }

    private suspend fun stagedSameAccountRemove(group: MlsGroup, leafIndex: Int): Staged {
        val manager = MlsGroupManager(MemoryStore())
        manager.adoptGroup(group.routingId(), MlsGroup.restore(group.saveState(), MarmotGroupPolicy))
        val result = manager.stageRemoveOwnAccountDevices(group.routingId(), listOf(leafIndex))
        val inner = NostrSignerInternal(observer).sign(
            GroupEvent.build(
                encryptedContentBase64 = GroupEventEncryption.encrypt(result.result.framedCommitBytes, result.result.preCommitExporterSecret),
                nostrGroupId = group.routingId(),
            ),
        )
        val change = GovernanceChange.of(group.view(), listOf(PendingProposal(Proposal.Remove(leafIndex), group.leafIndex)))
        return Staged(MlsGroup.restore(result.pendingState, MarmotGroupPolicy), result.result, inner, checkNotNull(change))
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
    fun sameAccountDeviceAddAndNonLastLeafRemoveAreExempt() = runTest {
        val group = governedGroup(accountDevices = true)
        assertTrue(AccountDevicesV1.isRequired(group.view().extensions))
        assertEquals(observer.pubKey.toHexKey(), group.memberIdentityHex(group.leafIndex))
        val beforeMembers = group.currentMemberIdentities()
        val beforeAdmins = group.currentAdminIdentities()
        val beforeExtensions = group.view().extensions
        val add = stagedSameAccountAdd(group)
        assertEquals(null, GovernanceGate.admit(proposerGroup, roomId, ownCommit(add, proposerGroup, signer = observer)).exceptionOrNull()?.message)
        val addInspection = assertNotNull(GovernanceGate.inspect(proposerGroup, add.inner))
        assertTrue(GovernanceGate.isAccountInternalDeviceChange(addInspection))
        assertEquals(beforeMembers, addInspection.after.currentMemberIdentities())
        assertEquals(beforeAdmins, addInspection.after.currentAdminIdentities())
        assertEquals(beforeExtensions, addInspection.after.view().extensions)

        // Self-authored device changes are recognized directly from priorState + framedCommitBytes + pendingState
        // even though MlsGroup.processFramedCommit refuses commits authored by ownLeafIndex.
        assertNull(GovernanceGate.inspect(group, add.inner))
        assertTrue(
            GovernanceGate.isAccountInternalDeviceCommit(
                priorState = group.saveState(),
                framedCommitBytes = add.result.framedCommitBytes,
                pendingState = add.group.saveState(),
            ),
        )

        proposerGroup = MlsGroup.restore(proposerGroup.saveState(), MarmotGroupPolicy).also {
            it.processFramedCommit(GroupEventEncryption.decrypt(add.inner.encryptedContent(), proposerGroup.exporterSecret()))
        }
        val deviceLeaf = assertNotNull(add.group.members().firstNotNullOfOrNull { (index, leaf) ->
            index.takeIf {
                index != add.group.leafIndex &&
                    (leaf.credential as? Credential.Basic)?.identity?.toHexKey() == observer.pubKey.toHexKey()
            }
        })
        val remove = stagedSameAccountRemove(add.group, deviceLeaf)
        assertEquals(null, GovernanceGate.admit(proposerGroup, roomId, ownCommit(remove, proposerGroup, signer = observer)).exceptionOrNull()?.message)
        val removeInspection = assertNotNull(GovernanceGate.inspect(proposerGroup, remove.inner))
        assertTrue(GovernanceGate.isAccountInternalDeviceChange(removeInspection))
        assertTrue(
            GovernanceGate.isAccountInternalDeviceCommit(
                priorState = add.group.saveState(),
                framedCommitBytes = remove.result.framedCommitBytes,
                pendingState = remove.group.saveState(),
            ),
        )
        assertEquals(beforeMembers, removeInspection.after.currentMemberIdentities())
        assertEquals(beforeAdmins, removeInspection.after.currentAdminIdentities())
        assertEquals(beforeExtensions, removeInspection.after.view().extensions)
    }

    @Test
    fun sameAccountDeviceAddCannotSmuggleAnotherMemberOrAdminChange() = runTest {
        val group = governedGroup(accountDevices = true)
        val other = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(KeyPair()))
        val own = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(proposer))
        val mixedAdd = staged(group) {
            it.proposeAdd(own.keyPackage.toTlsBytes())
            it.proposeAdd(other.keyPackage.toTlsBytes())
        }
        assertEquals(
            "only the group can sign a change like this one",
            refusal(GovernanceGate.admit(group, roomId, ownCommit(mixedAdd, group))),
        )

        val otherMember = group.currentMemberIdentities().single { it != proposerHex }
        val mixedAdmin = staged(group) {
            it.proposeAdd(own.keyPackage.toTlsBytes())
            it.proposeAppDataUpdate(AdminPolicyV1.COMPONENT_ID, AdminPolicyV1.ofHex(listOf(proposerHex, otherMember)).encode())
        }
        assertEquals(
            "only the group can sign a change like this one",
            refusal(GovernanceGate.admit(group, roomId, ownCommit(mixedAdmin, group))),
        )
    }

    @Test
    fun signedWholeAccountRemovalCannotLeaveOneDeviceBehindEvenWhenReAdding() = runTest {
        val group = governedGroup(accountDevices = true)
        val observerLeaves = group.members().mapNotNull { (index, leaf) ->
            index.takeIf { (leaf.credential as? Credential.Basic)?.identity?.toHexKey() == observer.pubKey.toHexKey() }
        }.sorted()
        assertEquals(2, observerLeaves.size)
        val firstLeaf = observerLeaves[0]
        val secondLeaf = observerLeaves[1]

        // Partial Remove(A1) + Add(A3) leaves A2 active and MUST be refused.
        val replacementKeyPackage = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(observer))
        val partialReplace = stagedFrom(proposerGroup, proposer) { copy ->
            copy.proposeRemove(firstLeaf)
            copy.proposeAdd(replacementKeyPackage.keyPackage.toTlsBytes())
        }
        assertEquals(
            "a whole-account removal cannot leave a device behind",
            refusal(GovernanceGate.admit(group, roomId, statement(partialReplace, group))),
        )
        assertFalse(
            GovernanceGate.isAccountInternalDeviceCommit(
                priorState = proposerGroup.saveState(),
                framedCommitBytes = partialReplace.result.framedCommitBytes,
                pendingState = partialReplace.group.saveState(),
            ),
        )

        // Full Remove(A1) + Remove(A2) + Add(A3) removes every pre-commit leaf of observer and MUST be admitted.
        val fullReplace = stagedFrom(proposerGroup, proposer) { copy ->
            copy.proposeRemove(firstLeaf)
            copy.proposeRemove(secondLeaf)
            copy.proposeAdd(replacementKeyPackage.keyPackage.toTlsBytes())
        }
        assertEquals(
            null,
            GovernanceGate.admit(group, roomId, statement(fullReplace, group)).exceptionOrNull()?.message,
        )
    }

    @Test
    fun governedDisbandIsAdmittedWhenCommitterHoldsSecondDeviceLeaf() = runTest {
        val observerGroup = governedGroup(accountDevices = true)
        val proposerSecondDevice = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(proposer))
        val addSecond = stagedFrom(proposerGroup, proposer) { copy ->
            copy.proposeAdd(proposerSecondDevice.keyPackage.toTlsBytes())
        }
        proposerGroup = MlsGroup.restore(addSecond.group.saveState(), MarmotGroupPolicy)
        val syncedObserver = MlsGroup.restore(observerGroup.saveState(), MarmotGroupPolicy).also {
            it.processFramedCommit(GroupEventEncryption.decrypt(addSecond.inner.encryptedContent(), observerGroup.exporterSecret()))
        }

        val disband = stagedFrom(proposerGroup, proposer) { copy ->
            copy.proposeAppDataUpdate(GroupLifecycleV1.COMPONENT_ID, GroupLifecycleV1.DISBANDED.encode())
            copy.proposeAppDataUpdate(AdminPolicyV1.COMPONENT_ID, AdminPolicyV1.ofHex(listOf(proposerHex)).encode())
            for ((leafIndex, _) in copy.members()) {
                if (leafIndex != copy.leafIndex) copy.proposeRemove(leafIndex)
            }
        }
        assertEquals(
            null,
            GovernanceGate.admit(syncedObserver, roomId, statement(disband, syncedObserver)).exceptionOrNull()?.message,
        )
    }

    @Test
    fun accountInternalBypassNeverRemovesAnotherAccountOrItsOwnLastLeaf() = runTest {
        val group = governedGroup(accountDevices = true)
        val otherLeaf = assertNotNull(group.members().firstNotNullOfOrNull { (index, leaf) ->
            index.takeIf { (leaf.credential as? Credential.Basic)?.identity?.toHexKey() != proposerHex }
        })
        val another = staged(group) { it.proposeRemove(otherLeaf) }
        assertEquals(
            "only the group can sign a change like this one",
            refusal(GovernanceGate.admit(group, roomId, ownCommit(another, group))),
        )

        // Last-leaf removal via SelfRemove for an admin (and removing another account's only remaining leaf)
        // cannot bypass governance via OwnCommitEvent.
        val nonLast = stagedSameAccountRemove(group, group.members().map { it.first }.first { it != group.leafIndex && it != proposerGroup.leafIndex })
        val afterDropProposer = MlsGroup.restore(proposerGroup.saveState(), MarmotGroupPolicy).also {
            it.processFramedCommit(GroupEventEncryption.decrypt(nonLast.inner.encryptedContent(), proposerGroup.exporterSecret()))
        }
        val makeObserverAdmin = stagedFrom(afterDropProposer, proposer) { copy ->
            copy.proposeAppDataUpdate(AdminPolicyV1.COMPONENT_ID, AdminPolicyV1.ofHex(listOf(proposerHex, observer.pubKey.toHexKey())).encode())
        }
        val afterAdminProposer = MlsGroup.restore(makeObserverAdmin.group.saveState(), MarmotGroupPolicy)
        val afterAdminObserver = MlsGroup.restore(nonLast.group.saveState(), MarmotGroupPolicy).also {
            it.processFramedCommit(GroupEventEncryption.decrypt(makeObserverAdmin.inner.encryptedContent(), nonLast.group.exporterSecret()))
        }
        val adminSelfRemove = MlsGroup.restore(afterAdminObserver.saveState(), permissiveMarmotPolicy()).buildSelfRemoveProposalMessage().first
        val proposerCommitsLast = stagedFrom(afterAdminProposer, proposer, permissive = true) { copy ->
            copy.processMessage(adminSelfRemove)
        }
        assertEquals(
            "its change is not one this group can make",
            refusal(GovernanceGate.admit(afterAdminObserver, roomId, ownCommit(proposerCommitsLast, afterAdminObserver))),
        )
        assertEquals(
            "its change is not one this group can make",
            refusal(
                GovernanceGate.admit(
                    afterAdminObserver,
                    roomId,
                    ownCommit(proposerCommitsLast, afterAdminObserver, signer = observer),
                ),
            ),
        )
        assertFalse(
            GovernanceGate.isAccountInternalDeviceCommit(
                priorState = afterAdminProposer.saveState(),
                framedCommitBytes = proposerCommitsLast.result.framedCommitBytes,
                pendingState = proposerCommitsLast.group.saveState(),
            ),
        )
        val removeObserverOnlyLeaf = stagedFrom(afterDropProposer, proposer) { copy ->
            copy.proposeRemove(nonLast.group.leafIndex)
        }
        assertEquals(
            "only the group can sign a change like this one",
            refusal(GovernanceGate.admit(nonLast.group, roomId, ownCommit(removeObserverOnlyLeaf, nonLast.group))),
        )
        assertFalse(
            GovernanceGate.isAccountInternalDeviceCommit(
                priorState = afterDropProposer.saveState(),
                framedCommitBytes = removeObserverOnlyLeaf.result.framedCommitBytes,
                pendingState = removeObserverOnlyLeaf.group.saveState(),
            ),
        )
    }

    private fun permissiveMarmotPolicy() = object : MlsGroupPolicy by MarmotGroupPolicy {
        override fun authorizeCommit(group: GroupView, proposals: List<PendingProposal>, committerLeafIndex: Int) = Unit

        override fun authorizeProposal(group: GroupView, proposal: PendingProposal) = Unit

        override fun authorizeSelfRemove(group: GroupView) = Unit

        override fun validateResultingState(
            parentExtensions: List<Extension>,
            proposals: List<PendingProposal>,
            committerLeafIndex: Int,
            resulting: GroupView,
        ) = Unit
    }

    @Test
    fun sameAccountDeviceChangeRequiresAccountDevicesAndValidatedIdentityProof() = runTest {
        val group = governedGroup(accountDevices = false)
        val add = stagedSameAccountAdd(group, permissive = true)
        assertEquals(
            "its change is not one this group can make",
            refusal(GovernanceGate.admit(proposerGroup, roomId, ownCommit(add, proposerGroup, signer = observer))),
        )

        val enabled = governedGroup(accountDevices = true)
        val forged = keyPackageClaiming(proposerHex, proofBy = NostrSignerInternal(KeyPair()))
        val forgedAdd = staged(enabled, permissive = true) { it.proposeAdd(forged.keyPackage.toTlsBytes()) }
        assertEquals(
            "its change is not one this group can make",
            refusal(GovernanceGate.admit(proposerGroup, roomId, ownCommit(forgedAdd, proposerGroup, signer = observer))),
        )
        val valid = governedGroup(accountDevices = true)
        val validAdd = stagedSameAccountAdd(valid)
        assertEquals(
            "it was not sent by the member who made it",
            refusal(GovernanceGate.admit(proposerGroup, roomId, ownCommit(validAdd, valid, signer = KeyPair()))),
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
