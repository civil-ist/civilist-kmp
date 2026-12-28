package ist.civil.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.database.model.ProductSetting
import ist.civil.compose.database.model.RoutineCheck
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow

/**
 * A person's goals, their grids, their ticks and their journal (docs/harada-method.md), raw.
 *
 * Every read and update is scoped by the owner's key, because one database holds every profile on
 * the device. Inserts abort on a primary-key collision, and updates predicate on `ownerPubKey`, so
 * one profile can never overwrite another's row. Reached only through `EncryptedGoalDao`, which
 * seals and opens the columns a person typed.
 */
@Dao
internal interface GoalDao {
    // Goals

    @Query("SELECT * FROM Goal WHERE ownerPubKey = :owner ORDER BY position, createdAt")
    fun observeGoals(owner: HexKey): Flow<List<Goal>>

    @Query("SELECT * FROM Goal WHERE ownerPubKey = :owner ORDER BY position, createdAt")
    suspend fun getGoals(owner: HexKey): List<Goal>

    @Query("SELECT * FROM Goal WHERE ownerPubKey = :owner AND id = :id")
    suspend fun getGoal(owner: HexKey, id: String): Goal?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertGoal(goal: Goal)

    @Query(
        """
        UPDATE Goal SET title = :title, why = :why, measure = :measure, serves = :serves,
            obstacles = :obstacles, targetDate = :targetDate, updatedAt = :at
        WHERE ownerPubKey = :owner AND id = :id
        """
    )
    suspend fun updateGoalText(
        owner: HexKey,
        id: String,
        title: String,
        why: String?,
        measure: String?,
        serves: String?,
        obstacles: String?,
        targetDate: String?,
        at: Instant,
    ): Int

    @Query("UPDATE Goal SET status = :status, achievedAt = :achievedAt, updatedAt = :at WHERE ownerPubKey = :owner AND id = :id")
    suspend fun setGoalStatus(owner: HexKey, id: String, status: GoalStatus, achievedAt: Instant?, at: Instant): Int

    @Query("UPDATE Goal SET isFocus = 0 WHERE ownerPubKey = :owner AND isFocus = 1")
    suspend fun clearFocus(owner: HexKey): Int

    @Query("UPDATE Goal SET isFocus = 1 WHERE ownerPubKey = :owner AND id = :id")
    suspend fun markFocus(owner: HexKey, id: String): Int

    @Query("UPDATE Goal SET position = :position WHERE ownerPubKey = :owner AND id = :id")
    suspend fun setGoalPosition(owner: HexKey, id: String, position: Int): Int

    @Query("DELETE FROM Goal WHERE ownerPubKey = :owner AND id = :id")
    suspend fun deleteGoal(owner: HexKey, id: String): Int

    // Pillars

    @Query("SELECT * FROM GoalPillar WHERE ownerPubKey = :owner")
    fun observePillars(owner: HexKey): Flow<List<GoalPillar>>

    @Query("SELECT * FROM GoalPillar WHERE ownerPubKey = :owner")
    suspend fun getPillars(owner: HexKey): List<GoalPillar>

    @Query("SELECT * FROM GoalPillar WHERE ownerPubKey = :owner AND goalId = :goalId ORDER BY position")
    suspend fun getPillarsOf(owner: HexKey, goalId: String): List<GoalPillar>

    @Query("SELECT * FROM GoalPillar WHERE ownerPubKey = :owner AND id = :id")
    suspend fun getPillar(owner: HexKey, id: String): GoalPillar?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPillar(pillar: GoalPillar)

    @Query("UPDATE GoalPillar SET title = :title, updatedAt = :at WHERE ownerPubKey = :owner AND id = :id")
    suspend fun updatePillarTitle(owner: HexKey, id: String, title: String, at: Instant): Int

    @Query("UPDATE GoalPillar SET position = :position, updatedAt = :at WHERE ownerPubKey = :owner AND id = :id")
    suspend fun setPillarPosition(owner: HexKey, id: String, position: Int, at: Instant): Int

    @Query("DELETE FROM GoalPillar WHERE ownerPubKey = :owner AND id = :id")
    suspend fun deletePillar(owner: HexKey, id: String): Int

    // Actions

    @Query("SELECT * FROM GoalAction WHERE ownerPubKey = :owner")
    fun observeActions(owner: HexKey): Flow<List<GoalAction>>

    @Query("SELECT * FROM GoalAction WHERE ownerPubKey = :owner")
    suspend fun getActions(owner: HexKey): List<GoalAction>

    @Query("SELECT * FROM GoalAction WHERE ownerPubKey = :owner AND pillarId = :pillarId ORDER BY position")
    suspend fun getActionsOf(owner: HexKey, pillarId: String): List<GoalAction>

    @Query("SELECT * FROM GoalAction WHERE ownerPubKey = :owner AND id = :id")
    suspend fun getAction(owner: HexKey, id: String): GoalAction?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAction(action: GoalAction)

    @Query(
        """
        UPDATE GoalAction SET title = :title, kind = :kind, dueOn = :dueOn, doneOn = :doneOn,
            weekdays = :weekdays, routineSince = :routineSince, updatedAt = :at
        WHERE ownerPubKey = :owner AND id = :id
        """
    )
    suspend fun updateAction(
        owner: HexKey,
        id: String,
        title: String,
        kind: ActionKind,
        dueOn: String?,
        doneOn: String?,
        weekdays: Int?,
        routineSince: String?,
        at: Instant,
    ): Int

    @Query("UPDATE GoalAction SET position = :position, updatedAt = :at WHERE ownerPubKey = :owner AND id = :id")
    suspend fun setActionPosition(owner: HexKey, id: String, position: Int, at: Instant): Int

    @Query("DELETE FROM GoalAction WHERE ownerPubKey = :owner AND id = :id")
    suspend fun deleteAction(owner: HexKey, id: String): Int

    // Ticks

    @Query("SELECT * FROM RoutineCheck WHERE ownerPubKey = :owner")
    fun observeChecks(owner: HexKey): Flow<List<RoutineCheck>>

    @Query("SELECT * FROM RoutineCheck WHERE ownerPubKey = :owner")
    suspend fun getChecks(owner: HexKey): List<RoutineCheck>

    @Query("SELECT COUNT(*) FROM RoutineCheck WHERE ownerPubKey = :owner AND actionId = :actionId")
    suspend fun countChecks(owner: HexKey, actionId: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCheck(check: RoutineCheck): Long

    @Query("DELETE FROM RoutineCheck WHERE ownerPubKey = :owner AND actionId = :actionId AND day = :day")
    suspend fun deleteCheck(owner: HexKey, actionId: String, day: String): Int

    @Query("DELETE FROM RoutineCheck WHERE ownerPubKey = :owner AND actionId = :actionId")
    suspend fun deleteChecksOf(owner: HexKey, actionId: String): Int

    // Journal

    @Query("SELECT * FROM JournalEntry WHERE ownerPubKey = :owner ORDER BY day DESC")
    fun observeJournal(owner: HexKey): Flow<List<JournalEntry>>

    @Query("SELECT * FROM JournalEntry WHERE ownerPubKey = :owner ORDER BY day DESC")
    suspend fun getJournal(owner: HexKey): List<JournalEntry>

    @Query("SELECT * FROM JournalEntry WHERE ownerPubKey = :owner AND day = :day")
    suspend fun getJournalEntry(owner: HexKey, day: String): JournalEntry?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertJournalEntry(entry: JournalEntry)

    @Query("DELETE FROM JournalEntry WHERE ownerPubKey = :owner AND day = :day")
    suspend fun deleteJournalEntry(owner: HexKey, day: String): Int

    @Query(
        """
        UPDATE JournalEntry SET wentWell = :wentWell, toImprove = :toImprove, tomorrow = :tomorrow, updatedAt = :at
        WHERE ownerPubKey = :owner AND id = :id
        """
    )
    suspend fun updateJournalEntry(owner: HexKey, id: String, wentWell: String?, toImprove: String?, tomorrow: String?, at: Instant): Int

    // Settings

    @Query("SELECT * FROM ProductSetting WHERE ownerPubKey = :owner AND `key` = :key")
    suspend fun getSetting(owner: HexKey, key: String): ProductSetting?

    @Query("SELECT * FROM ProductSetting WHERE ownerPubKey = :owner AND `key` = :key")
    fun observeSetting(owner: HexKey, key: String): Flow<ProductSetting?>

    /** Replaces only the owner's own row: the owner is part of the primary key. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putSetting(setting: ProductSetting)

    // Forgetting a profile, children first so no cascade is relied on.

    @Query("DELETE FROM RoutineCheck WHERE LOWER(ownerPubKey) = LOWER(:owner)")
    suspend fun deleteAllChecks(owner: HexKey): Int

    @Query("DELETE FROM GoalAction WHERE LOWER(ownerPubKey) = LOWER(:owner)")
    suspend fun deleteAllActions(owner: HexKey): Int

    @Query("DELETE FROM GoalPillar WHERE LOWER(ownerPubKey) = LOWER(:owner)")
    suspend fun deleteAllPillars(owner: HexKey): Int

    @Query("DELETE FROM Goal WHERE LOWER(ownerPubKey) = LOWER(:owner)")
    suspend fun deleteAllGoals(owner: HexKey): Int

    @Query("DELETE FROM JournalEntry WHERE LOWER(ownerPubKey) = LOWER(:owner)")
    suspend fun deleteAllJournal(owner: HexKey): Int

    @Query("DELETE FROM ProductSetting WHERE LOWER(ownerPubKey) = LOWER(:owner)")
    suspend fun deleteAllSettings(owner: HexKey): Int
}
