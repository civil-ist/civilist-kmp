package ist.civil.compose.database

import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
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
import ist.civil.compose.security.PendingProductErasureStore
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
import okio.Path.Companion.toPath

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

    private fun productDbBytes(appDir: File): ByteArray {
        val parts = appDir.listFiles().orEmpty()
            .filter { it.name.startsWith("civilist-product.db") && it.isFile }
            .map { it.readBytes() }
        val out = ByteArray(parts.sumOf { it.size })
        var offset = 0
        for (part in parts) {
            part.copyInto(out, offset)
            offset += part.size
        }
        return out
    }

    private fun ByteArray.containsAscii(needle: String): Boolean {
        val target = needle.encodeToByteArray()
        if (target.isEmpty() || target.size > size) return false
        outer@ for (i in 0..(size - target.size)) {
            for (j in target.indices) {
                if (this[i + j] != target[j]) continue@outer
            }
            return true
        }
        return false
    }

    @Test
    fun `forgetOwner and wipeData scrub deleted ciphertext from db and wal files`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-wal-scrub")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerA = KeyPair().pubKey.toHexKey()
        val ownerB = KeyPair().pubKey.toHexKey()

        val db = openPersistent(appDir)
        try {
            val idA = "CANARY_ROW_ID_OWNER_A_001"
            val idB = "CANARY_ROW_ID_OWNER_B_002"
            db.assetDao().insertAsset(sampleAsset(idA, ownerA, "Owner A Secret Safe"))
            db.assetDao().insertAsset(sampleAsset(idB, ownerB, "Owner B Kept Watch"))
            val rawCipherA = db.rawAssetDao().getAsset(ownerA, idA)!!.name
            val rawCipherB = db.rawAssetDao().getAsset(ownerB, idB)!!.name
            assertTrue(productDbBytes(appDir).containsAscii(rawCipherA))

            db.forgetOwner(ownerA)

            assertEquals(emptyList(), db.assetDao().getAssets(ownerA))
            assertEquals(1, db.assetDao().getAssets(ownerB).size)
            val afterForgetBytes = productDbBytes(appDir)
            assertFalse(afterForgetBytes.containsAscii(idA), "Owner A row id survived forgetOwner scrub")
            assertFalse(afterForgetBytes.containsAscii(rawCipherA), "Owner A ciphertext survived forgetOwner scrub")
            assertTrue(afterForgetBytes.containsAscii(rawCipherB))

            db.wipeData()
            val afterWipeBytes = productDbBytes(appDir)
            assertFalse(afterWipeBytes.containsAscii(idB), "Owner B row id survived wipeData scrub")
            assertFalse(afterWipeBytes.containsAscii(rawCipherB), "Owner B ciphertext survived wipeData scrub")
        } finally {
            db.close()
        }
    }

    @Test
    fun `forgetOwner blocked by busy WAL reader keeps pending erasure and completes scrub on reopen`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-busy-reader")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerA = KeyPair().pubKey.toHexKey()
        val ownerB = KeyPair().pubKey.toHexKey()
        val idA = "BUSY_CANARY_OWNER_A_111"

        var rawCipherA = ""
        val db = openPersistent(appDir)
        var rawReader: SQLiteConnection? = null
        try {
            db.assetDao().insertAsset(sampleAsset(idA, ownerA, "Gold Bullion"))
            db.assetDao().insertAsset(sampleAsset("KEPT_B", ownerB, "Silver Coin"))
            rawCipherA = db.rawAssetDao().getAsset(ownerA, idA)!!.name

            // Pin an open WAL read snapshot so wal_checkpoint(TRUNCATE) is busy.
            rawReader = BundledSQLiteDriver().open(File(appDir, "civilist-product.db").absolutePath)
            rawReader.execSQL("BEGIN DEFERRED")
            rawReader.prepare("SELECT COUNT(*) FROM `Asset`").use { stmt ->
                assertTrue(stmt.step())
                assertEquals(2L, stmt.getLong(0))
            }

            assertFailsWith<DatabaseSecretKeyException> {
                db.forgetOwner(ownerA)
            }
            assertTrue(
                ownerA.lowercase() in PendingProductErasureStore.loadPendingOwners(appDir.absolutePath.toPath()),
            )
        } finally {
            runCatching { db.close() }
        }

        // Release reader, then reopen -> onOpen completes verified WAL+VACUUM scrub and clears pending state.
        runCatching { rawReader?.execSQL("COMMIT") }
        runCatching { rawReader?.close() }

        val reopened = openPersistent(appDir)
        try {
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerA))
            assertEquals(1, reopened.assetDao().getAssets(ownerB).size)
            assertEquals(emptySet(), PendingProductErasureStore.loadPendingOwners(appDir.absolutePath.toPath()))
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idA))
            assertFalse(bytes.containsAscii(rawCipherA))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `pending owner erasure recorded on disk runs automatically on next open`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-pending-erasure")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerA = KeyPair().pubKey.toHexKey()
        val ownerB = KeyPair().pubKey.toHexKey()

        val first = openPersistent(appDir)
        try {
            first.assetDao().insertAsset(sampleAsset("a1", ownerA, "Should Be Erased"))
            first.assetDao().insertAsset(sampleAsset("b1", ownerB, "Should Stay"))
        } finally {
            first.close()
        }

        PendingProductErasureStore.recordPendingOwner(appDir.absolutePath.toPath(), ownerA)

        val reopened = openPersistent(appDir)
        try {
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerA))
            assertEquals(listOf("Should Stay"), reopened.assetDao().getAssets(ownerB).map { it.name })
            assertEquals(emptySet(), PendingProductErasureStore.loadPendingOwners(appDir.absolutePath.toPath()))
            val markerFile = File(appDir, PendingProductErasureStore.FILE_NAME)
            assertTrue(markerFile.isFile && markerFile.length() == 0L, "cleared marker must be replaced durably with empty payload")

            // A recreated profile for ownerA must keep its newly added register on subsequent opens.
            reopened.assetDao().insertAsset(sampleAsset("a2", ownerA, "Recreated Safe"))
        } finally {
            reopened.close()
        }

        val thirdOpen = openPersistent(appDir)
        try {
            assertEquals(listOf("Recreated Safe"), thirdOpen.assetDao().getAssets(ownerA).map { it.name })
        } finally {
            thirdOpen.close()
        }
    }

    @Test
    fun `pending wipeAll recorded on disk wipes all owners and scrubs WAL on next open`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-pending-wipe")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerA = KeyPair().pubKey.toHexKey()
        val ownerB = KeyPair().pubKey.toHexKey()
        val idA = "WIPE_CANARY_OWNER_A_111"
        val idB = "WIPE_CANARY_OWNER_B_222"

        var rawCipherA = ""
        var rawCipherB = ""
        val first = openPersistent(appDir)
        try {
            first.assetDao().insertAsset(sampleAsset(idA, ownerA, "Omega Speedmaster"))
            first.assetDao().insertAsset(sampleAsset(idB, ownerB, "Platinum Bar"))
            rawCipherA = first.rawAssetDao().getAsset(ownerA, idA)!!.name
            rawCipherB = first.rawAssetDao().getAsset(ownerB, idB)!!.name
        } finally {
            first.close()
        }

        PendingProductErasureStore.recordPendingWipeAll(appDir.absolutePath.toPath())

        val reopened = openPersistent(appDir)
        try {
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerA))
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerB))
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).isEmpty)
            val markerFile = File(appDir, PendingProductErasureStore.FILE_NAME)
            assertTrue(markerFile.isFile && markerFile.length() == 0L)
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idA), "Owner A id survived pending wipeAll scrub")
            assertFalse(bytes.containsAscii(idB), "Owner B id survived pending wipeAll scrub")
            assertFalse(bytes.containsAscii(rawCipherA), "Owner A ciphertext survived pending wipeAll scrub")
            assertFalse(bytes.containsAscii(rawCipherB), "Owner B ciphertext survived pending wipeAll scrub")

            reopened.assetDao().insertAsset(sampleAsset("fresh", ownerA, "Post-Wipe Asset"))
        } finally {
            reopened.close()
        }

        val thirdOpen = openPersistent(appDir)
        try {
            assertEquals(listOf("Post-Wipe Asset"), thirdOpen.assetDao().getAssets(ownerA).map { it.name })
        } finally {
            thirdOpen.close()
        }
    }

    @Test
    fun `wipeData blocked by busy WAL reader keeps pending wipeAll and completes scrub on reopen`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-busy-wipe")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerA = KeyPair().pubKey.toHexKey()
        val idA = "BUSY_WIPE_CANARY_A"

        var rawCipherA = ""
        val db = openPersistent(appDir)
        var rawReader: SQLiteConnection? = null
        try {
            db.assetDao().insertAsset(sampleAsset(idA, ownerA, "Vault Gold"))
            rawCipherA = db.rawAssetDao().getAsset(ownerA, idA)!!.name

            rawReader = BundledSQLiteDriver().open(File(appDir, "civilist-product.db").absolutePath)
            rawReader.execSQL("BEGIN DEFERRED")
            rawReader.prepare("SELECT COUNT(*) FROM `Asset`").use { stmt ->
                assertTrue(stmt.step())
                assertEquals(1L, stmt.getLong(0))
            }

            assertFailsWith<DatabaseSecretKeyException> {
                db.wipeData()
            }
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).wipeAll)
        } finally {
            runCatching { db.close() }
        }

        runCatching { rawReader?.execSQL("COMMIT") }
        runCatching { rawReader?.close() }

        val reopened = openPersistent(appDir)
        try {
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerA))
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).isEmpty)
            val markerFile = File(appDir, PendingProductErasureStore.FILE_NAME)
            assertTrue(markerFile.isFile && markerFile.length() == 0L)
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idA))
            assertFalse(bytes.containsAscii(rawCipherA))
        } finally {
            reopened.close()
        }
    }
}
