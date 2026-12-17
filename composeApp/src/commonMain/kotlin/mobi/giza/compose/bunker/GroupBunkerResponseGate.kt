package mobi.giza.compose.bunker

import co.touchlab.kermit.Logger
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.relay.client.INostrClient
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip46RemoteSigner.NostrConnectEvent
import com.vitorpamplona.quartz.nip57Zaps.PrivateZapEvent
import com.vitorpamplona.quartz.nip57Zaps.ZapRequestEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import mobi.giza.compose.exceptions.SigningRejectedException

internal data class GroupBunkerResponseCorrelation(
    val requestId: String,
    val clientPubKey: HexKey,
    val authorizationGeneration: Long,
)

/** Exact RPC -> encrypted response admission, with lifecycle waits for revoke/stop. */
internal class GroupBunkerResponseGate(
    val transportPublicKey: HexKey,
    private val currentGeneration: (HexKey) -> Long?,
    private val onDenied: () -> Unit = {},
    private val maxPendingResponses: Int = 64,
) {
    private data class RequestKey(val requestId: String, val client: HexKey)
    private sealed interface Admission {
        data class Unsigned(val client: HexKey?) : Admission
        data class Deny(val client: HexKey) : Admission
        data class Signed(val client: HexKey, val generation: Long) : Admission
    }
    private data class State(
        val released: Map<RequestKey, Long> = emptyMap(),
        val admissions: Map<String, Admission> = emptyMap(),
        val activePublications: Int = 0,
        val revoking: Boolean = false,
        val closed: Boolean = false,
    )

    private val state = MutableStateFlow(State())

    fun authorizeReturn(correlation: GroupBunkerResponseCorrelation) {
        val client = correlation.clientPubKey.lowercase()
        if (currentGeneration(client) != correlation.authorizationGeneration) {
            throw SigningRejectedException("The requester's authorization generation changed before signed response release")
        }
        val key = RequestKey(correlation.requestId, client)
        state.update { current ->
            if (current.closed || current.revoking || current.released.containsKey(key)) {
                throw SigningRejectedException("Signed response authorization was closed, revoked, or already used")
            }
            current.copy(released = current.released + (key to correlation.authorizationGeneration))
        }
    }

    /** Called by the transport signer after the response event ID exists. */
    suspend fun onResponseSigned(
        eventId: String,
        correlation: GroupBunkerResponseCorrelation?,
        completeRequest: suspend (GroupBunkerResponseCorrelation) -> Unit,
    ) {
        state.update { current ->
            if (correlation == null) {
                return@update current.copy(admissions = current.admissions + (eventId to Admission.Unsigned(null)))
            }
            val client = correlation.clientPubKey.lowercase()
            val key = RequestKey(correlation.requestId, client)
            val generation = current.released[key]
            val admission = if (generation == null) {
                Admission.Deny(client)
            } else {
                Admission.Signed(client, generation)
            }
            val withoutRelease = current.copy(released = current.released - key)
            if (current.closed || current.admissions.size >= maxPendingResponses) {
                withoutRelease
            } else {
                withoutRelease.copy(admissions = current.admissions + (eventId to admission))
            }
        }
        if (correlation != null) completeRequest(correlation)
    }

    suspend fun revoke() {
        state.update { it.copy(revoking = true) }
        try {
            state.first { it.activePublications == 0 }
        } finally {
            state.update { it.copy(revoking = false) }
        }
    }

    suspend fun close() {
        state.update { it.copy(closed = true, revoking = true) }
        state.first { it.activePublications == 0 }
        state.update { State(closed = true) }
    }

    fun publish(eventId: String, clientPubKey: HexKey, publish: () -> Unit): Boolean {
        val client = clientPubKey.lowercase()
        var admission: Admission? = null
        state.update { current ->
            val candidate = current.admissions[eventId]
            if (current.closed || current.revoking || candidate == null) {
                current.copy(admissions = current.admissions - eventId)
            } else {
                admission = candidate
                current.copy(
                    admissions = current.admissions - eventId,
                    activePublications = current.activePublications + 1,
                )
            }
        }
        val allowed = when (val current = admission) {
            is Admission.Unsigned -> current.client == null || current.client == client
            is Admission.Signed -> current.client == client && currentGeneration(client) == current.generation
            is Admission.Deny, null -> false
        }
        try {
            if (allowed) publish()
        } finally {
            if (admission != null) state.update { it.copy(activePublications = it.activePublications - 1) }
        }
        if (!allowed) onDenied()
        return allowed
    }
}

/** Captures the exact response event ID while preserving the transport signer's other operations. */
internal class GroupBunkerTransportSigner(
    private val delegate: com.vitorpamplona.quartz.nip01Core.signers.NostrSigner,
    private val gate: GroupBunkerResponseGate,
    private val responseCorrelation: suspend () -> GroupBunkerResponseCorrelation?,
    private val completeCorrelation: suspend (GroupBunkerResponseCorrelation) -> Unit,
) : com.vitorpamplona.quartz.nip01Core.signers.NostrSigner(delegate.pubKey) {
    override fun isWriteable(): Boolean = delegate.isWriteable()

    override fun hasForegroundSupport(): Boolean = delegate.hasForegroundSupport()

    override suspend fun <T : Event> sign(
        createdAt: Long,
        kind: Int,
        tags: Array<Array<String>>,
        content: String,
    ): T {
        val signed = delegate.sign<T>(createdAt, kind, tags, content)
        gate.onResponseSigned(signed.id, responseCorrelation(), completeCorrelation)
        return signed
    }

    override suspend fun nip04Encrypt(plaintext: String, toPublicKey: HexKey): String =
        delegate.nip04Encrypt(plaintext, toPublicKey)

    override suspend fun nip04Decrypt(ciphertext: String, fromPublicKey: HexKey): String =
        delegate.nip04Decrypt(ciphertext, fromPublicKey)

    override suspend fun nip44Encrypt(plaintext: String, toPublicKey: HexKey): String =
        delegate.nip44Encrypt(plaintext, toPublicKey)

    override suspend fun nip44Decrypt(ciphertext: String, fromPublicKey: HexKey): String =
        delegate.nip44Decrypt(ciphertext, fromPublicKey)

    override suspend fun decryptZapEvent(event: ZapRequestEvent): PrivateZapEvent = delegate.decryptZapEvent(event)

    override suspend fun deriveKey(nonce: HexKey): HexKey = delegate.deriveKey(nonce)

    override suspend fun signPsbt(psbtHex: String): String = delegate.signPsbt(psbtHex)
}

/** Applies the response gate only to this manager's NIP-46 envelopes; other client traffic delegates. */
internal class GroupBunkerResponseClient(
    private val delegate: INostrClient,
    private val gateFor: (transportPublicKey: HexKey) -> GroupBunkerResponseGate?,
) : INostrClient by delegate {
    private val logger = Logger.withTag("GroupBunkerResponseClient")

    override fun publish(event: Event, relayList: Set<NormalizedRelayUrl>) {
        if (event !is NostrConnectEvent) {
            delegate.publish(event, relayList)
            return
        }
        val client = event.tags.firstOrNull { it.size >= 2 && it[0] == "p" }?.get(1)
        val gate = gateFor(event.pubKey)
        if (client == null || gate == null || !gate.publish(event.id, client) { delegate.publish(event, relayList) }) {
            logger.w("Dropped an unadmitted or revoked group bunker response")
        }
    }
}
