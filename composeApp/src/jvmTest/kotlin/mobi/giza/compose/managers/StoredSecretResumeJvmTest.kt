package mobi.giza.compose.managers

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip44Encryption.Nip44
import fr.acinq.bitcoin.ByteVector32
import fr.acinq.bitcoin.PrivateKey
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mobi.giza.compose.ExperimentalFeatures
import mobi.giza.compose.cryptography.storedsecret.SecretDealer
import mobi.giza.compose.database.model.types.DkgRitualStage
import mobi.giza.compose.database.model.types.FrostSigningStage
import mobi.giza.compose.database.model.types.KeyOrigin
import mobi.giza.compose.database.model.types.ShareGenerationState
import mobi.giza.compose.database.model.types.StoredSecretRecoveryState
import mobi.giza.compose.database.model.types.StoredSecretState
import mobi.giza.compose.extensions.toHex
import mobi.giza.compose.nostr.dkg.DkgRitualEvents
import mobi.giza.compose.nostr.groupdm.AdminSeal
import mobi.giza.compose.nostr.storedsecret.StoredSecretDeal
import mobi.giza.compose.nostr.storedsecret.StoredSecretEvents
import mobi.giza.compose.nostr.storedsecret.StoredSecretType

/**
 * What a dealt key must never be mistaken for, and what a restart must finish: a deal that
 * names a key this device already holds, a ritual message that names a dealt key, and the
 * steps a crash can cut short between a deal and the group holding it.
 */
class StoredSecretResumeJvmTest {
    private val network = StoredSecretNetwork(n = 3, t = 2)

    @AfterTest
    fun close() {
        StoredSecretWalScrub.verifyScrub = { it.scrubFreedPagesVerified() }
        network.close()
        ExperimentalFeatures.storedSecretsOverride = null
    }

    private suspend fun held(type: StoredSecretType = StoredSecretType.NSEC): mobi.giza.compose.database.model.StoredSecret {
        ExperimentalFeatures.storedSecretsOverride = true
        val alice = network.all().first()
        val dealt = StoredSecretManager.deal(alice.db, alice.room, alice.publicKey, alice.privateKey, type, "Treasury", KeyPair().privKey!!.toHex())
        network.pump()
        network.approveAllSigning()
        network.devices.forEach { assertEquals(StoredSecretState.HELD, it.secret(dealt.id)!!.state) }
        return dealt
    }

    @Test
    fun `a deal that names the room's own key is ignored, and the room's share is untouched`() = runBlocking<Unit> {
        ExperimentalFeatures.storedSecretsOverride = true
        val (alice, bob) = network.all()
        val roomKey = bob.db.dkgSessionDao().getSessionById(network.ceremonyId)!!

        // A well-formed deal in every other respect, whose secret id is the room key's id.
        val secretId = network.ceremonyId
        val holders = StoredSecretManager.holdersOf(alice.db, alice.db.dkgSessionDao().getSessionById(network.ceremonyId)!!)
        val material = SecretDealer.deal(PrivateKey(ByteVector32("4".repeat(64))), holders.size, network.t, ByteArray(32) { 9 })
        val host = ChillDkgRitualManager.deriveHostSecretKey(alice.privateKey)
        val body = StoredSecretDeal(
            secret = secretId, type = StoredSecretType.NSEC.wire, label = "Hijack",
            thresholdPublicKey = material.thresholdPublicKey.value.toHex(),
            publicShares = material.publicShares.map { it.value.toHex() },
            threshold = network.t, holders = holders, dealerHostKey = host.publicKey().value.toHex(),
        ).encode()
        val sealed = AdminSeal.seal(body, host, holders.map { it.host })
        val shares = holders.mapIndexed { id, holder ->
            holder.host to Nip44.encrypt("${material.secretShares[id].value.toHex()}:$secretId", host.value.toByteArray(), holder.host.hexToByteArray().copyOfRange(1, 33)).encodePayload()
        }.toMap()
        val tags = arrayOf(
            arrayOf(StoredSecretEvents.SECRET_TAG, secretId),
            arrayOf(StoredSecretEvents.HOST_KEY_TAG, host.publicKey().value.toHex()),
        ) + AdminSeal.slotTags(sealed.slots) + StoredSecretEvents.shareTags(shares)
        val deal = Event("d".repeat(64), alice.publicKey, 1_700_000_000, StoredSecretEvents.DEAL, tags, sealed.content, "")

        StoredSecretManager.process(bob.db, bob.room, deal, bob.publicKey, bob.privateKey)

        val after = bob.db.dkgSessionDao().getSessionById(network.ceremonyId)!!
        assertEquals(roomKey.secretShare, after.secretShare, "the room's share is the room's")
        assertEquals(KeyOrigin.CEREMONY, after.origin)
        assertNull(bob.secret(secretId))
    }

    @Test
    fun `a ritual FAILURE that names a dealt key fails nothing`() = runBlocking<Unit> {
        val secret = held()
        val (alice, bob) = network.devices
        val failure = Event(
            "f".repeat(64), alice.publicKey, 1_700_000_000, DkgRitualEvents.FAILURE,
            arrayOf(arrayOf("dkg_session", secret.id)), "walking away", "",
        )
        ChillDkgRitualManager.processRitualPayload(bob.db, bob.room, failure, bob.publicKey, bob.privateKey)
        val key = bob.db.dkgSessionDao().getSessionById(secret.id)!!
        assertEquals(DkgRitualStage.COMPLETE, key.stage)
        assertNotNull(key.secretShare)
        assertEquals(StoredSecretState.HELD, bob.secret(secret.id)!!.state)
    }

    @Test
    fun `a record signed before a crash takes effect on restart`() = runBlocking<Unit> {
        ExperimentalFeatures.storedSecretsOverride = true
        val (alice, bob, carol) = network.all()
        val dealt = StoredSecretManager.deal(alice.db, alice.room, alice.publicKey, alice.privateKey, StoredSecretType.OPAQUE, "Wifi", "hunter2")
        network.pump()
        network.approveAllSigning()
        // Carol's device died between COMPLETE and the record's effect: put it back as it was.
        val session = carol.db.frostSigningSessionDao().getSessionsForChatRoom(network.roomId).single()
        assertEquals(FrostSigningStage.COMPLETE, session.stage)
        carol.db.storedSecretDao().upsert(carol.secret(dealt.id)!!.copy(state = StoredSecretState.AWAITING_RECORD))

        assertTrue(StoredSecretManager.resume(carol.db, carol.publicKey, carol.privateKey) >= 1)
        assertEquals(StoredSecretState.HELD, carol.secret(dealt.id)!!.state)
        // And a second sweep finds nothing to do.
        assertEquals(0, StoredSecretManager.resume(carol.db, carol.publicKey, carol.privateKey))
        listOf(alice, bob).forEach { assertEquals(StoredSecretState.HELD, it.secret(dealt.id)!!.state) }
    }

    @Test
    fun `a holder that died before acking acks on restart, and the dealer proposes the record it missed`() = runBlocking<Unit> {
        ExperimentalFeatures.storedSecretsOverride = true
        val (alice, bob, carol) = network.all()
        val dealt = StoredSecretManager.deal(alice.db, alice.room, alice.publicKey, alice.privateKey, StoredSecretType.NSEC, "Treasury", KeyPair().privKey!!.toHex())
        // Carol keeps the deal and dies before her ACK leaves: nothing of hers is carried.
        network.pump(hold = { event, _ -> event.publicKey == carol.publicKey })
        val mine = carol.db.marmotInnerEventDao().getByChatRoomAndKinds(network.roomId, listOf(StoredSecretEvents.ACK))
            .filter { it.publicKey == carol.publicKey }
        mine.forEach { carol.db.marmotInnerEventDao().deleteById(it.id) }
        val row = carol.db.storedSecretDao().getHolders(dealt.id).single { it.memberPublicKey == carol.publicKey }
        carol.db.storedSecretDao().upsertHolders(listOf(row.copy(ackedAt = null)))
        carol.db.storedSecretDao().upsert(carol.secret(dealt.id)!!.copy(state = StoredSecretState.DEALING))
        assertEquals(StoredSecretState.DEALING, alice.secret(dealt.id)!!.state)

        StoredSecretManager.resume(carol.db, carol.publicKey, carol.privateKey)
        assertEquals(1, network.outbox(carol).count { it.kind == StoredSecretEvents.ACK }, "Carol's ACK, sent once")
        StoredSecretManager.resume(carol.db, carol.publicKey, carol.privateKey)
        assertEquals(1, network.outbox(carol).count { it.kind == StoredSecretEvents.ACK }, "and not again")
        network.pump()
        assertNotNull(alice.secret(dealt.id)!!.recordSessionId, "every holder acked, so the dealer proposed the record")

        // Had the dealer died between the last ACK and proposing it, its restart proposes it.
        alice.db.storedSecretDao().upsert(alice.secret(dealt.id)!!.copy(recordSessionId = null))
        StoredSecretManager.resume(alice.db, alice.publicKey, alice.privateKey)
        assertNotNull(alice.secret(dealt.id)!!.recordSessionId)
    }

    @Test
    fun `a secret left RETIRED with an unwiped share before a crash is wiped on restart`() = runBlocking<Unit> {
        val secret = held()
        val (_, bob) = network.devices
        assertNotNull(bob.db.dkgSessionDao().getSessionById(secret.id)!!.secretShare)

        // Simulate a crash after marking the row RETIRED but before wiping the share.
        bob.db.storedSecretDao().upsert(bob.secret(secret.id)!!.copy(state = StoredSecretState.RETIRED))

        assertTrue(StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey) >= 1)
        val wiped = bob.db.dkgSessionDao().getSessionById(secret.id)!!
        assertNull(wiped.secretShare)
        assertEquals("", wiped.round1Random)
        assertEquals("", wiped.round2AuxRandom)
        assertTrue(
            bob.db.keyShareDao().getGenerations(secret.id)
                .all { it.secretShare == null && it.state == ShareGenerationState.WIPED }
        )
        assertEquals(0, StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey))
    }

    @Test
    fun `a secret left FAILED with an unwiped share before a crash is wiped on restart`() = runBlocking<Unit> {
        ExperimentalFeatures.storedSecretsOverride = true
        val (alice, bob) = network.all()
        val dealt = StoredSecretManager.deal(
            alice.db, alice.room, alice.publicKey, alice.privateKey,
            StoredSecretType.NSEC, "Failing", KeyPair().privKey!!.toHex(),
        )
        network.pump()
        assertNotNull(bob.db.dkgSessionDao().getSessionById(dealt.id)!!.secretShare)

        // Simulate a crash after marking the row FAILED but before wiping the share.
        bob.db.storedSecretDao().upsert(
            bob.secret(dealt.id)!!.copy(state = StoredSecretState.FAILED, failureReason = "declined")
        )

        assertTrue(StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey) >= 1)
        val wiped = bob.db.dkgSessionDao().getSessionById(dealt.id)!!
        assertNull(wiped.secretShare)
        assertEquals("", wiped.round1Random)
        assertEquals("", wiped.round2AuxRandom)
        assertTrue(
            bob.db.keyShareDao().getGenerations(dealt.id)
                .all { it.secretShare == null && it.state == ShareGenerationState.WIPED }
        )
        assertEquals(0, StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey))
    }

    @Test
    fun `a retired secret with cleared share rows and pending WAL scrub finishes scrubbing on restart`() = runBlocking<Unit> {
        val secret = held()
        val (_, bob) = network.devices

        // Simulate crash after commit (rows cleared and RETIRED) but before WAL truncation verified.
        val key = bob.db.dkgSessionDao().getSessionById(secret.id)!!
        bob.db.dkgSessionDao().upsert(key.copy(secretShare = null, round1Random = "", round2AuxRandom = ""))
        bob.db.keyShareDao().getGenerations(secret.id).forEach { row ->
            bob.db.keyShareDao().upsert(row.copy(secretShare = null, state = ShareGenerationState.WIPED))
        }
        bob.db.storedSecretDao().upsert(bob.secret(secret.id)!!.copy(state = StoredSecretState.RETIRED, walScrubPending = true))

        assertTrue(StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey) >= 1)
        assertEquals(false, bob.secret(secret.id)!!.walScrubPending)
        assertEquals(0, StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey))
    }

    @Test
    fun `a closed recovery left with partials and pending WAL scrub before a crash is cleaned on restart`() = runBlocking<Unit> {
        val secret = held(StoredSecretType.OPAQUE)
        val (alice, bob) = network.devices
        val req = StoredSecretRecoveryManager.request(bob.db, bob.room, bob.publicKey, bob.privateKey, secret.id, "")
        network.pump()
        StoredSecretRecoveryManager.approve(alice.db, alice.room, alice.publicKey, alice.privateKey, req.id)
        network.pump()

        // Simulate crash after marking CLOSED with walScrubPending = true before partial deletion/scrub completed.
        val closed = bob.db.storedSecretDao().getRecovery(req.id)!!.copy(
            state = StoredSecretRecoveryState.CLOSED,
            walScrubPending = true,
        )
        bob.db.storedSecretDao().upsert(closed)
        assertTrue(
            bob.db.marmotInnerEventDao()
                .getByChatRoomAndKinds(network.roomId, listOf(StoredSecretEvents.RECOVERY_PARTIAL))
                .any { StoredSecretEvents.parseRequestId(it.tags) == req.id }
        )

        assertTrue(StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey) >= 1)
        assertTrue(
            bob.db.marmotInnerEventDao()
                .getByChatRoomAndKinds(network.roomId, listOf(StoredSecretEvents.RECOVERY_PARTIAL))
                .none { StoredSecretEvents.parseRequestId(it.tags) == req.id }
        )
        assertEquals(false, bob.db.storedSecretDao().getRecovery(req.id)!!.walScrubPending)
        assertNull(StoredSecretRecoveryManager.open(bob.db, req.id, bob.publicKey, bob.privateKey))
        assertEquals(0, StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey))
    }

    @Test
    fun `concurrent partial deletion preserves walScrubPending when an earlier scrub finishes`() = runBlocking<Unit> {
        val secret = held(StoredSecretType.OPAQUE)
        val (alice, bob, carol) = network.devices
        val req = StoredSecretRecoveryManager.request(bob.db, bob.room, bob.publicKey, bob.privateKey, secret.id, "")
        network.pump()
        StoredSecretRecoveryManager.approve(alice.db, alice.room, alice.publicKey, alice.privateKey, req.id)
        network.pump()

        val firstScrubStarted = CompletableDeferred<Unit>()
        val releaseFirstScrub = CompletableDeferred<Unit>()
        var scrubCalls = 0
        StoredSecretWalScrub.verifyScrub = { db ->
            scrubCalls++
            when (scrubCalls) {
                1 -> {
                    firstScrubStarted.complete(Unit)
                    releaseFirstScrub.await()
                    true
                }
                2 -> false
                else -> db.scrubFreedPagesVerified()
            }
        }

        val revealJob = launch {
            assertNotNull(StoredSecretRecoveryManager.reveal(bob.db, req.id, bob.publicKey, bob.privateKey))
        }
        withTimeout(2_000) { firstScrubStarted.await() }

        // A late partial arrives for the now-CLOSED request and is deleted while scrub #1 is still in flight.
        StoredSecretRecoveryManager.approve(carol.db, carol.room, carol.publicKey, carol.privateKey, req.id)
        val latePartial = carol.db.marmotInnerEventDao()
            .getByChatRoomAndKinds(network.roomId, listOf(StoredSecretEvents.RECOVERY_PARTIAL))
            .single { StoredSecretEvents.parseRequestId(it.tags) == req.id && it.publicKey == carol.publicKey }
        bob.db.marmotInnerEventDao().upsert(latePartial)
        val latePartialEvent = Event(
            id = latePartial.id,
            pubKey = latePartial.publicKey,
            createdAt = latePartial.createdAt.epochSeconds,
            kind = latePartial.kind,
            tags = latePartial.tags,
            content = latePartial.content,
            sig = "",
        )
        StoredSecretRecoveryManager.process(bob.db, bob.room, latePartialEvent, bob.publicKey, bob.privateKey)

        // Release scrub #1: it must NOT clear walScrubPending because scrub #2 failed after a newer deletion.
        releaseFirstScrub.complete(Unit)
        revealJob.join()

        assertTrue(
            bob.db.marmotInnerEventDao()
                .getByChatRoomAndKinds(network.roomId, listOf(StoredSecretEvents.RECOVERY_PARTIAL))
                .none { StoredSecretEvents.parseRequestId(it.tags) == req.id }
        )
        assertTrue(bob.db.storedSecretDao().getRecovery(req.id)!!.walScrubPending)

        // Restart recovery scrub retries and clears walScrubPending once verified.
        assertTrue(StoredSecretManager.resume(bob.db, bob.publicKey, bob.privateKey) >= 1)
        assertFalse(bob.db.storedSecretDao().getRecovery(req.id)!!.walScrubPending)
    }
}
