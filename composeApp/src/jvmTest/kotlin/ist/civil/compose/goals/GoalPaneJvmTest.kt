package ist.civil.compose.goals

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import ist.civil.compose.ui.composable.GoalScreen
import ist.civil.compose.ui.composable.GoalsScreen
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.ui.composable.widgets.ProvideSnackbarHost
import mobi.giza.compose.ui.theme.GizaTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * docs/harada-method.md, Phase 7: from Expanded up the goals list has the chosen goal's chart beside
 * it, and a goal's grid is the whole grid with the chosen block beside it. Below, a goal is a route.
 */
@OptIn(ExperimentalTestApi::class)
class GoalPaneJvmTest {
    private val h = GoalHarness()
    private val opened = mutableListOf<String>()

    @AfterTest
    fun tearDown() = h.close()

    private fun seed(): Pair<String, String> = runBlocking {
        val thread = h.threadChart()
        val other = h.repository.createGoal(GoalDraft(title = "Learn isiXhosa"))
        h.repository.setPillar(other, 0, "Speaking")
        thread to other
    }

    @Composable
    private fun Goals() {
        GizaTheme {
            ProvideSnackbarHost {
                GoalsScreen(
                    activeUserPublicKey = h.me.nostrPublicKey,
                    repository = h.repository,
                    onOpenGoal = { opened += it },
                    onNavigateToRoute = {},
                    onNavigateBack = {},
                    onOpenToday = {},
                    onOpenJournal = {},
                    onOpenTodayEntry = {},
                    onEditGoal = {},
                )
            }
        }
    }

    private fun ComposeUiTest.awaitDescription(description: String, count: Int = 1) {
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription(description).fetchSemanticsNodes().size == count }
    }

    @Test
    fun `in a wide window the focus goal's chart is beside the list, then the goal chosen`() = runDesktopComposeUiTest(1200, 900) {
        seed()
        setContent { Goals() }

        awaitDescription("Goal, #1 pick, 8 teams")
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Learn isiXhosa").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("Learn isiXhosa").onFirst().performClick()
        awaitDescription("Goal, Learn isiXhosa")
        awaitDescription("Pillar 1 of 8, Speaking, 0 of 8 actions")
        awaitDescription("Goal, #1 pick, 8 teams", count = 0)
        assertEquals(emptyList(), opened, "a wide window opens a goal beside the list, not as a route")
    }

    @Test
    fun `in a narrow window a goal is a route`() = runDesktopComposeUiTest(400, 900) {
        val (_, other) = seed()
        setContent { Goals() }

        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Learn isiXhosa").fetchSemanticsNodes().isNotEmpty() }
        onAllNodesWithText("Learn isiXhosa").onFirst().performClick()
        waitUntil(timeoutMillis = 5_000) { opened.isNotEmpty() }
        assertEquals(listOf(other), opened)
    }

    @Composable
    private fun Goal(id: String) {
        GizaTheme {
            ProvideSnackbarHost {
                GoalScreen(goalId = id, repository = h.repository, onEditGoal = {}, onDeleted = {}, onNavigateBack = {})
            }
        }
    }

    @Test
    fun `a wide grid is the whole grid, and a tap there opens the block beside it`() = runDesktopComposeUiTest(1200, 1000) {
        val (thread, _) = seed()
        setContent { Goal(thread) }

        // Before a block is chosen, only the whole grid has karma's empty slot.
        val empty = "Action 5 of 8 in Karma, empty"
        awaitDescription(empty, count = 1)
        onAllNodesWithContentDescription("Action 2 of 8 in Karma, Pick up litter, idea").onFirst().performClick()
        awaitDescription(empty, count = 2)
    }

    @Test
    fun `a wide list stays one column`() = runDesktopComposeUiTest(1200, 900) {
        val (thread, _) = seed()
        runBlocking { h.repository.setView(GoalView.LIST) }
        setContent { Goal(thread) }

        awaitDescription("Pillar 7 of 8, Karma, 4 of 8 actions")
        awaitDescription("Action 2 of 8 in Karma, Pick up litter, idea", count = 0)
    }

    @Test
    fun `a narrow grid is one block at a time`() = runDesktopComposeUiTest(400, 900) {
        val (thread, _) = seed()
        setContent { Goal(thread) }

        awaitDescription("Pillar 7 of 8, Karma, 4 of 8 actions")
        awaitDescription("Action 2 of 8 in Karma, Pick up litter, idea", count = 0)
    }
}
