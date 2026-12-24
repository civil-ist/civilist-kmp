package mobi.giza.compose.managers

import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.marmot.appComponents.CurrentProfileGroupFactory
import com.vitorpamplona.marmot.appComponents.GroupProfileV1
import com.vitorpamplona.marmot.groups.MarmotGroupPolicy
import com.vitorpamplona.marmot.mip01Groups.MarmotGroupData
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

class MlsGroupProfileTest {
    private val creator = KeyPair()
    private val creatorHex = creator.pubKey.toHexKey()
    private val roomId = "ab".repeat(32)

    private suspend fun currentGroup(description: String, name: String = "current", relays: List<String> = listOf("wss://current.example")) =
        CurrentProfileGroupFactory.createGroup(
            signer = NostrSignerInternal(creator),
            nostrGroupId = RandomInstance.bytes(32),
            relays = relays,
            profile = GroupProfileV1(name = name, description = description),
        )

    private fun legacyGroup(name: String = "legacy", description: String = "legacy description") = MlsGroup.create(
        identity = creatorHex.hexToByteArray(),
        initialExtensions = listOf(
            MarmotGroupData(
                nostrGroupId = roomId,
                name = name,
                description = description,
                adminPubkeys = listOf(creatorHex),
                relays = listOf("wss://legacy.example"),
            ).toExtension(),
        ),
        policy = MarmotGroupPolicy,
    )

    @Test
    fun currentProfileRoutesByRandomAddressButUsesDeclaredRoomIdentity() = runTest {
        val group = currentGroup(MarmotRoomIdentity.describe("description", roomId))

        assertEquals(roomId, group.roomId())
        assertNotEquals(roomId, group.routingId())
        assertEquals(64, group.routingId().length)
        assertEquals("current", group.roomName())
        assertEquals(listOf("wss://current.example"), group.roomRelays())
        assertNull(group.retentionSeconds())
    }

    @Test
    fun currentProfileWithoutIdentityFallsBackToRoutingAddress() = runTest {
        val group = currentGroup("description without identity")

        assertEquals(group.routingId(), group.roomId())
        assertEquals("description without identity", group.roomDescription())
    }

    @Test
    fun legacyProfileUsesItsExtensionForEveryAccessor() = runTest {
        val group = legacyGroup()

        assertEquals(roomId, group.roomId())
        assertEquals(roomId, group.routingId())
        assertEquals("legacy", group.roomName())
        assertEquals("legacy description", group.roomDescription())
        assertEquals(listOf("wss://legacy.example"), group.roomRelays())
        assertNull(group.retentionSeconds())
    }

    @Test
    fun blankCurrentNameAndDescriptionAreNull() = runTest {
        val group = currentGroup(description = "", name = "")

        assertNull(group.roomName())
        assertNull(group.roomDescription())
        assertEquals(listOf("wss://current.example"), group.roomRelays())
    }

    @Test
    fun keyedRoomRequiresAPathRatherThanGovernanceMarkerAlone() = runTest {
        val governedOnly = currentGroup(GovernanceMarker.describe("description", 1))
        val keyedOnly = currentGroup("${KeyedRoomPathParser.PATH_MARKER}m/9420/0/0")
        val governedAndKeyed = currentGroup(
            GovernanceMarker.describe("${KeyedRoomPathParser.PATH_MARKER}m/9420/0/0", 2),
        )

        assertEquals(false, GovernanceGate.isGoverned(governedOnly))
        assertEquals(false, GovernanceGate.isGoverned(keyedOnly))
        assertEquals(true, GovernanceGate.isGoverned(governedAndKeyed))
        assertEquals(2, GovernanceGate.minimumAdmins(governedAndKeyed))
    }
}
