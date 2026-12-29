package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.repository.ClearImpact
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate

/** The repository's rules against a real database (docs/harada-method.md, Phase 2). */
class DatabaseGoalRepositoryJvmTest {
    private val h = GoalHarness()
    private val repo get() = h.repository

    @AfterTest
    fun close() = h.close()

    @Test
    fun `the first goal is the focus, a second does not take it, and make focus moves it`(): Unit = runBlocking {
        val first = repo.createGoal(GoalDraft(title = "Run a marathon"))
        val second = repo.createGoal(GoalDraft(title = "Learn isiXhosa"))
        assertEquals(first, repo.book().focus?.id)

        repo.makeFocus(second)
        assertEquals(second, repo.book().focus?.id)
        assertEquals(1, repo.book().goals.count { it.isFocus })
    }

    @Test
    fun `achieving the focus passes it on, and restoring takes it back only when free`(): Unit = runBlocking {
        val first = repo.createGoal(GoalDraft(title = "Run a marathon"))
        val second = repo.createGoal(GoalDraft(title = "Learn isiXhosa"))

        repo.markAchieved(first)
        val book = repo.book()
        assertEquals(GoalStatus.ACHIEVED, book.goal(first)?.status)
        assertEquals(second, book.focus?.id)

        repo.archive(second)
        assertNull(repo.book().focus)
        repo.restore(first)
        assertEquals(first, repo.book().focus?.id)
        repo.restore(second)
        assertEquals(first, repo.book().focus?.id)
    }

    @Test
    fun `the thread's chart round-trips through the repository`(): Unit = runBlocking {
        val id = h.threadChart()
        val chart = repo.book().chart(id)!!
        assertEquals(Completeness(8, 4), Ow64Grid.completeness(chart))
        assertEquals("Pick up litter", chart.actionAt(Ow64Fixtures.KARMA, 1)?.title)
        assertEquals("The team", chart.goal.serves)
    }

    @Test
    fun `an action needs its pillar`(): Unit = runBlocking {
        val id = repo.createGoal(GoalDraft(title = "Run a marathon"))
        assertFailsWith<IllegalArgumentException> { repo.setAction(id, 0, 0, CellDraft(text = "Long run")) }
    }

    @Test
    fun `swapping two actions keeps both, and swapping into an empty slot moves one`(): Unit = runBlocking {
        val id = h.threadChart()
        repo.swapActions(id, Ow64Fixtures.KARMA, 0, 3)
        var chart = repo.book().chart(id)!!
        assertEquals("Be someone people want to support", chart.actionAt(Ow64Fixtures.KARMA, 0)?.title)
        assertEquals("Respect umpires", chart.actionAt(Ow64Fixtures.KARMA, 3)?.title)

        repo.swapActions(id, Ow64Fixtures.KARMA, 1, 7)
        chart = repo.book().chart(id)!!
        assertNull(chart.actionAt(Ow64Fixtures.KARMA, 1))
        assertEquals("Pick up litter", chart.actionAt(Ow64Fixtures.KARMA, 7)?.title)

        repo.swapPillars(id, 0, Ow64Fixtures.KARMA)
        chart = repo.book().chart(id)!!
        assertEquals("Karma", chart.pillarAt(0)?.title)
        assertEquals("Pick up litter", chart.actionAt(0, 7)?.title, "actions move with their pillar")
    }

    @Test
    fun `a routine is ticked today and before, never tomorrow`(): Unit = runBlocking {
        val id = h.threadChart()
        val routine = repo.setAction(id, Ow64Fixtures.KARMA, 2, CellDraft(text = "Be positive", kind = ActionKind.ROUTINE))
        val today = repo.today()
        assertEquals(LocalDate(2026, 12, 28), today)
        assertEquals("2026-12-28", repo.book().actions.single { it.id == routine }.routineSince)

        repo.tick(routine, today, checked = true)
        repo.tick(routine, LocalDate(2026, 12, 27), checked = true)
        assertEquals(2, repo.book().tickedDays(routine).size)
        assertFailsWith<IllegalArgumentException> { repo.tick(routine, LocalDate(2026, 12, 29), checked = true) }

        repo.tick(routine, LocalDate(2026, 12, 27), checked = false)
        assertEquals(setOf(today), repo.book().tickedDays(routine))
    }

    @Test
    fun `changing a routine to an idea keeps its ticks, clearing it takes them`(): Unit = runBlocking {
        val id = h.threadChart()
        val routine = repo.setAction(id, Ow64Fixtures.KARMA, 2, CellDraft(text = "Be positive", kind = ActionKind.ROUTINE))
        repo.tick(routine, repo.today(), checked = true)

        repo.setAction(id, Ow64Fixtures.KARMA, 2, CellDraft(text = "Be positive", kind = ActionKind.IDEA))
        assertEquals(1, repo.book().checks.size)
        assertEquals(ClearImpact(actions = 0, ticks = 1), repo.clearImpact(id, Ow64Fixtures.KARMA, 2))
        assertEquals(ClearImpact(actions = 4, ticks = 1), repo.clearImpact(id, Ow64Fixtures.KARMA))

        repo.clearAction(id, Ow64Fixtures.KARMA, 2)
        assertEquals(emptyList(), repo.book().checks)
    }

    @Test
    fun `a routine made an idea and a routine again keeps its days, its start and its history`(): Unit = runBlocking {
        val id = h.threadChart()
        val mwf = Weekdays.bit(kotlinx.datetime.DayOfWeek.MONDAY) or Weekdays.bit(kotlinx.datetime.DayOfWeek.WEDNESDAY) or
            Weekdays.bit(kotlinx.datetime.DayOfWeek.FRIDAY)
        val routine = repo.setAction(id, Ow64Fixtures.KARMA, 2, CellDraft(text = "Be positive", kind = ActionKind.ROUTINE, weekdays = mwf))
        repo.tick(routine, LocalDate(2026, 12, 28), checked = true) // Monday

        h.advanceDays(2) // Wednesday 30
        repo.setAction(id, Ow64Fixtures.KARMA, 2, CellDraft(text = "Be positive", kind = ActionKind.IDEA))
        val dormant = repo.book().actions.single { it.id == routine }
        assertEquals(mwf, dormant.weekdays, "the days are kept while it is an idea")
        assertEquals("2026-12-28", dormant.routineSince)

        h.advanceDays(2) // Friday 1 January
        repo.setAction(id, Ow64Fixtures.KARMA, 2, CellDraft(text = "Be positive", kind = ActionKind.ROUTINE, weekdays = mwf))
        val back = repo.book().actions.single { it.id == routine }
        assertEquals("2026-12-28", back.routineSince, "its start is not reset")
        assertTrue(RoutineSchedule.isDue(back, LocalDate(2026, 12, 28)), "the Monday it was ticked still counts")
        val month = MonthSheet.build(repo.book().goals, repo.book().pillars, repo.book().actions, repo.book().checks, 2026, kotlinx.datetime.Month.DECEMBER, repo.today())
        assertEquals(SheetMark.TICK, month.rows.single { it.action.id == routine }.marks[27])
        assertEquals(1, RoutineStats.rate(back, repo.book().tickedDays(routine), repo.today(), RoutineStats.MONTH).done)
    }

    @Test
    fun `a task is marked done today and undone`(): Unit = runBlocking {
        val id = h.threadChart()
        val task = repo.setAction(id, Ow64Fixtures.KARMA, 4, CellDraft(text = "Thank the groundstaff", kind = ActionKind.TASK, dueOn = LocalDate(2026, 12, 30)))
        repo.setTaskDone(task, done = true)
        assertEquals("2026-12-28", repo.book().actions.single { it.id == task }.doneOn)
        repo.setTaskDone(task, done = false)
        assertNull(repo.book().actions.single { it.id == task }.doneOn)
    }

    @Test
    fun `deleting a goal keeps the journal`(): Unit = runBlocking {
        val id = h.threadChart()
        repo.putJournal(repo.today(), wentWell = "Picked up litter", toImprove = "", tomorrow = "Thank the umpire")
        repo.deleteGoal(id)
        assertEquals(emptyList(), repo.book().goals)
        val entry = repo.observeJournal().first().single()
        assertEquals("Picked up litter", entry.wentWell)
        assertNull(entry.toImprove)
    }

    @Test
    fun `the view setting is the profile's own`(): Unit = runBlocking {
        assertEquals(GoalView.GRID, repo.observeView().first())
        repo.setView(GoalView.LIST)
        assertEquals(GoalView.LIST, repo.observeView().first())

        h.identity.value = h.other
        assertEquals(GoalView.GRID, repo.observeView().first())
        assertTrue(repo.book().goals.isEmpty())
    }
}
