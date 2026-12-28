package ist.civil.compose.goals

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import ist.civil.compose.ui.composable.GoalScreen
import ist.civil.compose.ui.view.model.CellTarget
import ist.civil.compose.ui.view.model.GoalUIState
import ist.civil.compose.ui.view.model.GoalViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mobi.giza.compose.ui.composable.widgets.ProvideSnackbarHost
import mobi.giza.compose.ui.theme.GizaTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** docs/harada-method.md, Phase 4b: the list, and the toggle between it and the grid. */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
class GoalListJvmTest {
    private val h = GoalHarness()

    @AfterTest
    fun tearDown() = h.close()

    private fun withMain(block: suspend () -> Unit) {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            runBlocking { block() }
        } finally {
            h.viewModels.clear()
            Dispatchers.resetMain()
        }
    }

    private suspend fun GoalViewModel.settled(done: (GoalUIState) -> Boolean): GoalUIState =
        withTimeout(10_000) { state.first { !it.loading && done(it) } }

    private suspend fun GoalViewModel.awaitDone(start: ((Boolean) -> Unit) -> Unit): Boolean {
        val done = CompletableDeferred<Boolean>()
        start { done.complete(it) }
        return withTimeout(10_000) { done.await() }
    }

    @Test
    fun `the list is remembered for the profile, after the page is rebuilt, and for it only`() = withMain {
        val id = h.threadChart()
        val first = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        first.settled { it.chart != null }
        first.setView(GoalView.LIST)
        first.settled { it.view == GoalView.LIST }

        val rebuilt = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        assertEquals(GoalView.LIST, rebuilt.settled { it.view == GoalView.LIST }.view)
        assertEquals(emptySet(), rebuilt.state.value.openPillars, "pillars start closed (D19)")

        h.identity.value = h.other
        assertEquals(GoalView.GRID, h.repository.observeView().first())
    }

    @Test
    fun `opening karma shows its four actions and four empty slots, in order`() = withMain {
        val id = h.threadChart()
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        val state = vm.settled { it.chart != null }
        vm.setView(GoalView.LIST)
        vm.togglePillar(Ow64Fixtures.KARMA)
        assertEquals(setOf(Ow64Fixtures.KARMA), vm.state.value.openPillars)
        assertEquals(Ow64Fixtures.KARMA, vm.state.value.pillar)

        val karma = state.chart!!.outline().pillars[Ow64Fixtures.KARMA]
        assertEquals(Ow64Fixtures.KARMA_ACTIONS + listOf(null, null, null, null), karma.actions.map { it.action?.title })

        vm.expandAll()
        assertEquals((0..7).toSet(), vm.state.value.openPillars)
        vm.collapseAll()
        assertEquals(emptySet(), vm.state.value.openPillars)
    }

    @Test
    fun `the grid's block becomes the list's open pillar, and back`() = withMain {
        val id = h.threadChart()
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        vm.settled { it.chart != null }
        vm.goTo(Ow64Fixtures.KARMA)
        vm.setView(GoalView.LIST)
        assertEquals(setOf(Ow64Fixtures.KARMA), vm.state.value.openPillars)

        vm.togglePillar(0)
        vm.setView(GoalView.GRID)
        assertEquals(0, vm.state.value.pillar, "the pillar opened last is the block the grid shows")
    }

    @Test
    fun `an edit and a move in the list show in the grid`() = withMain {
        val id = h.threadChart()
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        vm.settled { it.chart != null }
        vm.setView(GoalView.LIST)

        assertTrue(vm.awaitDone { vm.save(CellTarget.Action(Ow64Fixtures.KARMA, 2), CellDraft(text = "Stay positive"), it) })
        assertTrue(vm.awaitDone { vm.move(CellTarget.Action(Ow64Fixtures.KARMA, 0), 7, it) })
        val chart = vm.settled { s -> s.chart?.actionAt(Ow64Fixtures.KARMA, 7) != null }.chart!!

        val cells = Ow64Grid.cells(chart).filterIsInstance<Ow64Cell.Action>().filter { it.pillarPosition == Ow64Fixtures.KARMA }
        assertEquals("Stay positive", cells.single { it.position == 2 }.action?.title)
        assertEquals("Respect umpires", cells.single { it.position == 7 }.action?.title)
        assertEquals(null, cells.single { it.position == 0 }.action)
    }

    @Test
    fun `back leaves the list at once, and steps out of a block in the grid first`() = withMain {
        val id = h.threadChart()
        val vm = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        vm.settled { it.chart != null }
        vm.goTo(Ow64Fixtures.KARMA)
        assertTrue(vm.state.value.backStepsOut)

        // The device run found back swallowed here: a place was set, so the handler was on, but
        // the list has nothing to step out of.
        vm.setView(GoalView.LIST)
        assertEquals(Ow64Fixtures.KARMA, vm.state.value.pillar)
        assertEquals(false, vm.state.value.backStepsOut)
        assertEquals(false, vm.stepOut())
    }

    @Test
    fun `a phone-width list reads a closed and an open pillar`() = runDesktopComposeUiTest(360, 900) {
        val id = runBlocking {
            val id = h.threadChart()
            h.repository.setView(GoalView.LIST)
            id
        }
        setContent {
            GizaTheme {
                ProvideSnackbarHost {
                    GoalScreen(goalId = id, repository = h.repository, onEditGoal = {}, onDeleted = {}, onNavigateBack = {})
                }
            }
        }
        val karma = "Pillar 7 of 8, Karma, 4 of 8 actions"
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(karma).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription(karma).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        onNodeWithContentDescription("Pillar 1 of 8, Body, 0 of 8 actions").assertExists()

        onNodeWithContentDescription(karma).performClick()
        val litter = "Action 2 of 8 in Karma, Pick up litter, idea"
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(litter).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription(karma).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        // The last slot is below the fold of a lazy list: scroll to it, as a person would.
        onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Action 8 of 8 in Karma, empty"))
        onNodeWithContentDescription("Action 8 of 8 in Karma, empty").assertExists()
        onNodeWithText("List").assertExists()
    }
}
