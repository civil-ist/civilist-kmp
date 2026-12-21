package ist.civil.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert

@Dao
interface ChatMessageBroadcastNostrEventReceiptRelationDao {
    @Query(
        "SELECT * FROM ChatMessageBroadcastNostrEventReceiptRelation " +
            "WHERE chatMessageId = :chatMessageId AND broadcastNostrEventReceiptId = :broadcastNostrEventReceiptId " +
            "LIMIT 1"
    )
    suspend fun getByChatMessageAndReceipt(
        chatMessageId: Long,
        broadcastNostrEventReceiptId: Long,
    ): ist.civil.compose.database.model.ChatMessageBroadcastNostrEventReceiptRelation?

    @Upsert
    suspend fun upsert(chatMessageBroadcastNostrEventReceiptRelation: ist.civil.compose.database.model.ChatMessageBroadcastNostrEventReceiptRelation)
}