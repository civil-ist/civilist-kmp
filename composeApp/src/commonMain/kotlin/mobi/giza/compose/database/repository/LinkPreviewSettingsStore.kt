package mobi.giza.compose.database.repository

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.model.ChatPreferences

/**
 * An identity's link preview setting and its one-time notice. docs/link-previews.md, D7.
 *
 * No row means the defaults: previews on, notice not yet answered. So an identity that upgrades
 * generates previews from the first link it types, the same as a new one.
 */
class LinkPreviewSettingsStore(private val database: GizaDatabase) {

    fun observe(userPublicKey: HexKey): Flow<ChatPreferences> =
        database.chatPreferencesDao().observe(userPublicKey).map { it ?: ChatPreferences(userPublicKey) }

    suspend fun get(userPublicKey: HexKey): ChatPreferences =
        database.chatPreferencesDao().get(userPublicKey) ?: ChatPreferences(userPublicKey)

    suspend fun setGenerate(userPublicKey: HexKey, on: Boolean) {
        database.chatPreferencesDao().upsert(get(userPublicKey).copy(generateLinkPreviews = on))
    }

    /** The notice was answered: with *Turn off* ([turnOff]) or with *OK*. Either way it is not shown again. */
    suspend fun answerNotice(userPublicKey: HexKey, turnOff: Boolean) {
        val current = get(userPublicKey)
        database.chatPreferencesDao().upsert(
            current.copy(
                linkPreviewNoticeAnswered = true,
                generateLinkPreviews = current.generateLinkPreviews && !turnOff,
            )
        )
    }
}
