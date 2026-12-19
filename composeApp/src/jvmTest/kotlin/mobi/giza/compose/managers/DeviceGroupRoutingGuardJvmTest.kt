package mobi.giza.compose.managers

import androidx.room3.Room
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupTrust
import com.vitorpamplona.marmot.features.devicePairing.PairingMessage
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase

class DeviceGroupRoutingGuardJvmTest {
    private val db = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())
    private val signer = NostrSignerInternal(KeyPair())

    @AfterTest
    fun close() = db.close()

    @Test
    fun confirmedLinkWrapsRemainHiddenWithoutAnEngine() = runBlocking<Unit> {
        val owner = signer.pubKey
        val groupId = "a".repeat(64)
        DeviceGroupStores(db, owner).trust.save(
            DeviceGroupTrust(
                ownSlot = "b".repeat(64),
                trustedGroupId = "c".repeat(64),
                trustedNostrGroupId = groupId,
            ),
        )
        val hidden = DeviceGroupDelivery.wrapWelcome(
            welcomeBytes = byteArrayOf(1),
            recipientPubKey = owner,
            keyPackageEventId = "d".repeat(64),
            relays = listOf(NormalizedRelayUrl("ws://127.0.0.1:8080")),
            nostrGroupId = groupId,
            signer = signer,
        ).giftWrapEvent
        val ordinary = DeviceGroupDelivery.wrapWelcome(
            welcomeBytes = byteArrayOf(2),
            recipientPubKey = owner,
            keyPackageEventId = "e".repeat(64),
            relays = listOf(NormalizedRelayUrl("ws://127.0.0.1:8080")),
            nostrGroupId = "f".repeat(64),
            signer = signer,
        ).giftWrapEvent

        assertTrue(DeviceGroupRoutingGuard.isHiddenGroup(db, owner, groupId))
        assertFalse(DeviceGroupRoutingGuard.isHiddenGroup(db, owner, "f".repeat(64)))
        assertTrue(DeviceGroupRoutingGuard.isHiddenWrap(db, owner, hidden, signer))
        assertFalse(DeviceGroupRoutingGuard.isHiddenWrap(db, owner, ordinary, signer))
        val pairing = DeviceGroupDelivery.wrapPairing(
            PairingMessage.Request("1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64)),
            signer,
        )
        assertTrue(DeviceGroupRoutingGuard.isHiddenWrap(db, owner, pairing, signer))
    }
}
