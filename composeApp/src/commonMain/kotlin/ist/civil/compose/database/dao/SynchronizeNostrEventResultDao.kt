package ist.civil.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Upsert

@Dao
interface SynchronizeNostrEventResultDao {
    @Upsert
    suspend fun upsert(synchronizeNostrEventResult: ist.civil.compose.database.model.SynchronizeNostrEventResult)
}