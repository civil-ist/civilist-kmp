package ist.civil.compose.goals

import ist.civil.app.CivilistProfileActions
import ist.civil.compose.assets.AssetTestSupport
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.ui.composable.navigation.routes.GoalsRoute
import ist.civil.compose.ui.view.model.EditGoalUIState
import ist.civil.compose.ui.view.model.EditGoalViewModel
import ist.civil.compose.ui.view.model.GoalViewModel
import ist.civil.compose.ui.view.model.GoalsViewModel
import ist.civil.compose.ui.view.state.GoalsUIState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/**
 * docs/harada-method.md, Phase 3: the goals list and the goal form, through their view models on a
 * real database. A state is awaited on its flow, never by sleeping.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GoalScreensJvmTest {
    private val h = GoalHarness()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() {
        h.viewModels.clear()
        Dispatchers.resetMain()
        h.close()
    }

    private suspend fun <T> StateFlow<T>.await(done: (T) -> Boolean): T = withTimeout(10_000) { first(done) }

    private suspend fun GoalsViewModel.loaded(done: (GoalsUIState.Loaded) -> Boolean = { true }): GoalsUIState.Loaded =
        state.await { it is GoalsUIState.Loaded && done(it) } as GoalsUIState.Loaded

    private suspend fun EditGoalViewModel.saveAndWait(): String? {
        val id = CompletableDeferred<String?>()
        save { id.complete(it) }
        return withTimeout(10_000) { id.await() }
    }

    @Test
    fun `an empty profile says so`(): Unit = runBlocking {
        val list = h.vm { GoalsViewModel(h.repository) }.also { it.initiate() }
        assertTrue(list.loaded().isEmpty)
    }

    @Test
    fun `add a goal with every prompt, and it is the focus`(): Unit = runBlocking {
        val form = h.vm { EditGoalViewModel(h.repository, goalId = null) }
        assertFalse(form.state.value.canSave, "a goal with no title saved")
        form.update {
            it.copy(
                title = "#1 pick, 8 teams",
                why = "To play at the top",
                measure = "Drafted first",
                serves = "The team, and the kids who watch",
                obstacles = "Control of the fastball",
                targetDate = LocalDate(2029, 10, 1),
            )
        }
        val id = assertNotNull(form.saveAndWait())

        val list = h.vm { GoalsViewModel(h.repository) }.also { it.initiate() }
        val focus = assertNotNull(list.loaded { it.focus != null }.focus)
        assertEquals(id, focus.goal.id)
        assertEquals("The team, and the kids who watch", focus.goal.serves)
        assertEquals("Control of the fastball", focus.goal.obstacles)
        assertEquals(LocalDate(2026, 12, 28).daysUntil(LocalDate(2029, 10, 1)), focus.daysLeft)
        assertFalse(focus.overdue)
    }

    @Test
    fun `editing loads the goal and saves the change`(): Unit = runBlocking {
        val id = h.repository.createGoal(GoalDraft(title = "Run a marathon"))
        val form = h.vm { EditGoalViewModel(h.repository, goalId = id) }
        form.state.await { !it.loading }
        assertEquals("Run a marathon", form.state.value.draft.title)
        form.update { it.copy(title = "Run a marathon under four hours", targetDate = LocalDate(2026, 1, 1)) }
        assertEquals(id, form.saveAndWait())

        val list = h.vm { GoalsViewModel(h.repository) }.also { it.initiate() }
        val focus = list.loaded { it.focus?.goal?.title == "Run a marathon under four hours" }.focus!!
        assertTrue(focus.overdue)
    }

    @Test
    fun `a second goal does not take the focus, make focus moves it, achieving passes it on`(): Unit = runBlocking {
        val first = h.repository.createGoal(GoalDraft(title = "Run a marathon"))
        val second = h.repository.createGoal(GoalDraft(title = "Learn isiXhosa"))
        val list = h.vm { GoalsViewModel(h.repository) }.also { it.initiate() }
        assertEquals(first, list.loaded().focus?.goal?.id)
        assertEquals(listOf(second), list.loaded().active.map { it.goal.id })

        list.makeFocus(second)
        list.loaded { it.focus?.goal?.id == second }

        list.markAchieved(second)
        val after = list.loaded { it.achieved.isNotEmpty() }
        assertEquals(first, after.focus?.goal?.id)
        assertEquals(GoalStatus.ACHIEVED, after.achieved.single().goal.status)

        list.archive(first)
        val archived = list.loaded { it.archived.isNotEmpty() }
        assertEquals(null, archived.focus)
        list.restore(first)
        assertEquals(first, list.loaded { it.focus != null }.focus?.goal?.id)

        list.delete(first)
        assertEquals(listOf(second), list.loaded { it.focus == null && it.archived.isEmpty() && it.active.isEmpty() }.achieved.map { it.goal.id })
    }

    @Test
    fun `an edit of a goal that has gone says so`(): Unit = runBlocking {
        val form = h.vm { EditGoalViewModel(h.repository, goalId = "gone") }
        val state: EditGoalUIState = form.state.await { !it.loading }
        assertTrue(state.missing)
    }

    @Test
    fun `a goal form saves nothing for a profile that opened under it`(): Unit = runBlocking {
        val id = h.repository.createGoal(GoalDraft(title = "Run a marathon"))
        val form = h.vm { EditGoalViewModel(h.repository, goalId = id) }
        form.state.await { !it.loading }
        form.update { it.copy(title = "Run two marathons") }

        h.identity.value = h.other
        assertEquals(null, form.saveAndWait())
        assertTrue(form.state.value.missing, "the form no longer shows the last profile's goal")
        assertEquals(emptyList(), h.repository.book().goals)

        val fresh = h.vm { EditGoalViewModel(h.repository, goalId = null) }
        h.identity.value = h.me
        fresh.update { it.copy(title = "Learn isiXhosa") }
        assertEquals(null, fresh.saveAndWait(), "a new goal goes to the profile the form was opened for")
    }

    @Test
    fun `the goal page's days left move on at midnight`(): Unit = runBlocking {
        val id = h.repository.createGoal(GoalDraft(title = "Run a marathon", targetDate = LocalDate(2027, 1, 7)))
        val page = h.vm { GoalViewModel(h.repository, id) }.also { it.initiate() }
        assertEquals(10, page.state.await { it.card != null }.card!!.daysLeft)

        h.advanceDays(1)
        h.dayTicks.emit(Unit)
        assertEquals(9, page.state.await { it.card?.daysLeft == 9 }.card!!.daysLeft)
    }

    @Test
    fun `every profile has a goals row, read-only ones too`() {
        val row = CivilistProfileActions.single { it.key == "goals" }
        assertFalse(row.requiresSigning, "goals sign nothing (D3)")
        assertEquals(GoalsRoute(activeUserPublicKey = "pk"), row.route("pk"))
        // A read-only identity can still keep goals: nothing asks it to sign.
        h.identity.value = AssetTestSupport.readOnlyIdentity("goals-npub")
        runBlocking {
            val id = h.repository.createGoal(GoalDraft(title = "Read every day"))
            assertEquals(id, h.repository.book().focus?.id)
        }
    }
}
