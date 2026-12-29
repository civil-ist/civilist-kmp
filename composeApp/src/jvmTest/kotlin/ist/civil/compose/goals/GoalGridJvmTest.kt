package ist.civil.compose.goals

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.repository.ClearImpact
import ist.civil.compose.ui.composable.GoalScreen
import ist.civil.compose.ui.view.model.CellTarget
import ist.civil.compose.ui.view.model.GoalUIState
import ist.civil.compose.ui.view.model.GoalViewModel
import ist.civil.compose.ui.view.model.SheetError
import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import mobi.giza.compose.ui.composable.widgets.ProvideSnackbarHost
import mobi.giza.compose.ui.theme.GizaTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** docs/harada-method.md, Phase 4a: the grid, through its view model and in a composition. */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class GoalGridJvmTest {
    private val h = GoalHarness()

    @AfterTest
    fun tearDown() = h.close()

    private fun <T> withMain(block: suspend () -> T): T {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        return try {
            runBlocking { block() }
        } finally {
            h.viewModels.clear()
            Dispatchers.resetMain()
        }
    }

    private suspend fun GoalViewModel.settled(done: (GoalUIState) -> Boolean): GoalUIState =
        withTimeout(10_000) { state.first { !it.loading && done(it) } }

    private suspend fun GoalViewModel.saveAndWait(target: CellTarget, draft: CellDraft): Boolean {
        val done = CompletableDeferred<Boolean>()
        save(target, draft) { done.complete(it) }
        return withTimeout(10_000) { done.await() }
    }

    private fun karmaInCentre(state: GoalUIState): Ow64Cell.Pillar =
        Ow64Grid.block(state.chart!!, Ow64Grid.MIDDLE).filterIsInstance<Ow64Cell.Pillar>().single { it.position == Ow64Fixtures.KARMA }

    @Test
    fun `filling a pillar's actions shows on it in the centre block`() = withMain {
        val id = h.repository.createGoal(GoalDraft(title = "#1 pick, 8 teams"))
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        assertTrue(vm.saveAndWait(CellTarget.Pillar(Ow64Fixtures.KARMA), CellDraft(text = "Karma")))
        assertTrue(vm.saveAndWait(CellTarget.Action(Ow64Fixtures.KARMA, 0), CellDraft(text = "Respect umpires")))
        assertEquals(1, karmaInCentre(vm.settled { s -> s.chart?.allActions()?.size == 1 }).filledActions)

        (1..7).forEach { a -> vm.saveAndWait(CellTarget.Action(Ow64Fixtures.KARMA, a), CellDraft(text = "Action $a")) }
        assertEquals(8, karmaInCentre(vm.settled { s -> s.chart?.allActions()?.size == 8 }).filledActions)
    }

    @Test
    fun `a Mon Wed Fri routine is on Monday's sheet and not Tuesday's`() = withMain {
        val id = h.threadChart()
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        val mwf = Weekdays.bit(DayOfWeek.MONDAY) or Weekdays.bit(DayOfWeek.WEDNESDAY) or Weekdays.bit(DayOfWeek.FRIDAY)
        vm.saveAndWait(CellTarget.Action(Ow64Fixtures.KARMA, 2), CellDraft(text = "Be positive", kind = ActionKind.ROUTINE, weekdays = mwf))
        vm.settled { s -> s.routines == 1 }

        val book = h.repository.book()
        val monday = TodaySheet.build(book.goals, book.pillars, book.actions, book.checks, LocalDate(2026, 12, 28))
        val tuesday = TodaySheet.build(book.goals, book.pillars, book.actions, book.checks, LocalDate(2026, 12, 29))
        assertEquals(listOf("Be positive"), monday.groups.flatMap { g -> g.routines.map { it.action.title } })
        assertEquals(0, tuesday.total)
    }

    @Test
    fun `clearing a pillar with five actions says five, then clears them`() = withMain {
        val id = h.threadChart()
        h.repository.setAction(id, Ow64Fixtures.KARMA, 4, CellDraft(text = "Thank the groundstaff"))
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        vm.settled { it.chart != null }
        assertEquals(ClearImpact(actions = 5, ticks = 0), vm.clearImpact(CellTarget.Pillar(Ow64Fixtures.KARMA)))

        val cleared = CompletableDeferred<Boolean>()
        vm.clear(CellTarget.Pillar(Ow64Fixtures.KARMA)) { cleared.complete(it) }
        assertTrue(withTimeout(10_000) { cleared.await() })
        val after = vm.settled { s -> s.chart?.pillarAt(Ow64Fixtures.KARMA) == null }
        assertEquals(Completeness(7, 0), Ow64Grid.completeness(after.chart!!))
    }

    @Test
    fun `zooming in and stepping out, and moving a pillar keeps the person with it`() = withMain {
        val id = h.threadChart()
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        vm.settled { it.chart != null }
        vm.goTo(Ow64Fixtures.KARMA)
        assertEquals(Ow64Fixtures.KARMA, vm.state.value.pillar)

        val moved = CompletableDeferred<Boolean>()
        vm.move(CellTarget.Pillar(Ow64Fixtures.KARMA), 0) { moved.complete(it) }
        assertTrue(withTimeout(10_000) { moved.await() })
        assertEquals(0, vm.state.value.pillar)
        assertEquals("Karma", vm.settled { s -> s.chart?.pillarAt(0)?.title == "Karma" }.chart?.pillarAt(0)?.title)

        vm.showWholeGrid(true)
        assertTrue(vm.stepOut())
        assertFalse(vm.state.value.wholeGrid)
        assertTrue(vm.stepOut())
        assertEquals(null, vm.state.value.pillar)
        assertFalse(vm.stepOut(), "at the centre, back leaves the page")
    }

    @Test
    fun `a task with no due date is marked done from its cell`() = withMain {
        val id = h.threadChart()
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        vm.saveAndWait(CellTarget.Action(Ow64Fixtures.KARMA, 5), CellDraft(text = "Write to the coach", kind = ActionKind.TASK))
        val task = vm.settled { s -> s.chart?.actionAt(Ow64Fixtures.KARMA, 5) != null }.chart!!.actionAt(Ow64Fixtures.KARMA, 5)!!

        vm.setTaskDone(task.id, true)
        assertEquals("2026-12-28", vm.settled { s -> s.chart?.actionAt(Ow64Fixtures.KARMA, 5)?.doneOn != null }.chart!!.actionAt(Ow64Fixtures.KARMA, 5)!!.doneOn)
        vm.setTaskDone(task.id, false)
        assertEquals(null, vm.settled { s -> s.chart?.actionAt(Ow64Fixtures.KARMA, 5)?.doneOn == null }.chart!!.actionAt(Ow64Fixtures.KARMA, 5)!!.doneOn)
    }

    @Test
    fun `a clear that cannot be counted is not counted as nothing`() = withMain {
        val id = h.threadChart()
        val flaky = FlakyGoalRepository(h.repository)
        val vm = h.vm { GoalViewModel(flaky, id) }.also { it.initiate() }
        vm.settled { it.chart != null }
        flaky.failWrites = true
        assertEquals(null, vm.clearImpact(CellTarget.Pillar(Ow64Fixtures.KARMA)))
    }

    @Test
    fun `while a save is in flight the sheet takes no edits and no second save`() = withMain {
        val id = h.threadChart()
        val flaky = FlakyGoalRepository(h.repository)
        val vm = h.vm { GoalViewModel(flaky, id) }.also { it.initiate() }
        vm.settled { it.chart != null }
        val cell = CellTarget.Action(Ow64Fixtures.KARMA, 5)
        vm.openSheet(cell)
        vm.editSheet(CellDraft(text = "Thank the umpire"))
        val gate = CompletableDeferred<Unit>().also { flaky.cellGate = it }

        vm.saveSheet()
        assertTrue(vm.state.value.sheet!!.pending)
        vm.editSheet(CellDraft(text = "Thank the umpire twice"))
        vm.saveSheet()
        vm.openSheet(CellTarget.Action(Ow64Fixtures.KARMA, 6))
        assertEquals("Thank the umpire", vm.state.value.sheet!!.draft.text, "what is being written is what the sheet shows")
        assertEquals(cell, vm.state.value.sheet!!.target)

        gate.complete(Unit)
        withTimeout(10_000) { vm.state.first { it.sheet == null } }
        assertEquals(1, flaky.cellWrites)
        assertEquals("Thank the umpire", vm.settled { s -> s.chart?.actionAt(Ow64Fixtures.KARMA, 5) != null }.chart!!.actionAt(Ow64Fixtures.KARMA, 5)!!.title)
    }

    @Test
    fun `a sheet dismissed mid-save comes back with its draft if the save fails`() = withMain {
        val id = h.threadChart()
        val flaky = FlakyGoalRepository(h.repository)
        val vm = h.vm { GoalViewModel(flaky, id) }.also { it.initiate() }
        vm.settled { it.chart != null }
        vm.openSheet(CellTarget.Action(Ow64Fixtures.KARMA, 5))
        vm.editSheet(CellDraft(text = "Thank the umpire"))
        val gate = CompletableDeferred<Unit>().also { flaky.cellGate = it }
        flaky.failWrites = true

        vm.saveSheet()
        vm.dismissSheet()
        assertFalse(vm.state.value.sheet!!.shown)
        gate.complete(Unit)
        val back = withTimeout(10_000) { vm.state.first { it.sheet?.error != null } }.sheet!!
        assertTrue(back.shown)
        assertFalse(back.pending)
        assertEquals(SheetError.NOT_SAVED, back.error)
        assertEquals("Thank the umpire", back.draft.text)

        vm.dismissSheet()
        assertEquals(null, vm.state.value.sheet, "with nothing in flight, dismissing closes it")
    }

    @Test
    fun `the open sheet and its draft survive the page being recreated`() = withMain {
        val id = h.threadChart()
        val saved = SavedStateHandle()
        val first = h.vm { GoalViewModel(h.repository, id, saved) }.also { it.initiate() }
        first.settled { it.chart != null }
        first.openSheet(CellTarget.Action(Ow64Fixtures.KARMA, 5))
        val mwf = Weekdays.bit(DayOfWeek.MONDAY) or Weekdays.bit(DayOfWeek.FRIDAY)
        first.editSheet(CellDraft(text = "Stretch", kind = ActionKind.ROUTINE, weekdays = mwf))

        val second = h.vm { GoalViewModel(h.repository, id, saved) }
        val sheet = second.state.value.sheet!!
        assertEquals(CellTarget.Action(Ow64Fixtures.KARMA, 5), sheet.target)
        assertEquals(CellDraft(text = "Stretch", kind = ActionKind.ROUTINE, weekdays = mwf), sheet.draft)
        assertFalse(sheet.pending)
    }

    @Test
    fun `a save that fails keeps the sheet open with what was typed`() = runDesktopComposeUiTest(360, 1000) {
        val id = runBlocking { h.threadChart() }
        val flaky = FlakyGoalRepository(h.repository)
        setContent {
            GizaTheme {
                ProvideSnackbarHost {
                    GoalScreen(goalId = id, repository = flaky, onEditGoal = {}, onDeleted = {}, onNavigateBack = {})
                }
            }
        }
        val karma = "Pillar 7 of 8, Karma, 4 of 8 actions"
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(karma).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription(karma).performClick()
        val empty = "Action 5 of 8 in Karma, empty"
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(empty).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription(empty).performClick()
        waitUntil(timeoutMillis = 5_000) { onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasSetTextAction()).performTextInput("Thank the umpire")

        flaky.failWrites = true
        onNodeWithText("Save").performClick()
        val failed = "That didn’t save. What you typed is still here; try again."
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(failed).fetchSemanticsNodes().isNotEmpty() }
        onNode(hasSetTextAction()).assert(hasText("Thank the umpire"))

        flaky.failWrites = false
        onNodeWithText("Save").performClick()
        val saved = "Action 5 of 8 in Karma, Thank the umpire, idea"
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(saved).fetchSemanticsNodes().isNotEmpty() }
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(failed).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `a phone-width grid reads every cell in full and zooms to a pillar`() = runDesktopComposeUiTest(360, 900) {
        val id = runBlocking { h.threadChart() }
        setContent {
            GizaTheme {
                ProvideSnackbarHost {
                    GoalScreen(goalId = id, repository = h.repository, onEditGoal = {}, onDeleted = {}, onNavigateBack = {})
                }
            }
        }
        val karma = "Pillar 7 of 8, Karma, 4 of 8 actions"
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(karma).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("Pillar 1 of 8, Body, 0 of 8 actions").assertExists()
        onNodeWithContentDescription("Goal, #1 pick, 8 teams").assertExists()

        onNodeWithContentDescription(karma).performClick()
        val litter = "Action 2 of 8 in Karma, Pick up litter, idea"
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(litter).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription("Action 5 of 8 in Karma, empty").assertExists()
    }
}
