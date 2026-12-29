package ist.civil.compose.database.dao

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.database.model.RoutineCheck
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * `CivilistProductDatabase` v2's goal tables on their own (docs/harada-method.md, Phase 1): owner
 * scoping, the cascades, the unique positions, and sealing at rest.
 */
class GoalDaoJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())

    @AfterTest
    fun closeDb() = db.close()

    private val dao get() = db.goalDao()
    private val me = KeyPair().pubKey.toHexKey()
    private val other = KeyPair().pubKey.toHexKey()
    private val at = Instant.fromEpochSeconds(1_798_000_000)

    private suspend fun chart(owner: String = me, goalId: String = "g1") {
        dao.insertGoal(Goal(id = goalId, ownerPubKey = owner, title = "#1 pick, 8 teams", why = "To play"))
        dao.insertPillar(GoalPillar(id = "$goalId-p6", ownerPubKey = owner, goalId = goalId, position = 6, title = "Karma"))
        dao.insertAction(
            GoalAction(
                id = "$goalId-a1",
                ownerPubKey = owner,
                pillarId = "$goalId-p6",
                position = 1,
                title = "Pick up litter",
                kind = ActionKind.ROUTINE,
                weekdays = 0b1111111,
                routineSince = "2026-12-01",
            ),
        )
        dao.insertCheck(RoutineCheck(actionId = "$goalId-a1", day = "2026-12-28", ownerPubKey = owner, checkedAt = at))
    }

    @Test
    fun `a second profile's goals are invisible and untouchable`(): Unit = runBlocking {
        chart()
        chart(owner = other, goalId = "g2")

        assertEquals(listOf("g1"), dao.getGoals(me).map { it.id })
        assertEquals(listOf("g1"), dao.observeGoals(me).first().map { it.id })
        assertNull(dao.getGoal(me, "g2"))
        assertEquals(listOf("g1-p6"), dao.getPillars(me).map { it.id })
        assertEquals(listOf("g1-a1"), dao.getActions(me).map { it.id })
        assertEquals(listOf("g1-a1"), dao.getChecks(me).map { it.actionId })
        assertEquals(0, dao.deleteGoal(me, "g2"), "one owner deleted another's goal")
        assertEquals(0, dao.updatePillarTitle(dao.getPillar(other, "g2-p6")!!.copy(ownerPubKey = me, title = "Mine"), at))
        assertEquals("Karma", dao.getPillar(other, "g2-p6")?.title)
    }

    @Test
    fun `deleting a goal takes its pillars, actions and ticks, and not the journal`(): Unit = runBlocking {
        chart()
        dao.putJournalEntry(JournalEntry(id = "j1", ownerPubKey = me, day = "2026-12-28", wentWell = "Ran"), at)

        dao.deleteGoal(me, "g1")

        assertEquals(emptyList(), dao.getPillars(me))
        assertEquals(emptyList(), dao.getActions(me))
        assertEquals(emptyList(), dao.getChecks(me))
        assertEquals("Ran", dao.getJournalEntry(me, "2026-12-28")?.wentWell)
    }

    @Test
    fun `positions are unique within a goal and within a pillar`(): Unit = runBlocking {
        chart()
        assertFails("two pillars at position 6") {
            dao.insertPillar(GoalPillar(id = "p-dup", ownerPubKey = me, goalId = "g1", position = 6, title = "Luck"))
        }
        assertFails("two actions at position 1") {
            dao.insertAction(GoalAction(id = "a-dup", ownerPubKey = me, pillarId = "g1-p6", position = 1, title = "Be positive"))
        }
        // The same positions in another goal are fine.
        dao.insertGoal(Goal(id = "g3", ownerPubKey = me, title = "Run a marathon"))
        dao.insertPillar(GoalPillar(id = "g3-p6", ownerPubKey = me, goalId = "g3", position = 6, title = "Rest"))
    }

    @Test
    fun `what a person typed is ciphertext in SQLite`(): Unit = runBlocking {
        chart()
        dao.putJournalEntry(JournalEntry(id = "j1", ownerPubKey = me, day = "2026-12-28", toImprove = "Sleep earlier"), at)
        val raw = db.rawGoalDao()

        val goal = raw.getGoal(me, "g1")!!
        assertFalse("pick" in goal.title)
        assertFalse("play" in goal.why!!)
        assertFalse("Karma" in raw.getPillar(me, "g1-p6")!!.title)
        assertFalse("litter" in raw.getAction(me, "g1-a1")!!.title)
        assertFalse("Sleep" in raw.getJournalEntry(me, "2026-12-28")!!.toImprove!!)
        // What the app sets is in the clear (D5).
        assertEquals("2026-12-01", raw.getAction(me, "g1-a1")!!.routineSince)
        assertEquals("2026-12-28", raw.getJournalEntry(me, "2026-12-28")!!.day)
    }

    @Test
    fun `a day has one journal entry, rewritten in place`(): Unit = runBlocking {
        dao.putJournalEntry(JournalEntry(id = "j1", ownerPubKey = me, day = "2026-12-28", wentWell = "Ran"), at)
        dao.putJournalEntry(JournalEntry(id = "j2", ownerPubKey = me, day = "2026-12-28", wentWell = "Ran 5km"), at)

        val journal = dao.getJournal(me)
        assertEquals(1, journal.size)
        assertEquals("j1", journal.single().id)
        assertEquals("Ran 5km", journal.single().wentWell)
    }

    @Test
    fun `a setting is one profile's own`(): Unit = runBlocking {
        dao.putSetting(me, "goals.view", "list", at)
        dao.putSetting(other, "goals.view", "grid", at)
        dao.putSetting(me, "goals.view", "grid", at)

        assertEquals("grid", dao.getSetting(me, "goals.view"))
        assertEquals("grid", dao.getSetting(other, "goals.view"))
        dao.putSetting(other, "goals.view", "list", at)
        assertEquals("grid", dao.getSetting(me, "goals.view"))
    }

    @Test
    fun `forgetting a profile takes its goals, journal and settings and leaves another's`(): Unit = runBlocking {
        chart()
        chart(owner = other, goalId = "g2")
        dao.putJournalEntry(JournalEntry(id = "j1", ownerPubKey = me, day = "2026-12-28", wentWell = "Ran"), at)
        dao.putSetting(me, "goals.view", "list", at)
        dao.putSetting(other, "goals.view", "list", at)

        db.forgetOwner(me)

        assertEquals(emptyList(), dao.getGoals(me))
        assertEquals(emptyList(), dao.getChecks(me))
        assertEquals(emptyList(), dao.getJournal(me))
        assertNull(dao.getSetting(me, "goals.view"))
        assertEquals(listOf("g2"), dao.getGoals(other).map { it.id })
        assertEquals(1, dao.getChecks(other).size)
        assertEquals("list", dao.getSetting(other, "goals.view"))

        db.wipeData()
        assertEquals(emptyList(), dao.getGoals(other))
        assertNull(dao.getSetting(other, "goals.view"))
    }
}
