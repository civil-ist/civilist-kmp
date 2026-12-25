package ist.civil.compose.nostr.media

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.signers.NostrSigner
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Publishes one wrap to [recipient]'s DM relays. True when a relay took it; false when every
 * relay refused it, which for an ephemeral wrap means "try the stored fallback".
 */
fun interface WrapPublisher {
    suspend fun publish(wrap: Event, recipient: HexKey): Boolean
}

/**
 * [PeerSignalRelay] over Nostr. docs/p2p-media-webtorrent.md, D4.
 *
 * Outgoing: the loopback tracker hands over libtorrent's offers and answers; each offer goes to
 * the next person the [router] names for its torrent, and each answer back to whoever made the
 * offer, as an ephemeral gift wrap, and as a stored one when the recipient's relays refuse that.
 *
 * Incoming: [receive] opens a wrap from the identity's subscription, drops it unless its sealer
 * may talk about that torrent, remembers who made an offer, and hands the signal to the tracker,
 * which drops it in turn unless this device's libtorrent announced the torrent.
 *
 * Both ways, [currentMembers] is asked for the torrent's chat as it is at that moment, and only
 * its members are written to or heard from. A torrent's registration is a snapshot; someone
 * removed from the group since it was taken gets no more offers or network addresses, and what
 * they send is dropped. Null from it means "no list to go by", and only tests give that.
 *
 * The roster read and the effect -- the wrap's publication, the tracker's delivery -- are not
 * one step, and a commit can land between them. So each effect runs inside [fence], which a
 * commit removing someone passes through before it is written: an effect for them that has not
 * started never does, and one under way is cancelled before the commit goes on.
 */
class NostrPeerSignalRelay(
    private val signer: NostrSigner,
    private val router: PeerSignalRouter,
    private val publisher: WrapPublisher,
    private val now: () -> Long,
    private val currentMembers: suspend (chatRoomId: String) -> Set<HexKey>? = { null },
    private val fence: MembershipFence = MembershipFence.shared,
) : PeerSignalRelay {

    private val mutex = Mutex()

    /** The tracker this relay delivers to; set once both exist, since each needs the other. */
    var tracker: SignalDelivery? = null

    /** Offers in this announce round so far, per torrent, so each goes to the next target. */
    private val roundOffers = mutableMapOf<String, Int>()
    private val roundStartedAt = mutableMapOf<String, Long>()

    /** The chat [infoHashHex] was registered in, and its members, lowercased, as they are now. */
    private class Roster(val chatRoomId: String?, val members: Set<HexKey>?)

    private suspend fun rosterFor(infoHashHex: String): Roster {
        val chatRoomId = mutex.withLock { router.chatRoomOf(infoHashHex) } ?: return Roster(null, null)
        return Roster(chatRoomId, currentMembers(chatRoomId)?.map { it.lowercase() }?.toSet())
    }

    /** [effect], for [key], on the far side of [fence]; or straight away for a torrent with no chat. */
    private suspend fun <T> fenced(roster: Roster, key: HexKey, effect: suspend () -> T): T? {
        val chatRoomId = roster.chatRoomId ?: return effect()
        return fence.admit(chatRoomId, key, effect)
    }

    override suspend fun sendOffer(signal: PeerSignal): Boolean {
        val at = now()
        val roster = rosterFor(signal.infoHashHex)
        val members = roster.members
        val target = mutex.withLock {
            pruneLocked(at)
            val started = roundStartedAt[signal.infoHashHex]
            if (started == null || at - started >= ROUND_SECONDS) {
                roundStartedAt[signal.infoHashHex] = at
                roundOffers[signal.infoHashHex] = 0
            }
            val index = roundOffers.getValue(signal.infoHashHex)
            roundOffers[signal.infoHashHex] = index + 1
            router.targetFor(signal.infoHashHex, indexInRound = index, now = at, currentMembers = members)
        } ?: return false
        return fenced(roster, target) { send(signal, target, at) } ?: false
    }

    override suspend fun sendAnswer(signal: PeerSignal, toPeerIdHex: String) {
        val roster = rosterFor(signal.infoHashHex)
        val target = mutex.withLock {
            pruneLocked(now())
            router.answerTargetFor(signal.offerIdHex)?.takeIf { router.mayTalkAbout(signal.infoHashHex, it, roster.members) }
        } ?: return
        fenced(roster, target) { send(signal, target, now()) }
    }

    private suspend fun send(signal: PeerSignal, target: HexKey, at: Long): Boolean {
        val ephemeral = PeerSignalWraps.wrap(signer, target, signal, at)
        if (publisher.publish(ephemeral, target)) return true
        val stored = PeerSignalWraps.wrap(signer, target, signal, at, ephemeral = false)
        return publisher.publish(stored, target)
    }

    /** A wrap from this identity's subscription. Returns whether its signal reached libtorrent. */
    suspend fun receive(wrap: Event): Boolean {
        val opened = PeerSignalWraps.open(wrap, signer) ?: return false
        return receiveOpened(opened)
    }

    /**
     * A signal already opened, whose seal was checked: the gift-wrap pipeline opens stored
     * fallback wraps itself. Returns whether it reached libtorrent.
     */
    suspend fun receiveOpened(opened: PeerSignalWraps.Opened): Boolean {
        val signal = opened.signal
        val at = now()
        // A signal lasts minutes (D4). One older than that, or from the future, is a replay or a
        // clock nobody should act on: the connection it set up is long gone, or not yet anyone's.
        opened.createdAt?.let { createdAt ->
            if (at - createdAt > PeerSignals.LIFETIME_SECONDS || createdAt - at > CLOCK_SLACK_SECONDS) return false
        }
        val roster = rosterFor(signal.infoHashHex)
        val allowed = mutex.withLock {
            pruneLocked(at)
            router.mayTalkAbout(signal.infoHashHex, opened.senderPublicKey, roster.members)
        }
        if (!allowed) return false
        return fenced(roster, opened.senderPublicKey) {
            if (signal.type == PeerSignal.Type.OFFER) mutex.withLock { router.rememberOffer(signal.offerIdHex, opened.senderPublicKey, at) }
            tracker?.deliver(signal) ?: false
        } ?: false
    }

    /** Remembers who may talk about [infoHashHex], under the same lock every signal reads it with. */
    suspend fun register(infoHashHex: String, chatRoomId: String, sender: HexKey, members: Collection<HexKey>) = mutex.withLock {
        router.register(infoHashHex, chatRoomId, sender, members, now())
    }

    /** Forgets [infoHashHex]'s rounds and who may talk about it: the torrent stopped. */
    suspend fun forget(infoHashHex: String, preserveProgress: Boolean = false) = mutex.withLock {
        roundStartedAt.remove(infoHashHex)
        roundOffers.remove(infoHashHex)
        router.forget(infoHashHex, preserveProgress = preserveProgress, now = now())
    }

    /**
     * Rounds long over, and offers past their signal's lifetime, are forgotten on every signal
     * either way, so a torrent no longer fetched leaves nothing behind. Under [mutex].
     */
    private fun pruneLocked(at: Long) {
        roundStartedAt.entries.filter { at - it.value >= ROUND_SECONDS * 12 }.forEach { stale ->
            roundStartedAt.remove(stale.key)
            roundOffers.remove(stale.key)
        }
        router.prune(at)
    }

    private companion object {
        /** Offers libtorrent makes within this long of each other are one round. */
        const val ROUND_SECONDS = 5L

        /** How far ahead of this device's clock a signal may say it was made. */
        const val CLOCK_SLACK_SECONDS = 60L
    }
}
