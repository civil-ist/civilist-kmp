package mobi.giza.compose.managers

import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.ExperimentalFeatures
import mobi.giza.compose.database.model.StoredSecret
import mobi.giza.compose.database.model.types.StoredSecretRecoveryState
import mobi.giza.compose.database.model.types.StoredSecretState
import mobi.giza.compose.extensions.toHex
import mobi.giza.compose.nostr.storedsecret.StoredSecretEvents
import mobi.giza.compose.nostr.storedsecret.StoredSecretType

/**
 * Phase 11 of docs/group-stored-secrets.md: the group stops holding a secret by the room's key
 * signing its retirement, and every holder wipes its share.
 */
class StoredSecretRetireJvmTest {
    private val network = StoredSecretNetwork(n = 3, t = 2)

    @AfterTest
    fun close() {
        network.close()
        ExperimentalFeatures.storedSecretsOverride = null
    }

    private suspend fun held(type: StoredSecretType): StoredSecret {
        ExperimentalFeatures.storedSecretsOverride = true
        val alice = network.all().first()
        val secret = if (type == StoredSecretType.NSEC) KeyPair().privKey!!.toHex() else "the wifi password"
        val dealt = StoredSecretManager.deal(alice.db, alice.room, alice.publicKey, alice.privateKey, type, "Retiring", secret)
        network.pump()
        network.approveAllSigning()
        assertEquals(StoredSecretState.HELD, alice.secret(dealt.id)!!.state)
        return dealt
    }

    @Test
    fun `the group retires a stored nsec, every share is wiped, and it signs nothing more`() = runBlocking<Unit> {
        val secret = held(StoredSecretType.NSEC)
        val (_, bob) = network.devices
        StoredSecretManager.proposeRetire(bob.db, bob.room, bob.publicKey, secret.id)
        network.pump()
        network.approveAllSigning()

        network.devices.forEach { device ->
            assertEquals(StoredSecretState.RETIRED, device.secret(secret.id)!!.state, "device ${device.index}")
            assertNull(device.db.dkgSessionDao().getSessionById(secret.id)!!.secretShare, "device ${device.index} wiped its share")
        }
        assertFailsWith<IllegalStateException> {
            FrostSigningManager.proposeSigning(bob.db, bob.room, bob.publicKey, kind = 1, tags = arrayOf(), content = "after", key = bob.db.dkgSessionDao().getSessionById(secret.id)!!)
        }
    }

    @Test
    fun `a retired secret can no longer be opened`() = runBlocking<Unit> {
        val secret = held(StoredSecretType.OPAQUE)
        val (alice, bob) = network.devices
        StoredSecretManager.proposeRetire(alice.db, alice.room, alice.publicKey, secret.id)
        network.pump()
        network.approveAllSigning()
        assertFailsWith<IllegalStateException> {
            StoredSecretRecoveryManager.request(bob.db, bob.room, bob.publicKey, bob.privateKey, secret.id, "")
        }
        // And it cannot be retired twice.
        assertFailsWith<IllegalStateException> { StoredSecretManager.proposeRetire(bob.db, bob.room, bob.publicKey, secret.id) }
    }

    @Test
    fun `retiring a secret closes an already OPENED recovery and prevents opening`() = runBlocking<Unit> {
        val secret = held(StoredSecretType.OPAQUE)
        val (alice, bob) = network.devices
        val req = StoredSecretRecoveryManager.request(bob.db, bob.room, bob.publicKey, bob.privateKey, secret.id, "Before retire")
        network.pump()
        StoredSecretRecoveryManager.approve(alice.db, alice.room, alice.publicKey, alice.privateKey, req.id)
        network.pump()
        assertEquals("the wifi password", StoredSecretRecoveryManager.open(bob.db, req.id, bob.publicKey, bob.privateKey))
        assertEquals(StoredSecretRecoveryState.OPENED, bob.db.storedSecretDao().getRecovery(req.id)!!.state)

        StoredSecretManager.proposeRetire(alice.db, alice.room, alice.publicKey, secret.id)
        network.pump()
        network.approveAllSigning()

        assertNull(StoredSecretRecoveryManager.open(bob.db, req.id, bob.publicKey, bob.privateKey))
        assertNull(StoredSecretRecoveryManager.reveal(bob.db, req.id, bob.publicKey, bob.privateKey))
        assertEquals(StoredSecretRecoveryState.CLOSED, bob.db.storedSecretDao().getRecovery(req.id)!!.state)
        assertTrue(
            bob.db.marmotInnerEventDao()
                .getByChatRoomAndKinds(network.roomId, listOf(StoredSecretEvents.RECOVERY_PARTIAL))
                .isEmpty()
        )
    }
}
