package ist.civil.compose.managers

import com.vitorpamplona.quartz.nip01Core.core.Event
import ist.civil.compose.database.CivilistDatabase
import ist.civil.compose.database.model.DkgSession
import ist.civil.compose.database.model.types.KeyOrigin
import ist.civil.compose.database.model.types.StoredSecretState
import ist.civil.compose.nostr.storedsecret.StoredSecretEvents
import ist.civil.compose.nostr.storedsecret.StoredSecretStatement

/**
 * What a signer checks before putting its share behind anything about a stored secret
 * (docs/group-stored-secrets.md, D7 and D8), run in `FrostSigningManager.acceptProposal`
 * beside the other refusals and again on approval.
 *
 * Two questions:
 * - **A record or a retirement, signed by the room's key.** Does it name a secret this device
 *   holds, in this key's own room, and the very deal this device opened? A record for a deal
 *   that failed, one that names another deal's hash, or one about a secret another group holds
 *   is declined. Admins of two groups overlap, so the same signers could otherwise put one
 *   room's key behind retiring the other room's secret.
 * - **Anything signed by a stored key.** Only an nsec, only once the group holds it, and only a
 *   profile or a post, which every signer can be shown before signing (D8). The refusals every
 *   signature passes -- a wallet's kinds first -- run before this one, as for any key.
 */
object StoredSecretRefusal {
    /** The kinds a stored nsec signs: what a signer can be shown before signing (D8). */
    val SIGNABLE_KINDS: Set<Int> = ist.civil.compose.nostr.GroupEventProposal.ACCEPTED_KINDS

    suspend fun of(database: CivilistDatabase, key: DkgSession, events: List<Event>, chatRoomId: String? = null): String? {
        if (key.origin == KeyOrigin.DEALT) return storedKeyRefusal(database, key, events, chatRoomId)
        events.forEach { event ->
            when (event.kind) {
                StoredSecretEvents.RECORD -> recordRefusal(database, key, event, chatRoomId)?.let { return it }
                StoredSecretEvents.RETIRE -> retireRefusal(database, key, event, chatRoomId)?.let { return it }
            }
        }
        return null
    }

    /** Whether a stored key may sign [events] at all, before anybody is asked. */
    private suspend fun storedKeyRefusal(database: CivilistDatabase, key: DkgSession, events: List<Event>, chatRoomId: String?): String? {
        val secret = database.storedSecretDao().getById(key.id) ?: return "A stored key this device has no record of"
        return when {
            secret.chatRoomId != key.chatRoomId || (chatRoomId != null && (secret.chatRoomId != chatRoomId || key.chatRoomId != chatRoomId)) ->
                "A stored key belonging to another group"
            secret.type != ist.civil.compose.nostr.storedsecret.StoredSecretType.NSEC -> "A stored secret doesn't sign"
            secret.state != StoredSecretState.HELD -> "This key is still being stored"
            events.any { it.kind !in SIGNABLE_KINDS } -> "A stored key signs a profile or a post, and nothing else"
            events.any { it.pubKey != secret.npub } -> "An event that isn't authored by the stored key"
            else -> null
        }
    }

    private suspend fun recordRefusal(database: CivilistDatabase, key: DkgSession, event: Event, chatRoomId: String?): String? {
        val statement = StoredSecretStatement.decode(event.content) ?: return "A record that can't be read"
        val secret = database.storedSecretDao().getById(statement.secret) ?: return "A record for a secret this device doesn't hold"
        return when {
            !FrostSigningManager.isRoomCeremonyKey(database, secret.chatRoomId, key) || (chatRoomId != null && secret.chatRoomId != chatRoomId) ->
                "A record for a secret another group holds"
            statement.deal != secret.dealHash -> "A record for another deal than the one this device checked"
            secret.state == StoredSecretState.FAILED -> "A record for a secret that couldn't be stored"
            secret.state == StoredSecretState.RETIRED -> "A record for a secret the group no longer holds"
            else -> null
        }
    }

    private suspend fun retireRefusal(database: CivilistDatabase, key: DkgSession, event: Event, chatRoomId: String?): String? {
        val statement = StoredSecretStatement.decode(event.content) ?: return "A retirement that can't be read"
        val secret = database.storedSecretDao().getById(statement.secret) ?: return "A retirement for a secret this device doesn't hold"
        return when {
            !FrostSigningManager.isRoomCeremonyKey(database, secret.chatRoomId, key) || (chatRoomId != null && secret.chatRoomId != chatRoomId) ->
                "A retirement for a secret another group holds"
            secret.state != StoredSecretState.HELD -> "A retirement for a secret the group doesn't hold"
            else -> null
        }
    }
}
