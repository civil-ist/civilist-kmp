package ist.civil.compose.nostr

import com.vitorpamplona.quartz.nip01Core.core.Kind
import mobi.giza.compose.exceptions.LocalOnlyEventException
import mobi.giza.compose.extension.HostKind

/**
 * Kinds civil.ist signs and never sends: not to a relay, not in a gift wrap, not in a Marmot
 * message, not to a group to sign. docs/asset-management.md, *Why the signed event must never be
 * broadcast*.
 *
 * civil.ist declares them to the library as [HOST_KINDS], `localOnly`, and the library's send paths
 * refuse them (giza-kmp's `mobi.giza.compose.extension.LocalOnlyKinds`): where an EVENT frame is
 * built, where the relay pool publishes a row, where a gift wrap's or a Marmot message's payload is
 * made, and where a group signing proposal is opened. [refuse] is the same check for civil.ist's own
 * code, which keeps working whether or not the library's extensions are installed.
 *
 * The number is spelled here and nowhere else in civil.ist's code: `AssetPremiseJvmTest` and
 * `docs/scripts/asset-audit.sh` both fail on it anywhere else.
 */
object LocalOnlyKinds {
    /** A person's signed statement of an asset they own and what it is worth. */
    const val ASSET_ATTESTATION: Kind = 30450

    val ALL: Set<Kind> = setOf(ASSET_ATTESTATION)

    /** What civil.ist hands the library's runtime: each kind here, local-only. */
    val HOST_KINDS: List<HostKind> = ALL.map { HostKind(it, localOnly = true) }

    fun isLocalOnly(kind: Kind): Boolean = kind in ALL

    /** Throws [LocalOnlyEventException] if [kind] must not leave the device by [path]. */
    fun refuse(kind: Kind, path: String) {
        if (isLocalOnly(kind)) throw LocalOnlyEventException(kind, path)
    }
}
