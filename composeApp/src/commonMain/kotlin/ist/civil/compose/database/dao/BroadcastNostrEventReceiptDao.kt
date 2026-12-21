package ist.civil.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface BroadcastNostrEventReceiptDao {
    @Query("SELECT * FROM BroadcastNostrEventReceipt")
    suspend fun  getAllBroadcastNostrEventReceipts(): List<ist.civil.compose.database.model.BroadcastNostrEventReceipt>

    @Query("SELECT * FROM BroadcastNostrEventReceipt WHERE id = :id")
    fun getBroadcastNostrEventReceiptById(id: Long): Flow<ist.civil.compose.database.model.BroadcastNostrEventReceipt?>

    @Query("SELECT * FROM BroadcastNostrEventReceipt WHERE nostrEventId = :nostrEventId")
    fun getBroadcastNostrEventReceiptByNostrEventId(nostrEventId: String): Flow<ist.civil.compose.database.model.BroadcastNostrEventReceipt?>

    @Query(
        "SELECT * FROM BroadcastNostrEventReceipt " +
            "WHERE nostrEventId = :nostrEventId AND relayURL = :relayURL AND isAccepted = 1 " +
            "ORDER BY id ASC LIMIT 1"
    )
    suspend fun getAcceptedReceiptByEventAndRelay(
        nostrEventId: String,
        relayURL: String,
    ): ist.civil.compose.database.model.BroadcastNostrEventReceipt?

    @Query(
        "SELECT EXISTS(SELECT 1 FROM BroadcastNostrEventReceipt " +
            "WHERE nostrEventId = :nostrEventId AND isAccepted = 1)"
    )
    suspend fun hasAcceptedReceiptForEvent(nostrEventId: String): Boolean

    @Upsert
    suspend fun upsert(broadcastNostrEventReceipt: ist.civil.compose.database.model.BroadcastNostrEventReceipt): Long
}