package ist.civil.compose.database.repository

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import ist.civil.compose.database.CivilistDatabase
import ist.civil.compose.database.model.ChatPreferences

/**
 * An identity's link preview setting and its one-time notice. docs/link-previews.md, D7.
 *
 * No row means the defaults: previews on, notice not yet answered. So an identity that upgrades
 * generates previews from the first link it types, the same as a new one.
 */
class LinkPreviewSettingsStore(private val database: CivilistDatabase) {

    fun observe(userPublicKey: HexKey): Flow<ChatPreferences> =
        database.chatPreferencesDao().observe(userPublicKey).map { it ?: ChatPreferences(userPublicKey) }

    suspend fun get(userPublicKey: HexKey): ChatPreferences =
        database.chatPreferencesDao().get(userPublicKey) ?: ChatPreferences(userPublicKey)

    suspend fun setGenerate(userPublicKey: HexKey, on: Boolean) {
        withContext(NonCancellable) {
            database.chatPreferencesDao().setGenerate(userPublicKey, on)
        }
    }

    /** The notice was answered: with *Turn off* ([turnOff]) or with *OK*. Either way it is not shown again. */
    suspend fun answerNotice(userPublicKey: HexKey, turnOff: Boolean) {
        withContext(NonCancellable) {
            database.chatPreferencesDao().answerNotice(userPublicKey, turnOff)
        }
    }
}
