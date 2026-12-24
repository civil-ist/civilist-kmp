package ist.civil.compose.database.crypto

import androidx.room3.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.vitorpamplona.crypto.random.RandomInstance
import fr.acinq.bitcoin.crypto.Digest
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.extensions.toHex
import ist.civil.compose.security.DatabaseSecretCipher
import ist.civil.compose.security.DatabaseSecretKeyException
import ist.civil.compose.security.DatabaseSecretKeySource
import ist.civil.compose.security.ProductDatabaseSecretKeyStore
import ist.civil.compose.security.withDatabaseKeyDirectoryLock
import kotlin.concurrent.Volatile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coordinates DEK loading and fail-closed missing-key detection for
 * [CivilistProductDatabase] inside `RoomDatabase.Callback.onOpen`.
 */
class ProductDatabaseSecretCipherHolder(
    internal val keySource: DatabaseSecretKeySource,
) {
    private val initMutex = Mutex()

    @Volatile
    private var cipher: DatabaseSecretCipher? = null

    @Volatile
    private var loadedDekFingerprint: String? = null

    @Volatile
    private var initialized: Boolean = false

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
            }
        }
    }

    /**
     * Ensures [onDatabaseOpen] has completed before a DAO write encrypts its first row on a
     * lazily opened database. Fast-paths to a single volatile read once initialized.
     */
    suspend fun ensureReady(database: CivilistProductDatabase): DatabaseSecretCipher {
        if (initialized) {
            return requireCipher()
        }
        database.useReaderConnection { }
        return requireCipher()
    }

    fun requireCipher(): DatabaseSecretCipher =
        cipher ?: throw DatabaseSecretKeyException("Product database secret cipher is not initialized")

    fun destroy() {
        initialized = false
        loadedDekFingerprint = null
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

    private fun readApplicationId(connection: SQLiteConnection): Long =
        connection.prepare("PRAGMA application_id").use { stmt ->
            if (stmt.step()) stmt.getLong(0) else 0L
        }

    private fun stampApplicationId(connection: SQLiteConnection) {
        connection.execSQL("PRAGMA application_id = $PRODUCT_DB_APPLICATION_ID")
    }

    private fun hasAnyProductRows(connection: SQLiteConnection): Boolean {
        for (table in PRODUCT_TABLES) {
            val tableExists = connection.prepare(
                "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = '$table' LIMIT 1",
            ).use { stmt ->
                stmt.step()
            }
            if (!tableExists) continue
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

        private val PRODUCT_TABLES = listOf(
            "Asset",
            "AssetCategory",
            "AssetLabel",
            "AssetLabelRelation",
            "AssetAttestation",
        )
    }
}
