package ist.civil.compose.database.builder

import androidx.room3.Room
import androidx.room3.RoomDatabase
import ist.civil.compose.PlatformContext
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.security.DesktopStoragePermissions
import java.io.File
import okio.Path.Companion.toPath

actual object PlatformProductDatabaseBuilder {
    actual fun getDatabaseBuilder(platformContext: PlatformContext): RoomDatabase.Builder<CivilistProductDatabase> {
        val appDir = DesktopStoragePermissions.prepareApplicationDirectory(platformContext.applicationDir)
        val dbFile = File(appDir, PRODUCT_DATABASE_FILE_NAME)
        DesktopStoragePermissions.hardenDatabaseFiles(dbFile)
        return Room.databaseBuilder<CivilistProductDatabase>(name = dbFile.absolutePath)
    }

    actual fun getInMemoryDatabaseBuilder(platform: PlatformContext): RoomDatabase.Builder<CivilistProductDatabase> =
        Room.inMemoryDatabaseBuilder()

    actual fun getPersistentDatabaseConfig(platformContext: PlatformContext): PersistentProductDatabaseConfig {
        val appDir = DesktopStoragePermissions.prepareApplicationDirectory(platformContext.applicationDir)
        val dbFile = File(appDir, PRODUCT_DATABASE_FILE_NAME)
        DesktopStoragePermissions.hardenDatabaseFiles(dbFile)
        return PersistentProductDatabaseConfig(
            builder = Room.databaseBuilder<CivilistProductDatabase>(name = dbFile.absolutePath),
            keyDirectory = appDir.absolutePath.toPath(),
        )
    }
}
