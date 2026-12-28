package ist.civil.compose.database.repository

import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import ist.civil.compose.database.model.GoalStatus
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.database.model.RoutineCheck
import ist.civil.compose.goals.CellDraft
import ist.civil.compose.goals.GoalDraft
import ist.civil.compose.goals.GoalView
import ist.civil.compose.goals.Ow64Grid
import ist.civil.compose.repository.ClearImpact
import ist.civil.compose.repository.GoalBook
import ist.civil.compose.repository.GoalRepository
import mobi.giza.compose.identity.Identity
import kotlin.time.Clock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.delay
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** A profile's goals in `civilist-product.db` (docs/harada-method.md, Phase 2). */
class DatabaseGoalRepository(
    private val database: CivilistProductDatabase,
    private val activeIdentity: StateFlow<Identity?>,
    private val clock: Clock = Clock.System,
    private val timeZone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    /**
     * When to look at the date again. By default just after each local midnight, and at least hourly
     * so a change of time zone or clock is noticed too. Tests pass their own, to cross midnight
     * without waiting for it.
     */
    dayTicks: Flow<Unit>? = null,
) : GoalRepository {
    private val dayTicks: Flow<Unit> = dayTicks ?: flow {
        while (true) {
            val now = clock.now()
            val zone = timeZone()
            val nextMidnight = now.toLocalDateTime(zone).date.plus(DatePeriod(days = 1)).atStartOfDayIn(zone)
            delay((nextMidnight - now).coerceIn(1.seconds, 1.hours) + 1.seconds)
            emit(Unit)
        }
    }

    override fun observeToday(): Flow<LocalDate> =
        merge(flowOf(Unit), dayTicks).map { today() }.distinctUntilChanged()
    private val dao get() = database.goalDao()

    override val ownerPubKey: HexKey? get() = activeIdentity.value?.nostrPublicKey

    private fun owner(): HexKey = ownerPubKey ?: throw IllegalStateException("No profile is open")

    override fun today(): LocalDate = clock.now().toLocalDateTime(timeZone()).date

    private fun newId(): String = RandomInstance.bytes(32).toHexKey()

    /** Opens the cipher before a transaction, so nothing inside one has to open a reader. */
    private suspend fun <T> transaction(owner: HexKey, block: suspend () -> T): T {
        database.secretCipherHolder.ensureReady(database)
        return database.withWriteTransaction(owner, block = block)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> perOwner(none: T, flow: (HexKey) -> Flow<T>): Flow<T> =
        activeIdentity.map { it?.nostrPublicKey }.flatMapLatest { owner -> if (owner == null) flowOf(none) else flow(owner) }

    override fun observeBook(): Flow<GoalBook> = perOwner(GoalBook(ownerPubKey = null)) { owner ->
        combine(
            dao.observeGoals(owner),
            dao.observePillars(owner),
            dao.observeActions(owner),
            dao.observeChecks(owner),
        ) { goals, pillars, actions, checks -> GoalBook(owner, goals, pillars, actions, checks) }
    }

    override suspend fun book(): GoalBook {
        val owner = ownerPubKey ?: return GoalBook(ownerPubKey = null)
        return GoalBook(owner, dao.getGoals(owner), dao.getPillars(owner), dao.getActions(owner), dao.getChecks(owner))
    }

    // Goals

    override suspend fun createGoal(draft: GoalDraft): String {
        require(draft.canSave) { "a goal has a title within its limits" }
        val owner = owner()
        val id = newId()
        transaction(owner) {
            val goals = dao.getGoals(owner)
            val now = clock.now()
            dao.insertGoal(
                Goal(
                    id = id,
                    ownerPubKey = owner,
                    title = draft.title.trim(),
                    why = GoalDraft.blankToNull(draft.why),
                    measure = GoalDraft.blankToNull(draft.measure),
                    serves = GoalDraft.blankToNull(draft.serves),
                    obstacles = GoalDraft.blankToNull(draft.obstacles),
                    targetDate = draft.targetDate?.toString(),
                    position = (goals.maxOfOrNull { it.position } ?: -1) + 1,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            if (goals.none { it.isFocus && it.status == GoalStatus.ACTIVE }) dao.setFocus(owner, id)
        }
        return id
    }

    override suspend fun editGoal(goalId: String, draft: GoalDraft): Boolean {
        require(draft.canSave) { "a goal has a title within its limits" }
        val owner = owner()
        return transaction(owner) {
            val goal = dao.getGoal(owner, goalId) ?: return@transaction false
            dao.updateGoalText(
                goal.copy(
                    title = draft.title.trim(),
                    why = GoalDraft.blankToNull(draft.why),
                    measure = GoalDraft.blankToNull(draft.measure),
                    serves = GoalDraft.blankToNull(draft.serves),
                    obstacles = GoalDraft.blankToNull(draft.obstacles),
                    targetDate = draft.targetDate?.toString(),
                ),
                clock.now(),
            ) > 0
        }
    }

    override suspend fun makeFocus(goalId: String): Boolean {
        val owner = owner()
        return transaction(owner) {
            val goal = dao.getGoal(owner, goalId)?.takeIf { it.status == GoalStatus.ACTIVE } ?: return@transaction false
            dao.setFocus(owner, goal.id) > 0
        }
    }

    /** Leaves [goalId]'s status as [status], passing the focus on when it held it (D1). */
    private suspend fun leaveActive(goalId: String, status: GoalStatus): Boolean {
        val owner = owner()
        return transaction(owner) {
            val goal = dao.getGoal(owner, goalId) ?: return@transaction false
            val now = clock.now()
            dao.setGoalStatus(owner, goalId, status, achievedAt = now.takeIf { status == GoalStatus.ACHIEVED }, at = now)
            if (goal.isFocus) passFocusOn(owner, except = goalId)
            true
        }
    }

    private suspend fun passFocusOn(owner: HexKey, except: String) {
        val next = dao.getGoals(owner).firstOrNull { it.id != except && it.status == GoalStatus.ACTIVE }
        dao.setFocus(owner, next?.id)
    }

    override suspend fun markAchieved(goalId: String): Boolean = leaveActive(goalId, GoalStatus.ACHIEVED)

    override suspend fun archive(goalId: String): Boolean = leaveActive(goalId, GoalStatus.ARCHIVED)

    override suspend fun restore(goalId: String): Boolean {
        val owner = owner()
        return transaction(owner) {
            dao.getGoal(owner, goalId) ?: return@transaction false
            dao.setGoalStatus(owner, goalId, GoalStatus.ACTIVE, achievedAt = null, at = clock.now())
            if (dao.getGoals(owner).none { it.isFocus && it.status == GoalStatus.ACTIVE }) dao.setFocus(owner, goalId)
            true
        }
    }

    override suspend fun deleteGoal(goalId: String): Boolean {
        val owner = owner()
        return transaction(owner) {
            val goal = dao.getGoal(owner, goalId) ?: return@transaction false
            dao.deleteGoal(owner, goalId)
            if (goal.isFocus) passFocusOn(owner, except = goalId)
            true
        }
    }

    // Pillars

    private suspend fun pillarAt(owner: HexKey, goalId: String, position: Int): GoalPillar? =
        dao.getPillarsOf(owner, goalId).firstOrNull { it.position == position }

    private fun requirePosition(position: Int) = require(position in Ow64Grid.POSITIONS) { "a position is 0..7, not $position" }

    override suspend fun setPillar(goalId: String, position: Int, title: String): String {
        requirePosition(position)
        val text = title.trim()
        require(text.isNotEmpty() && text.length <= ist.civil.compose.goals.GoalLimits.CELL) { "a pillar has a short name" }
        val owner = owner()
        return transaction(owner) {
            requireNotNull(dao.getGoal(owner, goalId)) { "no such goal" }
            val existing = pillarAt(owner, goalId, position)
            val now = clock.now()
            if (existing != null) {
                dao.updatePillarTitle(existing.copy(title = text), now)
                existing.id
            } else {
                val id = newId()
                dao.insertPillar(GoalPillar(id, owner, goalId, position, text, now, now))
                id
            }
        }
    }

    override suspend fun clearPillar(goalId: String, position: Int): Boolean {
        val owner = owner()
        return transaction(owner) {
            val pillar = pillarAt(owner, goalId, position) ?: return@transaction false
            dao.deletePillar(owner, pillar.id) > 0
        }
    }

    override suspend fun swapPillars(goalId: String, from: Int, to: Int) {
        requirePosition(from)
        requirePosition(to)
        if (from == to) return
        val owner = owner()
        transaction(owner) {
            val a = pillarAt(owner, goalId, from)
            val b = pillarAt(owner, goalId, to)
            val now = clock.now()
            // Through a free position, so the unique index never sees two at once.
            a?.let { dao.setPillarPosition(owner, it.id, TEMP_POSITION, now) }
            b?.let { dao.setPillarPosition(owner, it.id, from, now) }
            a?.let { dao.setPillarPosition(owner, it.id, to, now) }
        }
    }

    // Actions

    private suspend fun requirePillar(owner: HexKey, goalId: String, pillarPosition: Int): GoalPillar =
        requireNotNull(pillarAt(owner, goalId, pillarPosition)) { "an action belongs to a pillar" }

    private suspend fun actionAt(owner: HexKey, pillarId: String, position: Int): GoalAction? =
        dao.getActionsOf(owner, pillarId).firstOrNull { it.position == position }

    override suspend fun setAction(goalId: String, pillarPosition: Int, position: Int, draft: CellDraft): String {
        requirePosition(pillarPosition)
        requirePosition(position)
        require(draft.canSave) { "an action has a short text, and a routine at least one day" }
        val owner = owner()
        return transaction(owner) {
            val pillar = requirePillar(owner, goalId, pillarPosition)
            val existing = actionAt(owner, pillar.id, position)
            val now = clock.now()
            val today = today().toString()
            // D7: a routine made an idea or a task keeps its ticks, its days and the day it first
            // became a routine, so making it a routine again loses nothing -- its history still
            // counts in rates, streaks and the month sheet.
            val routineSince = if (draft.kind == ActionKind.ROUTINE) existing?.routineSince ?: today else existing?.routineSince
            val weekdays = if (draft.kind == ActionKind.ROUTINE) draft.weekdays else existing?.weekdays
            val action = GoalAction(
                id = existing?.id ?: newId(),
                ownerPubKey = owner,
                pillarId = pillar.id,
                position = position,
                title = draft.text.trim(),
                kind = draft.kind,
                dueOn = draft.dueOn?.toString().takeIf { draft.kind == ActionKind.TASK },
                doneOn = existing?.doneOn.takeIf { draft.kind == ActionKind.TASK && existing?.kind == ActionKind.TASK },
                weekdays = weekdays,
                routineSince = routineSince,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now,
            )
            if (existing == null) dao.insertAction(action) else dao.updateAction(action, now)
            action.id
        }
    }

    override suspend fun clearAction(goalId: String, pillarPosition: Int, position: Int): Boolean {
        val owner = owner()
        return transaction(owner) {
            val pillar = pillarAt(owner, goalId, pillarPosition) ?: return@transaction false
            val action = actionAt(owner, pillar.id, position) ?: return@transaction false
            dao.deleteAction(owner, action.id) > 0
        }
    }

    override suspend fun swapActions(goalId: String, pillarPosition: Int, from: Int, to: Int) {
        requirePosition(from)
        requirePosition(to)
        if (from == to) return
        val owner = owner()
        transaction(owner) {
            val pillar = requirePillar(owner, goalId, pillarPosition)
            val a = actionAt(owner, pillar.id, from)
            val b = actionAt(owner, pillar.id, to)
            val now = clock.now()
            a?.let { dao.setActionPosition(owner, it.id, TEMP_POSITION, now) }
            b?.let { dao.setActionPosition(owner, it.id, from, now) }
            a?.let { dao.setActionPosition(owner, it.id, to, now) }
        }
    }

    override suspend fun clearImpact(goalId: String, pillarPosition: Int, actionPosition: Int?): ClearImpact {
        val owner = owner()
        val pillar = pillarAt(owner, goalId, pillarPosition) ?: return ClearImpact(0, 0)
        val actions = dao.getActionsOf(owner, pillar.id).filter { actionPosition == null || it.position == actionPosition }
        return ClearImpact(
            actions = if (actionPosition == null) actions.size else 0,
            ticks = actions.sumOf { dao.countChecks(owner, it.id) },
        )
    }

    override suspend fun setTaskDone(actionId: String, done: Boolean): Boolean {
        val owner = owner()
        return transaction(owner) {
            val action = dao.getAction(owner, actionId)?.takeIf { it.kind == ActionKind.TASK } ?: return@transaction false
            dao.updateAction(action.copy(doneOn = if (done) today().toString() else null), clock.now()) > 0
        }
    }

    // Ticks

    override suspend fun tick(actionId: String, day: LocalDate, checked: Boolean) {
        require(day <= today()) { "a day that has not come cannot be ticked" }
        val owner = owner()
        transaction(owner) {
            val action = requireNotNull(dao.getAction(owner, actionId)) { "no such action" }
            if (checked) {
                require(action.kind == ActionKind.ROUTINE) { "only a routine is ticked" }
                dao.insertCheck(RoutineCheck(actionId, day.toString(), owner, clock.now()))
            } else {
                dao.deleteCheck(owner, actionId, day.toString())
            }
        }
    }

    // Journal

    override fun observeJournal(): Flow<List<JournalEntry>> = perOwner(emptyList()) { dao.observeJournal(it) }

    override suspend fun putJournal(day: LocalDate, wentWell: String, toImprove: String, tomorrow: String) {
        require(day <= today()) { "a day that has not come has no entry" }
        val limit = ist.civil.compose.goals.GoalLimits.TEXT
        require(listOf(wentWell, toImprove, tomorrow).all { it.trim().length <= limit }) { "an entry's prompts are within their limit" }
        val owner = owner()
        val now = clock.now()
        transaction(owner) {
            dao.putJournalEntry(
                JournalEntry(
                    id = newId(),
                    ownerPubKey = owner,
                    day = day.toString(),
                    wentWell = GoalDraft.blankToNull(wentWell),
                    toImprove = GoalDraft.blankToNull(toImprove),
                    tomorrow = GoalDraft.blankToNull(tomorrow),
                    createdAt = now,
                    updatedAt = now,
                ),
                now,
            )
        }
    }

    // The view (D18)

    override fun observeView(): Flow<GoalView> =
        perOwner(GoalView.GRID) { owner -> dao.observeSetting(owner, GoalView.SETTING_KEY).map { GoalView.fromStored(it) } }

    override suspend fun setView(view: GoalView) {
        val owner = owner()
        dao.putSetting(owner, GoalView.SETTING_KEY, view.stored, clock.now())
    }

    private companion object {
        const val TEMP_POSITION = -1
    }
}
