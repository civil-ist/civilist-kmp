package ist.civil.compose.database

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import fr.acinq.phoenix.security.JvmKeyStore
import ist.civil.compose.database.builder.PlatformProductDatabaseBuilder
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.model.Asset
import ist.civil.compose.database.model.Goal
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mobi.giza.compose.PlatformContext
import mobi.giza.compose.security.DatabaseSecretKeySource
import mobi.giza.compose.security.DesktopKeyStoreBootstrap

/**
 * A `civilist-product.db` written at v1, the register's, opens at v2 with goals beside it
 * (docs/harada-method.md, Phases 0 and 1), its sealed rows still opening under the same DEK.
 *
 * The v1 file is made the way an install made it: the persistent database writes and seals an asset,
 * then the file is put back to exactly v1 -- the goal tables gone, `user_version` 1, and v1's identity
 * hash from the exported `1.json` in `room_master_table`, which is all Room reads to decide what it
 * is opening. Room then runs `AutoMigration(1, 2)` and validates every table against the entities.
 */
class CivilistProductDatabaseMigrationJvmTest {
    private val appDir: File = Files.createTempDirectory("civilist-product-migrate").toFile()

    @AfterTest
    fun cleanup() {
        JvmKeyStore.lock()
        appDir.deleteRecursively()
    }

    private fun open(): CivilistProductDatabase {
        val config = PlatformProductDatabaseBuilder.getPersistentDatabaseConfig(PlatformContext(appDir))
        return getProductRoomDatabase(config.builder, DatabaseSecretKeySource.PlatformKeyStore(config.keyDirectory))
    }

    private val v1IdentityHash: String by lazy {
        val schemaRoot = File("schemas").takeIf { it.isDirectory } ?: File("composeApp/schemas")
        val json = File(schemaRoot, "ist.civil.compose.database.CivilistProductDatabase/1.json").readText()
        Json.parseToJsonElement(json).jsonObject.getValue("database").jsonObject.getValue("identityHash").jsonPrimitive.content
    }

    private fun putBackToV1() {
        val connection = BundledSQLiteDriver().open(File(appDir, "civilist-product.db").absolutePath)
        try {
            for (table in listOf("RoutineCheck", "GoalAction", "GoalPillar", "Goal", "JournalEntry", "ProductSetting")) {
                connection.execSQL("DROP TABLE IF EXISTS `$table`")
            }
            connection.execSQL("UPDATE room_master_table SET identity_hash = '$v1IdentityHash' WHERE id = 42")
            connection.execSQL("PRAGMA user_version = 1")
        } finally {
            connection.close()
        }
    }

    @Test
    fun `a v1 register opens at v2 with its sealed rows intact and goals beside it`(): Unit = runBlocking {
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val owner = KeyPair().pubKey.toHexKey()

        val first = open()
        try {
            first.assetDao().upsertAsset(
                Asset(id = "a1", ownerPubKey = owner, name = "2014 Toyota Corolla", quantity = "1"),
            )
        } finally {
            first.close()
        }
        putBackToV1()

        val migrated = open()
        try {
            assertEquals("2014 Toyota Corolla", migrated.assetDao().getAsset(owner, "a1")?.name)
            migrated.goalDao().insertGoal(Goal(id = "g1", ownerPubKey = owner, title = "#1 pick, 8 teams"))
            assertEquals("#1 pick, 8 teams", assertNotNull(migrated.goalDao().getGoal(owner, "g1")).title)
        } finally {
            migrated.close()
        }
    }
}
