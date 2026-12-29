package ist.civil.compose.goals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The geometry of OW64 (docs/harada-method.md, *The grid*), on the thread's chart. */
class Ow64GridTest {
    private val chart = Ow64Fixtures.chart()
    private val cells = Ow64Grid.cells(chart)

    private fun at(row: Int, col: Int) = cells.single { it.row == row && it.col == col }

    @Test
    fun `there are 81 cells, one per coordinate, row by row`() {
        assertEquals(81, cells.size)
        assertEquals((0..8).flatMap { r -> (0..8).map { c -> r to c } }, cells.map { it.row to it.col })
    }

    @Test
    fun `the goal is the middle and nowhere else`() {
        assertIs<Ow64Cell.Middle>(at(4, 4))
        assertEquals(1, cells.count { it is Ow64Cell.Middle })
    }

    @Test
    fun `a pillar sits around the goal in the direction its block sits in the grid`() {
        val body = at(3, 3) as Ow64Cell.Pillar
        assertEquals(0, body.position)
        assertTrue(body.inCentre)
        assertEquals("Body", body.pillar?.title)
        val bodyMiddle = at(1, 1) as Ow64Cell.Pillar
        assertEquals("Body", bodyMiddle.pillar?.title)
        assertEquals(false, bodyMiddle.inCentre)

        assertEquals("Mental toughness", (at(5, 5) as Ow64Cell.Pillar).pillar?.title)
        assertEquals("Mental toughness", (at(7, 7) as Ow64Cell.Pillar).pillar?.title)
    }

    @Test
    fun `karma and its actions are where the plan draws them`() {
        assertEquals("Karma", (at(5, 4) as Ow64Cell.Pillar).pillar?.title)
        assertEquals("Karma", (at(7, 4) as Ow64Cell.Pillar).pillar?.title)
        assertEquals("Respect umpires", (at(6, 3) as Ow64Cell.Action).action?.title)
        assertEquals("Pick up litter", (at(6, 4) as Ow64Cell.Action).action?.title)
        assertEquals("Be positive", (at(6, 5) as Ow64Cell.Action).action?.title)
        assertEquals("Be someone people want to support", (at(7, 3) as Ow64Cell.Action).action?.title)
        assertNull((at(7, 5) as Ow64Cell.Action).action)
        assertEquals(4, (at(5, 4) as Ow64Cell.Pillar).filledActions)
    }

    @Test
    fun `action 2 of pillar 5 is at (6, 2)`() {
        val cell = at(6, 2) as Ow64Cell.Action
        assertEquals(5, cell.pillarPosition)
        assertEquals(2, cell.position)
    }

    @Test
    fun `completeness counts pillars and actions`() {
        assertEquals(Completeness(pillars = 8, actions = 4), Ow64Grid.completeness(chart))
    }

    @Test
    fun `an empty chart is the goal and eighty empty cells`() {
        val empty = Ow64Chart(Ow64Fixtures.goal(), emptyList(), emptyList())
        val all = Ow64Grid.cells(empty)
        assertEquals(81, all.size)
        assertEquals(16, all.count { it is Ow64Cell.Pillar && it.pillar == null })
        assertEquals(64, all.count { it is Ow64Cell.Action && it.pillar == null && it.action == null })
        assertEquals(Completeness(0, 0), Ow64Grid.completeness(empty))
    }

    @Test
    fun `a block is its nine cells in cell order`() {
        val karmaBlock = Ow64Grid.block(chart, Ow64Grid.blockOf(Ow64Fixtures.KARMA))
        assertEquals(9, karmaBlock.size)
        assertEquals(listOf(6 to 3, 6 to 4, 6 to 5, 7 to 3, 7 to 4, 7 to 5, 8 to 3, 8 to 4, 8 to 5), karmaBlock.map { it.row to it.col })
        assertEquals(7, Ow64Grid.blockOf(Ow64Fixtures.KARMA))
        assertNull(Ow64Grid.pillarOfBlock(4))
    }
}
