package mobi.giza.compose.managers

import com.vitorpamplona.quartz.nip01Core.core.Event
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.model.DkgSession
import mobi.giza.compose.database.model.types.KeyOrigin
import mobi.giza.compose.database.model.types.StoredSecretState
import mobi.giza.compose.nostr.storedsecret.StoredSecretEvents
import mobi.giza.compose.nostr.storedsecret.StoredSecretStatement

/**
 * What a signer checks before putting its share behind anything about a stored secret
 * (docs/group-stored-secrets.md, D7 and D8), run in `FrostSigningManager.acceptProposal`
 * beside the other refusals and again on approval.
 *
 * Two questions:
 * - **A record or a retirement, signed by the room's key.** Does it name a secret this device
 *   holds, and the very deal this device opened? A record for a deal that failed, or one that
 *   names another deal's hash, is declined.
 * - **Anything signed by a stored key** (Phase 7).
 */
object StoredSecretRefusal {
    suspend fun of(database: GizaDatabase, key: DkgSession, events: List<Event>): String? {
        if (key.origin == KeyOrigin.DEALT) return null
        events.forEach { event ->
            when (event.kind) {
                StoredSecretEvents.RECORD -> recordRefusal(database, event)?.let { return it }
                StoredSecretEvents.RETIRE -> retireRefusal(database, event)?.let { return it }
            }
        }
        return null
    }

    private suspend fun recordRefusal(database: GizaDatabase, event: Event): String? {
        val statement = StoredSecretStatement.decode(event.content) ?: return "A record that can't be read"
        val secret = database.storedSecretDao().getById(statement.secret) ?: return "A record for a secret this device doesn't hold"
        return when {
            statement.deal != secret.dealHash -> "A record for another deal than the one this device checked"
            secret.state == StoredSecretState.FAILED -> "A record for a secret that couldn't be stored"
            secret.state == StoredSecretState.RETIRED -> "A record for a secret the group no longer holds"
            else -> null
        }
    }

    private suspend fun retireRefusal(database: GizaDatabase, event: Event): String? {
        val statement = StoredSecretStatement.decode(event.content) ?: return "A retirement that can't be read"
        val secret = database.storedSecretDao().getById(statement.secret) ?: return "A retirement for a secret this device doesn't hold"
        return if (secret.state != StoredSecretState.HELD) "A retirement for a secret the group doesn't hold" else null
    }
}
