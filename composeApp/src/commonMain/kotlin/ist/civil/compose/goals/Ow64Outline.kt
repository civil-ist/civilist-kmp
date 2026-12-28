package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar

/**
 * The same chart as the List view draws it (docs/harada-method.md, D17): the goal, then eight pillar
 * slots in position order, each with eight action slots when it has a pillar. Empty slots stay, as
 * in the grid (D19).
 */
data class Ow64Outline(val goal: Goal, val pillars: List<PillarNode>) {
    val completeness: Completeness
        get() = Completeness(pillars.count { it.pillar != null }, pillars.sumOf { it.filled })
}

data class PillarNode(
    val position: Int,
    /** Null for an *Add pillar* slot, which has no action slots under it. */
    val pillar: GoalPillar?,
    val actions: List<ActionSlot>,
) {
    val filled: Int get() = actions.count { it.action != null }
    val routines: Int get() = actions.count { it.action?.kind == ActionKind.ROUTINE }
}

/** One of a pillar's eight places; [action] null is an *Add action* slot. */
data class ActionSlot(val position: Int, val action: GoalAction?)

fun Ow64Chart.outline(): Ow64Outline = Ow64Outline(
    goal = goal,
    pillars = Ow64Grid.POSITIONS.map { p ->
        val pillar = pillarAt(p)
        PillarNode(
            position = p,
            pillar = pillar,
            actions = if (pillar == null) emptyList() else Ow64Grid.POSITIONS.map { a -> ActionSlot(a, actionAt(p, a)) },
        )
    },
)
