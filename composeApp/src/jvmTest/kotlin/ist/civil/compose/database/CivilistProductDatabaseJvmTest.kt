package ist.civil.compose.database

import androidx.room3.Room
import androidx.room3.useReaderConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import fr.acinq.phoenix.security.JvmKeyStore
import mobi.giza.compose.PlatformContext
import ist.civil.compose.assets.AssetRecord
import ist.civil.compose.assets.AssetTestSupport
import ist.civil.compose.assets.Money
import ist.civil.compose.database.builder.PlatformProductDatabaseBuilder
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.model.Asset
import ist.civil.compose.database.model.AssetCategory
import ist.civil.compose.database.repository.DatabaseAssetRepository
import mobi.giza.compose.identity.Identity
import mobi.giza.compose.security.DatabaseSecretKeyException
import mobi.giza.compose.security.DatabaseSecretKeySource
import mobi.giza.compose.security.DatabaseSecretKeyStore
import mobi.giza.compose.security.DesktopKeyStoreBootstrap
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
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath

/**
 * Verifies [CivilistProductDatabase] persistence, independent DEK sealing (`civilist-product-dek.enc`),
 * fail-closed missing-key checks, [CivilistProductDatabase.wipeData], and schema separation from
 * [GizaDatabase].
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
    fun `exported schemas keep CivilistProductDatabase v1 separate from GizaDatabase`() {
        val schemaRoot = File("schemas").takeIf { it.isDirectory } ?: File("composeApp/schemas")
        val productSchema = File(schemaRoot, "ist.civil.compose.database.CivilistProductDatabase/1.json")
        // The library's schemas, from the submodule (composeApp/build.gradle.kts sets the directory).
        val auxSchema70 = File(System.getProperty("civilist.librarySchemaDir"), "70.json")
        assertTrue(productSchema.isFile, "Missing exported CivilistProductDatabase schema at ${productSchema.path}")
        assertTrue(auxSchema70.isFile, "Missing GizaDatabase v70 schema at ${auxSchema70.path}")
        val productJson = productSchema.readText()
        val auxJson = auxSchema70.readText()
        assertTrue("AssetAttestation" in productJson)
        assertFalse("AssetAttestation" in auxJson)
        // v2 adds goals on a profile (docs/harada-method.md), still nowhere near the library's.
        val productV2 = File(schemaRoot, "ist.civil.compose.database.CivilistProductDatabase/2.json").readText()
        for (table in listOf("Goal", "GoalPillar", "GoalAction", "RoutineCheck", "JournalEntry", "ProductSetting")) {
            assertTrue("\"tableName\": \"$table\"" in productV2, "v2 schema is missing $table")
            assertFalse("\"tableName\": \"$table\"" in auxJson, "the library's schema has $table")
        }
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
            assertTrue(markerFile.isFile, "cleared marker must remain durably written")
            assertTrue("PENDING_" !in markerFile.readText(), "cleared marker must hold no pending entries")
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).seq >= 1L)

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
            assertTrue(markerFile.isFile && "PENDING_" !in markerFile.readText())
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).seq >= 1L)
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
            assertTrue(markerFile.isFile && "PENDING_" !in markerFile.readText())
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).seq >= 1L)
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idA))
            assertFalse(bytes.containsAscii(rawCipherA))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `saveAsset paused after ready is fenced by concurrent forgetOwner and leaves no surviving row`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-fence-forget")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val identityA = AssetTestSupport.signingIdentity("fence/a")
        val identityB = AssetTestSupport.signingIdentity("fence/b")
        val ownerA = identityA.nostrPublicKey
        val ownerB = identityB.nostrPublicKey
        val idSeedA = "FENCE_FORGET_SEED_A"
        val idRaceA = "FENCE_FORGET_RACE_A"
        val now = Instant.fromEpochSeconds(1_797_811_200)

        val db = openPersistent(appDir)
        val active = MutableStateFlow<Identity?>(identityA)
        val repo = DatabaseAssetRepository(db, active)
        try {
            db.assetDao().insertAsset(sampleAsset(idSeedA, ownerA, "Existing Asset A"))
            db.assetDao().insertAsset(sampleAsset("KEPT_B", ownerB, "Existing Asset B"))

            val reachedBeforeTx = CompletableDeferred<Unit>()
            val releaseSave = CompletableDeferred<Unit>()
            db.beforeWriteTransactionHookForTest = {
                reachedBeforeTx.complete(Unit)
                releaseSave.await()
            }

            val raceRecord = AssetRecord(
                id = idRaceA,
                ownerPubKey = ownerA,
                name = "Late Racing Asset",
                quantity = 1,
                estimate = Money(123_400, "ZAR"),
                createdAt = now,
                updatedAt = now,
            )
            val saveJob = async(Dispatchers.Default) {
                runCatching { repo.saveAsset(raceRecord, emptySet()) }.exceptionOrNull()
            }
            withTimeout(5_000) { reachedBeforeTx.await() }

            db.beforeWriteTransactionHookForTest = null
            db.forgetOwner(ownerA)
            assertEquals(emptyList(), db.assetDao().getAssets(ownerA))
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).isEmpty)

            releaseSave.complete(Unit)
            assertTrue(saveJob.await() is ProductWriteFencedException, "in-flight save must fail with ProductWriteFencedException")

            assertEquals(emptyList(), db.assetDao().getAssets(ownerA))
            assertEquals(1, db.assetDao().getAssets(ownerB).size)
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idSeedA))
            assertFalse(bytes.containsAscii(idRaceA))
        } finally {
            db.beforeWriteTransactionHookForTest = null
            db.close()
        }

        val reopened = openPersistent(appDir)
        try {
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerA))
            assertEquals(1, reopened.assetDao().getAssets(ownerB).size)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `saveAsset paused after ready is fenced by concurrent wipeData and leaves no surviving row`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-fence-wipe")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val identityA = AssetTestSupport.signingIdentity("fence-wipe/a")
        val identityB = AssetTestSupport.signingIdentity("fence-wipe/b")
        val ownerA = identityA.nostrPublicKey
        val ownerB = identityB.nostrPublicKey
        val idRaceA = "FENCE_WIPE_RACE_A"
        val now = Instant.fromEpochSeconds(1_797_811_200)

        val db = openPersistent(appDir)
        val repo = DatabaseAssetRepository(db, MutableStateFlow<Identity?>(identityA))
        try {
            db.assetDao().insertAsset(sampleAsset("SEED_A", ownerA, "Existing A"))
            db.assetDao().insertAsset(sampleAsset("SEED_B", ownerB, "Existing B"))

            val reachedBeforeTx = CompletableDeferred<Unit>()
            val releaseSave = CompletableDeferred<Unit>()
            db.beforeWriteTransactionHookForTest = {
                reachedBeforeTx.complete(Unit)
                releaseSave.await()
            }

            val raceRecord = AssetRecord(
                id = idRaceA,
                ownerPubKey = ownerA,
                name = "Late Racing Wipe Asset",
                quantity = 1,
                estimate = Money(50_000, "ZAR"),
                createdAt = now,
                updatedAt = now,
            )
            val saveJob = async(Dispatchers.Default) {
                runCatching { repo.saveAsset(raceRecord, emptySet()) }.exceptionOrNull()
            }
            withTimeout(5_000) { reachedBeforeTx.await() }

            db.beforeWriteTransactionHookForTest = null
            db.wipeData()
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).isEmpty)

            releaseSave.complete(Unit)
            assertTrue(saveJob.await() is ProductWriteFencedException, "in-flight save must fail with ProductWriteFencedException")

            assertEquals(emptyList(), db.assetDao().getAssets(ownerA))
            assertEquals(emptyList(), db.assetDao().getAssets(ownerB))
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idRaceA))
            assertFalse(bytes.containsAscii("SEED_A"))
            assertFalse(bytes.containsAscii("SEED_B"))
        } finally {
            db.beforeWriteTransactionHookForTest = null
            db.close()
        }
    }

    @Test
    fun `write inside active transaction is rolled back when prepareForgetOwner fires before commit`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-fence-commit")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val identityA = AssetTestSupport.signingIdentity("fence-commit/a")
        val ownerA = identityA.nostrPublicKey
        val now = Instant.fromEpochSeconds(1_797_811_200)

        val db = openPersistent(appDir)
        val repo = DatabaseAssetRepository(db, MutableStateFlow<Identity?>(identityA))
        try {
            db.beforeWriteCommitHookForTest = {
                db.prepareForgetOwner(ownerA)
            }
            val record = AssetRecord(
                id = "ROLLBACK_BEFORE_COMMIT",
                ownerPubKey = ownerA,
                name = "Should Roll Back",
                quantity = 1,
                createdAt = now,
                updatedAt = now,
            )
            assertFailsWith<ProductWriteFencedException> {
                repo.saveAsset(record, emptySet())
            }
            assertEquals(emptyList(), db.rawAssetDao().getAssets(ownerA))
            assertTrue(ownerA.lowercase() in PendingProductErasureStore.loadPendingOwners(appDir.absolutePath.toPath()))
        } finally {
            db.beforeWriteCommitHookForTest = null
            db.close()
        }
    }

    @Test
    fun `forgetOwner erases mixed-case ownerPubKey rows on warm path`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-mixed-case")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerLower = KeyPair().pubKey.toHexKey().lowercase()
        val ownerMixed = ownerLower.mapIndexed { idx, ch -> if (idx % 2 == 0) ch.uppercaseChar() else ch }.joinToString("")
        val idMixed = "MIXED_CASE_OWNER_ASSET"

        val db = openPersistent(appDir)
        try {
            db.assetDao().insertAsset(sampleAsset(idMixed, ownerMixed, "Mixed Case Asset"))
            assertEquals(1, db.rawAssetDao().getAssets(ownerMixed).size)
            val rawCipher = db.rawAssetDao().getAsset(ownerMixed, idMixed)!!.name

            db.forgetOwner(ownerLower)
            assertEquals(emptyList(), db.rawAssetDao().getAssets(ownerMixed))
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idMixed))
            assertFalse(bytes.containsAscii(rawCipher))
        } finally {
            db.close()
        }
    }

    @Test
    fun `writer capturing during epoch bump before pending marker disk write is fenced`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-epoch-gap")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerA = KeyPair().pubKey.toHexKey()
        val ownerB = KeyPair().pubKey.toHexKey()

        val db = openPersistent(appDir)
        try {
            db.assetDao().insertAsset(sampleAsset("a1", ownerA, "Owner A Asset"))
            db.assetDao().insertAsset(sampleAsset("b1", ownerB, "Owner B Asset"))

            var captureAttemptedDuringOwnerGap = false
            db.secretCipherHolder.afterErasureEpochBumpHookForTest = {
                captureAttemptedDuringOwnerGap = true
                assertFailsWith<ProductWriteFencedException> {
                    db.captureWriteToken(ownerA)
                }
            }
            db.forgetOwner(ownerA)
            assertTrue(captureAttemptedDuringOwnerGap)

            var captureAttemptedDuringWipeGap = false
            db.secretCipherHolder.afterErasureEpochBumpHookForTest = {
                captureAttemptedDuringWipeGap = true
                assertFailsWith<ProductWriteFencedException> {
                    db.captureWriteToken(ownerB)
                }
            }
            db.wipeData()
            assertTrue(captureAttemptedDuringWipeGap)
        } finally {
            db.secretCipherHolder.afterErasureEpochBumpHookForTest = null
            db.close()
        }

        val reopened = openPersistent(appDir)
        try {
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerA))
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerB))
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).isEmpty)
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `older forgetOwner does not clear newer overlapping prepareForgetOwner intent and cold reopen completes it`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-overlap-forget")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerA = KeyPair().pubKey.toHexKey()
        val ownerB = KeyPair().pubKey.toHexKey()
        val idPostIntent = "OVERLAP_FORGET_CANARY_A"

        var rawCipherPostIntent = ""
        val db = openPersistent(appDir)
        try {
            db.assetDao().insertAsset(sampleAsset("seed-a", ownerA, "Initial A"))
            db.assetDao().insertAsset(sampleAsset("seed-b", ownerB, "Kept B"))

            var fired = false
            db.beforeErasureClearHookForTest = {
                if (!fired) {
                    fired = true
                    db.prepareForgetOwner(ownerA)
                    db.rawAssetDao().insertAsset(sampleAsset(idPostIntent, ownerA, "Post-Intent Row"))
                    rawCipherPostIntent = db.rawAssetDao().getAsset(ownerA, idPostIntent)!!.name
                }
            }
            db.forgetOwner(ownerA)
            assertTrue(fired)
            val stateAfterFirst = PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath())
            assertTrue((stateAfterFirst.ownerGenerations[ownerA.lowercase()] ?: 0L) >= 2L)
            assertTrue(db.secretCipherHolder.pendingMaintenance)
        } finally {
            db.beforeErasureClearHookForTest = null
            db.close()
        }

        val reopened = openPersistent(appDir)
        try {
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerA))
            assertEquals(listOf("Kept B"), reopened.assetDao().getAssets(ownerB).map { it.name })
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).isEmpty)
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idPostIntent))
            assertFalse(bytes.containsAscii(rawCipherPostIntent))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `older wipeData does not clear newer overlapping prepareWipeData intent and cold reopen completes it`(): Unit = runBlocking {
        val appDir = newDir("civilist-product-overlap-wipe")
        DesktopKeyStoreBootstrap.unlockDurably("product-db-passphrase".toCharArray(), appDir)
        val ownerA = KeyPair().pubKey.toHexKey()
        val idPostIntent = "OVERLAP_WIPE_CANARY_A"

        var rawCipherPostIntent = ""
        val db = openPersistent(appDir)
        try {
            db.assetDao().insertAsset(sampleAsset("seed-a", ownerA, "Initial A"))

            var fired = false
            db.beforeErasureClearHookForTest = {
                if (!fired) {
                    fired = true
                    db.prepareWipeData()
                    db.rawAssetDao().insertAsset(sampleAsset(idPostIntent, ownerA, "Post-Wipe-Intent Row"))
                    rawCipherPostIntent = db.rawAssetDao().getAsset(ownerA, idPostIntent)!!.name
                }
            }
            db.wipeData()
            assertTrue(fired)
            val stateAfterFirst = PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath())
            assertTrue(stateAfterFirst.wipeAllGeneration >= 2L)
            assertTrue(db.secretCipherHolder.pendingMaintenance)
        } finally {
            db.beforeErasureClearHookForTest = null
            db.close()
        }

        val reopened = openPersistent(appDir)
        try {
            assertEquals(emptyList(), reopened.assetDao().getAssets(ownerA))
            assertTrue(PendingProductErasureStore.loadPendingState(appDir.absolutePath.toPath()).isEmpty)
            val bytes = productDbBytes(appDir)
            assertFalse(bytes.containsAscii(idPostIntent))
            assertFalse(bytes.containsAscii(rawCipherPostIntent))
        } finally {
            reopened.close()
        }
    }
}
