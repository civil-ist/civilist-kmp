package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.ui.view.model.GoalsViewModel
import ist.civil.compose.ui.view.model.MonthSheetUIState
import ist.civil.compose.ui.view.model.MonthSheetViewModel
import ist.civil.compose.ui.view.model.TodayUIState
import ist.civil.compose.ui.view.model.TodayViewModel
import ist.civil.compose.ui.view.state.GoalsUIState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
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

/**
 * docs/harada-method.md, Phase 5: the check sheet and the month sheet, through their view models,
 * with a clock the test moves across midnight.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TodayScreensJvmTest {
    private val h = GoalHarness()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() {
        h.viewModels.clear()
        Dispatchers.resetMain()
        h.close()
    }

    private suspend fun TodayViewModel.loaded(done: (TodayUIState.Loaded) -> Boolean = { true }): TodayUIState.Loaded =
        withTimeout(10_000) { state.first { it is TodayUIState.Loaded && done(it) } } as TodayUIState.Loaded

    /** The thread's chart with three of karma's actions made daily routines. */
    private suspend fun threeRoutines(): List<String> {
        val id = h.threadChart()
        return (0..2).map { a ->
            h.repository.setAction(id, Ow64Fixtures.KARMA, a, CellDraft(text = Ow64Fixtures.KARMA_ACTIONS[a], kind = ActionKind.ROUTINE))
        }
    }

    @Test
    fun `tick two of three, cross midnight, go back and untick one`(): Unit = runBlocking {
        val routines = threeRoutines()
        val today = h.vm { TodayViewModel(h.repository) }.also { it.initiate() }
        val first = today.loaded()
        assertEquals(3, first.sheet.total)
        assertFalse(first.canGoForward, "today is as far forward as the sheet goes")

        today.tick(routines[0], true)
        today.tick(routines[1], true)
        assertEquals(2, today.loaded { it.sheet.done == 2 }.sheet.done)

        // The goals list says so too.
        val list = h.vm { GoalsViewModel(h.repository) }.also { it.initiate() }
        val summary = withTimeout(10_000) { list.state.first { it is GoalsUIState.Loaded && it.todayDone == 2 } } as GoalsUIState.Loaded
        assertEquals(3, summary.todayTotal)

        h.advanceDays(1)
        val tomorrow = h.vm { TodayViewModel(h.repository) }.also { it.initiate() }
        val fresh = tomorrow.loaded()
        assertEquals(LocalDate(2026, 12, 29), fresh.day)
        assertEquals(0, fresh.sheet.done)

        tomorrow.previousDay()
        val yesterday = tomorrow.loaded { it.day == LocalDate(2026, 12, 28) }
        assertEquals(2, yesterday.sheet.done)
        assertTrue(yesterday.canGoForward)
        tomorrow.tick(routines[1], false)
        assertEquals(1, tomorrow.loaded { it.day == LocalDate(2026, 12, 28) && it.sheet.done == 1 }.sheet.done)

        tomorrow.nextDay()
        assertEquals(LocalDate(2026, 12, 29), tomorrow.loaded { it.isToday }.day)
        tomorrow.nextDay()
        assertEquals(LocalDate(2026, 12, 29), tomorrow.loaded().day, "never past today")
    }

    @Test
    fun `an open sheet on today moves to the new day at midnight, one on an earlier day stays`(): Unit = runBlocking {
        threeRoutines()
        val onToday = h.vm { TodayViewModel(h.repository) }.also { it.initiate() }
        val onYesterday = h.vm { TodayViewModel(h.repository, initialDay = LocalDate(2026, 12, 27)) }.also { it.initiate() }
        onToday.loaded()
        onYesterday.loaded()

        h.advanceDays(1)
        h.dayTicks.emit(Unit)

        val moved = onToday.loaded { it.day == LocalDate(2026, 12, 29) }
        assertEquals(LocalDate(2026, 12, 29), moved.today)
        assertFalse(moved.canGoForward)
        val stayed = onYesterday.loaded { it.today == LocalDate(2026, 12, 29) }
        assertEquals(LocalDate(2026, 12, 27), stayed.day)
        assertTrue(stayed.canGoForward)
    }

    @Test
    fun `a day that has not come is never opened`(): Unit = runBlocking {
        threeRoutines()
        val vm = h.vm { TodayViewModel(h.repository, initialDay = LocalDate(2027, 1, 5)) }.also { it.initiate() }
        assertEquals(LocalDate(2026, 12, 28), vm.loaded().day)
    }

    @Test
    fun `the month sheet follows the ticks with a rate and a streak`(): Unit = runBlocking {
        val routines = threeRoutines()
        h.repository.tick(routines[0], LocalDate(2026, 12, 28), true)
        h.advanceDays(1)
        h.repository.tick(routines[0], LocalDate(2026, 12, 29), true)

        val month = h.vm { MonthSheetViewModel(h.repository) }.also { it.initiate() }
        val sheet = (withTimeout(10_000) { month.state.first { it is MonthSheetUIState.Loaded } } as MonthSheetUIState.Loaded).sheet
        val row = sheet.rows.first { it.action.id == routines[0] }
        assertEquals(2, row.streak)
        assertEquals(Rate(done = 2, scheduled = 2), row.rate)
        assertEquals(SheetMark.TICK, row.marks[27])
        assertEquals(SheetMark.TICK, row.marks[28])
        assertEquals(SheetMark.FUTURE, row.marks[29])
        assertEquals(SheetMark.BLANK, sheet.rows.first { it.action.id == routines[1] }.marks[28])
    }

    @Test
    fun `a tick that does not land says so`(): Unit = runBlocking {
        val routines = threeRoutines()
        val flaky = FlakyGoalRepository(h.repository).apply { failWrites = true }
        val today = h.vm { TodayViewModel(flaky) }.also { it.initiate() }
        today.loaded()
        val said = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(10_000) { today.notSaved.first() } }
        today.tick(routines[0], true)
        said.await()
        assertEquals(0, today.loaded().sheet.done, "the box shows what is stored")
    }
}
