package mobi.giza.compose.bunker

import co.touchlab.kermit.Logger
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebSocket
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebSocketListener
import com.vitorpamplona.quartz.nip01Core.relay.sockets.WebsocketBuilder
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import mobi.giza.compose.identity.remote.KtorWebsocketBuilder

/** Ktor transport with a bounded application queue in front of Ktor's bounded frame queue. */
internal class GroupBunkerWebsocketBuilder(
    private val scope: CoroutineScope,
    httpClient: HttpClient = KtorWebsocketBuilder.defaultRemoteSignerHttpClient,
    private val outgoingCapacity: Int = KtorWebsocketBuilder.MAX_OUTGOING_QUEUE,
    private val openSession: suspend (NormalizedRelayUrl) -> DefaultWebSocketSession = { url ->
        httpClient.webSocketSession(urlString = url.url)
    },
) : WebsocketBuilder {
    init {
        require(outgoingCapacity > 0) { "Outgoing queue capacity must be positive" }
    }

    override fun build(url: NormalizedRelayUrl, out: WebSocketListener): WebSocket =
        GroupBunkerWebSocket(url, out, scope, outgoingCapacity, openSession)
}

private class GroupBunkerWebSocket(
    private val url: NormalizedRelayUrl,
    private val listener: WebSocketListener,
    private val scope: CoroutineScope,
    private val outgoingCapacity: Int,
    private val openSession: suspend (NormalizedRelayUrl) -> DefaultWebSocketSession,
) : WebSocket {
    private val logger = Logger.withTag("GroupBunkerWebSocket")

    @Volatile
    private var connectionJob: Job? = null

    @Volatile
    private var connectionToken: Any? = null

    @Volatile
    private var outgoing: Channel<String>? = null

    @Volatile
    private var isOpen = false

    @Volatile
    private var peerClosed = false

    override fun needsReconnect(): Boolean = connectionJob?.isActive != true

    override fun endedByPeer(): Boolean = peerClosed

    override fun connect() {
        if (connectionJob?.isActive == true) return
        peerClosed = false
        val token = Any()
        connectionToken = token
        val sendChannel = Channel<String>(outgoingCapacity)
        outgoing = sendChannel
        connectionJob = scope.launch(Dispatchers.IO) {
            var session: DefaultWebSocketSession? = null
            var writerJob: Job? = null
            try {
                session = openSession(url)
                val activeSession = session
                writerJob = launch(Dispatchers.IO) {
                    for (text in sendChannel) {
                        activeSession.send(Frame.Text(text))
                    }
                }
                if (connectionToken === token) {
                    isOpen = true
                    listener.onOpen(pingMillis = 0, compression = false)
                }
                for (frame in activeSession.incoming) {
                    if (frame is Frame.Text && connectionToken === token) listener.onMessage(frame.readText())
                }
                val closeReason = activeSession.closeReason.await()
                if (connectionToken === token) {
                    peerClosed = true
                    listener.onClosed(
                        code = closeReason?.code?.toInt() ?: CloseReason.Codes.NORMAL.code.toInt(),
                        reason = closeReason?.message.orEmpty(),
                    )
                }
            } catch (e: CancellationException) {
                runCatching { session?.close(CloseReason(CloseReason.Codes.NORMAL, "Client disconnect")) }
                throw e
            } catch (e: Throwable) {
                logger.w("Group bunker relay socket error on ${url.url}: ${e.message}")
                if (connectionToken === token) {
                    listener.onFailure(t = e, code = null, response = e.message)
                }
            } finally {
                if (connectionToken === token) isOpen = false
                writerJob?.cancel()
                if (outgoing === sendChannel) outgoing = null
                sendChannel.close()
                runCatching { session?.close() }
            }
        }
    }

    override fun disconnect() {
        isOpen = false
        connectionToken = null
        val job = connectionJob
        connectionJob = null
        outgoing?.close()
        outgoing = null
        job?.cancel()
    }

    override fun send(msg: String): Boolean {
        if (!isOpen) return false
        val channel = outgoing ?: return false
        if (connectionJob?.isActive != true) return false
        return channel.trySend(msg).isSuccess.also { accepted ->
            if (!accepted) {
                logger.w("Group bunker outgoing queue full ($outgoingCapacity); rejecting relay message")
            }
        }
    }
}
