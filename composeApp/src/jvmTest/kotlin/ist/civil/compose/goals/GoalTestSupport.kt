package ist.civil.compose.goals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room3.Room
import ist.civil.compose.assets.AssetTestSupport
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.repository.DatabaseGoalRepository
import mobi.giza.compose.identity.Identity
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.datetime.TimeZone

/** A movable clock, so a test can cross midnight without waiting for one. */
internal class TestClock(var now: Instant) : Clock {
    override fun now(): Instant = now
}

/** A real in-memory product database with a goal repository over it, for one or two profiles. */
internal class GoalHarness(
    /** Monday 28 December 2026, 10:00 in Johannesburg. */
    start: Instant = Instant.parse("2026-12-28T08:00:00Z"),
) : AutoCloseable {
    val db: CivilistProductDatabase = getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())
    val clock = TestClock(start)
    val me: Identity = AssetTestSupport.signingIdentity("goals-me")
    val other: Identity = AssetTestSupport.signingIdentity("goals-other")
    val identity = MutableStateFlow<Identity?>(me)
    val repository = DatabaseGoalRepository(db, identity, clock, timeZone = { TimeZone.of("Africa/Johannesburg") })

    /**
     * The view models a test makes, so tearDown can cancel their work ([ViewModelStore.clear])
     * before it resets Main: otherwise a collector still running races the reset.
     */
    val viewModels = ViewModelStore()
    var madeViewModels = 0

    inline fun <reified T : ViewModel> vm(noinline make: () -> T): T =
        ViewModelProvider.create(viewModels, viewModelFactory { initializer { make() } })["vm-${madeViewModels++}", T::class]

    fun advanceDays(days: Int) {
        clock.now = Instant.fromEpochSeconds(clock.now.epochSeconds + days * 86_400L)
    }

    /** Builds the thread's chart through the repository: the goal, eight pillars, four karma actions. */
    suspend fun threadChart(): String {
        val id = repository.createGoal(GoalDraft(title = "#1 pick, 8 teams", serves = "The team"))
        Ow64Fixtures.PILLARS.forEachIndexed { p, title -> repository.setPillar(id, p, title) }
        Ow64Fixtures.KARMA_ACTIONS.forEachIndexed { a, title ->
            repository.setAction(id, Ow64Fixtures.KARMA, a, CellDraft(text = title))
        }
        return id
    }

    override fun close() {
        viewModels.clear()
        db.close()
    }
}
