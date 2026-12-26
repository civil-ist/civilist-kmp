package ist.civil.compose.assets

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.verify
import kotlin.time.Instant

/**
 * Checks a signed asset record a person was handed, or is about to hand on
 * (docs/asset-management.md, Phase 8). Nothing here reaches a relay: the record came by hand and
 * is checked by arithmetic.
 *
 * What a valid result proves is what the plan's headline says: the holder of [Valid.pubKey]'s key
 * signed this statement. Not that they own the thing, and not when -- [Valid.signedAt] is a number
 * the signer chose.
 */
object AttestationVerifier {
    sealed interface Result {
        /** Not an event at all. */
        data object Unreadable : Result

        /** An event, but not an asset record: another kind, or content that is not one. */
        data object NotAnAttestation : Result

        /** An asset record whose id or signature does not check: it was changed after signing. */
        data object SignatureInvalid : Result

        data class Valid(
            val pubKey: String,
            val signedAt: Instant,
            val name: String,
            val quantity: Int,
            val estimate: Money?,
            val estimatedOn: String,
            val serialNumber: String?,
            val description: String?,
        ) : Result
    }

    fun check(json: String): Result {
        val event = runCatching { Event.fromJson(json.trim()) }.getOrNull() ?: return Result.Unreadable
        if (event.kind != AssetAttestor.KIND) return Result.NotAnAttestation
        val body = AssetContent.read(event.content) ?: return Result.NotAnAttestation
        if (!runCatching { event.verify() }.getOrDefault(false)) return Result.SignatureInvalid
        return Result.Valid(
            pubKey = event.pubKey,
            signedAt = Instant.fromEpochSeconds(event.createdAt),
            name = body.name,
            quantity = body.quantity,
            estimate = Money.fromCanonical(body.estimate.amount, body.estimate.currency),
            estimatedOn = body.estimate.on,
            serialNumber = body.serialNumber,
            description = body.description,
        )
    }
}
