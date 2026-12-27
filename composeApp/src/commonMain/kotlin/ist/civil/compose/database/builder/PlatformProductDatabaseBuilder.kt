package ist.civil.compose.database.builder

import androidx.room3.RoomDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import mobi.giza.compose.PlatformContext
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.crypto.ProductDatabaseSecretCipherHolder
import mobi.giza.compose.extensions.QuartzLogRedaction
import mobi.giza.compose.security.DatabaseSecretKeySource
import mobi.giza.compose.database.builder.SecureDeleteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import okio.Path

internal const val PRODUCT_DATABASE_FILE_NAME: String = "civilist-product.db"

data class PersistentProductDatabaseConfig(
    val builder: RoomDatabase.Builder<CivilistProductDatabase>,
    val keyDirectory: Path,
)

expect object PlatformProductDatabaseBuilder {
    fun getDatabaseBuilder(platformContext: PlatformContext): RoomDatabase.Builder<CivilistProductDatabase>

    fun getInMemoryDatabaseBuilder(platform: PlatformContext): RoomDatabase.Builder<CivilistProductDatabase>

    fun getPersistentDatabaseConfig(platformContext: PlatformContext): PersistentProductDatabaseConfig
}

fun getProductRoomDatabase(
    builder: RoomDatabase.Builder<CivilistProductDatabase>,
    secretKeySource: DatabaseSecretKeySource,
): CivilistProductDatabase {
    QuartzLogRedaction.install()
    val secretHolder = ProductDatabaseSecretCipherHolder(secretKeySource)
    val database = builder
        .addCallback(
            object : RoomDatabase.Callback() {
                override suspend fun onOpen(connection: SQLiteConnection) {
                    secretHolder.onDatabaseOpen(connection)
                }
            },
        )
        .setDriver(
            SecureDeleteDriver(
                delegate = BundledSQLiteDriver(),
                onOpenPolicyCheck = { isFileBacked ->
                    if (isFileBacked && secretKeySource is DatabaseSecretKeySource.EphemeralForInMemory) {
                        throw IllegalStateException(
                            "File-backed CivilistProductDatabase requires DatabaseSecretKeySource.PlatformKeyStore",
                        )
                    }
                },
            ),
        )
        .setQueryCoroutineContext(Dispatchers.IO)
        .build()
    database.attachSecretCipherHolder(secretHolder)
    return database
}

/**
 * Convenience overload strictly for unit tests (uses an ephemeral in-memory 32-byte XChaCha20-Poly1305
 * DEK). Production code MUST call the 2-argument [getProductRoomDatabase] with an explicit
 * [DatabaseSecretKeySource].
 */
internal fun getProductRoomDatabase(
    builder: RoomDatabase.Builder<CivilistProductDatabase>,
): CivilistProductDatabase =
    getProductRoomDatabase(builder, DatabaseSecretKeySource.EphemeralForInMemory)
