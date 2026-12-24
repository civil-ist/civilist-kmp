package ist.civil.compose.database.builder

import androidx.room3.Room
import androidx.room3.RoomDatabase
import ist.civil.compose.PlatformContext
import ist.civil.compose.database.CivilistProductDatabase
import okio.Path.Companion.toPath

actual object PlatformProductDatabaseBuilder {
    actual fun getDatabaseBuilder(platformContext: PlatformContext): RoomDatabase.Builder<CivilistProductDatabase> {
        val appContext = platformContext.applicationContext
        val dbFile = appContext.getDatabasePath(PRODUCT_DATABASE_FILE_NAME)
        return Room.databaseBuilder<CivilistProductDatabase>(
            context = appContext,
            name = dbFile.absolutePath,
        )
    }

    actual fun getInMemoryDatabaseBuilder(platform: PlatformContext): RoomDatabase.Builder<CivilistProductDatabase> =
        Room.inMemoryDatabaseBuilder(context = platform.applicationContext)

    actual fun getPersistentDatabaseConfig(platformContext: PlatformContext): PersistentProductDatabaseConfig {
        val appContext = platformContext.applicationContext
        val dbFile = appContext.getDatabasePath(PRODUCT_DATABASE_FILE_NAME)
        val dbDir = dbFile.parentFile ?: appContext.filesDir
        return PersistentProductDatabaseConfig(
            builder = Room.databaseBuilder<CivilistProductDatabase>(
                context = appContext,
                name = dbFile.absolutePath,
            ),
            keyDirectory = dbDir.absolutePath.toPath(),
        )
    }
}
