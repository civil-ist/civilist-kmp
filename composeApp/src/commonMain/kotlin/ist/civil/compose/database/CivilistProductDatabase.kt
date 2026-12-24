package ist.civil.compose.database

import androidx.room3.ColumnTypeConverters
import androidx.room3.ConstructedBy
import androidx.room3.Database
import androidx.room3.RoomDatabase
import androidx.room3.immediateTransaction
import androidx.room3.useWriterConnection
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.converters.CivilistConverters
import ist.civil.compose.database.crypto.EncryptedAssetDao
import ist.civil.compose.database.crypto.ProductDatabaseSecretCipherHolder
import ist.civil.compose.database.dao.AssetDao
import ist.civil.compose.database.model.Asset
import ist.civil.compose.database.model.AssetAttestation
import ist.civil.compose.database.model.AssetCategory
import ist.civil.compose.database.model.AssetLabel
import ist.civil.compose.database.model.AssetLabelRelation

/**
 * Room database dedicated to civil.ist-only product features (starting with the Asset Register).
 *
 * Kept separate from [CivilistDatabase] so upstream protocol schema versions stay 1:1 and never
 * collide with civil.ist product tables across syncs.
 */
@Database(
    entities = [
        Asset::class,
        AssetAttestation::class,
        AssetCategory::class,
        AssetLabel::class,
        AssetLabelRelation::class,
    ],
    version = 1,
)
@ConstructedBy(CivilistProductDatabaseConstructor::class)
@ColumnTypeConverters(CivilistConverters::class)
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

    /**
     * Deletes every civil.ist product record owned by [owner]. Assets are deleted first so
     * label relations and attestations cascade cleanly; then categories in one statement; then labels.
     */
    suspend fun forgetOwner(owner: HexKey) {
        secretCipherHolder.ensureReady(this)
        useWriterConnection { transactor ->
            transactor.immediateTransaction {
                val assets = assetDao()
                assets.deleteAllAssets(owner)
                assets.deleteAllCategories(owner)
                assets.deleteAllLabels(owner)
            }
        }
    }

    /** Deletes all civil.ist product tables and scrubs freed pages / WAL frames. */
    suspend fun wipeData() {
        secretCipherHolder.ensureReady(this)
        useWriterConnection { transactor ->
            transactor.immediateTransaction {
                transactor.usePrepared("PRAGMA defer_foreign_keys = ON") { it.step() }
                val tables = buildList {
                    transactor.usePrepared(
                        "SELECT `name` FROM `sqlite_master` " +
                            "WHERE `type` = 'table' " +
                            "AND `name` NOT LIKE 'sqlite_%' " +
                            "AND `name` NOT LIKE 'room_%'",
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
            transactor.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { it.step() }
            transactor.usePrepared("VACUUM") { it.step() }
            transactor.usePrepared("PRAGMA wal_checkpoint(TRUNCATE)") { it.step() }
        }
    }
}
