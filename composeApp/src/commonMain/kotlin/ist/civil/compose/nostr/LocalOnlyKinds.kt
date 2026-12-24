package ist.civil.compose.nostr

import com.vitorpamplona.quartz.nip01Core.core.Kind
import ist.civil.compose.exceptions.LocalOnlyEventException

/**
 * Kinds this app signs and never sends: not to a relay, not in a gift wrap, not in a Marmot
 * message, not to a group to sign. docs/asset-management.md, *Why the signed event must never be
 * broadcast*.
 *
 * This is one of four things that keep an asset attestation on the device, and the only one in
 * the send paths themselves: [refuse] is called where an EVENT frame is built, where the relay
 * pool publishes a row, where a gift wrap's or a Marmot message's payload is made, and where a
 * group signing proposal is opened. Each refuses out loud, so a path that should never have been
 * reached is a crash in a test rather than a leak in a release.
 *
 * The number is spelled here and nowhere else in the app's code: `AssetPremiseJvmTest` and
 * `docs/scripts/asset-audit.sh` both fail on it anywhere else.
 */
object LocalOnlyKinds {
    /** A person's signed statement of an asset they own and what it is worth. */
    const val ASSET_ATTESTATION: Kind = 30450

    val ALL: Set<Kind> = setOf(ASSET_ATTESTATION)

    fun isLocalOnly(kind: Kind): Boolean = kind in ALL

    /** Throws [LocalOnlyEventException] if [kind] must not leave the device by [path]. */
    fun refuse(kind: Kind, path: String) {
        if (isLocalOnly(kind)) throw LocalOnlyEventException(kind, path)
    }
}
