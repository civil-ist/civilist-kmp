package ist.civil.compose.extensions

import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.marmot.appComponents.CurrentProfileGroupFactory
import com.vitorpamplona.marmot.groups.MarmotGroupPolicy
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.test.runTest

class MlsGroupExtensionsTest {
    @Test
    fun fixedExporterIsDeterministicAcrossRestoreAndChangesWithEpoch() = runTest {
        val signer = NostrSignerInternal(KeyPair())
        val group = CurrentProfileGroupFactory.createGroup(
            signer = signer,
            nostrGroupId = RandomInstance.bytes(32),
            relays = listOf("wss://relay.example"),
        )
        val direct = group.exporterSecret("marmot", "group-event".encodeToByteArray(), 32)
        val before = group.exporterSecret()
        val restored = MlsGroup.restore(group.saveState(), MarmotGroupPolicy)

        assertEquals(32, before.size)
        assertEquals(direct.toList(), before.toList())
        assertEquals(before.toList(), restored.exporterSecret().toList())

        val joiner = CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(KeyPair()))
        group.addMember(joiner.keyPackage.toTlsBytes())
        assertFalse(before.contentEquals(group.exporterSecret()))
    }
}
