package mobi.giza.compose.nostr.media

import com.vitorpamplona.crypto.sha2.sha256
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/**
 * docs/p2p-media-webtorrent.md, D4 end to end, short of real relays: a file crosses between two
 * devices whose loopback trackers signal through [NostrPeerSignalRelay], every offer and answer
 * sealed by its sender, wrapped, carried, and opened by its recipient. The in-memory "relays"
 * refuse every other ephemeral wrap, so the stored fallback carries part of the conversation.
 */
class WebTorrentOverNostrJvmTest {

    private val directory: File = Files.createTempDirectory("giza-webtorrent-nostr").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        directory.deleteRecursively()
    }

    @Test
    fun `a file crosses between two devices signalled by gift-wrapped offers and answers`(): Unit = runBlocking {
        val alice = NostrSignerInternal(KeyPair())
        val bob = NostrSignerInternal(KeyPair())
        val now = { System.currentTimeMillis() / 1000 }
        val carried = ConcurrentLinkedQueue<Event>()
        var refuseEphemeral = false

        lateinit var aliceRelay: NostrPeerSignalRelay
        lateinit var bobRelay: NostrPeerSignalRelay
        val relays = WrapPublisher { wrap, recipient ->
            if (wrap.kind == PeerSignals.WRAP_KIND) {
                refuseEphemeral = !refuseEphemeral
                if (refuseEphemeral) return@WrapPublisher false
            }
            carried += wrap
            val to = if (recipient == alice.pubKey) aliceRelay else bobRelay
            scope.launch { to.receive(wrap) }
            true
        }

        val aliceRouter = PeerSignalRouter()
        val bobRouter = PeerSignalRouter()
        aliceRelay = NostrPeerSignalRelay(alice, aliceRouter, relays, now)
        bobRelay = NostrPeerSignalRelay(bob, bobRouter, relays, now)
        val aliceTracker = LoopbackTracker(aliceRelay, announceIntervalSeconds = 5).also { aliceRelay.tracker = it }
        val bobTracker = LoopbackTracker(bobRelay, announceIntervalSeconds = 5).also { bobRelay.tracker = it }

        val ciphertext = Random(11).nextBytes(500_000)
        val torrent = Torrents.build(ciphertext, sha256(ciphertext))
        val aliceDir = File(directory, "alice").apply { mkdirs() }
        val bobDir = File(directory, "bob").apply { mkdirs() }
        File(aliceDir, torrent.name).writeBytes(ciphertext)

        // What each device knows from the chat: Alice sent the file in a chat with Bob.
        val members = listOf(alice.pubKey, bob.pubKey)
        aliceRouter.register(torrent.infoHashHex, chatRoomId = "room", sender = alice.pubKey, members = members, now = now())
        bobRouter.register(torrent.infoHashHex, chatRoomId = "room", sender = alice.pubKey, members = members, now = now())

        val aliceTorrents = LibtorrentTransport(aliceTracker.start(), scope = scope, listenInterfaces = "127.0.0.1:0")
        val bobTorrents = LibtorrentTransport(bobTracker.start(), scope = scope, listenInterfaces = "127.0.0.1:0")
        try {
            aliceTorrents.seed(torrent.bytes, aliceDir.absolutePath)
            try {
                withTimeout(90_000) { bobTorrents.fetch(torrent.infoHashHex, bobDir.absolutePath) }
            } catch (_: TimeoutCancellationException) {
                fail("no transfer in 90 s; ${carried.size} wraps carried; bob ${bobTorrents.status()}")
            }
            assertContentEquals(ciphertext, File(bobDir, torrent.name).readBytes())
            assertTrue(carried.any { it.kind == PeerSignals.WRAP_KIND }, "ephemeral wraps carried signals")
            assertTrue(carried.any { it.kind == GiftWrapEvent.KIND }, "the stored fallback carried signals")
        } finally {
            aliceTorrents.close()
            bobTorrents.close()
            aliceTracker.stop()
            bobTracker.stop()
        }
    }
}
