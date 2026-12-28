package ist.civil.compose.database

import androidx.room3.AutoMigration
import androidx.room3.ColumnTypeConverters
import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.Transactor
import androidx.room3.immediateTransaction
import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import mobi.giza.compose.database.converters.GizaConverters
import ist.civil.compose.database.crypto.EncryptedAssetDao
import ist.civil.compose.database.crypto.EncryptedGoalDao
import ist.civil.compose.database.crypto.ProductDatabaseSecretCipherHolder
import ist.civil.compose.database.dao.AssetDao
import ist.civil.compose.database.dao.GoalDao
import ist.civil.compose.database.model.Asset
import ist.civil.compose.database.model.AssetAttestation
import ist.civil.compose.database.model.AssetCategory
import ist.civil.compose.database.model.AssetLabel
import ist.civil.compose.database.model.AssetLabelRelation
import ist.civil.compose.database.model.Goal
import ist.civil.compose.database.model.GoalAction
import ist.civil.compose.database.model.GoalPillar
import ist.civil.compose.database.model.JournalEntry
import ist.civil.compose.database.model.ProductSetting
import ist.civil.compose.database.model.RoutineCheck
import ist.civil.compose.database.model.ProductMaintenanceState
import mobi.giza.compose.security.DatabaseSecretKeyException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Thrown when an in-flight product database write is fenced by a concurrent or pending
 * [CivilistProductDatabase.forgetOwner] or [CivilistProductDatabase.wipeData].
 */
class ProductWriteFencedException(message: String) : IllegalStateException(message)

/**
 * Snapshot of erasure epochs captured before a product database mutation runs. Passed to
 * [CivilistProductDatabase.withWriteTransaction] so any erasure initiated before `COMMIT` aborts
 * and rolls back the write.
 */
class WriteFenceToken internal constructor(
    internal val owner: HexKey?,
    internal val wipeEpoch: Long,
    internal val ownerEpoch: Long,
)

internal class ActiveProductWriteFence(
    val database: CivilistProductDatabase,
    val token: WriteFenceToken,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ActiveProductWriteFence>
}

/**
 * Room database dedicated to civil.ist-only product features: the register of assets
 * (docs/asset-management.md, v1) and goals on a profile (docs/harada-method.md, v2).
 *
 * Kept separate from [GizaDatabase] so upstream protocol schema versions stay 1:1 and never
 * collide with civil.ist product tables across syncs.
 */
@Database(
    entities = [
        Asset::class,
        AssetAttestation::class,
        AssetCategory::class,
        AssetLabel::class,
        AssetLabelRelation::class,
        ProductMaintenanceState::class,
        Goal::class,
        GoalPillar::class,
        GoalAction::class,
        RoutineCheck::class,
        JournalEntry::class,
        ProductSetting::class,
    ],
    version = 2,
    autoMigrations = [
        // Goals on a profile: six new tables, nothing about the register changes.
        AutoMigration(from = 1, to = 2),
    ],
)
@ConstructedBy(CivilistProductDatabaseConstructor::class)
@ColumnTypeConverters(GizaConverters::class)
abstract class CivilistProductDatabase : RoomDatabase() {
    internal lateinit var secretCipherHolder: ProductDatabaseSecretCipherHolder
        private set

    internal fun attachSecretCipherHolder(holder: ProductDatabaseSecretCipherHolder) {
        check(!::secretCipherHolder.isInitialized) { "ProductDatabaseSecretCipherHolder already attached" }
        secretCipherHolder = holder
    }

    internal fun destroySecretKey() {
        if (::secretCipherHolder.isInitialized) {
            secretCipherHolder.destroy()
        }
    }

    private val encryptedAssetDao: AssetDao by lazy {
        EncryptedAssetDao(this, rawAssetDao(), secretCipherHolder)
    }

    internal abstract fun rawAssetDao(): AssetDao

    /** A person's register of assets, sealed at rest (docs/asset-management.md). */
    fun assetDao(): AssetDao = encryptedAssetDao

    internal abstract fun rawGoalDao(): GoalDao

    private val encryptedGoalDao: EncryptedGoalDao by lazy {
        EncryptedGoalDao(this, rawGoalDao(), secretCipherHolder)
    }

    /** A person's goals, their grids, ticks, journal and settings, sealed at rest (docs/harada-method.md). */
    fun goalDao(): EncryptedGoalDao = encryptedGoalDao

    internal var beforeWriteTransactionHookForTest: (suspend () -> Unit)? = null
    internal var beforeWriteCommitHookForTest: (suspend () -> Unit)? = null
    internal var beforeErasureClearHookForTest: (suspend () -> Unit)? = null

    /** Captures a write-fence epoch token for [owner] (or any owner when `null`). */
    fun captureWriteToken(owner: HexKey?): WriteFenceToken =
        secretCipherHolder.captureWriteToken(owner)

    internal fun assertOwnerNotFenced(owner: HexKey) =
        secretCipherHolder.assertOwnerNotFenced(owner)

    /**
     * Executes [block] inside an immediate SQLite write transaction fenced against concurrent or
     * pending [forgetOwner] / [wipeData] calls from entry through immediately before `COMMIT`.
     *
     * Reentrant calls on the same database reuse the outer transaction and validate that any nested
     * owner matches (or is not fenced when the outer scope is owner-agnostic).
     */
    suspend fun <T> withWriteTransaction(
        owner: HexKey?,
        token: WriteFenceToken? = null,
        block: suspend () -> T,
    ): T {
        val activeFence = coroutineContext[ActiveProductWriteFence]
        if (activeFence != null && activeFence.database === this) {
            secretCipherHolder.assertWriteAllowed(activeFence.token)
            if (owner != null) {
                val norm = owner.trim().lowercase()
                if (activeFence.token.owner == null) {
                    secretCipherHolder.assertOwnerNotFenced(norm)
                } else if (activeFence.token.owner != norm) {
                    throw ProductWriteFencedException("Nested product write owner mismatch")
                }
            }
            return block()
        }

        val effectiveToken = token ?: secretCipherHolder.captureWriteToken(owner)
        if (token != null && owner != null && token.owner != null && token.owner != owner.trim().lowercase()) {
            throw ProductWriteFencedException("Write token owner mismatch")
        }
        secretCipherHolder.assertWriteAllowed(effectiveToken)
        secretCipherHolder.ensureReady(this)
        secretCipherHolder.assertWriteAllowed(effectiveToken)
        beforeWriteTransactionHookForTest?.invoke()
        return useWriterConnection { transactor ->
            transactor.immediateTransaction {
                secretCipherHolder.assertWriteAllowed(effectiveToken)
                val result = withContext(ActiveProductWriteFence(this@CivilistProductDatabase, effectiveToken)) {
                    block()
                }
                beforeWriteCommitHookForTest?.invoke()
                secretCipherHolder.assertWriteAllowed(effectiveToken)
                result
            }
        }
    }

    /**
     * Durably records intent to erase [owner]'s civil.ist product records before any credential,
     * preference, or auxiliary table deletion begins. Safe to call repeatedly.
     */
    fun prepareForgetOwner(owner: HexKey) {
        secretCipherHolder.recordPendingOwnerErasure(owner)
    }

    /**
     * Durably records whole-database wipe intent before auxiliary table deletion begins.
     */
    fun prepareWipeData() {
        secretCipherHolder.recordPendingWipeAll()
    }

    /**
     * Deletes every civil.ist product record owned by [owner] and runs verified WAL truncation +
     * `VACUUM` + WAL truncation.
     *
     * Persists the pending erasure durably before touching SQLite and marks `pendingWalScrub = 1`
     * inside the delete transaction so an interruption or busy WAL checkpoint is completed on next
     * open or operation.
     */
    suspend fun forgetOwner(owner: HexKey) {
        val normalized = owner.trim().lowercase()
        val servicedGen = secretCipherHolder.recordPendingOwnerErasure(owner)
        secretCipherHolder.enterActiveOwnerErasure(owner)
        try {
            secretCipherHolder.withMaintenanceLock {
                // Trigger onOpen if not yet open; avoid looping back into servicePendingMaintenance()
                // before our own delete transaction commits.
                useReaderConnection { }
                secretCipherHolder.requireCipher()
                val deleteGen = maxOf(
                    servicedGen,
                    secretCipherHolder.loadPendingState().ownerGenerations[normalized] ?: servicedGen,
                )
                useWriterConnection { transactor ->
                    transactor.immediateTransaction {
                        deleteOwnerInTx(transactor, owner)
                        setPendingWalScrubInTx(transactor, pending = true)
                    }
                    verifyWalTruncateAndVacuumUnderWriterLock(transactor)
                    transactor.immediateTransaction {
                        setPendingWalScrubInTx(transactor, pending = false)
                    }
                }
                beforeErasureClearHookForTest?.invoke()
                // Defense in depth: advance epoch again right before clearing the serviced generation.
                secretCipherHolder.bumpEpochsForPendingMaintenance(wipeAll = false, owners = setOf(owner))
                secretCipherHolder.clearPendingState(
                    servicedWipeGen = null,
                    servicedOwnerGens = mapOf(normalized to deleteGen),
                )
            }
        } finally {
            secretCipherHolder.exitActiveOwnerErasure(owner)
        }
    }

    /**
     * Deletes all civil.ist product tables and verifies `PRAGMA wal_checkpoint(TRUNCATE)` ->
     * `VACUUM` -> `PRAGMA wal_checkpoint(TRUNCATE)`.
     */
    suspend fun wipeData() {
        val servicedWipeGen = secretCipherHolder.recordPendingWipeAll()
        secretCipherHolder.enterActiveWipeAll()
        try {
            secretCipherHolder.withMaintenanceLock {
                useReaderConnection { }
                secretCipherHolder.requireCipher()
                val deleteWipeGen = maxOf(
                    servicedWipeGen,
                    secretCipherHolder.loadPendingState().wipeAllGeneration,
                )
                useWriterConnection { transactor ->
                    transactor.immediateTransaction {
                        deleteAllProductTablesInTx(transactor)
                        setPendingWalScrubInTx(transactor, pending = true)
                    }
                    verifyWalTruncateAndVacuumUnderWriterLock(transactor)
                    transactor.immediateTransaction {
                        setPendingWalScrubInTx(transactor, pending = false)
                    }
                }
                beforeErasureClearHookForTest?.invoke()
                // Defense in depth: advance wipeEpoch again right before clearing the serviced generation.
                secretCipherHolder.bumpEpochsForPendingMaintenance(wipeAll = true, owners = emptySet())
                secretCipherHolder.clearPendingState(servicedWipeGen = deleteWipeGen)
            }
        } finally {
            secretCipherHolder.exitActiveWipeAll()
        }
    }

    internal suspend fun servicePendingMaintenance() {
        // Check active writer transaction before taking maintenanceMutex so a DAO call inside a
        // repository transaction never inverts the writer -> maintenanceMutex lock order.
        val inActiveTx = useWriterConnection { transactor -> transactor.inTransaction() }
        if (inActiveTx) return

        secretCipherHolder.withMaintenanceLock {
            val pending = secretCipherHolder.loadPendingState()
            var skippedDueToActiveTx = false
            useWriterConnection { transactor ->
                if (transactor.inTransaction()) {
                    skippedDueToActiveTx = true
                    return@useWriterConnection
                }
                var needsScrub = readPendingWalScrub(transactor)
                if (!pending.isEmpty) {
                    secretCipherHolder.bumpEpochsForPendingMaintenance(pending.wipeAll, pending.owners)
                    transactor.immediateTransaction {
                        if (pending.wipeAll) {
                            deleteAllProductTablesInTx(transactor)
                        } else {
                            for (owner in pending.owners) {
                                deleteOwnerInTx(transactor, owner)
                            }
                        }
                        setPendingWalScrubInTx(transactor, pending = true)
                    }
                    needsScrub = true
                }
                if (needsScrub) {
                    verifyWalTruncateAndVacuumUnderWriterLock(transactor)
                    transactor.immediateTransaction {
                        setPendingWalScrubInTx(transactor, pending = false)
                    }
                }
            }
            if (skippedDueToActiveTx) return@withMaintenanceLock
            if (!pending.isEmpty) {
                secretCipherHolder.bumpEpochsForPendingMaintenance(pending.wipeAll, pending.owners)
                secretCipherHolder.clearPendingState(
                    servicedWipeGen = pending.wipeAllGeneration.takeIf { it > 0L },
                    servicedOwnerGens = pending.ownerGenerations,
                )
            } else {
                secretCipherHolder.pendingMaintenance = !secretCipherHolder.loadPendingState().isEmpty
            }
        }
    }

    private suspend fun deleteAllProductTablesInTx(transactor: Transactor) {
        transactor.usePrepared("PRAGMA defer_foreign_keys = ON") { it.step() }
        val tables = buildList {
            transactor.usePrepared(
                "SELECT `name` FROM `sqlite_master` " +
                    "WHERE `type` = 'table' " +
                    "AND `name` NOT LIKE 'sqlite_%' " +
                    "AND `name` NOT LIKE 'room_%' " +
                    "AND `name` != '${ProductDatabaseSecretCipherHolder.MAINTENANCE_TABLE}'",
            ) { stmt ->
                while (stmt.step()) {
                    add(stmt.getText(0))
                }
            }
        }
        for (table in tables) {
            val escaped = table.replace("`", "``")
            transactor.usePrepared("DELETE FROM `$escaped`") { it.step() }
        }
    }

    private suspend fun deleteOwnerInTx(transactor: Transactor, owner: HexKey) {
        val raw = rawAssetDao()
        raw.deleteAllAssets(owner)
        raw.deleteAllCategories(owner)
        raw.deleteAllLabels(owner)
        val goals = rawGoalDao()
        goals.deleteAllChecks(owner)
        goals.deleteAllActions(owner)
        goals.deleteAllPillars(owner)
        goals.deleteAllGoals(owner)
        goals.deleteAllJournal(owner)
        goals.deleteAllSettings(owner)
    }

    private suspend fun readPendingWalScrub(transactor: Transactor): Boolean {
        val exists = transactor.usePrepared(
            "SELECT 1 FROM `sqlite_master` WHERE `type` = 'table' AND `name` = '${ProductDatabaseSecretCipherHolder.MAINTENANCE_TABLE}' LIMIT 1",
        ) { it.step() }
        if (!exists) return false
        return transactor.usePrepared(
            "SELECT `pendingWalScrub` FROM `${ProductDatabaseSecretCipherHolder.MAINTENANCE_TABLE}` " +
                "WHERE `id` = ${ProductMaintenanceState.SINGLETON_ID} LIMIT 1",
        ) { stmt ->
            stmt.step() && stmt.getLong(0) != 0L
        }
    }

    private suspend fun setPendingWalScrubInTx(transactor: Transactor, pending: Boolean) {
        val value = if (pending) 1 else 0
        transactor.usePrepared(
            "INSERT OR REPLACE INTO `${ProductDatabaseSecretCipherHolder.MAINTENANCE_TABLE}` " +
                "(`id`, `pendingWalScrub`) VALUES (${ProductMaintenanceState.SINGLETON_ID}, $value)",
        ) { it.step() }
    }

    private suspend fun verifyWalTruncateAndVacuumUnderWriterLock(
        transactor: Transactor,
        maxAttempts: Int = 5,
    ) {
        suspend fun checkpointTruncateVerified(phase: String) {
            val attempts = maxAttempts.coerceAtLeast(1)
            for (attempt in 1..attempts) {
                val truncated = transactor.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { statement ->
                    if (!statement.step()) {
                        false
                    } else {
                        val busy = statement.getLong(0)
                        val logFrames = statement.getLong(1)
                        val checkpointedFrames = statement.getLong(2)
                        busy == 0L && logFrames <= 0L && checkpointedFrames <= 0L
                    }
                }
                if (truncated) return
                if (attempt < attempts) {
                    delay(25L * attempt)
                }
            }
            throw DatabaseSecretKeyException(
                "Unable to guarantee product database WAL scrub: wal_checkpoint(TRUNCATE) remained busy $phase",
            )
        }

        checkpointTruncateVerified("before VACUUM")
        try {
            transactor.usePrepared("VACUUM") { it.step() }
        } catch (err: Throwable) {
            throw DatabaseSecretKeyException(
                "Unable to guarantee product database page compaction: VACUUM failed (${err.message})",
                err,
            )
        }
        checkpointTruncateVerified("after VACUUM")
    }
}
