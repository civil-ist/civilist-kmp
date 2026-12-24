package mobi.giza.compose.nostr.media

import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nipB7Blossom.BlossomAuthorizationEvent
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.pluginOrNull
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.delete
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Uploads an attachment's ciphertext to a Blossom server, and deletes it again when its message
 * expires. docs/p2p-media-webtorrent.md, D5, D8 and D9.
 *
 * Every upload is authorized by a key made for that one file (BUD-02, kind 24242), as White Noise
 * does, so the server cannot tie the blob to the sender's npub. The key is returned so the copy
 * can be deleted later, and it authorizes nothing else. The body is sent as
 * `application/octet-stream`: it is ciphertext, and its real media type is the server's business
 * no more than its contents are.
 */
class BlossomUploader(
    private val http: HttpClient,
    /** For tests against a local server only; a real server is always `https`. */
    private val allowLoopbackCleartext: Boolean = false,
) {
    /**
     * A copy on a server: [url] goes in the `blossom-v1` locator, and [server] and [uploadKeyHex]
     * into [mobi.giza.compose.database.model.ChatAttachment], to delete it from where it was put.
     * The descriptor's [url] may name another host, a CDN in front of the server, and is not
     * where a delete goes.
     */
    data class Uploaded(val url: String, val uploadKeyHex: String, val server: String)

    class UploadFailed(message: String) : Exception(message)

    suspend fun upload(server: String, ciphertext: ByteArray, ciphertextSha256: ByteArray): Uploaded {
        val root = serverRoot(server)
        val hash = ciphertextSha256.toHexKey()
        val key = KeyPair()
        val auth = BlossomAuthorizationEvent.createUploadAuth(
            hash = hash,
            size = ciphertext.size.toLong(),
            alt = "Upload an encrypted attachment",
            signer = NostrSignerInternal(key),
            servers = listOf(root),
            expiration = nowSeconds() + AUTH_LIFETIME_SECONDS,
        )
        val response = http.put("$root/upload") {
            transferTimeout()
            header(HttpHeaders.Authorization, auth.toAuthorizationHeader())
            contentType(ContentType.Application.OctetStream)
            setBody(ciphertext)
        }
        if (!response.status.isSuccess()) throw UploadFailed("$root refused the upload: ${response.status}")

        val descriptor = runCatching { json.parseToJsonElement(response.bodyAsText()).jsonObject }.getOrNull()
            ?: throw UploadFailed("$root answered without a blob descriptor")
        val returnedHash = descriptor["sha256"]?.jsonPrimitive?.contentOrNull
        if (returnedHash?.lowercase() != hash) throw UploadFailed("$root stored a different blob: $returnedHash")
        val url = descriptor["url"]?.jsonPrimitive?.contentOrNull ?: "$root/$hash"
        requireAllowed(url)
        return Uploaded(url, key.privKey!!.toHexKey(), root)
    }

    /** Deletes the copy at [server] (BUD-02 `DELETE /<sha256>`), with the key that uploaded it. Whether the server agreed. */
    suspend fun delete(server: String, ciphertextSha256Hex: String, uploadKeyHex: String): Boolean {
        val root = serverRoot(server)
        val signer = NostrSignerInternal(KeyPair(privKey = Torrents.hexToBytes(uploadKeyHex) ?: return false))
        val auth = BlossomAuthorizationEvent.createDeleteAuth(
            hash = ciphertextSha256Hex,
            alt = "Delete an expired attachment",
            signer = signer,
            servers = listOf(root),
        )
        return runCatching {
            http.delete("$root/$ciphertextSha256Hex") { header(HttpHeaders.Authorization, auth.toAuthorizationHeader()) }.status.isSuccess()
        }.getOrDefault(false)
    }

    /** A file of up to the auto-fetch limit takes longer than a page: the request may run this long. */
    private fun HttpRequestBuilder.transferTimeout() {
        if (http.pluginOrNull(HttpTimeout) != null) timeout { requestTimeoutMillis = TRANSFER_TIMEOUT_MILLIS }
    }

    private fun serverRoot(server: String): String {
        requireAllowed(server)
        return server.trimEnd('/')
    }

    private fun requireAllowed(url: String) {
        val https = url.startsWith("https://")
        val loopback = allowLoopbackCleartext && (url.startsWith("http://127.0.0.1") || url.startsWith("http://localhost"))
        if (!https && !loopback) throw UploadFailed("not an https URL: $url")
    }

    private fun nowSeconds() = kotlin.time.Clock.System.now().epochSeconds

    private companion object {
        /** Some servers refuse a token that lives longer than a minute (quartz notes Buzz's strict mode). */
        const val AUTH_LIFETIME_SECONDS = 60L

        /** A whole transfer of a file Giza sends or fetches, at most 25 MB. */
        const val TRANSFER_TIMEOUT_MILLIS = 120_000L
        val json = Json { ignoreUnknownKeys = true }
    }
}
