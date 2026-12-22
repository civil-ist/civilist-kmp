package mobi.giza.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlinx.coroutines.flow.Flow
import mobi.giza.compose.database.model.ChatPreferences

@Dao
interface ChatPreferencesDao {
    @Query("SELECT * FROM ChatPreferences WHERE userPublicKey = :userPublicKey")
    fun observe(userPublicKey: HexKey): Flow<ChatPreferences?>

    @Query("SELECT * FROM ChatPreferences WHERE userPublicKey = :userPublicKey")
    suspend fun get(userPublicKey: HexKey): ChatPreferences?

    @Upsert
    suspend fun upsert(preferences: ChatPreferences)
}
