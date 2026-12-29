package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The list view's tree (docs/harada-method.md, D17), held to the grid so the two cannot drift. */
class Ow64OutlineTest {
    private val chart = Ow64Fixtures.chart()
    private val outline = chart.outline()

    @Test
    fun `eight pillar nodes in position order, karma with eight slots and four filled`() {
        assertEquals((0..7).toList(), outline.pillars.map { it.position })
        assertEquals(Ow64Fixtures.PILLARS, outline.pillars.map { it.pillar?.title })
        val karma = outline.pillars[Ow64Fixtures.KARMA]
        assertEquals(8, karma.actions.size)
        assertEquals(4, karma.filled)
        assertEquals(Ow64Fixtures.KARMA_ACTIONS, karma.actions.take(4).map { it.action?.title })
        assertEquals(listOf(null, null, null, null), karma.actions.drop(4).map { it.action })
        assertEquals(Completeness(8, 4), outline.completeness)
    }

    @Test
    fun `an empty pillar slot has no action slots`() {
        val partial = Ow64Chart(chart.goal, chart.pillars.filter { it.position != 2 }, chart.actions).outline()
        assertNull(partial.pillars[2].pillar)
        assertEquals(emptyList(), partial.pillars[2].actions)
    }

    @Test
    fun `routines are counted per pillar`() {
        val routines = Ow64Chart(chart.goal, chart.pillars, Ow64Fixtures.karmaActions(kind = ActionKind.ROUTINE)).outline()
        assertEquals(4, routines.pillars[Ow64Fixtures.KARMA].routines)
        assertEquals(0, routines.pillars[0].routines)
    }

    @Test
    fun `every place in the outline holds what its cell in the grid holds`() {
        val cells = Ow64Grid.cells(chart)
        for (node in outline.pillars) {
            val pillarCells = cells.filterIsInstance<Ow64Cell.Pillar>().filter { it.position == node.position }
            assertEquals(2, pillarCells.size)
            pillarCells.forEach { assertEquals(node.pillar?.title, it.pillar?.title) }
            for (slot in node.actions) {
                val cell = cells.filterIsInstance<Ow64Cell.Action>()
                    .single { it.pillarPosition == node.position && it.position == slot.position }
                assertEquals(slot.action?.title, cell.action?.title)
            }
        }
    }
}
