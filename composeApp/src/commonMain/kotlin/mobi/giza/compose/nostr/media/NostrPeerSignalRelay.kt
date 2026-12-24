package mobi.giza.compose.nostr.media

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
 */
class NostrPeerSignalRelay(
    private val signer: NostrSigner,
    private val router: PeerSignalRouter,
    private val publisher: WrapPublisher,
    private val now: () -> Long,
) : PeerSignalRelay {

    private val mutex = Mutex()

    /** The tracker this relay delivers to; set once both exist, since each needs the other. */
    var tracker: LoopbackTracker? = null

    /** Offers in this announce round so far, per torrent, so each goes to the next target. */
    private val roundOffers = mutableMapOf<String, Int>()
    private val roundStartedAt = mutableMapOf<String, Long>()

    override suspend fun sendOffer(signal: PeerSignal): Boolean {
        val at = now()
        val target = mutex.withLock {
            // Rounds long over are forgotten, so a torrent no longer fetched leaves nothing behind.
            roundStartedAt.entries.filter { at - it.value >= ROUND_SECONDS * 12 }.forEach { stale ->
                roundStartedAt.remove(stale.key)
                roundOffers.remove(stale.key)
            }
            val started = roundStartedAt[signal.infoHashHex]
            if (started == null || at - started >= ROUND_SECONDS) {
                roundStartedAt[signal.infoHashHex] = at
                roundOffers[signal.infoHashHex] = 0
            }
            val index = roundOffers.getValue(signal.infoHashHex)
            roundOffers[signal.infoHashHex] = index + 1
            router.targetsFor(signal.infoHashHex, offerCount = index + 1, now = at).getOrNull(index)
        } ?: return false
        return send(signal, target, at)
    }

    override suspend fun sendAnswer(signal: PeerSignal, toPeerIdHex: String) {
        val target = mutex.withLock { router.answerTargetFor(signal.offerIdHex) } ?: return
        send(signal, target, now())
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
        val allowed = mutex.withLock {
            val may = router.mayTalkAbout(signal.infoHashHex, opened.senderPublicKey)
            if (may && signal.type == PeerSignal.Type.OFFER) router.rememberOffer(signal.offerIdHex, opened.senderPublicKey, at)
            may
        }
        if (!allowed) return false
        return tracker?.deliver(signal) ?: false
    }

    private companion object {
        /** Offers libtorrent makes within this long of each other are one round. */
        const val ROUND_SECONDS = 5L

        /** How far ahead of this device's clock a signal may say it was made. */
        const val CLOCK_SLACK_SECONDS = 60L
    }
}
