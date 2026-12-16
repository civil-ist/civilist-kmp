package mobi.giza.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import kotlinx.coroutines.flow.Flow
import mobi.giza.compose.database.model.StoredSecret
import mobi.giza.compose.database.model.StoredSecretHolder
import mobi.giza.compose.database.model.StoredSecretRecovery
import mobi.giza.compose.database.model.StoredSecretRecoveryAnswer

/** The secrets stored with a group, as this device holds them (docs/group-stored-secrets.md). */
@Dao
interface StoredSecretDao {
    @Upsert
    suspend fun upsert(secret: StoredSecret)

    @Query("SELECT * FROM StoredSecret WHERE id = :id")
    suspend fun getById(id: String): StoredSecret?

    @Query("SELECT * FROM StoredSecret WHERE id = :id")
    fun observeById(id: String): Flow<StoredSecret?>

    @Query("SELECT * FROM StoredSecret WHERE chatRoomId = :chatRoomId ORDER BY createdAt DESC")
    suspend fun getForChatRoom(chatRoomId: String): List<StoredSecret>

    @Query("SELECT * FROM StoredSecret WHERE chatRoomId = :chatRoomId ORDER BY createdAt DESC")
    fun observeForChatRoom(chatRoomId: String): Flow<List<StoredSecret>>

    /** Every secret on this device for [userPublicKey], for the resume sweep. */
    @Query("SELECT * FROM StoredSecret WHERE userPublicKey = :userPublicKey ORDER BY createdAt ASC")
    suspend fun getForUser(userPublicKey: String): List<StoredSecret>

    @Upsert
    suspend fun upsertHolders(holders: List<StoredSecretHolder>)

    @Query("SELECT * FROM StoredSecretHolder WHERE secretId = :secretId ORDER BY participantId ASC")
    suspend fun getHolders(secretId: String): List<StoredSecretHolder>

    @Query("SELECT * FROM StoredSecretHolder WHERE secretId = :secretId ORDER BY participantId ASC")
    fun observeHolders(secretId: String): Flow<List<StoredSecretHolder>>

    @Upsert
    suspend fun upsert(recovery: StoredSecretRecovery)

    @Query("SELECT * FROM StoredSecretRecovery WHERE id = :id")
    suspend fun getRecovery(id: String): StoredSecretRecovery?

    @Query("SELECT * FROM StoredSecretRecovery WHERE secretId = :secretId ORDER BY createdAt DESC")
    suspend fun getRecoveries(secretId: String): List<StoredSecretRecovery>

    @Query("SELECT * FROM StoredSecretRecovery WHERE secretId = :secretId ORDER BY createdAt DESC")
    fun observeRecoveries(secretId: String): Flow<List<StoredSecretRecovery>>

    @Upsert
    suspend fun upsert(answer: StoredSecretRecoveryAnswer)

    @Query("SELECT * FROM StoredSecretRecoveryAnswer WHERE requestId = :requestId ORDER BY answeredAt ASC")
    suspend fun getAnswers(requestId: String): List<StoredSecretRecoveryAnswer>

    @Query(
        "SELECT a.* FROM StoredSecretRecoveryAnswer a JOIN StoredSecretRecovery r ON a.requestId = r.id " +
            "WHERE r.secretId = :secretId ORDER BY a.answeredAt ASC"
    )
    fun observeAnswersForSecret(secretId: String): Flow<List<StoredSecretRecoveryAnswer>>

    @Query(
        "UPDATE StoredSecret SET walScrubPending = 0 " +
            "WHERE id = :id AND walScrubPending = 1 AND walScrubGeneration = :expectedGeneration"
    )
    suspend fun clearWalScrubPendingIfGeneration(id: String, expectedGeneration: Long): Int

    @Query(
        "UPDATE StoredSecretRecovery SET walScrubPending = 0 " +
            "WHERE id = :id AND walScrubPending = 1 AND walScrubGeneration = :expectedGeneration"
    )
    suspend fun clearRecoveryWalScrubPendingIfGeneration(id: String, expectedGeneration: Long): Int

    @Query(
        "UPDATE StoredSecretRecovery SET walScrubGeneration = walScrubGeneration + 1 " +
            "WHERE id = :id AND walScrubPending = 1"
    )
    suspend fun bumpPendingRecoveryWalScrubGeneration(id: String): Int
}
