package mobi.giza.compose.nostr.media

import com.vitorpamplona.quartz.nip01Core.core.Event
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Where peer signals arrive, between the places that hear them and the transfer engine that
 * answers them. docs/p2p-media-webtorrent.md, D4.
 *
 * Two places hear them, and neither may do the engine's work: the live subscription hears
 * ephemeral wraps (kind 21059) and holds no signer for a remote identity, and the gift-wrap
 * pipeline opens stored fallback wraps (kind 1059) inside a database transaction, where nothing
 * should wait on a socket. Both hand over and return; [forwardTo] drains them outside.
 *
 * One process-wide inbox, because one identity is active at a time and the database layer that
 * hears fallback wraps is built without the engine. The buffers are small and drop the oldest
 * signal: an offer is only worth answering within seconds, and a burst nobody is draining is
 * worth nothing later.
 */
object PeerSignalInbox {
    private const val CAPACITY = 64

    private val wraps = Channel<Event>(CAPACITY, BufferOverflow.DROP_OLDEST)
    private val opened = Channel<PeerSignalWraps.Opened>(CAPACITY, BufferOverflow.DROP_OLDEST)

    /** An ephemeral wrap from the live subscription, still sealed. */
    fun offerWrap(wrap: Event) {
        wraps.trySend(wrap)
    }

    /** A signal the gift-wrap pipeline already opened, whose seal it checked. */
    fun offerOpened(signal: PeerSignalWraps.Opened) {
        opened.trySend(signal)
    }

    /** The next opened signal waiting, for a test that has no engine draining the inbox. */
    internal fun pollOpened(): PeerSignalWraps.Opened? = opened.tryReceive().getOrNull()

    /** Hands everything that arrives to [relay], until cancelled. */
    suspend fun forwardTo(relay: NostrPeerSignalRelay): Unit = coroutineScope {
        launch { for (wrap in wraps) runCatching { relay.receive(wrap) } }
        launch { for (signal in opened) runCatching { relay.receiveOpened(signal) } }
    }
}
