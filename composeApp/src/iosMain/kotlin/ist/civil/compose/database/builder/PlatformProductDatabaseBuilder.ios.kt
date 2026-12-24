package ist.civil.compose.database.builder

import androidx.room3.Room
import androidx.room3.RoomDatabase
import ist.civil.compose.PlatformContext
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.security.IosStorageHardening
import kotlinx.cinterop.ExperimentalForeignApi
import okio.Path.Companion.toPath
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSUserDomainMask

actual object PlatformProductDatabaseBuilder {
    actual fun getDatabaseBuilder(platformContext: PlatformContext): RoomDatabase.Builder<CivilistProductDatabase> =
        getPersistentDatabaseConfig(platformContext).builder

    @OptIn(ExperimentalForeignApi::class)
    private fun documentDirectory(): String {
        val documentDirectory = NSFileManager.defaultManager.URLForDirectory(
            directory = NSDocumentDirectory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = false,
            error = null,
        )
        return requireNotNull(documentDirectory?.path)
    }

    actual fun getInMemoryDatabaseBuilder(platform: PlatformContext): RoomDatabase.Builder<CivilistProductDatabase> =
        Room.inMemoryDatabaseBuilder()

    actual fun getPersistentDatabaseConfig(platformContext: PlatformContext): PersistentProductDatabaseConfig {
        IosStorageHardening.hardenLocalStorage()
        val auxDbPath = IosStorageHardening.prepareDatabaseFilePath(documentDirectory())
        val keyDir = requireNotNull(auxDbPath.toPath().parent) {
            "Resolved iOS database path has no parent directory"
        }
        val productDbPath = keyDir.resolve(PRODUCT_DATABASE_FILE_NAME).toString()
        IosStorageHardening.hardenDatabaseFiles(productDbPath)
        return PersistentProductDatabaseConfig(
            builder = Room.databaseBuilder<CivilistProductDatabase>(name = productDbPath),
            keyDirectory = keyDir,
        )
    }
}
