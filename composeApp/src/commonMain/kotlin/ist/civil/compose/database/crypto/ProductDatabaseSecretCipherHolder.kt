package ist.civil.compose.database.crypto

import androidx.room3.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import fr.acinq.bitcoin.crypto.Digest
import ist.civil.compose.database.ActiveProductWriteFence
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.ProductWriteFencedException
import ist.civil.compose.database.WriteFenceToken
import mobi.giza.compose.extensions.toHex
import mobi.giza.compose.security.DatabaseSecretCipher
import mobi.giza.compose.security.DatabaseSecretKeyException
import mobi.giza.compose.security.DatabaseSecretKeySource
import ist.civil.compose.security.PendingProductErasureStore
import ist.civil.compose.security.ProductDatabaseSecretKeyStore
import mobi.giza.compose.security.HostDatabaseKeyFiles.withDatabaseKeyDirectoryLock
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates DEK loading, fail-closed missing-key detection, durable pending owner erasure,
 * lock-free in-flight write fencing, and verified WAL+VACUUM scrubbing for
 * [CivilistProductDatabase] inside `RoomDatabase.Callback.onOpen`.
 */
@OptIn(ExperimentalAtomicApi::class)
class ProductDatabaseSecretCipherHolder(
    internal val keySource: DatabaseSecretKeySource,
) {
    private data class ErasureFenceState(
        val wipeEpoch: Long = 0L,
        val ownerEpochs: Map<HexKey, Long> = emptyMap(),
        val pendingWipeGen: Long = 0L,
        val pendingOwnerGens: Map<HexKey, Long> = emptyMap(),
        val activeWipeCount: Int = 0,
        val activeOwners: Map<HexKey, Int> = emptyMap(),
    )

    private val initMutex = Mutex()
    private val maintenanceMutex = Mutex()
    private var ephemeralSeq: Long = 0L
    private var ephemeralPendingWipeGen: Long = 0L
    private val ephemeralPendingOwnerGens = mutableMapOf<HexKey, Long>()
    private val fenceState = AtomicReference(ErasureFenceState())
    internal var afterErasureEpochBumpHookForTest: (() -> Unit)? = null

    @Volatile
    private var cipher: DatabaseSecretCipher? = null

    @Volatile
    private var loadedDekFingerprint: String? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    internal var pendingMaintenance: Boolean = false

    init {
        when (keySource) {
            is DatabaseSecretKeySource.EphemeralForInMemory -> {
                val dek = RandomInstance.bytes(DatabaseSecretCipher.KEY_BYTES)
                try {
                    cipher = DatabaseSecretCipher(dek)
                    loadedDekFingerprint = fingerprint(dek)
                } finally {
                    dek.fill(0)
                }
            }

            is DatabaseSecretKeySource.PlatformKeyStore -> {
                val loaded = ProductDatabaseSecretKeyStore.loadExisting(keySource.directory, keySource.keyName)
                if (loaded != null) {
                    try {
                        cipher = DatabaseSecretCipher(loaded)
                        loadedDekFingerprint = fingerprint(loaded)
                    } finally {
                        loaded.fill(0)
                    }
                }
                val initialPending = PendingProductErasureStore.loadPendingState(keySource.directory)
                if (!initialPending.isEmpty) {
                    updateFenceState { state ->
                        state.copy(
                            pendingWipeGen = initialPending.wipeAllGeneration,
                            pendingOwnerGens = initialPending.ownerGenerations,
                        )
                    }
                    pendingMaintenance = true
                }
            }
            // The library's own test source never reaches civil.ist's database.
            else -> throw IllegalStateException("CivilistProductDatabase takes PlatformKeyStore or EphemeralForInMemory")
        }
    }

    private inline fun updateFenceState(transform: (ErasureFenceState) -> ErasureFenceState): ErasureFenceState {
        while (true) {
            val current = fenceState.load()
            val updated = transform(current)
            if (fenceState.compareAndSet(current, updated)) {
                return updated
            }
        }
    }

    internal fun recordPendingOwnerErasure(owner: HexKey): Long {
        val normalized = owner.trim().lowercase()
        if (normalized.isEmpty()) return 0L
        // Atomically bump ownerEpoch AND enter activeOwners in one CAS so no writer can ever
        // observe the bumped epoch before pending/active state is visible.
        updateFenceState { state ->
            val nextEpoch = (state.ownerEpochs[normalized] ?: 0L) + 1L
            val nextActive = (state.activeOwners[normalized] ?: 0) + 1
            state.copy(
                ownerEpochs = state.ownerEpochs + (normalized to nextEpoch),
                activeOwners = state.activeOwners + (normalized to nextActive),
            )
        }
        return try {
            afterErasureEpochBumpHookForTest?.invoke()
            val gen = when (keySource) {
                is DatabaseSecretKeySource.PlatformKeyStore ->
                    PendingProductErasureStore.recordPendingOwner(keySource.directory, normalized)
                is DatabaseSecretKeySource.EphemeralForInMemory -> {
                    val nextSeq = ++ephemeralSeq
                    ephemeralPendingOwnerGens[normalized] = nextSeq
                    nextSeq
                }
                // The library's own test source never reaches civil.ist's database.
                else -> throw IllegalStateException("CivilistProductDatabase takes PlatformKeyStore or EphemeralForInMemory")
            }
            updateFenceState { state ->
                val merged = maxOf(state.pendingOwnerGens[normalized] ?: 0L, gen)
                state.copy(pendingOwnerGens = state.pendingOwnerGens + (normalized to merged))
            }
            pendingMaintenance = true
            gen
        } finally {
            exitActiveOwnerErasure(normalized)
        }
    }

    internal fun recordPendingWipeAll(): Long {
        // Atomically bump wipeEpoch AND increment activeWipeCount in one CAS before disk write.
        updateFenceState { state ->
            state.copy(
                wipeEpoch = state.wipeEpoch + 1L,
                activeWipeCount = state.activeWipeCount + 1,
            )
        }
        return try {
            afterErasureEpochBumpHookForTest?.invoke()
            val gen = when (keySource) {
                is DatabaseSecretKeySource.PlatformKeyStore ->
                    PendingProductErasureStore.recordPendingWipeAll(keySource.directory)
                is DatabaseSecretKeySource.EphemeralForInMemory -> {
                    val nextSeq = ++ephemeralSeq
                    ephemeralPendingWipeGen = nextSeq
                    nextSeq
                }
                // The library's own test source never reaches civil.ist's database.
                else -> throw IllegalStateException("CivilistProductDatabase takes PlatformKeyStore or EphemeralForInMemory")
            }
            updateFenceState { state ->
                state.copy(pendingWipeGen = maxOf(state.pendingWipeGen, gen))
            }
            pendingMaintenance = true
            gen
        } finally {
            exitActiveWipeAll()
        }
    }

    internal fun enterActiveOwnerErasure(owner: HexKey) {
        val normalized = owner.trim().lowercase()
        if (normalized.isEmpty()) return
        updateFenceState { state ->
            val count = (state.activeOwners[normalized] ?: 0) + 1
            state.copy(activeOwners = state.activeOwners + (normalized to count))
        }
    }

    internal fun exitActiveOwnerErasure(owner: HexKey) {
        val normalized = owner.trim().lowercase()
        if (normalized.isEmpty()) return
        updateFenceState { state ->
            val current = state.activeOwners[normalized] ?: return@updateFenceState state
            val next = if (current <= 1) state.activeOwners - normalized else state.activeOwners + (normalized to (current - 1))
            state.copy(activeOwners = next)
        }
    }

    internal fun enterActiveWipeAll() {
        updateFenceState { state ->
            state.copy(activeWipeCount = state.activeWipeCount + 1)
        }
    }

    internal fun exitActiveWipeAll() {
        updateFenceState { state ->
            state.copy(activeWipeCount = (state.activeWipeCount - 1).coerceAtLeast(0))
        }
    }

    internal fun bumpEpochsForPendingMaintenance(wipeAll: Boolean, owners: Set<HexKey>) {
        if (!wipeAll && owners.isEmpty()) return
        val normalizedOwners = owners.map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        updateFenceState { state ->
            val nextWipe = if (wipeAll) state.wipeEpoch + 1L else state.wipeEpoch
            val nextOwnerEpochs = if (normalizedOwners.isEmpty()) {
                state.ownerEpochs
            } else {
                state.ownerEpochs.toMutableMap().apply {
                    for (owner in normalizedOwners) {
                        put(owner, (get(owner) ?: 0L) + 1L)
                    }
                }
            }
            state.copy(wipeEpoch = nextWipe, ownerEpochs = nextOwnerEpochs)
        }
    }

    internal fun captureWriteToken(owner: HexKey?): WriteFenceToken {
        val normOwner = owner?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val state = fenceState.load()
        if (state.activeWipeCount > 0 || state.pendingWipeGen > 0L) {
            throw ProductWriteFencedException("Product database wipe is in progress or pending")
        }
        if (normOwner != null && ((state.activeOwners[normOwner] ?: 0) > 0 || (state.pendingOwnerGens[normOwner] ?: 0L) > 0L)) {
            throw ProductWriteFencedException("Owner erasure is in progress or pending")
        }
        if (pendingMaintenance) {
            val pending = loadPendingState()
            if (pending.wipeAll) {
                throw ProductWriteFencedException("Product database wipe is pending")
            }
            if (normOwner != null && normOwner in pending.owners) {
                throw ProductWriteFencedException("Owner erasure is pending")
            }
        }
        return WriteFenceToken(
            owner = normOwner,
            wipeEpoch = state.wipeEpoch,
            ownerEpoch = normOwner?.let { state.ownerEpochs[it] ?: 0L } ?: 0L,
        )
    }

    internal fun assertWriteAllowed(token: WriteFenceToken) {
        val state = fenceState.load()
        if (state.wipeEpoch != token.wipeEpoch || state.activeWipeCount > 0 || state.pendingWipeGen > 0L) {
            throw ProductWriteFencedException("Product database wipe fenced in-flight write")
        }
        val normOwner = token.owner
        if (normOwner != null) {
            if (
                (state.ownerEpochs[normOwner] ?: 0L) != token.ownerEpoch ||
                (state.activeOwners[normOwner] ?: 0) > 0 ||
                (state.pendingOwnerGens[normOwner] ?: 0L) > 0L
            ) {
                throw ProductWriteFencedException("Owner erasure fenced in-flight write")
            }
        }
        if (pendingMaintenance) {
            val pending = loadPendingState()
            if (pending.wipeAll) {
                throw ProductWriteFencedException("Pending product database wipe fenced in-flight write")
            }
            if (normOwner != null && normOwner in pending.owners) {
                throw ProductWriteFencedException("Pending owner erasure fenced in-flight write")
            }
        }
    }

    internal fun assertOwnerNotFenced(owner: HexKey) {
        val normOwner = owner.trim().lowercase()
        val state = fenceState.load()
        if (state.activeWipeCount > 0 || state.pendingWipeGen > 0L) {
            throw ProductWriteFencedException("Product database wipe is in progress or pending")
        }
        if (normOwner.isNotEmpty() && ((state.activeOwners[normOwner] ?: 0) > 0 || (state.pendingOwnerGens[normOwner] ?: 0L) > 0L)) {
            throw ProductWriteFencedException("Owner erasure is in progress or pending")
        }
        if (pendingMaintenance) {
            val pending = loadPendingState()
            if (pending.wipeAll) {
                throw ProductWriteFencedException("Product database wipe is pending")
            }
            if (normOwner.isNotEmpty() && normOwner in pending.owners) {
                throw ProductWriteFencedException("Owner erasure is pending")
            }
        }
    }

    internal fun loadPendingState(): PendingProductErasureStore.PendingErasureState =
        when (keySource) {
            is DatabaseSecretKeySource.PlatformKeyStore ->
                PendingProductErasureStore.loadPendingState(keySource.directory)
            is DatabaseSecretKeySource.EphemeralForInMemory -> PendingProductErasureStore.PendingErasureState(
                seq = ephemeralSeq,
                wipeAllGeneration = ephemeralPendingWipeGen,
                ownerGenerations = ephemeralPendingOwnerGens.toMap(),
            )
            // The library's own test source never reaches civil.ist's database.
            else -> throw IllegalStateException("CivilistProductDatabase takes PlatformKeyStore or EphemeralForInMemory")
        }

    internal fun loadPendingOwnerErasures(): Set<HexKey> = loadPendingState().owners

    internal fun clearPendingState(
        servicedWipeGen: Long? = null,
        servicedOwnerGens: Map<HexKey, Long> = emptyMap(),
    ): PendingProductErasureStore.PendingErasureState {
        val remaining = when (keySource) {
            is DatabaseSecretKeySource.PlatformKeyStore ->
                PendingProductErasureStore.clearPendingState(keySource.directory, servicedWipeGen, servicedOwnerGens)
            is DatabaseSecretKeySource.EphemeralForInMemory -> {
                if (servicedWipeGen != null && ephemeralPendingWipeGen in 1L..servicedWipeGen) {
                    ephemeralPendingWipeGen = 0L
                }
                val normalized = servicedOwnerGens.entries.associate { (k, v) -> k.trim().lowercase() to v }
                val iter = ephemeralPendingOwnerGens.iterator()
                while (iter.hasNext()) {
                    val (owner, gen) = iter.next()
                    val clearedByWipe = servicedWipeGen != null && gen <= servicedWipeGen
                    val clearedByOwner = normalized[owner]?.let { gen <= it } ?: false
                    if (clearedByWipe || clearedByOwner) {
                        iter.remove()
                    }
                }
                PendingProductErasureStore.PendingErasureState(
                    seq = ephemeralSeq,
                    wipeAllGeneration = ephemeralPendingWipeGen,
                    ownerGenerations = ephemeralPendingOwnerGens.toMap(),
                )
            }
            // The library's own test source never reaches civil.ist's database.
            else -> throw IllegalStateException("CivilistProductDatabase takes PlatformKeyStore or EphemeralForInMemory")
        }
        updateFenceState { state ->
            state.copy(
                pendingWipeGen = remaining.wipeAllGeneration,
                pendingOwnerGens = remaining.ownerGenerations,
            )
        }
        pendingMaintenance = !remaining.isEmpty
        return remaining
    }

    internal fun clearPendingOwnerErasures(owners: Set<HexKey>) {
        if (owners.isEmpty()) return
        clearPendingState(
            servicedWipeGen = null,
            servicedOwnerGens = owners.associate { it.trim().lowercase() to Long.MAX_VALUE },
        )
    }

    /**
     * Ensures [onDatabaseOpen] (and any deferred owner erasure or WAL+VACUUM scrub) has completed
     * before a DAO read or write runs. Fast-paths to volatile reads once initialized and clean.
     */
    suspend fun ensureReady(database: CivilistProductDatabase): DatabaseSecretCipher {
        val activeFence = coroutineContext[ActiveProductWriteFence]
        if (activeFence != null && activeFence.database === database) {
            assertWriteAllowed(activeFence.token)
            return requireCipher()
        }
        if (!initialized) {
            database.useReaderConnection { }
        }
        if (pendingMaintenance) {
            database.servicePendingMaintenance()
        }
        return requireCipher()
    }

    fun requireCipher(): DatabaseSecretCipher =
        cipher ?: throw DatabaseSecretKeyException("Product database secret cipher is not initialized")

    fun destroy() {
        updateFenceState { state ->
            state.copy(
                wipeEpoch = state.wipeEpoch + 1L,
                pendingWipeGen = 0L,
                pendingOwnerGens = emptyMap(),
                activeWipeCount = 0,
                activeOwners = emptyMap(),
            )
        }
        initialized = false
        pendingMaintenance = false
        loadedDekFingerprint = null
        ephemeralSeq = 0L
        ephemeralPendingWipeGen = 0L
        ephemeralPendingOwnerGens.clear()
        cipher?.destroy()
        cipher = null
    }

    /**
     * Invoked from `RoomDatabase.Callback.onOpen(connection)` strictly before any DAO query runs.
     */
    suspend fun onDatabaseOpen(connection: SQLiteConnection) {
        if (initialized) return
        initMutex.withLock {
            if (initialized) return
            when (keySource) {
                is DatabaseSecretKeySource.EphemeralForInMemory -> {
                    requireCipher()
                    val appId = readApplicationId(connection)
                    if (appId == 0L) {
                        stampApplicationId(connection)
                    } else if (appId != PRODUCT_DB_APPLICATION_ID.toLong()) {
                        throw DatabaseSecretKeyException("Unexpected application_id on CivilistProductDatabase")
                    }
                    servicePendingMaintenanceOnOpen(connection)
                    initialized = true
                }

                is DatabaseSecretKeySource.PlatformKeyStore -> {
                    initializePersistentKeyLocked(connection, keySource)
                }
                // The library's own test source never reaches civil.ist's database.
                else -> throw IllegalStateException("CivilistProductDatabase takes PlatformKeyStore or EphemeralForInMemory")
            }
        }
    }

    private fun initializePersistentKeyLocked(
        connection: SQLiteConnection,
        source: DatabaseSecretKeySource.PlatformKeyStore,
    ) {
        try {
            withDatabaseKeyDirectoryLock(source.directory) {
                val appId = readApplicationId(connection)
                val hasRows = hasAnyProductRows(connection)
                val reloaded = ProductDatabaseSecretKeyStore.loadExisting(source.directory, source.keyName)

                if (reloaded != null) {
                    try {
                        val reloadedFp = fingerprint(reloaded)
                        if (cipher == null) {
                            cipher = DatabaseSecretCipher(reloaded)
                            loadedDekFingerprint = reloadedFp
                        } else if (loadedDekFingerprint != reloadedFp) {
                            throw DatabaseSecretKeyException(
                                "Product database key file changed unexpectedly while waiting for initialization lock",
                            )
                        }
                    } finally {
                        reloaded.fill(0)
                    }
                    if (appId != 0L && appId != PRODUCT_DB_APPLICATION_ID.toLong()) {
                        throw DatabaseSecretKeyException("Unexpected application_id on CivilistProductDatabase")
                    }
                    if (appId == 0L) {
                        stampApplicationId(connection)
                    }
                    servicePendingMaintenanceOnOpen(connection)
                } else {
                    if (cipher != null) {
                        throw DatabaseSecretKeyException(
                            "Product database key file vanished while waiting for initialization lock",
                        )
                    }
                    if (appId != 0L || hasRows) {
                        throw DatabaseSecretKeyException(
                            "Product database key file missing for existing CivilistProductDatabase",
                        )
                    }
                    val freshDek = RandomInstance.bytes(DatabaseSecretCipher.KEY_BYTES)
                    try {
                        ProductDatabaseSecretKeyStore.write(source.directory, freshDek, source.keyName)
                        cipher = DatabaseSecretCipher(freshDek)
                        loadedDekFingerprint = fingerprint(freshDek)
                    } finally {
                        freshDek.fill(0)
                    }
                    stampApplicationId(connection)
                    val pending = loadPendingState()
                    if (!pending.isEmpty) {
                        clearPendingState(
                            servicedWipeGen = pending.wipeAllGeneration.takeIf { it > 0L },
                            servicedOwnerGens = pending.ownerGenerations,
                        )
                    } else {
                        pendingMaintenance = false
                    }
                }
                initialized = true
            }
        } catch (err: DatabaseSecretKeyException) {
            throw err
        } catch (err: Exception) {
            if (err::class.simpleName == "SecurityException") {
                throw DatabaseSecretKeyException("Product database key directory validation failed", err)
            }
            throw err
        }
    }

    private fun servicePendingMaintenanceOnOpen(connection: SQLiteConnection) {
        val pending = loadPendingState()
        var needsScrub = readPendingWalScrub(connection)
        if (!pending.isEmpty) {
            bumpEpochsForPendingMaintenance(pending.wipeAll, pending.owners)
            connection.execSQL("BEGIN IMMEDIATE")
            try {
                if (pending.wipeAll) {
                    deleteAllProductTables(connection)
                } else {
                    for (owner in pending.owners) {
                        deleteOwnerRows(connection, owner)
                    }
                }
                setPendingWalScrub(connection, pending = true)
                connection.execSQL("COMMIT")
            } catch (err: Throwable) {
                runCatching { connection.execSQL("ROLLBACK") }
                throw err
            }
            needsScrub = true
        }
        if (needsScrub) {
            pendingMaintenance = true
            verifyWalTruncateAndVacuum(connection)
            setPendingWalScrub(connection, pending = false)
            if (!pending.isEmpty) {
                bumpEpochsForPendingMaintenance(pending.wipeAll, pending.owners)
                clearPendingState(
                    servicedWipeGen = pending.wipeAllGeneration.takeIf { it > 0L },
                    servicedOwnerGens = pending.ownerGenerations,
                )
            }
        }
        val remaining = loadPendingState()
        updateFenceState { state ->
            state.copy(
                pendingWipeGen = remaining.wipeAllGeneration,
                pendingOwnerGens = remaining.ownerGenerations,
            )
        }
        pendingMaintenance = !remaining.isEmpty
    }

    internal suspend fun <T> withMaintenanceLock(block: suspend () -> T): T =
        maintenanceMutex.withLock { block() }

    private fun deleteAllProductTables(connection: SQLiteConnection) {
        connection.execSQL("PRAGMA defer_foreign_keys = ON")
        val tables = buildList {
            connection.prepare(
                "SELECT `name` FROM `sqlite_master` " +
                    "WHERE `type` = 'table' " +
                    "AND `name` NOT LIKE 'sqlite_%' " +
                    "AND `name` NOT LIKE 'room_%' " +
                    "AND `name` != '$MAINTENANCE_TABLE'",
            ).use { stmt ->
                while (stmt.step()) {
                    add(stmt.getText(0))
                }
            }
        }
        for (table in tables) {
            val escaped = table.replace("`", "``")
            connection.execSQL("DELETE FROM `$escaped`")
        }
    }

    private fun deleteOwnerRows(connection: SQLiteConnection, owner: HexKey) {
        for (table in OWNER_TABLES) {
            if (!tableExists(connection, table)) continue
            connection.prepare("DELETE FROM `$table` WHERE LOWER(ownerPubKey) = ?").use { stmt ->
                stmt.bindText(1, owner.lowercase())
                stmt.step()
            }
        }
    }

    private fun readPendingWalScrub(connection: SQLiteConnection): Boolean {
        if (!tableExists(connection, MAINTENANCE_TABLE)) return false
        return connection.prepare(
            "SELECT pendingWalScrub FROM $MAINTENANCE_TABLE WHERE id = 1 LIMIT 1",
        ).use { stmt ->
            stmt.step() && stmt.getLong(0) != 0L
        }
    }

    private fun setPendingWalScrub(connection: SQLiteConnection, pending: Boolean) {
        if (!tableExists(connection, MAINTENANCE_TABLE)) return
        val value = if (pending) 1 else 0
        connection.execSQL(
            "INSERT OR REPLACE INTO $MAINTENANCE_TABLE (id, pendingWalScrub) VALUES (1, $value)",
        )
    }

    private fun verifyWalTruncateAndVacuum(connection: SQLiteConnection) {
        checkpointTruncateOrThrow(connection, "before VACUUM")
        try {
            connection.execSQL("VACUUM")
        } catch (err: Throwable) {
            throw DatabaseSecretKeyException(
                "Unable to guarantee product database compaction: VACUUM failed (${err.message})",
                err,
            )
        }
        checkpointTruncateOrThrow(connection, "after VACUUM")
    }

    private fun checkpointTruncateOrThrow(connection: SQLiteConnection, phase: String) {
        connection.prepare("PRAGMA wal_checkpoint(TRUNCATE)").use { stmt ->
            if (!stmt.step()) {
                throw DatabaseSecretKeyException("PRAGMA wal_checkpoint(TRUNCATE) returned no status row")
            }
            val busy = stmt.getLong(0)
            val logFrames = stmt.getLong(1)
            val checkpointedFrames = stmt.getLong(2)
            if (busy != 0L || logFrames > 0L || checkpointedFrames > 0L) {
                throw DatabaseSecretKeyException(
                    "Unable to guarantee WAL scrub $phase: wal_checkpoint(TRUNCATE) did not " +
                        "truncate cleanly (busy=$busy, log=$logFrames, checkpointed=$checkpointedFrames)",
                )
            }
        }
    }

    private fun readApplicationId(connection: SQLiteConnection): Long =
        connection.prepare("PRAGMA application_id").use { stmt ->
            if (stmt.step()) stmt.getLong(0) else 0L
        }

    private fun stampApplicationId(connection: SQLiteConnection) {
        connection.execSQL("PRAGMA application_id = $PRODUCT_DB_APPLICATION_ID")
    }

    private fun tableExists(connection: SQLiteConnection, table: String): Boolean =
        connection.prepare(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1",
        ).use { stmt ->
            stmt.bindText(1, table)
            stmt.step()
        }

    private fun hasAnyProductRows(connection: SQLiteConnection): Boolean {
        for (table in PRODUCT_TABLES) {
            if (!tableExists(connection, table)) continue
            val hasRow = connection.prepare("SELECT 1 FROM `$table` LIMIT 1").use { stmt ->
                stmt.step()
            }
            if (hasRow) return true
        }
        return false
    }

    private fun fingerprint(dek: ByteArray): String =
        Digest.sha256().hash(dek).toHex()

    companion object {
        /** SQLite `PRAGMA application_id` marker (`"CPD1"`). */
        internal const val PRODUCT_DB_APPLICATION_ID: Int = 0x43504431
        internal const val MAINTENANCE_TABLE: String = "ProductMaintenanceState"

        /** Tables with an `ownerPubKey`, children before parents so no cascade is relied on. */
        private val OWNER_TABLES = listOf(
            "Asset",
            "AssetCategory",
            "AssetLabel",
            "RoutineCheck",
            "GoalAction",
            "GoalPillar",
            "Goal",
            "JournalEntry",
            "ProductSetting",
        )

        private val PRODUCT_TABLES = listOf(
            "Asset",
            "AssetCategory",
            "AssetLabel",
            "AssetLabelRelation",
            "AssetAttestation",
            "Goal",
            "GoalPillar",
            "GoalAction",
            "RoutineCheck",
            "JournalEntry",
            "ProductSetting",
        )
    }
}
