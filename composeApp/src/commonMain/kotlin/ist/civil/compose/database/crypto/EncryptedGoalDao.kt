package ist.civil.compose.database.crypto

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.dao.GoalDao
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.database.model.ProductSetting
import ist.civil.compose.database.model.RoutineCheck
import mobi.giza.compose.security.DatabaseSecretCipher
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Seals everything a person typed about their goals (docs/harada-method.md, D4), bound to table,
 * column and row id, so a value cannot be moved to another row or column and still open.
 */
internal object GoalSecretCodec {
    private fun DatabaseSecretCipher.s(v: String, table: String, column: String, row: String) =
        encryptText(v, table, column, row)

    private fun DatabaseSecretCipher.o(v: String, table: String, column: String, row: String) =
        decryptText(v, table, column, row)

    fun seal(c: DatabaseSecretCipher, table: String, column: String, row: String, v: String?): String? =
        v?.let { c.s(it, table, column, row) }

    fun open(c: DatabaseSecretCipher, table: String, column: String, row: String, v: String?): String? =
        v?.let { c.o(it, table, column, row) }

    fun encrypt(c: DatabaseSecretCipher, g: Goal): Goal = g.copy(
        title = c.s(g.title, "Goal", "title", g.id),
        why = seal(c, "Goal", "why", g.id, g.why),
        measure = seal(c, "Goal", "measure", g.id, g.measure),
        serves = seal(c, "Goal", "serves", g.id, g.serves),
        obstacles = seal(c, "Goal", "obstacles", g.id, g.obstacles),
        targetDate = seal(c, "Goal", "targetDate", g.id, g.targetDate),
    )

    fun decrypt(c: DatabaseSecretCipher, g: Goal): Goal = g.copy(
        title = c.o(g.title, "Goal", "title", g.id),
        why = open(c, "Goal", "why", g.id, g.why),
        measure = open(c, "Goal", "measure", g.id, g.measure),
        serves = open(c, "Goal", "serves", g.id, g.serves),
        obstacles = open(c, "Goal", "obstacles", g.id, g.obstacles),
        targetDate = open(c, "Goal", "targetDate", g.id, g.targetDate),
    )

    fun encrypt(c: DatabaseSecretCipher, p: GoalPillar) = p.copy(title = c.s(p.title, "GoalPillar", "title", p.id))

    fun decrypt(c: DatabaseSecretCipher, p: GoalPillar) = p.copy(title = c.o(p.title, "GoalPillar", "title", p.id))

    fun encrypt(c: DatabaseSecretCipher, a: GoalAction) = a.copy(
        title = c.s(a.title, "GoalAction", "title", a.id),
        dueOn = seal(c, "GoalAction", "dueOn", a.id, a.dueOn),
        doneOn = seal(c, "GoalAction", "doneOn", a.id, a.doneOn),
    )

    fun decrypt(c: DatabaseSecretCipher, a: GoalAction) = a.copy(
        title = c.o(a.title, "GoalAction", "title", a.id),
        dueOn = open(c, "GoalAction", "dueOn", a.id, a.dueOn),
        doneOn = open(c, "GoalAction", "doneOn", a.id, a.doneOn),
    )

    fun encrypt(c: DatabaseSecretCipher, j: JournalEntry) = j.copy(
        wentWell = seal(c, "JournalEntry", "wentWell", j.id, j.wentWell),
        toImprove = seal(c, "JournalEntry", "toImprove", j.id, j.toImprove),
        tomorrow = seal(c, "JournalEntry", "tomorrow", j.id, j.tomorrow),
    )

    fun decrypt(c: DatabaseSecretCipher, j: JournalEntry) = j.copy(
        wentWell = open(c, "JournalEntry", "wentWell", j.id, j.wentWell),
        toImprove = open(c, "JournalEntry", "toImprove", j.id, j.toImprove),
        tomorrow = open(c, "JournalEntry", "tomorrow", j.id, j.tomorrow),
    )
}

/**
 * A person's goals, sealed at rest: the only way to [GoalDao]. Every write runs in the product
 * database's fenced write transaction, so forgetting the profile part-way through refuses it.
 */
class EncryptedGoalDao internal constructor(
    private val database: CivilistProductDatabase,
    private val delegate: GoalDao,
    private val holder: ProductDatabaseSecretCipherHolder,
) {
    private suspend fun cipher() = holder.ensureReady(database)

    private suspend fun <T> write(owner: HexKey, block: suspend () -> T): T =
        database.withWriteTransaction(owner, block = block)

    // Goals

    fun observeGoals(owner: HexKey): Flow<List<Goal>> =
        delegate.observeGoals(owner).map { list -> holder.requireCipher().let { c -> list.map { GoalSecretCodec.decrypt(c, it) } } }

    suspend fun getGoals(owner: HexKey): List<Goal> {
        val c = cipher()
        return delegate.getGoals(owner).map { GoalSecretCodec.decrypt(c, it) }
    }

    suspend fun getGoal(owner: HexKey, id: String): Goal? = delegate.getGoal(owner, id)?.let { GoalSecretCodec.decrypt(cipher(), it) }

    suspend fun insertGoal(goal: Goal) = write(goal.ownerPubKey) {
        delegate.insertGoal(GoalSecretCodec.encrypt(holder.requireCipher(), goal))
    }

    /** Rewrites what the person typed about [goal]; its status, focus and position are left alone. */
    suspend fun updateGoalText(goal: Goal, at: Instant): Int = write(goal.ownerPubKey) {
        val sealed = GoalSecretCodec.encrypt(holder.requireCipher(), goal)
        delegate.updateGoalText(
            owner = goal.ownerPubKey,
            id = goal.id,
            title = sealed.title,
            why = sealed.why,
            measure = sealed.measure,
            serves = sealed.serves,
            obstacles = sealed.obstacles,
            targetDate = sealed.targetDate,
            at = at,
        )
    }

    suspend fun setGoalStatus(owner: HexKey, id: String, status: GoalStatus, achievedAt: Instant?, at: Instant) =
        write(owner) { delegate.setGoalStatus(owner, id, status, achievedAt, at) }

    /** Makes [id] the owner's one focus, or clears it when [id] is null (D1). */
    suspend fun setFocus(owner: HexKey, id: String?) = write(owner) {
        delegate.clearFocus(owner)
        if (id != null) delegate.markFocus(owner, id) else 0
    }

    suspend fun setGoalPosition(owner: HexKey, id: String, position: Int) =
        write(owner) { delegate.setGoalPosition(owner, id, position) }

    suspend fun deleteGoal(owner: HexKey, id: String) = write(owner) { delegate.deleteGoal(owner, id) }

    // Pillars

    fun observePillars(owner: HexKey): Flow<List<GoalPillar>> =
        delegate.observePillars(owner).map { list -> holder.requireCipher().let { c -> list.map { GoalSecretCodec.decrypt(c, it) } } }

    suspend fun getPillars(owner: HexKey): List<GoalPillar> {
        val c = cipher()
        return delegate.getPillars(owner).map { GoalSecretCodec.decrypt(c, it) }
    }

    suspend fun getPillarsOf(owner: HexKey, goalId: String): List<GoalPillar> {
        val c = cipher()
        return delegate.getPillarsOf(owner, goalId).map { GoalSecretCodec.decrypt(c, it) }
    }

    suspend fun getPillar(owner: HexKey, id: String): GoalPillar? =
        delegate.getPillar(owner, id)?.let { GoalSecretCodec.decrypt(cipher(), it) }

    suspend fun insertPillar(pillar: GoalPillar) = write(pillar.ownerPubKey) {
        delegate.insertPillar(GoalSecretCodec.encrypt(holder.requireCipher(), pillar))
    }

    suspend fun updatePillarTitle(pillar: GoalPillar, at: Instant) = write(pillar.ownerPubKey) {
        delegate.updatePillarTitle(pillar.ownerPubKey, pillar.id, GoalSecretCodec.encrypt(holder.requireCipher(), pillar).title, at)
    }

    suspend fun setPillarPosition(owner: HexKey, id: String, position: Int, at: Instant) =
        write(owner) { delegate.setPillarPosition(owner, id, position, at) }

    suspend fun deletePillar(owner: HexKey, id: String) = write(owner) { delegate.deletePillar(owner, id) }

    // Actions

    fun observeActions(owner: HexKey): Flow<List<GoalAction>> =
        delegate.observeActions(owner).map { list -> holder.requireCipher().let { c -> list.map { GoalSecretCodec.decrypt(c, it) } } }

    suspend fun getActions(owner: HexKey): List<GoalAction> {
        val c = cipher()
        return delegate.getActions(owner).map { GoalSecretCodec.decrypt(c, it) }
    }

    suspend fun getActionsOf(owner: HexKey, pillarId: String): List<GoalAction> {
        val c = cipher()
        return delegate.getActionsOf(owner, pillarId).map { GoalSecretCodec.decrypt(c, it) }
    }

    suspend fun getAction(owner: HexKey, id: String): GoalAction? =
        delegate.getAction(owner, id)?.let { GoalSecretCodec.decrypt(cipher(), it) }

    suspend fun insertAction(action: GoalAction) = write(action.ownerPubKey) {
        delegate.insertAction(GoalSecretCodec.encrypt(holder.requireCipher(), action))
    }

    /** Rewrites [action]'s text, kind and schedule; its pillar and position are left alone. */
    suspend fun updateAction(action: GoalAction, at: Instant): Int = write(action.ownerPubKey) {
        val sealed = GoalSecretCodec.encrypt(holder.requireCipher(), action)
        delegate.updateAction(
            owner = action.ownerPubKey,
            id = action.id,
            title = sealed.title,
            kind = sealed.kind,
            dueOn = sealed.dueOn,
            doneOn = sealed.doneOn,
            weekdays = sealed.weekdays,
            routineSince = sealed.routineSince,
            at = at,
        )
    }

    suspend fun setActionPosition(owner: HexKey, id: String, position: Int, at: Instant) =
        write(owner) { delegate.setActionPosition(owner, id, position, at) }

    suspend fun deleteAction(owner: HexKey, id: String) = write(owner) { delegate.deleteAction(owner, id) }

    // Ticks: nothing in them is typed.

    fun observeChecks(owner: HexKey): Flow<List<RoutineCheck>> = delegate.observeChecks(owner)

    suspend fun getChecks(owner: HexKey): List<RoutineCheck> = delegate.getChecks(owner)

    suspend fun countChecks(owner: HexKey, actionId: String): Int = delegate.countChecks(owner, actionId)

    suspend fun insertCheck(check: RoutineCheck): Long = write(check.ownerPubKey) { delegate.insertCheck(check) }

    suspend fun deleteCheck(owner: HexKey, actionId: String, day: String) =
        write(owner) { delegate.deleteCheck(owner, actionId, day) }

    suspend fun deleteChecksOf(owner: HexKey, actionId: String) = write(owner) { delegate.deleteChecksOf(owner, actionId) }

    // Journal

    fun observeJournal(owner: HexKey): Flow<List<JournalEntry>> =
        delegate.observeJournal(owner).map { list -> holder.requireCipher().let { c -> list.map { GoalSecretCodec.decrypt(c, it) } } }

    suspend fun getJournal(owner: HexKey): List<JournalEntry> {
        val c = cipher()
        return delegate.getJournal(owner).map { GoalSecretCodec.decrypt(c, it) }
    }

    suspend fun getJournalEntry(owner: HexKey, day: String): JournalEntry? =
        delegate.getJournalEntry(owner, day)?.let { GoalSecretCodec.decrypt(cipher(), it) }

    /**
     * Writes the day's entry: the existing one for its day if there is one, else [entry] as new. An
     * entry with all three prompts empty is no entry, so it deletes the day's row rather than
     * leaving the day reading as written.
     */
    suspend fun putJournalEntry(entry: JournalEntry, at: Instant) = write(entry.ownerPubKey) {
        if (entry.wentWell == null && entry.toImprove == null && entry.tomorrow == null) {
            delegate.deleteJournalEntry(entry.ownerPubKey, entry.day)
            return@write
        }
        val existing = delegate.getJournalEntry(entry.ownerPubKey, entry.day)
        val row = existing?.let { entry.copy(id = it.id, createdAt = it.createdAt) } ?: entry
        val sealed = GoalSecretCodec.encrypt(holder.requireCipher(), row)
        if (existing == null) {
            delegate.insertJournalEntry(sealed.copy(updatedAt = at))
        } else {
            delegate.updateJournalEntry(row.ownerPubKey, row.id, sealed.wentWell, sealed.toImprove, sealed.tomorrow, at)
        }
    }

    // Settings: in the clear (D18).

    suspend fun getSetting(owner: HexKey, key: String): String? = delegate.getSetting(owner, key)?.value

    fun observeSetting(owner: HexKey, key: String): Flow<String?> = delegate.observeSetting(owner, key).map { it?.value }

    suspend fun putSetting(owner: HexKey, key: String, value: String, at: Instant) =
        write(owner) { delegate.putSetting(ProductSetting(owner, key, value, at)) }
}
