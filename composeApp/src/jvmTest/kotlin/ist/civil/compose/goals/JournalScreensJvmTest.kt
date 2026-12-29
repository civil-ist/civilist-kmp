package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.ui.view.model.GoalsViewModel
import ist.civil.compose.ui.view.model.JournalEntryUIState
import ist.civil.compose.ui.view.model.JournalEntryViewModel
import ist.civil.compose.ui.view.model.JournalUIState
import ist.civil.compose.ui.view.model.JournalViewModel
import ist.civil.compose.ui.view.state.GoalsUIState
import kotlinx.coroutines.CompletableDeferred
import ist.civil.compose.goals.GoalLimits
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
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

        // Each keystroke may save on its own: wait for the entry as it stands after both.
        val listed = journal.loaded { it.todayWritten && it.entries.singleOrNull()?.tomorrow == "Thank the umpire" }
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

    private suspend fun JournalEntryViewModel.flushResult(): Boolean {
        val saved = CompletableDeferred<Boolean>()
        flush { saved.complete(it) }
        return withTimeout(10_000) { saved.await() }
    }

    @Test
    fun `an entry that cannot be read cannot be typed over`(): Unit = runBlocking {
        h.repository.putJournal(today, "Ran 5km", "Sleep earlier", "Thank the umpire")
        val flaky = FlakyGoalRepository(h.repository).apply { failJournalRead = true }

        val vm = h.vm { JournalEntryViewModel(flaky, today, saveDelayMillis = 0) }
        val state = vm.ready()
        assertTrue(state.loadFailed)
        assertFalse(state.editable)
        vm.update { it.copy(wentWell = "") }
        assertFalse(vm.state.value.dirty, "a blank form took typing")
        assertTrue(vm.flushResult(), "nothing typed, nothing to lose")
        assertEquals("Ran 5km", h.repository.observeJournal().first().single().wentWell)

        flaky.failJournalRead = false
        vm.load()
        assertEquals("Ran 5km", withTimeout(10_000) { vm.state.first { !it.loading && !it.loadFailed } }.wentWell)
    }

    @Test
    fun `a failed write keeps the text, and leaving waits for a real save`(): Unit = runBlocking {
        val flaky = FlakyGoalRepository(h.repository)
        val vm = h.vm { JournalEntryViewModel(flaky, today, saveDelayMillis = 60_000) }
        vm.ready()
        flaky.failWrites = true
        vm.update { it.copy(wentWell = "Picked up litter") }

        assertFalse(vm.flushResult())
        assertTrue(vm.state.value.dirty)
        assertTrue(vm.state.value.saveFailed)
        assertEquals("Picked up litter", vm.state.value.wentWell)
        assertEquals(emptyList(), h.repository.observeJournal().first())

        flaky.failWrites = false
        assertTrue(vm.flushResult())
        assertFalse(vm.state.value.saveFailed)
        assertEquals("Picked up litter", h.repository.observeJournal().first().single().wentWell)
    }

    @Test
    fun `text over the limit is not saved, and leaving says so`(): Unit = runBlocking {
        val vm = h.vm { JournalEntryViewModel(h.repository, today, saveDelayMillis = 60_000) }
        vm.ready()
        vm.update { it.copy(toImprove = "x".repeat(GoalLimits.TEXT + 1)) }
        assertFalse(vm.flushResult())
        assertTrue(vm.state.value.dirty)
    }

    @Test
    fun `typing during a write in flight is written before leaving`(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val flaky = FlakyGoalRepository(h.repository).apply { journalGate = gate }
        val vm = h.vm { JournalEntryViewModel(flaky, today, saveDelayMillis = 60_000) }
        vm.ready()
        vm.update { it.copy(wentWell = "Ran") }

        val saved = CompletableDeferred<Boolean>()
        vm.flush { saved.complete(it) }
        // The first write is held at the gate; type more, then let it through.
        vm.update { it.copy(wentWell = "Ran 5km") }
        gate.complete(Unit)

        assertTrue(withTimeout(10_000) { saved.await() })
        assertEquals("Ran 5km", h.repository.observeJournal().first().single().wentWell)
        assertFalse(vm.state.value.dirty)
    }

    @Test
    fun `clearing every prompt removes the day's entry`(): Unit = runBlocking {
        h.repository.putJournal(today, "Ran", "", "")
        assertEquals(1, h.repository.observeJournal().first().size)
        h.repository.putJournal(today, "  ", "", "")
        assertEquals(emptyList(), h.repository.observeJournal().first())
    }

    @Test
    fun `an entry for a day to come opens today's`(): Unit = runBlocking {
        assertEquals(today, entry(LocalDate(2027, 1, 1)).ready().day)
    }

    @Test
    fun `the journal list's today moves on at midnight`(): Unit = runBlocking {
        h.repository.putJournal(today, "Ran", "", "")
        val journal = h.vm { JournalViewModel(h.repository) }.also { it.initiate() }
        assertTrue(journal.loaded().todayWritten)

        h.advanceDays(1)
        h.dayTicks.emit(Unit)
        val next = journal.loaded { it.today == today.plus(DatePeriod(days = 1)) }
        assertFalse(next.todayWritten, "yesterday's entry is not today's")
    }

    @Test
    fun `a double back navigates once`(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val flaky = FlakyGoalRepository(h.repository).apply { journalGate = gate }
        val vm = h.vm { JournalEntryViewModel(flaky, today, saveDelayMillis = 60_000) }
        vm.ready()
        vm.update { it.copy(wentWell = "Ran") }

        var left = 0
        val done = CompletableDeferred<Unit>()
        vm.leave { left++; done.complete(Unit) }
        vm.leave { left++ }
        gate.complete(Unit)
        withTimeout(10_000) { done.await() }
        assertEquals(1, left)
        assertEquals(listOf("Ran"), flaky.journalWrites)
    }

    @Test
    fun `typing is never written to a profile that opened under the page`(): Unit = runBlocking {
        val vm = h.vm { JournalEntryViewModel(h.repository, today, saveDelayMillis = 60_000) }
        vm.ready()
        vm.update { it.copy(wentWell = "Mine") }

        h.identity.value = h.other
        assertTrue(vm.flushResult(), "nothing is left to write: the text was the last profile's")
        assertEquals(emptyList(), h.repository.observeJournal().first(), "the open profile's journal is untouched")
        val shown = vm.state.value
        assertTrue(shown.profileChanged)
        assertFalse(shown.editable)
        assertEquals("", shown.wentWell)

        // Trying again opens the day for the profile open now.
        vm.load()
        assertTrue(vm.ready().editable)
    }
}
