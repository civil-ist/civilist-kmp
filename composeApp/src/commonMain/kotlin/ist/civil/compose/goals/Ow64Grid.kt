package ist.civil.compose.goals

import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar

/**
 * One goal's Open Window 64, as rows: the goal, its pillars and their actions
 * (docs/harada-method.md, *The grid*). Positions place everything (D6); nothing here is stored as a
 * grid.
 */
data class Ow64Chart(
    val goal: Goal,
    val pillars: List<GoalPillar>,
    val actions: List<GoalAction>,
) {
    private val pillarsByPosition: Map<Int, GoalPillar> = pillars.filter { it.goalId == goal.id }.associateBy { it.position }
    private val actionsByPillar: Map<String, Map<Int, GoalAction>> =
        actions.groupBy { it.pillarId }.mapValues { (_, list) -> list.associateBy { it.position } }

    fun pillarAt(position: Int): GoalPillar? = pillarsByPosition[position]

    fun actionAt(pillarPosition: Int, position: Int): GoalAction? =
        pillarAt(pillarPosition)?.let { actionsByPillar[it.id]?.get(position) }

    /** The pillar's eight actions in position order, null where a slot is empty. */
    fun actionsOf(pillarPosition: Int): List<GoalAction?> = Ow64Grid.POSITIONS.map { actionAt(pillarPosition, it) }

    /** Every action of this goal, in grid order: pillar by pillar, then by position. */
    fun allActions(): List<GoalAction> = Ow64Grid.POSITIONS.flatMap { p -> actionsOf(p).filterNotNull() }
}

/** One of the 81 cells. [row] and [col] run 0..8 from the top left. */
sealed interface Ow64Cell {
    val row: Int
    val col: Int

    /** The middle of the grid, (4, 4). */
    data class Middle(override val row: Int, override val col: Int, val goal: Goal) : Ow64Cell

    /**
     * A pillar: [inCentre] for its place around the goal in the centre block, otherwise the middle of
     * its own block. [pillar] is null for an empty slot.
     */
    data class Pillar(
        override val row: Int,
        override val col: Int,
        val position: Int,
        val pillar: GoalPillar?,
        val inCentre: Boolean,
        val filledActions: Int,
    ) : Ow64Cell

    /** An action around its pillar. [pillar] null means the block has no pillar yet. */
    data class Action(
        override val row: Int,
        override val col: Int,
        val pillarPosition: Int,
        val position: Int,
        val pillar: GoalPillar?,
        val action: GoalAction?,
    ) : Ow64Cell
}

/** How much of a chart is filled in. */
data class Completeness(val pillars: Int, val actions: Int) {
    companion object {
        const val PILLARS = 8
        const val ACTIONS = 64
    }
}

/**
 * The geometry of OW64. Blocks of the 9 × 9, and cells inside a block, are numbered 0..8 row by row;
 * 4 is the middle. Position p (0..7) is block or cell [AROUND]`[p]`, so a pillar sits around the goal
 * in the same direction as its block sits in the grid.
 */
object Ow64Grid {
    const val MIDDLE = 4
    val POSITIONS: List<Int> = (0..7).toList()
    val AROUND: List<Int> = listOf(0, 1, 2, 3, 5, 6, 7, 8)

    /** The grid coordinates of [cell] in [block]. */
    fun coordinates(block: Int, cell: Int): Pair<Int, Int> = Pair((block / 3) * 3 + cell / 3, (block % 3) * 3 + cell % 3)

    /** The block holding position [pillarPosition]'s actions. */
    fun blockOf(pillarPosition: Int): Int = AROUND[pillarPosition]

    /** The pillar whose block is [block], or null for the centre. */
    fun pillarOfBlock(block: Int): Int? = AROUND.indexOf(block).takeIf { it >= 0 }

    /** The nine cells of [block], in cell order. */
    fun block(chart: Ow64Chart, block: Int): List<Ow64Cell> = (0..8).map { cell -> cellAt(chart, block, cell) }

    /** All 81 cells, row by row. */
    fun cells(chart: Ow64Chart): List<Ow64Cell> =
        (0..8).flatMap { block -> (0..8).map { cell -> cellAt(chart, block, cell) } }
            .sortedWith(compareBy({ it.row }, { it.col }))

    fun completeness(chart: Ow64Chart): Completeness = Completeness(
        pillars = POSITIONS.count { chart.pillarAt(it) != null },
        actions = POSITIONS.sumOf { p -> chart.actionsOf(p).count { it != null } },
    )

    private fun cellAt(chart: Ow64Chart, block: Int, cell: Int): Ow64Cell {
        val (row, col) = coordinates(block, cell)
        val pillarPosition = pillarOfBlock(block)
        return if (pillarPosition == null) {
            if (cell == MIDDLE) {
                Ow64Cell.Middle(row, col, chart.goal)
            } else {
                val p = AROUND.indexOf(cell)
                pillarCell(chart, row, col, p, inCentre = true)
            }
        } else if (cell == MIDDLE) {
            pillarCell(chart, row, col, pillarPosition, inCentre = false)
        } else {
            val a = AROUND.indexOf(cell)
            Ow64Cell.Action(row, col, pillarPosition, a, chart.pillarAt(pillarPosition), chart.actionAt(pillarPosition, a))
        }
    }

    private fun pillarCell(chart: Ow64Chart, row: Int, col: Int, position: Int, inCentre: Boolean) = Ow64Cell.Pillar(
        row = row,
        col = col,
        position = position,
        pillar = chart.pillarAt(position),
        inCentre = inCentre,
        filledActions = chart.actionsOf(position).count { it != null },
    )
}
