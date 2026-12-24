package ist.civil.compose.assets

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import com.vitorpamplona.quartz.nip01Core.signers.NostrSigner
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nip57Zaps.PrivateZapEvent
import com.vitorpamplona.quartz.nip57Zaps.ZapRequestEvent
import fr.acinq.bitcoin.Crypto
import ist.civil.compose.nostr.RetiredKinds
import ist.civil.compose.nostr.confederation.ConfederationKinds
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Phase 0 of docs/asset-management.md: the facts the plan rests on, checked against the real
 * libraries before anything is built over them.
 */
class AssetPremiseJvmTest {
    private val kind = 30450

    private fun keyPair(seed: String) = KeyPair(privKey = Crypto.sha256("asset-premise/$seed".encodeToByteArray()))

    private fun tags(assetId: String) = arrayOf(arrayOf("d", assetId), arrayOf("-"))

    @Test
    fun `check 1 - kind 30450 is free here`() {
        val retired = RetiredKinds.WALLET + RetiredKinds.GROUP_LIGHTNING
        assertFalse(kind in retired, "kind $kind is retired")
        val confederation = listOf(
            ConfederationKinds.PROPOSAL, ConfederationKinds.ACCEPTANCE, ConfederationKinds.REJECTION,
            ConfederationKinds.WITHDRAWAL, ConfederationKinds.CHARTER, ConfederationKinds.CHANGE,
            ConfederationKinds.ENDORSEMENT, ConfederationKinds.OBJECTION, ConfederationKinds.VOUCHER,
        )
        assertFalse(kind in confederation, "kind $kind is a confederation kind")

        // No code in the app spells it. The one file allowed to is the one that names it
        // local-only (Phase 3); everything else uses that name. A comment may mention it.
        val root = File("src/commonMain/kotlin")
        assertTrue(root.isDirectory, "run from composeApp: ${root.absolutePath}")
        val code = { f: File ->
            f.readLines().filterNot { line ->
                val t = line.trimStart()
                t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
            }.joinToString("\n")
        }
        val spelled = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.name != "LocalOnlyKinds.kt" }
            .filter { Regex("""\b$kind\b""").containsMatchIn(code(it)) }
            .map { it.path }
            .toList()
        assertEquals(emptyList(), spelled, "kind $kind is spelled outside LocalOnlyKinds.kt")
    }

    @Test
    fun `check 2 - a protected addressable event signs and verifies with a local key`(): Unit = runBlocking {
        val signer = NostrSignerInternal(keyPair("local"))
        val event = signer.sign<Event>(1_797_811_200L, kind, tags("a".repeat(64)), """{"v":1}""")
        assertTrue(event.verify())
        assertEquals(kind, event.kind)
        assertEquals(listOf("-"), event.tags[1].toList())
    }

    /** Stands in for a NIP-46 signer: it signs what it is given, and records what it saw. */
    private class RecordingRemoteSigner(private val delegate: NostrSignerInternal) : NostrSigner(delegate.pubKey) {
        val seen = mutableListOf<String>()
        override fun isWriteable(): Boolean = true
        override suspend fun <T : Event> sign(createdAt: Long, kind: Int, tags: Array<Array<String>>, content: String): T {
            seen += content
            return delegate.sign(createdAt, kind, tags, content)
        }
        override suspend fun nip04Encrypt(plaintext: String, toPublicKey: HexKey) = delegate.nip04Encrypt(plaintext, toPublicKey)
        override suspend fun nip04Decrypt(ciphertext: String, fromPublicKey: HexKey) = delegate.nip04Decrypt(ciphertext, fromPublicKey)
        override suspend fun nip44Encrypt(plaintext: String, toPublicKey: HexKey) = delegate.nip44Encrypt(plaintext, toPublicKey)
        override suspend fun nip44Decrypt(ciphertext: String, fromPublicKey: HexKey) = delegate.nip44Decrypt(ciphertext, fromPublicKey)
        override suspend fun decryptZapEvent(event: ZapRequestEvent): PrivateZapEvent = delegate.decryptZapEvent(event)
        override suspend fun deriveKey(nonce: HexKey): HexKey = throw UnsupportedOperationException()
        override suspend fun signPsbt(psbtHex: String): String = throw UnsupportedOperationException()
        override fun hasForegroundSupport(): Boolean = true
    }

    @Test
    fun `check 3 - a remote signer returns the id computed before the request`(): Unit = runBlocking {
        val local = NostrSignerInternal(keyPair("remote"))
        val remote = RecordingRemoteSigner(local)
        val content = """{"v":1,"name":"Bakkie"}"""
        val expected = EventHasher.hashId(remote.pubKey, 1_797_811_200L, kind, tags("b".repeat(64)), content)
        val event = remote.sign<Event>(1_797_811_200L, kind, tags("b".repeat(64)), content)
        assertEquals(expected, event.id)
        assertTrue(event.verify())
        // The signer sees everything about the asset: the disclosure on the sign sheet (D5).
        assertEquals(listOf(content), remote.seen)
    }

    @Serializable
    private data class Field(val name: String, val value: String)

    @Serializable
    private data class Purchase(val amount: String? = null, val currency: String? = null, val on: String? = null, val from: String? = null)

    @Serializable
    private data class Content(
        val v: Int,
        val name: String,
        val description: String? = null,
        val fields: List<Field>? = null,
        val quantity: Int,
        val purchase: Purchase? = null,
    )

    private val json = Json { explicitNulls = false; encodeDefaults = true; prettyPrint = false }

    @Test
    fun `check 4 - a fixed field order gives the same bytes every time, and an absent field is absent`() {
        val content = Content(
            v = 1,
            name = "Ōkuma table",
            description = null,
            fields = listOf(Field("Zeta", "1"), Field("Alpha", "2")),
            quantity = 1,
            purchase = Purchase(on = "2014-03-08"),
        )
        val first = json.encodeToString(Content.serializer(), content)
        val second = json.encodeToString(Content.serializer(), content)
        val roundTrip = json.encodeToString(Content.serializer(), json.decodeFromString(Content.serializer(), first))
        assertEquals(first, second)
        assertEquals(first, roundTrip)
        assertEquals(
            """{"v":1,"name":"Ōkuma table","fields":[{"name":"Zeta","value":"1"},{"name":"Alpha","value":"2"}],"quantity":1,"purchase":{"on":"2014-03-08"}}""",
            first,
        )
        // Non-ASCII stays as UTF-8, not \u escapes, so the bytes hashed are the bytes shown.
        assertTrue("Ōkuma" in first)
    }
}
