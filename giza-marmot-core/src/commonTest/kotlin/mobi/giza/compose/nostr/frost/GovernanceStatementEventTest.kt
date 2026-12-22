package mobi.giza.compose.nostr.frost

import com.vitorpamplona.marmot.appComponents.AdminPolicyV1
import com.vitorpamplona.marmot.appComponents.CurrentProfileGroupFactory
import com.vitorpamplona.marmot.mip01Groups.MarmotGroupData
import com.vitorpamplona.mls.group.GroupView
import com.vitorpamplona.mls.group.PendingProposal
import com.vitorpamplona.mls.messages.Proposal
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class GovernanceStatementEventTest {
    private val room = KeyPair()
    private val roomId = room.pubKey.toHexKey()
    private val alice = "a1".repeat(32)
    private val bob = "b2".repeat(32)
    private val carol = "c3".repeat(32)
    private val epoch = 7L
    private val group = groupWithAdmins(emptyList())

    private fun groupWithAdmins(admins: List<String>) = GroupView(
        extensions = if (admins.isEmpty()) emptyList() else listOf(
            MarmotGroupData(
                nostrGroupId = roomId,
                name = "governed",
                description = "",
                adminPubkeys = admins,
                relays = emptyList(),
            ).toExtension(),
        ),
        leafCount = 3,
        myLeafIndex = 0,
        identityAt = { listOf(alice, bob, carol).getOrNull(it) },
        capabilitiesAt = { null },
    )

    private fun pending(proposal: Proposal, from: Int = 0) = PendingProposal(proposal, senderLeafIndex = from)

    private fun adminsUpdate(vararg admins: String) = Proposal.AppDataUpdate(
        AdminPolicyV1.COMPONENT_ID,
        Proposal.AppDataUpdate.Operation.Update(AdminPolicyV1.ofHex(admins.toList()).encode()),
    )

    private fun statement(
        change: GovernanceChange,
        at: Long = epoch,
        signer: KeyPair = room,
        about: String = roomId,
        proposer: String = alice,
    ): Event = signedTestEvent(
        signer = signer,
        kind = GovernanceStatementEvent.KIND,
        tags = GovernanceStatementEvent.assembleTags(about, at, change, proposer),
        content = "commit-json",
    )

    @Test
    fun assembleTagsCanonicalizesEveryChangeSection() {
        val change = GovernanceChange(
            adds = setOf(AddedMember(carol, "cc"), AddedMember(alice, "aa")),
            removes = setOf(carol, bob),
            admins = setOf(carol, alice, bob),
            components = mapOf(20 to "twenty", 3 to "three"),
        )

        assertEquals(
            listOf(
                listOf("d", roomId), listOf("epoch", "7"),
                listOf("add", alice, "aa"), listOf("add", carol, "cc"),
                listOf("remove", bob), listOf("remove", carol),
                listOf("admins", alice, bob, carol),
                listOf("component", "3", "three"), listOf("component", "20", "twenty"),
                listOf("proposer", alice),
            ),
            GovernanceStatementEvent.assembleTags(roomId, epoch, change, alice).map { it.toList() },
        )
    }

    @Test
    fun statementRoundTripsAndAuthorizesOnlyTheExactChange() {
        val change = GovernanceChange(
            adds = setOf(AddedMember(carol, "ff".repeat(32))),
            removes = setOf(bob),
            admins = setOf(alice, carol),
            components = mapOf(0x800c to "ee".repeat(32)),
        )
        val event = statement(change)

        assertEquals(GovernanceStatement(roomId, epoch, alice, change), GovernanceStatementEvent.parse(event))
        assertTrue(GovernanceStatementEvent.authorises(event, roomId, epoch, change))
        assertFalse(GovernanceStatementEvent.authorises(event, roomId, epoch, change.copy(removes = emptySet())))
        assertFalse(GovernanceStatementEvent.authorises(event, roomId, epoch, change.copy(components = emptyMap())))
    }

    @Test
    fun forgedWrongRoomAndWrongEpochStatementsAreRejected() {
        val change = GovernanceChange(admins = setOf(alice, bob))
        val otherRoom = KeyPair()

        assertFalse(GovernanceStatementEvent.authorises(statement(change, signer = KeyPair()), roomId, epoch, change))
        assertFalse(GovernanceStatementEvent.authorises(statement(change, signer = otherRoom), roomId, epoch, change))
        assertFalse(GovernanceStatementEvent.authorises(statement(change, about = otherRoom.pubKey.toHexKey()), roomId, epoch, change))
        assertFalse(GovernanceStatementEvent.authorises(statement(change, at = epoch + 1), roomId, epoch, change))
        assertFalse(GovernanceStatementEvent.authorises(statement(change), roomId, epoch + 1, change))
    }

    @Test
    fun malformedNonCanonicalAndMissingTagsMakeNoStatement() {
        val valid = GovernanceStatementEvent.assembleTags(roomId, epoch, GovernanceChange(), alice)
        val malformed = listOf(
            valid.filterNot { it.firstOrNull() == "d" }.toTypedArray(),
            valid.filterNot { it.firstOrNull() == "epoch" }.toTypedArray(),
            valid + arrayOf(arrayOf("epoch", "8")),
            valid + arrayOf(arrayOf("add", alice)),
            valid + arrayOf(arrayOf("remove")),
            valid + arrayOf(arrayOf("component", "not-a-number", "digest")),
            valid + arrayOf(arrayOf("component", "1")),
            valid + arrayOf(arrayOf("admins", alice), arrayOf("admins", bob)),
        )

        malformed.forEach { tags ->
            val event = signedTestEvent(room, GovernanceStatementEvent.KIND, tags)
            assertNull(GovernanceStatementEvent.parse(event))
        }
        assertNull(GovernanceStatementEvent.parse(signedTestEvent(room, 1, valid)))
        assertFalse(GovernanceStatementEvent.authorises(statement(GovernanceChange()), "not-hex", epoch, GovernanceChange()))
    }

    @Test
    fun duplicateScalarValuesCollapseWithoutChangingTheChange() {
        val change = GovernanceChange(removes = setOf(bob), admins = setOf(alice, bob))
        val duplicated = GovernanceStatementEvent.assembleTags(roomId, epoch, change, alice) + arrayOf(
            arrayOf("remove", bob), arrayOf("remove", bob),
        )
        val event = signedTestEvent(room, GovernanceStatementEvent.KIND, duplicated)

        assertEquals(change, GovernanceStatementEvent.parse(event)?.change)
    }

    @Test
    fun addIsPinnedToIdentityAndExactKeyPackage() = runTest {
        val dave = KeyPair()
        val keyPackage = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(dave)).keyPackage
        val change = assertNotNull(GovernanceChange.of(group, listOf(pending(Proposal.Add(keyPackage)))))

        assertEquals(dave.pubKey.toHexKey(), change.adds.single().account)
        assertEquals(keyPackage.reference().toHexKey(), change.adds.single().keyPackageRef)
        val otherPackage = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(dave)).keyPackage
        val otherChange = assertNotNull(GovernanceChange.of(group, listOf(pending(Proposal.Add(otherPackage)))))
        assertFalse(GovernanceStatementEvent.authorises(statement(change), roomId, epoch, otherChange))
    }

    @Test
    fun removalNamesTheAccountAndUnknownLeafFailsClosed() {
        assertEquals(
            GovernanceChange(removes = setOf(carol)),
            GovernanceChange.of(group, listOf(pending(Proposal.Remove(2)))),
        )
        assertNull(GovernanceChange.of(group, listOf(pending(Proposal.Remove(99)))))
    }

    @Test
    fun nonAdminSelfLeaveIsExemptButCannotCoverAnotherChange() {
        val leave = pending(Proposal.SelfRemove(), from = 1)

        assertTrue(GovernanceChange.isExempt(group, listOf(leave)))
        assertTrue(GovernanceChange.isExempt(group, emptyList()))
        assertFalse(GovernanceChange.isExempt(group, listOf(leave, pending(Proposal.Remove(2)))))
        assertFalse(GovernanceChange.isExempt(group, listOf(leave, pending(adminsUpdate(alice)))))
        assertEquals(
            GovernanceChange(admins = setOf(alice)),
            GovernanceChange.of(group, listOf(leave, pending(adminsUpdate(alice)))),
        )
    }

    @Test
    fun activeAdminSelfLeaveIsSignedAndCannotEvadeTheGovernanceEffect() {
        val admins = groupWithAdmins(listOf(alice, bob))
        val adminLeave = pending(Proposal.SelfRemove(), from = 1)
        val memberLeave = pending(Proposal.SelfRemove(), from = 2)

        assertFalse(GovernanceChange.isExempt(admins, listOf(adminLeave)))
        assertTrue(GovernanceChange.isExempt(admins, listOf(memberLeave)))
        assertEquals(GovernanceChange(removes = setOf(bob)), GovernanceChange.of(admins, listOf(adminLeave)))
        assertTrue(GovernanceChange.isAdminSelfRemove(admins, adminLeave))
        assertTrue(GovernanceChange.isAdminSelfRemove(admins, pending(Proposal.SelfRemove(), from = 99)))
    }

    @Test
    fun unsupportedProposalAndContextRewriteAreNeverAuthorized() {
        assertNull(GovernanceChange.of(group, listOf(pending(Proposal.GroupContextExtensions(emptyList())))))
        val removal = Proposal.AppDataUpdate(
            AdminPolicyV1.COMPONENT_ID,
            Proposal.AppDataUpdate.Operation.Remove,
        )
        assertNull(GovernanceChange.of(group, listOf(pending(removal))))
    }

    @Test
    fun componentChangesUseStableHashesAndExplicitRemoval() {
        val update = Proposal.AppDataUpdate(42, Proposal.AppDataUpdate.Operation.Update(byteArrayOf(1, 2, 3)))
        val remove = Proposal.AppDataUpdate(7, Proposal.AppDataUpdate.Operation.Remove)
        val change = assertNotNull(GovernanceChange.of(group, listOf(pending(update), pending(remove))))

        assertEquals(64, change.components.getValue(42).length)
        assertEquals(GovernanceStatementEvent.REMOVED, change.components.getValue(7))
    }
}
