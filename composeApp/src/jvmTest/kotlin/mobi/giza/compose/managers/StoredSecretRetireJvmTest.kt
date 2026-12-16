package mobi.giza.compose.managers

import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip44Encryption.Nip44
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.ExperimentalFeatures
import mobi.giza.compose.database.model.StoredSecret
import mobi.giza.compose.database.model.MarmotGroupEvent
import mobi.giza.compose.database.model.MarmotInnerEvent
import mobi.giza.compose.database.model.NostrEvent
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

    private suspend fun dealsAt(device: StoredSecretNetwork.Device, secretId: String): List<MarmotInnerEvent> =
        device.db.marmotInnerEventDao()
            .getByChatRoomAndKinds(network.roomId, listOf(StoredSecretEvents.DEAL))
            .filter { StoredSecretEvents.parseSecretId(it.tags) == secretId }

    private fun openOwnShare(device: StoredSecretNetwork.Device, row: MarmotInnerEvent): String? = runCatching {
        val hostSecret = ChillDkgRitualManager.deriveHostSecretKey(device.privateKey)
        val hostPublic = hostSecret.publicKey().value.toHex()
        val dealerHost = StoredSecretEvents.value(row.tags, StoredSecretEvents.HOST_KEY_TAG)!!
        Nip44.decrypt(
            StoredSecretEvents.parseShares(row.tags).getValue(hostPublic),
            hostSecret.value.toByteArray(),
            dealerHost.hexToByteArray().copyOfRange(1, 33),
        )
    }.getOrNull()

    private suspend fun assertDealPurged(device: StoredSecretNetwork.Device, original: MarmotInnerEvent) {
        val current = device.db.marmotInnerEventDao().getById(original.id)
        if (current != null) {
            assertEquals("", current.content)
            assertTrue(StoredSecretEvents.parseShares(current.tags).isEmpty())
            assertNull(openOwnShare(device, current))
        }
        original.marmotGroupEventId?.let { outerId ->
            assertEquals("", device.db.marmotGroupEventDao().getMarmotGroupEventById(outerId)?.encryptedContent)
            assertEquals("", device.db.nostrEventDao().getNostrEventById(outerId)?.content)
        }
    }

    private suspend fun redeliver(device: StoredSecretNetwork.Device, original: MarmotInnerEvent, secret: StoredSecret) {
        val before = device.secret(secret.id)!!
        device.db.marmotInnerEventDao().upsert(original)
        StoredSecretManager.process(
            device.db,
            device.room,
            Event(original.id, original.publicKey, original.createdAt.epochSeconds, original.kind, original.tags, original.content, ""),
            device.publicKey,
            device.privateKey,
        )
        val after = device.secret(secret.id)!!
        assertEquals(before.state, after.state)
        assertTrue(after.walScrubGeneration >= before.walScrubGeneration)
        assertDealPurged(device, original)
    }

    @Test
    fun `the group retires a stored nsec, every share is wiped, and it signs nothing more`() = runBlocking<Unit> {
        val secret = held(StoredSecretType.NSEC)
        val (_, bob) = network.devices
        val originals = network.devices.associate { device ->
            val original = dealsAt(device, secret.id).single()
            assertTrue(openOwnShare(device, original)?.endsWith(":${secret.id}") == true)
            device to original
        }.toMutableMap()

        // Link Bob's canonical inner DEAL to both encrypted outer transport copies.
        val outerId = "44".repeat(32)
        bob.db.nostrEventDao().upsert(
            NostrEvent(id = outerId, pubKey = bob.publicKey, kind = 445, tags = emptyArray(), content = "outer transport", sig = "0".repeat(128))
        )
        bob.db.marmotGroupEventDao().upsert(
            MarmotGroupEvent(
                id = outerId,
                userPublicKey = bob.publicKey,
                publicKey = bob.publicKey,
                chatRoomId = network.roomId,
                signature = "signature",
                encryptedContent = "outer replay copy",
                expiresAt = null,
            )
        )
        originals[bob] = originals.getValue(bob).copy(marmotGroupEventId = outerId)
        bob.db.marmotInnerEventDao().upsert(originals.getValue(bob))

        StoredSecretManager.proposeRetire(bob.db, bob.room, bob.publicKey, secret.id)
        network.pump()
        network.approveAllSigning()

        network.devices.forEach { device ->
            assertEquals(StoredSecretState.RETIRED, device.secret(secret.id)!!.state, "device ${device.index}")
            assertNull(device.db.dkgSessionDao().getSessionById(secret.id)!!.secretShare, "device ${device.index} wiped its share")
            assertDealPurged(device, originals.getValue(device))
        }
        redeliver(bob, originals.getValue(bob), secret)
        assertFailsWith<IllegalStateException> {
            FrostSigningManager.proposeSigning(bob.db, bob.room, bob.publicKey, kind = 1, tags = arrayOf(), content = "after", key = bob.db.dkgSessionDao().getSessionById(secret.id)!!)
        }
    }

    @Test
    fun `a retired secret can no longer be opened`() = runBlocking<Unit> {
        val secret = held(StoredSecretType.OPAQUE)
        val (alice, bob) = network.devices
        val originals = network.devices.associate { device -> device to dealsAt(device, secret.id).single() }
        StoredSecretManager.proposeRetire(alice.db, alice.room, alice.publicKey, secret.id)
        network.pump()
        network.approveAllSigning()
        network.devices.forEach { device -> assertDealPurged(device, originals.getValue(device)) }
        redeliver(bob, originals.getValue(bob), secret)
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
