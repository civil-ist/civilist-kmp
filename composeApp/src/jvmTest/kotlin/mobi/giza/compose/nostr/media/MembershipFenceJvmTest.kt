package mobi.giza.compose.nostr.media

import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * docs/p2p-media-webtorrent.md, D4: a removal and a peer signal's effect, at the moment they cross.
 * Each test holds an effect at a barrier and lands the removal there.
 */
class MembershipFenceJvmTest {

    private val alice = NostrSignerInternal(KeyPair())
    private val bob = NostrSignerInternal(KeyPair())
    private val me = NostrSignerInternal(KeyPair())
    private val createdAt = 1_800_000_000L

    private val offer = PeerSignal(
        type = PeerSignal.Type.OFFER,
        infoHashHex = "d54c6fd2d929b4b17310323aec5d2c149dfc4b6e",
        offerIdHex = "11".repeat(20),
        peerIdHex = "22".repeat(20),
        sdp = "v=0\r\n",
    )
    private val answer = offer.copy(type = PeerSignal.Type.ANSWER)

    private fun relay(fence: MembershipFence, publisher: WrapPublisher, roster: suspend () -> Set<String> = { setOf(alice.pubKey, bob.pubKey, me.pubKey) }): NostrPeerSignalRelay {
        val router = PeerSignalRouter()
        router.register(offer.infoHashHex, chatRoomId = ROOM, sender = alice.pubKey, members = listOf(alice.pubKey, bob.pubKey), now = createdAt)
        return NostrPeerSignalRelay(me, router, publisher, now = { createdAt }, currentMembers = { roster() }, fence = fence)
    }

    @Test
    fun `a removal landing between the roster read and the send stops the send`() = runBlocking {
        val fence = MembershipFence()
        val sentTo = mutableListOf<String>()
        val relay = relay(fence, { _, to -> sentTo += to; true }, roster = {
            val read = setOf(alice.pubKey, bob.pubKey, me.pubKey)
            // The roster has been read; the commit removing Alice lands before anything is sent.
            fence.membersAre(ROOM, listOf(bob.pubKey, me.pubKey))
            read
        })

        assertFalse(relay.sendOffer(offer))
        assertTrue(sentTo.isEmpty(), "an offer went to Alice after the commit removing her")
    }

    @Test
    fun `a removal landing between the roster read and the delivery stops the delivery`() = runBlocking {
        val fence = MembershipFence()
        val delivered = mutableListOf<PeerSignal>()
        val relay = relay(fence, { _, _ -> true }, roster = {
            val read = setOf(alice.pubKey, bob.pubKey, me.pubKey)
            fence.membersAre(ROOM, listOf(alice.pubKey, me.pubKey))
            read
        })
        relay.tracker = SignalDelivery { delivered += it; true }

        assertFalse(relay.receiveOpened(PeerSignalWraps.Opened(bob.pubKey, offer, createdAt)))
        assertTrue(delivered.isEmpty(), "Bob's offer reached libtorrent after the commit removing him")
    }

    @Test
    fun `a removal cancels a send under way and returns only once it has stopped`() = runBlocking {
        val fence = MembershipFence()
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val relay = relay(fence, { _, _ ->
            entered.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        })

        val sending = async { relay.sendOffer(offer) }
        entered.await()
        withTimeout(5_000) { fence.membersAre(ROOM, listOf(bob.pubKey, me.pubKey)) }

        assertTrue(stopped.isCompleted, "the removal returned while the send to Alice was still running")
        assertFalse(sending.await())
    }

    @Test
    fun `a removal waits for an effect that cannot be cancelled`() = runBlocking {
        val fence = MembershipFence()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var finished = false
        val relay = relay(fence, { _, _ ->
            entered.complete(Unit)
            withContext(NonCancellable) {
                release.await()
                finished = true
            }
            true
        })

        launch { relay.sendOffer(offer) }
        entered.await()
        val removing = launch { fence.membersAre(ROOM, listOf(bob.pubKey, me.pubKey)) }
        delay(200)
        assertFalse(removing.isCompleted, "the removal went on with a send to Alice still in progress")

        release.complete(Unit)
        withTimeout(5_000) { removing.join() }
        assertTrue(finished)
    }

    @Test
    fun `a removal cancels a delivery under way`() = runBlocking {
        val fence = MembershipFence()
        val entered = CompletableDeferred<Unit>()
        val relay = relay(fence, { _, _ -> true })
        relay.tracker = SignalDelivery {
            entered.complete(Unit)
            awaitCancellation()
        }

        val receiving = async { relay.receiveOpened(PeerSignalWraps.Opened(bob.pubKey, offer, createdAt)) }
        entered.await()
        withTimeout(5_000) { fence.membersAre(ROOM, listOf(alice.pubKey, me.pubKey)) }

        assertFalse(receiving.await())
    }

    @Test
    fun `after a removal, neither a send nor a delivery for them starts - and those still in the room go on`() = runBlocking {
        val fence = MembershipFence()
        val sentTo = mutableListOf<String>()
        val delivered = mutableListOf<PeerSignal>()
        val relay = relay(fence, { _, to -> sentTo += to; true })
        relay.tracker = SignalDelivery { delivered += it; true }

        // Bob offers while a member, and Alice is sent an offer.
        assertTrue(relay.receiveOpened(PeerSignalWraps.Opened(bob.pubKey, offer, createdAt)))
        assertTrue(relay.sendOffer(offer.copy(offerIdHex = "33".repeat(20))))
        assertEquals(listOf(alice.pubKey), sentTo)

        // A commit removes Bob. The database roster has not caught up; the fence has.
        fence.membersAre(ROOM, listOf(alice.pubKey, me.pubKey))
        relay.sendAnswer(answer, toPeerIdHex = offer.peerIdHex)
        assertEquals(listOf(alice.pubKey), sentTo, "an answer, with this device's addresses, went to Bob")
        assertFalse(relay.receiveOpened(PeerSignalWraps.Opened(bob.pubKey, offer.copy(offerIdHex = "44".repeat(20)), createdAt)))
        assertEquals(1, delivered.size)

        val fromAlice = offer.copy(offerIdHex = "55".repeat(20))
        assertTrue(relay.receiveOpened(PeerSignalWraps.Opened(alice.pubKey, fromAlice, createdAt)))
        relay.sendAnswer(fromAlice.copy(type = PeerSignal.Type.ANSWER), toPeerIdHex = fromAlice.peerIdHex)
        assertEquals(listOf(alice.pubKey, alice.pubKey), sentTo)
    }

    @Test
    fun `a room the fence has no entry for is left to the roster`() = runBlocking {
        val fence = MembershipFence()
        assertEquals(true, fence.admit("unseen", alice.pubKey) { true })
        fence.membersAre("seen", listOf(bob.pubKey))
        assertNull(fence.admit("seen", alice.pubKey) { true })
        assertEquals(true, fence.admit("seen", bob.pubKey.uppercase()) { true })
    }

    @Test
    fun `a commit's removals are withdrawn before the engine applies it - and what was running for them has stopped`() = runBlocking {
        val fence = MembershipFence()
        val entered = CompletableDeferred<Unit>()
        var stoppedBeforeApply = false
        val relay = relay(fence, { _, _ ->
            entered.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stoppedBeforeApply = true
            }
        })
        val sending = async { relay.sendOffer(offer) }
        entered.await()

        var admittedDuringApply: Boolean? = null
        fence.changing(ROOM, leaving = listOf(alice.pubKey), settled = { listOf(bob.pubKey, me.pubKey) }) {
            assertTrue(stoppedBeforeApply, "the engine applied the commit with a send to Alice still running")
            admittedDuringApply = fence.admit(ROOM, alice.pubKey) { true } != null
        }

        assertEquals(false, admittedDuringApply, "Alice was admitted while the commit removing her was applied")
        assertFalse(sending.await())
        assertNull(fence.admit(ROOM, alice.pubKey) { true }, "Alice was admitted once the commit settled")
        assertEquals(true, fence.admit(ROOM, bob.pubKey) { true })
    }

    @Test
    fun `a commit the engine refuses leaves the room as it was`() = runBlocking {
        val fence = MembershipFence()
        runCatching {
            fence.changing(ROOM, leaving = listOf(alice.pubKey), settled = { listOf(alice.pubKey, bob.pubKey, me.pubKey) }) {
                error("refused")
            }
        }
        assertEquals(true, fence.admit(ROOM, alice.pubKey) { true }, "a refused commit still removed Alice")
    }

    private companion object {
        const val ROOM = "room"
    }
}
