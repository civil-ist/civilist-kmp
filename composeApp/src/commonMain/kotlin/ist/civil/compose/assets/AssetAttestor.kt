package ist.civil.compose.assets

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.model.AssetAttestation
import mobi.giza.compose.identity.Identity
import ist.civil.compose.nostr.LocalOnlyKinds
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.StateFlow

/** Where an asset's signature stands, worked out each time it is shown and never stored. */
enum class AttestationStatus {
    /** The newest attestation verifies and says what the asset says now. */
    Signed,

    /** It verifies, but something it signed has been edited since. */
    ChangedSinceSigned,

    /** There is no attestation. */
    NotSigned,

    /**
     * It fails to verify. Never written by this app: the database was altered from outside it,
     * and the screen says exactly that, with no repair offered.
     */
    SignatureDoesNotMatch,
}

/** Why an asset could not be signed. The asset is saved either way. */
class AssetSigningException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/**
 * Signs an asset with the active profile's key and keeps the signature on the device
 * (docs/asset-management.md, Phase 3).
 *
 * It is given a database and the active identity, and nothing that sends: no relay pool, no
 * notary, no bridge. Its constructor cannot be given one, and `asset-audit.sh` fails the build if
 * anything under `assets/` imports the network.
 */
class AssetAttestor(
    private val database: CivilistProductDatabase,
    private val activeIdentity: StateFlow<Identity?>,
    private val clock: Clock = Clock.System,
) {
    /**
     * Signs [asset] as it is now, checks the result, and stores it. A remote signer can take a while
     * or refuse, so this never runs inside a transaction. Throws [AssetSigningException] if the
     * profile cannot sign, the asset cannot be signed, or the signer's answer is not the event asked
     * for.
     */
    suspend fun sign(asset: AssetRecord): AssetAttestation {
        val identity = activeIdentity.value ?: throw AssetSigningException("No profile is open")
        if (identity.nostrPublicKey != asset.ownerPubKey) throw AssetSigningException("An asset is signed by its owner only")
        val signer = identity.signer ?: throw AssetSigningException("This profile cannot sign")
        if (!asset.canSign) throw AssetSigningException("An asset is signed once it says what it is worth")

        val content = AssetContent.of(asset)
        val tags = tagsFor(asset.id)
        val dao = database.assetDao()
        val writeToken = database.captureWriteToken(identity.nostrPublicKey)
        // Strictly after the asset's last signature, so "the newest" is never a tie. Two
        // signatures in one second -- a revaluation signed straight after the first -- would
        // otherwise share a created_at, and the older could be read as the current one.
        val previous = dao.getAttestations(identity.nostrPublicKey, asset.id).maxOfOrNull { it.signedAt.epochSeconds }
        val createdAt = maxOf(clock.now().epochSeconds, previous?.plus(1) ?: Long.MIN_VALUE)
        val expectedId = EventHasher.hashId(identity.nostrPublicKey, createdAt, KIND, tags, content)

        val event = try {
            signer.sign<Event>(createdAt, KIND, tags, content)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw AssetSigningException("The signer did not sign: ${e.message}", e)
        }
        if (event.id != expectedId || event.pubKey != identity.nostrPublicKey || !event.verify()) {
            throw AssetSigningException("The signer returned something other than the event it was asked to sign")
        }

        val attestation = AssetAttestation(
            eventId = event.id,
            assetId = asset.id,
            ownerPubKey = identity.nostrPublicKey,
            signedEventJson = event.toJson(),
            signedAt = Instant.fromEpochSeconds(createdAt),
        )
        database.withWriteTransaction(identity.nostrPublicKey, token = writeToken) {
            dao.insertAttestation(attestation)
        }
        return attestation
    }

    companion object {
        const val KIND = LocalOnlyKinds.ASSET_ATTESTATION

        /** NIP-31, so that a client shown the event says what it is rather than raw JSON. */
        const val ALT = "A private record of an asset. Not meant for relays."

        /** `d` names the asset; `-` is NIP-70's protected marker, so honest relays refuse a leak. */
        fun tagsFor(assetId: String): Array<Array<String>> =
            arrayOf(arrayOf("d", assetId), arrayOf("-"), arrayOf("alt", ALT))

        /**
         * The event [attestation] holds, if it is what it claims: it parses, its id and signature
         * verify, it is a 30450 by [owner] about [assetId], and it is the event the row is keyed by.
         */
        fun verified(attestation: AssetAttestation, owner: String, assetId: String): Event? {
            val event = runCatching { Event.fromJson(attestation.signedEventJson) }.getOrNull() ?: return null
            val ok = runCatching { event.verify() }.getOrDefault(false) &&
                event.id == attestation.eventId &&
                event.kind == KIND &&
                event.pubKey == owner &&
                event.tags.any { it.size >= 2 && it[0] == "d" && it[1] == assetId }
            return event.takeIf { ok }
        }

        /** Where [asset]'s signature stands, from its attestations. */
        fun status(asset: AssetRecord, attestations: List<AssetAttestation>): AttestationStatus {
            val newest = attestations.maxWithOrNull(compareBy<AssetAttestation> { it.signedAt }.thenBy { it.eventId })
                ?: return AttestationStatus.NotSigned
            val event = verified(newest, asset.ownerPubKey, asset.id) ?: return AttestationStatus.SignatureDoesNotMatch
            val current = runCatching { AssetContent.of(asset) }.getOrNull()
            return if (current == event.content) AttestationStatus.Signed else AttestationStatus.ChangedSinceSigned
        }
    }
}
