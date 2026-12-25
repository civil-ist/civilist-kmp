package ist.civil.compose.database.crypto

import androidx.room3.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.vitorpamplona.crypto.random.RandomInstance
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import fr.acinq.bitcoin.crypto.Digest
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.extensions.toHex
import ist.civil.compose.security.DatabaseSecretCipher
import ist.civil.compose.security.DatabaseSecretKeyException
import ist.civil.compose.security.DatabaseSecretKeySource
import ist.civil.compose.security.PendingProductErasureStore
import ist.civil.compose.security.ProductDatabaseSecretKeyStore
import ist.civil.compose.security.withDatabaseKeyDirectoryLock
import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates DEK loading, fail-closed missing-key detection, durable pending owner erasure, and
 * verified WAL+VACUUM scrubbing for [CivilistProductDatabase] inside `RoomDatabase.Callback.onOpen`.
 */
class ProductDatabaseSecretCipherHolder(
    internal val keySource: DatabaseSecretKeySource,
) {
    private val initMutex = Mutex()
    private val maintenanceMutex = Mutex()
    private val ephemeralPendingOwners = mutableSetOf<HexKey>()
    private var ephemeralPendingWipeAll: Boolean = false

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
            is DatabaseSecretKeySource.EphemeralForInMemory,
            is DatabaseSecretKeySource.EphemeralForTest,
            -> {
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
                if (!PendingProductErasureStore.loadPendingState(keySource.directory).isEmpty) {
                    pendingMaintenance = true
                }
            }
        }
    }

    internal fun recordPendingOwnerErasure(owner: HexKey) {
        val normalized = owner.trim().lowercase()
        if (normalized.isEmpty()) return
        when (keySource) {
            is DatabaseSecretKeySource.PlatformKeyStore ->
                PendingProductErasureStore.recordPendingOwner(keySource.directory, normalized)
            is DatabaseSecretKeySource.EphemeralForInMemory,
            is DatabaseSecretKeySource.EphemeralForTest,
            -> ephemeralPendingOwners += normalized
        }
        pendingMaintenance = true
    }

    internal fun recordPendingWipeAll() {
        when (keySource) {
            is DatabaseSecretKeySource.PlatformKeyStore ->
                PendingProductErasureStore.recordPendingWipeAll(keySource.directory)
            is DatabaseSecretKeySource.EphemeralForInMemory,
            is DatabaseSecretKeySource.EphemeralForTest,
            -> ephemeralPendingWipeAll = true
        }
        pendingMaintenance = true
    }

    internal fun loadPendingState(): PendingProductErasureStore.PendingErasureState =
        when (keySource) {
            is DatabaseSecretKeySource.PlatformKeyStore ->
                PendingProductErasureStore.loadPendingState(keySource.directory)
            is DatabaseSecretKeySource.EphemeralForInMemory,
            is DatabaseSecretKeySource.EphemeralForTest,
            -> PendingProductErasureStore.PendingErasureState(
                wipeAll = ephemeralPendingWipeAll,
                owners = ephemeralPendingOwners.toSet(),
            )
        }

    internal fun loadPendingOwnerErasures(): Set<HexKey> = loadPendingState().owners

    internal fun clearPendingState(clearWipeAll: Boolean, owners: Set<HexKey> = emptySet()) {
        if (!clearWipeAll && owners.isEmpty()) return
        when (keySource) {
            is DatabaseSecretKeySource.PlatformKeyStore ->
                PendingProductErasureStore.clearPendingState(keySource.directory, clearWipeAll, owners)
            is DatabaseSecretKeySource.EphemeralForInMemory,
            is DatabaseSecretKeySource.EphemeralForTest,
            -> {
                if (clearWipeAll) {
                    ephemeralPendingWipeAll = false
                }
                ephemeralPendingOwners.removeAll(owners.map { it.trim().lowercase() }.toSet())
            }
        }
    }

    internal fun clearPendingOwnerErasures(owners: Set<HexKey>) =
        clearPendingState(clearWipeAll = false, owners = owners)

    /**
     * Ensures [onDatabaseOpen] (and any deferred owner erasure or WAL+VACUUM scrub) has completed
     * before a DAO read or write runs. Fast-paths to volatile reads once initialized and clean.
     */
    suspend fun ensureReady(database: CivilistProductDatabase): DatabaseSecretCipher {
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
        initialized = false
        pendingMaintenance = false
        loadedDekFingerprint = null
        ephemeralPendingWipeAll = false
        ephemeralPendingOwners.clear()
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
                is DatabaseSecretKeySource.EphemeralForInMemory,
                is DatabaseSecretKeySource.EphemeralForTest,
                -> {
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
                        clearPendingState(clearWipeAll = pending.wipeAll, owners = pending.owners)
                    }
                    pendingMaintenance = false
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
                clearPendingState(clearWipeAll = pending.wipeAll, owners = pending.owners)
            }
        }
        pendingMaintenance = !loadPendingState().isEmpty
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

        private val OWNER_TABLES = listOf(
            "Asset",
            "AssetCategory",
            "AssetLabel",
        )

        private val PRODUCT_TABLES = listOf(
            "Asset",
            "AssetCategory",
            "AssetLabel",
            "AssetLabelRelation",
            "AssetAttestation",
        )
    }
}
