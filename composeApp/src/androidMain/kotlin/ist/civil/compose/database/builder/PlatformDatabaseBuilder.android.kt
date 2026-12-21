package ist.civil.compose.database.builder

import androidx.room3.Room
import androidx.room3.RoomDatabase
import ist.civil.compose.PlatformContext
import ist.civil.compose.database.CivilistDatabase
import okio.Path
import okio.Path.Companion.toPath

actual object PlatformDatabaseBuilder {
    actual fun getDatabaseBuilder(platformContext: PlatformContext): RoomDatabase.Builder<CivilistDatabase> {
        val appContext = platformContext.applicationContext

        val dbFile = appContext.getDatabasePath("aux.db")
        return Room.databaseBuilder<CivilistDatabase>(
            context = appContext,
            name = dbFile.absolutePath
        )
    }

    actual fun getInMemoryDatabaseBuilder(platform: PlatformContext): RoomDatabase.Builder<CivilistDatabase> {
        return Room.inMemoryDatabaseBuilder(
            context = platform.applicationContext
        )
    }

    actual fun getDatabaseKeyDirectory(platformContext: PlatformContext): Path {
        val dbDir = platformContext.applicationContext.getDatabasePath("aux.db").parentFile
            ?: platformContext.applicationContext.filesDir
        return dbDir.absolutePath.toPath()
    }

    actual fun getPersistentDatabaseConfig(platformContext: PlatformContext): PersistentDatabaseConfig {
        val appContext = platformContext.applicationContext
        val dbFile = appContext.getDatabasePath("aux.db")
        val dbDir = dbFile.parentFile ?: appContext.filesDir
        return PersistentDatabaseConfig(
            builder = Room.databaseBuilder<CivilistDatabase>(
                context = appContext,
                name = dbFile.absolutePath,
            ),
            keyDirectory = dbDir.absolutePath.toPath(),
        )
    }
}

internal actual fun hardenDatabaseFilesAfterOpen(fileName: String) = Unit