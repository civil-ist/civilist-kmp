package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.ui.view.model.GoalsViewModel
import ist.civil.compose.ui.view.model.JournalEntryUIState
import ist.civil.compose.ui.view.model.JournalEntryViewModel
import ist.civil.compose.ui.view.model.JournalUIState
import ist.civil.compose.ui.view.model.JournalViewModel
import ist.civil.compose.ui.view.state.GoalsUIState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** docs/harada-method.md, Phase 6: the journal, through its view models on a real database. */
@OptIn(ExperimentalCoroutinesApi::class)
class JournalScreensJvmTest {
    private val h = GoalHarness()
    private val today = LocalDate(2026, 12, 28)

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() {
        h.viewModels.clear()
        Dispatchers.resetMain()
        h.close()
    }

    /** An entry view model that writes as soon as the typing stops: no wall clock to wait on. */
    private fun entry(day: LocalDate = today) = h.vm { JournalEntryViewModel(h.repository, day, saveDelayMillis = 0) }

    private suspend fun JournalEntryViewModel.ready(): JournalEntryUIState = withTimeout(10_000) { state.first { !it.loading } }

    private suspend fun JournalEntryViewModel.flushed() {
        val done = CompletableDeferred<Unit>()
        flush { done.complete(Unit) }
        withTimeout(10_000) { done.await() }
    }

    private suspend fun JournalViewModel.loaded(done: (JournalUIState.Loaded) -> Boolean = { true }): JournalUIState.Loaded =
        withTimeout(10_000) { state.first { it is JournalUIState.Loaded && done(it) } } as JournalUIState.Loaded

    @Test
    fun `write today's entry and see it listed, with the goals list saying so`(): Unit = runBlocking {
        val journal = h.vm { JournalViewModel(h.repository) }.also { it.initiate() }
        assertFalse(journal.loaded().todayWritten)

        val vm = entry()
        vm.ready()
        vm.update { it.copy(wentWell = "Picked up litter after practice") }
        vm.update { it.copy(tomorrow = "Thank the umpire") }
        vm.flushed()
        assertFalse(vm.state.value.dirty)

        val listed = journal.loaded { it.todayWritten }
        assertEquals("Picked up litter after practice", listed.entries.single().wentWell)
        assertEquals("Thank the umpire", listed.entries.single().tomorrow)

        h.threadChart()
        val goals = h.vm { GoalsViewModel(h.repository) }.also { it.initiate() }
        assertTrue((withTimeout(10_000) { goals.state.first { it is GoalsUIState.Loaded } } as GoalsUIState.Loaded).journalWritten)
    }

    @Test
    fun `writing again the same day is the same entry, and it loads back`(): Unit = runBlocking {
        val first = entry()
        first.ready()
        first.update { it.copy(wentWell = "Ran") }
        first.flushed()

        val again = entry()
        assertEquals("Ran", again.ready().wentWell)
        again.update { it.copy(wentWell = "Ran 5km", toImprove = "Sleep earlier") }
        again.flushed()

        val entries = h.vm { JournalViewModel(h.repository) }.also { it.initiate() }.loaded { it.entries.singleOrNull()?.wentWell == "Ran 5km" }.entries
        assertEquals(1, entries.size)
        assertEquals("Sleep earlier", entries.single().toImprove)
    }

    @Test
    fun `the day's routines are counted beside the entry`(): Unit = runBlocking {
        val id = h.threadChart()
        val a = h.repository.setAction(id, Ow64Fixtures.KARMA, 0, CellDraft(text = "Respect umpires", kind = ActionKind.ROUTINE))
        h.repository.setAction(id, Ow64Fixtures.KARMA, 1, CellDraft(text = "Pick up litter", kind = ActionKind.ROUTINE))
        h.repository.tick(a, today, true)

        val state = entry().ready()
        assertEquals(1, state.routinesDone)
        assertEquals(2, state.routinesDue)
    }

    @Test
    fun `deleting a goal keeps the entry, and a second profile sees none`(): Unit = runBlocking {
        val id = h.threadChart()
        val vm = entry()
        vm.ready()
        vm.update { it.copy(wentWell = "Showed respect to the umpire") }
        vm.flushed()
        h.repository.deleteGoal(id)

        assertEquals("Showed respect to the umpire", h.vm { JournalViewModel(h.repository) }.also { it.initiate() }.loaded().entries.single().wentWell)

        h.identity.value = h.other
        assertEquals(emptyList(), h.vm { JournalViewModel(h.repository) }.also { it.initiate() }.loaded().entries)
    }

    @Test
    fun `an entry for a day to come opens today's`(): Unit = runBlocking {
        assertEquals(today, entry(LocalDate(2027, 1, 1)).ready().day)
    }
}
