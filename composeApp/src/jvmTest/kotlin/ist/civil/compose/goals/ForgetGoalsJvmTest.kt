package ist.civil.compose.goals

import androidx.room3.Room
import ist.civil.app.ProductLifecycleHooks
import ist.civil.compose.database.model.ActionKind
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.repository.DatabaseNostrRepository
import mobi.giza.compose.identity.Identity

/**
 * docs/harada-method.md, Phase 7: goals are on this device and nowhere else, so forgetting a profile
 * through the library's own path takes its goals, ticks, journal and settings -- and only its.
 */
class ForgetGoalsJvmTest {
    private val h = GoalHarness()
    private val auxDb: GizaDatabase = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())

    @AfterTest
    fun closeDb() {
        h.close()
        auxDb.close()
    }

    private suspend fun fill(identity: Identity) {
        h.identity.value = identity
        val id = h.threadChart()
        val routine = h.repository.setAction(id, Ow64Fixtures.KARMA, 4, CellDraft(text = "Stretch", kind = ActionKind.ROUTINE))
        h.repository.tick(routine, h.repository.today(), true)
        h.repository.putJournal(h.repository.today(), "Stretched", "", "")
        h.repository.setView(GoalView.LIST)
    }

    @Test
    fun `forgetting the first profile takes its goals and leaves the second's`(): Unit = runBlocking {
        fill(h.me)
        fill(h.other)

        DatabaseNostrRepository(
            database = auxDb,
            scope = CoroutineScope(Dispatchers.Default),
            activeIdentity = MutableStateFlow(null),
            lifecycleHooks = ProductLifecycleHooks { h.db },
        ).forgetLocalAccount(h.me.nostrPublicKey)

        h.identity.value = h.me
        val gone = h.repository.book()
        assertEquals(0, gone.goals.size)
        assertEquals(0, gone.pillars.size)
        assertEquals(0, gone.actions.size)
        assertEquals(0, gone.checks.size)
        assertEquals(emptyList(), h.repository.observeJournal().first())
        assertEquals(GoalView.GRID, h.repository.observeView().first())

        h.identity.value = h.other
        val kept = h.repository.book()
        assertEquals(1, kept.goals.size)
        assertEquals(8, kept.pillars.size)
        assertEquals(5, kept.actions.size)
        assertEquals(1, kept.checks.size)
        assertEquals(1, h.repository.observeJournal().first().size)
        assertEquals(GoalView.LIST, h.repository.observeView().first())
    }
}
