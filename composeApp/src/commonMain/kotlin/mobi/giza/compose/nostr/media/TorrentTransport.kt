package mobi.giza.compose.nostr.media

import ac.cinema.libtorrent.AddTorrentParams
import ac.cinema.libtorrent.Alert
import ac.cinema.libtorrent.AlertCategory
import ac.cinema.libtorrent.InfoHash
import ac.cinema.libtorrent.Session
import ac.cinema.libtorrent.SessionSettings
import ac.cinema.libtorrent.TorrentFlags
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Moves an attachment's ciphertext between devices. docs/p2p-media-webtorrent.md, D11.
 *
 * It is given ciphertext and returns ciphertext; it never sees a key. The files it reads and
 * writes are named by their ciphertext hash, in directories the caller owns.
 */
interface TorrentTransport {
    /**
     * Seeds [torrentFile] from [directory], which already holds the ciphertext under the torrent's
     * name. Returns the infohash, hex.
     */
    suspend fun seed(torrentFile: ByteArray, directory: String, webSeeds: List<String> = emptyList()): String

    /**
     * Fetches the torrent [infoHashHex] into [directory], from peers and [webSeeds], and returns
     * once every piece has arrived and been checked. Suspends until then.
     */
    suspend fun fetch(infoHashHex: String, directory: String, webSeeds: List<String> = emptyList())

    /** Stops seeding or fetching [infoHashHex], and deletes its files when [deleteFiles]. */
    suspend fun stop(infoHashHex: String, deleteFiles: Boolean)

    /** A snapshot of every torrent: the sender's peer count and the receiver's progress (D13). */
    suspend fun status(): List<TorrentProgress>

    suspend fun close()
}

data class TorrentProgress(
    val infoHashHex: String,
    val peers: Int,
    val bytesDone: Long,
    val bytesTotal: Long,
    val seeding: Boolean,
)

/**
 * [TorrentTransport] over libtorrent 2.1, through libtorrent-kmp. docs/p2p-media-webtorrent.md, D11.
 *
 * The session finds peers only through WebRTC, signalled by the [trackerUrl] that every torrent
 * names: the DHT, local peer discovery, UPnP and NAT-PMP are off. libtorrent is driven from one
 * coroutine that waits on its alert queue, and every other call is made from the IO dispatcher.
 */
class LibtorrentTransport(
    private val trackerUrl: String,
    stunServer: String? = null,
    private val scope: CoroutineScope,
    /** Where libtorrent listens for TCP and uTP; empty listens nowhere (Phase 0, check 3). */
    listenInterfaces: String = "",
    /** Sees every alert libtorrent raises, for logging. Called on the alert coroutine. */
    private val onAlert: ((Alert) -> Unit)? = null,
) : TorrentTransport {

    private val session: Session = Session.open(
        SessionSettings.build {
            enableDht = false
            enableLsd = false
            enableUpnp = false
            enableNatPmp = false
            this.listenInterfaces = listenInterfaces
            alertMask = AlertCategory.Error or AlertCategory.Status or AlertCategory.Tracker or AlertCategory.Peer
            stunServer?.let { setString("webtorrent_stun_server", it) }
        },
    )

    private val mutex = Mutex()
    private val finished = mutableMapOf<String, CompletableDeferred<Unit>>()
    private val alerts: Job = scope.launch(Dispatchers.IO) { pumpAlerts() }

    private suspend fun pumpAlerts() {
        // The pump's own job, not [scope]: close() cancels this coroutine and joins it, and the
        // scope outlives the transport.
        while (currentCoroutineContext().isActive) {
            session.waitForAlert(ALERT_WAIT_MILLIS)
            for (alert in session.popAlerts()) {
                onAlert?.invoke(alert)
                val infoHash = alert.torrentInfoHash?.v1?.toHexKey() ?: continue
                when (alert) {
                    is Alert.TorrentFinished -> mutex.withLock { finished.remove(infoHash) }?.complete(Unit)
                    is Alert.TorrentError -> mutex.withLock { finished.remove(infoHash) }
                        ?.completeExceptionally(IllegalStateException("torrent $infoHash failed: ${alert.error}"))
                    else -> Unit
                }
            }
        }
    }

    override suspend fun seed(torrentFile: ByteArray, directory: String, webSeeds: List<String>): String =
        withContext(Dispatchers.IO) {
            AddTorrentParams.fromTorrentBytes(torrentFile).use { params ->
                params.savePath = directory
                params.flags = TorrentFlags.Default
                params.addTracker(trackerUrl)
                webSeeds.forEach(params::addUrlSeed)
                val infoHash = requireNotNull(params.infoHash?.v1) { "not a v1 torrent" }.toHexKey()
                session.addTorrent(params).close()
                infoHash
            }
        }

    override suspend fun fetch(infoHashHex: String, directory: String, webSeeds: List<String>) {
        val done = CompletableDeferred<Unit>()
        mutex.withLock { finished[infoHashHex] = done }
        withContext(Dispatchers.IO) {
            val infoHash = requireNotNull(Torrents.hexToBytes(infoHashHex)) { "not hex: $infoHashHex" }
            AddTorrentParams.fromMagnet(Torrents.magnetUri(infoHash)).use { params ->
                params.savePath = directory
                params.flags = TorrentFlags.Default
                params.addTracker(trackerUrl)
                webSeeds.forEach(params::addUrlSeed)
                session.addTorrent(params).close()
            }
        }
        done.await()
    }

    override suspend fun stop(infoHashHex: String, deleteFiles: Boolean) {
        mutex.withLock { finished.remove(infoHashHex) }?.cancel()
        withContext(Dispatchers.IO) {
            session.findTorrent(InfoHash.fromHex(infoHashHex))?.use { session.removeTorrent(it, deleteFiles) }
        }
    }

    override suspend fun status(): List<TorrentProgress> = withContext(Dispatchers.IO) {
        session.torrents().map { handle ->
            handle.use {
                val status = it.status()
                TorrentProgress(
                    infoHashHex = status.infoHash?.v1?.toHexKey().orEmpty(),
                    peers = status.numPeers,
                    bytesDone = status.totalWantedDone,
                    bytesTotal = status.totalWanted,
                    seeding = status.isSeeding,
                )
            }
        }
    }

    override suspend fun close() {
        alerts.cancelAndJoin()
        withContext(Dispatchers.IO) { session.close() }
    }

    private companion object {
        const val ALERT_WAIT_MILLIS = 250
    }
}
