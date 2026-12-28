package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import kotlin.time.Instant

/**
 * The chart the source thread describes (docs/harada-method.md, *The method, as the source tells
 * it*): the goal, its eight pillars in the order the thread lists them, and the four karma actions.
 * A real chart catches mistakes a chart of A1…H8 hides.
 */
object Ow64Fixtures {
    val OWNER = "a".repeat(64)
    val AT: Instant = Instant.fromEpochSeconds(1_798_000_000)

    val PILLARS = listOf(
        "Body", "Control", "Sharpness", "Speed", "Pitch variance", "Personality", "Karma", "Mental toughness",
    )
    const val KARMA = 6
    val KARMA_ACTIONS = listOf("Respect umpires", "Pick up litter", "Be positive", "Be someone people want to support")

    fun goal(id: String = "g1") = Goal(id = id, ownerPubKey = OWNER, title = "#1 pick, 8 teams", isFocus = true, createdAt = AT, updatedAt = AT)

    fun pillars(goalId: String = "g1") = PILLARS.mapIndexed { p, title ->
        GoalPillar(id = "$goalId-p$p", ownerPubKey = OWNER, goalId = goalId, position = p, title = title, createdAt = AT, updatedAt = AT)
    }

    fun karmaActions(goalId: String = "g1", kind: ActionKind = ActionKind.IDEA) = KARMA_ACTIONS.mapIndexed { a, title ->
        GoalAction(id = "$goalId-k$a", ownerPubKey = OWNER, pillarId = "$goalId-p$KARMA", position = a, title = title, kind = kind, createdAt = AT, updatedAt = AT)
    }

    fun chart(goalId: String = "g1") = Ow64Chart(goal(goalId), pillars(goalId), karmaActions(goalId))
}
