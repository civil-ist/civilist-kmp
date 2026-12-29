package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate

/** The checks the goal form and the cell sheet make (D15, D8). */
class GoalDraftTest {
    @Test
    fun `a goal needs a title and nothing else`() {
        assertEquals(setOf(DraftProblem.TITLE_MISSING), GoalDraft(title = "  ").problems())
        assertTrue(GoalDraft(title = "Run a marathon").canSave)
    }

    @Test
    fun `the limits hold`() {
        assertEquals(setOf(DraftProblem.TITLE_TOO_LONG), GoalDraft(title = "x".repeat(GoalLimits.TITLE + 1)).problems())
        assertEquals(setOf(DraftProblem.TEXT_TOO_LONG), GoalDraft(title = "Run", serves = "y".repeat(GoalLimits.TEXT + 1)).problems())
        assertEquals(setOf(DraftProblem.TITLE_TOO_LONG), CellDraft(text = "z".repeat(GoalLimits.CELL + 1)).problems())
        assertTrue(CellDraft(text = "z".repeat(GoalLimits.CELL)).canSave)
    }

    @Test
    fun `a target date in the past is allowed and overdue`() {
        val late = GoalDraft(title = "Run", targetDate = LocalDate(2026, 1, 1))
        assertTrue(late.canSave)
        assertTrue(late.isOverdue(LocalDate(2026, 12, 28)))
        assertFalse(late.isOverdue(LocalDate(2025, 12, 28)))
    }

    @Test
    fun `a routine needs at least one day`() {
        assertEquals(setOf(DraftProblem.NO_WEEKDAYS), CellDraft(text = "Stretch", kind = ActionKind.ROUTINE, weekdays = 0).problems())
        assertTrue(CellDraft(text = "Stretch", kind = ActionKind.IDEA, weekdays = 0).canSave)
    }

    @Test
    fun `blank text is stored as nothing`() {
        assertEquals(null, GoalDraft.blankToNull("   "))
        assertEquals("Why", GoalDraft.blankToNull(" Why "))
    }
}
