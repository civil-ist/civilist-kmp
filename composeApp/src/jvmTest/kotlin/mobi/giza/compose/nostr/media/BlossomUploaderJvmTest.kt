package mobi.giza.compose.nostr.media

import com.vitorpamplona.crypto.sha2.sha256
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO as ClientCIO
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** docs/p2p-media-webtorrent.md, D5 and D9: the Blossom copy, against a local stand-in server. */
class BlossomUploaderJvmTest {

    private class FakeBlossom(val lie: Boolean = false) {
        val blobs = mutableMapOf<String, ByteArray>()
        val uploaders = mutableMapOf<String, String>()
        var contentType: String? = null

        fun authOf(header: String?): Event? =
            header?.removePrefix("Nostr ")?.let { runCatching { Event.fromJson(Base64.decode(it).decodeToString()) }.getOrNull() }
                ?.takeIf { it.kind == 24242 && it.verify() }

        val server: io.ktor.server.engine.EmbeddedServer<*, *> = embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            routing {
                put("/upload") {
                    val auth = authOf(call.request.header("Authorization"))
                    val body = call.receive<ByteArray>()
                    val hash = sha256(body).toHexKey()
                    if (auth == null || auth.tags.none { it[0] == "x" && it[1] == hash }) return@put call.respond(HttpStatusCode.Unauthorized)
                    contentType = call.request.header("Content-Type")
                    blobs[hash] = body
                    uploaders[hash] = auth.pubKey
                    val claimed = if (lie) "00".repeat(32) else hash
                    call.respondText("""{"url":"http://127.0.0.1:${call.request.local.localPort}/$hash","sha256":"$claimed","size":${body.size}}""")
                }
                delete("/{hash}") {
                    val hash = call.parameters["hash"]!!
                    val auth = authOf(call.request.header("Authorization"))
                    if (auth == null || auth.pubKey != uploaders[hash]) return@delete call.respond(HttpStatusCode.Unauthorized)
                    blobs.remove(hash)
                    call.respond(HttpStatusCode.OK)
                }
            }
        }

        fun port() = runBlocking { server.engine.resolvedConnectors().first().port }
    }

    private val ciphertext = Random(5).nextBytes(4_000)
    private val hash = sha256(ciphertext)

    @Test
    fun `an upload is authorized by a throwaway key, checked, and deleted with that key`() = runBlocking {
        val blossom = FakeBlossom()
        blossom.server.start(wait = false)
        HttpClient(ClientCIO).use { http ->
            val uploader = BlossomUploader(http, allowLoopbackCleartext = true)
            val root = "http://127.0.0.1:${blossom.port()}"

            val uploaded = uploader.upload(root, ciphertext, hash)
            assertEquals("$root/${hash.toHexKey()}", uploaded.url)
            assertTrue(blossom.blobs.containsKey(hash.toHexKey()))
            assertEquals("application/octet-stream", blossom.contentType)

            assertTrue(uploader.delete(root, hash.toHexKey(), uploaded.uploadKeyHex))
            assertTrue(blossom.blobs.isEmpty())
        }
        blossom.server.stop(0, 0)
    }

    @Test
    fun `a server that stores something else is refused, and cleartext is refused outside tests`() = runBlocking {
        val blossom = FakeBlossom(lie = true)
        blossom.server.start(wait = false)
        HttpClient(ClientCIO).use { http ->
            val root = "http://127.0.0.1:${blossom.port()}"
            assertFailsWith<BlossomUploader.UploadFailed> { BlossomUploader(http, allowLoopbackCleartext = true).upload(root, ciphertext, hash) }
            assertFailsWith<BlossomUploader.UploadFailed> { BlossomUploader(http).upload(root, ciphertext, hash) }
        }
        blossom.server.stop(0, 0)
    }
}
