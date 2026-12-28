package ist.civil.compose.database.model

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlin.time.Clock
import kotlin.time.Instant

/** Where a goal is in a person's life (docs/harada-method.md, D1). */
enum class GoalStatus { ACTIVE, ACHIEVED, ARCHIVED }

/** What an action in a goal's grid is (D7): most stay ideas, some become tasks or routines. */
enum class ActionKind { IDEA, TASK, ROUTINE }

/**
 * One long-term goal on a person's profile: the middle of its Open Window 64
 * (docs/harada-method.md).
 *
 * Every field a person typed is sealed at rest by `EncryptedGoalDao` (D4), the target date included,
 * which is why it is text. [id] is made on the device before the insert, because the cipher binds
 * each column to its row.
 */
@Entity(indices = [Index("ownerPubKey")])
data class Goal(
    @PrimaryKey
    val id: String,
    val ownerPubKey: HexKey,
    val title: String,
    val why: String? = null,
    /** How the person will know they have reached it. */
    val measure: String? = null,
    /** Who else it serves (D16). */
    val serves: String? = null,
    /** What stands in the way (D16). */
    val obstacles: String? = null,
    /** ISO 8601 calendar date. */
    val targetDate: String? = null,
    val status: GoalStatus = GoalStatus.ACTIVE,
    /** At most one per owner; the repository keeps it so (D1). */
    val isFocus: Boolean = false,
    /** Order in the person's list. */
    val position: Int = 0,
    val achievedAt: Instant? = null,
    val createdAt: Instant = Clock.System.now(),
    val updatedAt: Instant = Clock.System.now(),
)

/**
 * One of the eight pillars around a goal. [position] 0..7 places it in the grid (D6); two pillars
 * of one goal never share a position. Goes with its goal.
 */
@Entity(
    foreignKeys = [
        ForeignKey(
            entity = Goal::class,
            parentColumns = ["id"],
            childColumns = ["goalId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("ownerPubKey"), Index(value = ["goalId", "position"], unique = true)],
)
data class GoalPillar(
    @PrimaryKey
    val id: String,
    val ownerPubKey: HexKey,
    val goalId: String,
    val position: Int,
    /** Sealed at rest. */
    val title: String,
    val createdAt: Instant = Clock.System.now(),
    val updatedAt: Instant = Clock.System.now(),
)

/**
 * One of the eight actions around a pillar. [position] 0..7 places it in the pillar's block (D6).
 *
 * [weekdays] is a routine's schedule as a 7-bit mask, Monday the lowest bit (D8). [routineSince] is
 * the day it became a routine, in the clear because the app sets it and every rate reads it (D12).
 * A task's [dueOn] and [doneOn] are sealed.
 */
@Entity(
    foreignKeys = [
        ForeignKey(
            entity = GoalPillar::class,
            parentColumns = ["id"],
            childColumns = ["pillarId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("ownerPubKey"), Index(value = ["pillarId", "position"], unique = true)],
)
data class GoalAction(
    @PrimaryKey
    val id: String,
    val ownerPubKey: HexKey,
    val pillarId: String,
    val position: Int,
    /** Sealed at rest. */
    val title: String,
    val kind: ActionKind = ActionKind.IDEA,
    /** A task's due date, ISO 8601. Sealed. */
    val dueOn: String? = null,
    /** When a task was marked done, ISO 8601. Sealed. */
    val doneOn: String? = null,
    val weekdays: Int? = null,
    /** ISO 8601 date the action became a routine. */
    val routineSince: String? = null,
    val createdAt: Instant = Clock.System.now(),
    val updatedAt: Instant = Clock.System.now(),
)

/**
 * A routine ticked on a day (D9): the row's presence is the tick. [day] is the device's local date
 * when it was ticked, in the clear, and never rewritten.
 */
@Entity(
    primaryKeys = ["actionId", "day"],
    foreignKeys = [
        ForeignKey(
            entity = GoalAction::class,
            parentColumns = ["id"],
            childColumns = ["actionId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("ownerPubKey")],
)
data class RoutineCheck(
    val actionId: String,
    val day: String,
    val ownerPubKey: HexKey,
    val checkedAt: Instant = Clock.System.now(),
)

/**
 * The day's journal entry (D11): one per profile per day, not per goal, so it outlives any goal it
 * talks about. The three prompts are sealed.
 */
@Entity(indices = [Index("ownerPubKey"), Index(value = ["ownerPubKey", "day"], unique = true)])
data class JournalEntry(
    @PrimaryKey
    val id: String,
    val ownerPubKey: HexKey,
    /** ISO 8601 date, in the clear. */
    val day: String,
    val wentWell: String? = null,
    val toImprove: String? = null,
    val tomorrow: String? = null,
    val createdAt: Instant = Clock.System.now(),
    val updatedAt: Instant = Clock.System.now(),
)

/**
 * A profile's preference in civil.ist's own screens, such as how a goal's chart is shown (D18).
 * In the clear: a value names a choice, never anything the person wrote.
 */
@Entity(primaryKeys = ["ownerPubKey", "key"])
data class ProductSetting(
    val ownerPubKey: HexKey,
    val key: String,
    val value: String,
    val updatedAt: Instant = Clock.System.now(),
)
