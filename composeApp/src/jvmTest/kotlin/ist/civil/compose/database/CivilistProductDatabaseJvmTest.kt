package ist.civil.compose.database

import androidx.room3.Room
import androidx.room3.useReaderConnection
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import fr.acinq.phoenix.security.JvmKeyStore
import ist.civil.compose.PlatformContext
import ist.civil.compose.database.builder.PlatformProductDatabaseBuilder
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.model.Asset
import ist.civil.compose.database.model.AssetCategory
import ist.civil.compose.security.DatabaseSecretKeyException
import ist.civil.compose.security.DatabaseSecretKeySource
import ist.civil.compose.security.DatabaseSecretKeyStore
import ist.civil.compose.security.DesktopKeyStoreBootstrap
import ist.civil.compose.security.ProductDatabaseSecretKeyStore
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * Verifies [CivilistProductDatabase] persistence, independent DEK sealing (`civilist-product-dek.enc`),
 * fail-closed missing-key checks, [CivilistProductDatabase.wipeData], and schema separation from
 * [CivilistDatabase].
 */
class CivilistProductDatabaseJvmTest {
    private val tempDirs = mutableListOf<File>()

    private fun newDir(prefix: String): File =
        Files.createTempDirectory(prefix).toFile().also { tempDirs += it }

    @AfterTest
    fun cleanup() {
        JvmKeyStore.lock()
        tempDirs.forEach { it.deleteRecursively() }
        tempDirs.clear()
    }

    private fun openPersistent(appDir: File): CivilistProductDatabase {
        val config = PlatformProductDatabaseBuilder.getPersistentDatabaseConfig(PlatformContext(appDir))
        return getProductRoomDatabase(
            builder = config.builder,
            secretKeySource = DatabaseSecretKeySource.PlatformKeyStore(config.keyDirectory),
        )
    }

    private fun sampleAsset(id: String, owner: String, name: String) = Asset(
        id = id,
        ownerPubKey = owner,
        name = name,
        quantity = "1",
        estimateMinor = "250000",
        estimateCurrency = "ZAR",
        estimatedOn = "2026-12-24",
    )

    @Test
    fun `persistent product database seals at rest with its own db file and dek and survives reopen`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-persist")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val owner = KeyPair().pubKey.toHexKey()

        val first = openPersistent(appDir)
        try {
            first.assetDao().upsertAsset(sampleAsset("a1", owner, "1974 Seiko 6105"))
            val raw = first.rawAssetDao().getAsset(owner, "a1")!!
            assertNotEquals("1974 Seiko 6105", raw.name)
            assertFalse("Seiko" in raw.name)
        } finally {
            first.close()
        }

        assertTrue(File(appDir, "civilist-product.db").isFile)
        assertTrue(File(appDir, ProductDatabaseSecretKeyStore.FILE_NAME).isFile)
        assertFalse(File(appDir, "aux.db").exists())
        assertFalse(File(appDir, DatabaseSecretKeyStore.FILE_NAME).exists())

        val reopened = openPersistent(appDir)
        try {
            val loaded = reopened.assetDao().getAsset(owner, "a1")!!
            assertEquals("1974 Seiko 6105", loaded.name)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `reopening existing product database without its dek fails closed`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-missing-dek")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val owner = KeyPair().pubKey.toHexKey()

        val first = openPersistent(appDir)
        try {
            first.assetDao().upsertAsset(sampleAsset("a1", owner, "Family heirloom"))
        } finally {
            first.close()
        }

        val dekFile = File(appDir, ProductDatabaseSecretKeyStore.FILE_NAME)
        assertTrue(dekFile.delete())

        val reopened = openPersistent(appDir)
        try {
            assertFailsWith<DatabaseSecretKeyException> {
                reopened.assetDao().getAssets(owner)
            }
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `file-backed product database rejects EphemeralForInMemory key source`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-ephemeral-guard")
        val config = PlatformProductDatabaseBuilder.getPersistentDatabaseConfig(PlatformContext(appDir))
        val db = getProductRoomDatabase(
            builder = config.builder,
            secretKeySource = DatabaseSecretKeySource.EphemeralForInMemory,
        )
        try {
            assertFailsWith<IllegalStateException> {
                db.useReaderConnection { }
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun `wipeData clears all product tables`(): Unit = runBlocking {
        val db = getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())
        try {
            val owner = KeyPair().pubKey.toHexKey()
            db.assetDao().upsertCategory(AssetCategory(id = "c1", ownerPubKey = owner, name = "Tools"))
            db.assetDao().upsertAsset(sampleAsset("a1", owner, "Lathe").copy(categoryId = "c1"))

            db.wipeData()

            assertEquals(emptyList(), db.assetDao().getAssets(owner))
            assertEquals(emptyList(), db.assetDao().getCategories(owner))
        } finally {
            db.close()
        }
    }

    @Test
    fun `exported schemas keep CivilistProductDatabase v1 separate from CivilistDatabase`() {
        val schemaRoot = File("schemas").takeIf { it.isDirectory } ?: File("composeApp/schemas")
        val productSchema = File(schemaRoot, "ist.civil.compose.database.CivilistProductDatabase/1.json")
        val auxSchema70 = File(schemaRoot, "ist.civil.compose.database.CivilistDatabase/70.json")
        assertTrue(productSchema.isFile, "Missing exported CivilistProductDatabase schema at ${productSchema.path}")
        assertTrue(auxSchema70.isFile, "Missing CivilistDatabase v70 schema at ${auxSchema70.path}")
        val productJson = productSchema.readText()
        val auxJson = auxSchema70.readText()
        assertTrue("AssetAttestation" in productJson)
        assertFalse("AssetAttestation" in auxJson)
    }
}
