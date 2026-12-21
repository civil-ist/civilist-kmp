package ist.civil.compose.database.builder

import androidx.room3.Room
import androidx.room3.RoomDatabase
import ist.civil.compose.PlatformContext
import ist.civil.compose.database.CivilistDatabase
import ist.civil.compose.security.DesktopStoragePermissions
import java.io.File
import okio.Path
import okio.Path.Companion.toPath

actual object PlatformDatabaseBuilder {
    actual fun getDatabaseBuilder(platformContext: PlatformContext): RoomDatabase.Builder<CivilistDatabase> {
        // Under the context's application directory, not java.io.tmpdir -- which is what the
        // abandoned Aux implementation did behind a TODO, and which most systems clear on
        // reboot. The file keeps android's name so one app does not have two on disk.
        val appDir = DesktopStoragePermissions.prepareApplicationDirectory(platformContext.applicationDir)
        val dbFile = File(appDir, "aux.db")
        DesktopStoragePermissions.hardenDatabaseFiles(dbFile)
        return Room.databaseBuilder<CivilistDatabase>(name = dbFile.absolutePath)
    }

    actual fun getInMemoryDatabaseBuilder(platform: PlatformContext): RoomDatabase.Builder<CivilistDatabase> {
        return Room.inMemoryDatabaseBuilder()
    }

    actual fun getDatabaseKeyDirectory(platformContext: PlatformContext): Path {
        val appDir = DesktopStoragePermissions.prepareApplicationDirectory(platformContext.applicationDir)
        return appDir.absolutePath.toPath()
    }

    actual fun getPersistentDatabaseConfig(platformContext: PlatformContext): PersistentDatabaseConfig {
        val appDir = DesktopStoragePermissions.prepareApplicationDirectory(platformContext.applicationDir)
        val dbFile = File(appDir, "aux.db")
        DesktopStoragePermissions.hardenDatabaseFiles(dbFile)
        return PersistentDatabaseConfig(
            builder = Room.databaseBuilder<CivilistDatabase>(name = dbFile.absolutePath),
            keyDirectory = appDir.absolutePath.toPath(),
        )
    }
}

internal actual fun hardenDatabaseFilesAfterOpen(fileName: String) {
    DesktopStoragePermissions.hardenDatabaseFiles(File(fileName))
}
