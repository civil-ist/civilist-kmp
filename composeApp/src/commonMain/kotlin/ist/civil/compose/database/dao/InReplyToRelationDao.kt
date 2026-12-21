package ist.civil.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.Query
import androidx.room3.Upsert

@Dao
interface InReplyToRelationDao {
    @Query("SELECT * FROM InReplyToRelation WHERE replyingNostrEventId = :replyingNostrEventId")
    suspend fun getRepostByReplyingNostrEventId(replyingNostrEventId: String): ist.civil.compose.database.model.InReplyToRelation?

    @Query("SELECT * FROM InReplyToRelation WHERE inReplyToNostrEventId = :inReplyToNostrEventId")
    suspend fun getRepostByInReplyToNostrEventId(inReplyToNostrEventId: String): ist.civil.compose.database.model.InReplyToRelation?

    @Insert
    suspend fun insert(inReplyToRelation: ist.civil.compose.database.model.InReplyToRelation)

    @Upsert
    suspend fun upsert(inReplyToRelation: ist.civil.compose.database.model.InReplyToRelation)
}