package mobi.giza.compose.managers

import com.vitorpamplona.marmot.appComponents.CurrentProfileGroupFactory
import com.vitorpamplona.marmot.groups.MarmotGroupPolicy
import com.vitorpamplona.marmot.mip01Groups.MarmotGroupData
import com.vitorpamplona.mls.group.MlsGroup
import com.vitorpamplona.mls.messages.KeyPackageBundle
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class WelcomeBundleMatchTest {
    private val creator = KeyPair()

    private fun legacyGroup(): MlsGroup = MlsGroup.create(
        identity = creator.pubKey.toHexKey().hexToByteArray(),
        initialExtensions = listOf(
            MarmotGroupData.bootstrap(
                nostrGroupId = "a".repeat(64),
                creatorPubKey = creator.pubKey.toHexKey(),
                outboxRelays = listOf("wss://relay.example"),
            ).toExtension(),
        ),
        policy = MarmotGroupPolicy,
    )

    private suspend fun bundle(keyPair: KeyPair = KeyPair()): KeyPackageBundle =
        CurrentProfileGroupFactory.createKeyPackage(NostrSignerInternal(keyPair))

    @Test
    fun welcomeSelectsAddressedBundleRegardlessOfCandidateOrder() = runTest {
        val first = bundle()
        val second = bundle()
        val welcome = legacyGroup().addMember(second.keyPackage.toTlsBytes()).welcomeBytes!!

        assertSame(second, WelcomeBundleMatch.select(welcome, listOf(first, second)) { it.keyPackage.toTlsBytes() })
        assertSame(second, WelcomeBundleMatch.select(welcome, listOf(second, first)) { it.keyPackage.toTlsBytes() })
    }

    @Test
    fun welcomeSecretOrderWinsWhenSeveralOwnedBundlesAreAddressed() = runTest {
        val first = bundle()
        val second = bundle()
        val welcome = legacyGroup().addMembers(
            listOf(second.keyPackage.toTlsBytes(), first.keyPackage.toTlsBytes()),
        ).welcomeBytes!!

        assertSame(second, WelcomeBundleMatch.select(welcome, listOf(first, second)) { it.keyPackage.toTlsBytes() })
    }

    @Test
    fun sameAccountWithDifferentKeyPackageCannotSpoofBundleMatch() = runTest {
        val account = KeyPair()
        val offered = bundle(account)
        val otherPackageForSameAccount = bundle(account)
        val welcome = legacyGroup().addMember(offered.keyPackage.toTlsBytes()).welcomeBytes!!

        assertNull(
            WelcomeBundleMatch.select(welcome, listOf(otherPackageForSameAccount)) { it.keyPackage.toTlsBytes() },
        )
        assertTrue(WelcomeBundleMatch.addressedRefs(welcome).isNotEmpty())
    }

    @Test
    fun malformedCandidateAndThrowingAccessorAreSkipped() = runTest {
        val target = bundle()
        val welcome = legacyGroup().addMember(target.keyPackage.toTlsBytes()).welcomeBytes!!
        val candidates = listOf("bad" to ByteArray(3), "throws" to ByteArray(1), "target" to target.keyPackage.toTlsBytes())

        assertEquals(
            "target",
            WelcomeBundleMatch.select(welcome, candidates) {
                if (it.first == "throws") error("corrupt stored row") else it.second
            }?.first,
        )
    }

    @Test
    fun emptyUnknownAndNonWelcomeInputsChooseNothing() = runTest {
        val candidate = bundle()
        assertNull(WelcomeBundleMatch.select(ByteArray(0), listOf(candidate)) { it.keyPackage.toTlsBytes() })
        assertNull(WelcomeBundleMatch.select(ByteArray(16) { 1 }, listOf(candidate)) { it.keyPackage.toTlsBytes() })
        assertTrue(WelcomeBundleMatch.addressedRefs(ByteArray(0)).isEmpty())
        assertTrue(WelcomeBundleMatch.addressedRefs(ByteArray(16) { 1 }).isEmpty())

        val application = legacyGroup().encrypt("not a welcome".encodeToByteArray())
        assertTrue(WelcomeBundleMatch.addressedRefs(application).isEmpty())
    }
}
