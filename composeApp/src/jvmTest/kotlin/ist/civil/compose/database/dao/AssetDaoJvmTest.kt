package ist.civil.compose.database.dao

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.model.Asset
import ist.civil.compose.database.model.AssetAttestation
import ist.civil.compose.database.model.AssetCategory
import ist.civil.compose.database.model.AssetLabel
import ist.civil.compose.database.model.AssetLabelRelation
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * `CivilistProductDatabase` v1 (docs/asset-management.md, Phase 1): what the register's tables do on
 * their own, before any code arranges them.
 */
class AssetDaoJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())

    @AfterTest
    fun closeDb() = db.close()

    private val dao get() = db.assetDao()
    private val me = KeyPair().pubKey.toHexKey()
    private val other = KeyPair().pubKey.toHexKey()

    private fun asset(id: String, owner: String = me, categoryId: String? = null) = Asset(
        id = id,
        ownerPubKey = owner,
        name = "Asset $id",
        quantity = "1",
        estimateMinor = "9500000",
        estimateCurrency = "ZAR",
        estimatedOn = "2026-12-21",
        categoryId = categoryId,
    )

    private fun category(id: String, parentId: String? = null, owner: String = me) =
        AssetCategory(id = id, ownerPubKey = owner, name = "Category $id", parentId = parentId)

    @Test
    fun `a second profile's register is invisible`(): Unit = runBlocking {
        dao.upsertAsset(asset("a1"))
        dao.upsertAsset(asset("b1", owner = other))
        dao.upsertCategory(category("c1"))
        dao.upsertCategory(category("c2", owner = other))

        assertEquals(listOf("a1"), dao.getAssets(me).map { it.id })
        assertEquals(listOf("a1"), dao.observeAssets(me).first().map { it.id })
        assertNull(dao.getAsset(me, "b1"))
        assertEquals(listOf("c1"), dao.getCategories(me).map { it.id })
        assertEquals(0, dao.deleteAsset(me, "b1"), "one owner deleted another's asset")
        assertEquals(1, dao.countAssets(other))
    }

    @Test
    fun `deleting an asset takes its labels' relations and its attestations`(): Unit = runBlocking {
        dao.upsertAsset(asset("a1"))
        dao.upsertLabel(AssetLabel(id = "l1", ownerPubKey = me, name = "Insured"))
        dao.addLabel(AssetLabelRelation("a1", "l1"))
        dao.insertAttestation(
            AssetAttestation(eventId = "e".repeat(64), assetId = "a1", ownerPubKey = me, signedEventJson = "{}", signedAt = Instant.fromEpochSeconds(1_797_811_200)),
        )

        dao.deleteAsset(me, "a1")

        assertEquals(emptyList(), dao.getLabelRelations(me))
        assertEquals(emptyList(), dao.getAttestations(me, "a1"))
        assertEquals(listOf("l1"), dao.getLabels(me).map { it.id }, "the label itself went with the asset")
    }

    @Test
    fun `a category that disappears leaves its assets uncategorised`(): Unit = runBlocking {
        dao.upsertCategory(category("c1"))
        dao.upsertAsset(asset("a1", categoryId = "c1"))

        dao.deleteCategory(me, "c1")

        assertNull(dao.getAsset(me, "a1")!!.categoryId)
    }

    @Test
    fun `a category with children cannot be deleted on its own`(): Unit = runBlocking {
        dao.upsertCategory(category("c1"))
        dao.upsertCategory(category("c2", parentId = "c1"))

        assertFails { dao.deleteCategory(me, "c1") }
        assertEquals(setOf("c1", "c2"), dao.getCategories(me).map { it.id }.toSet())

        // Every category of a profile goes in one statement when it is forgotten.
        dao.deleteAllCategories(me)
        assertEquals(emptyList(), dao.getCategories(me))
    }

    @Test
    fun `moving and reassigning touch only the owner's rows`(): Unit = runBlocking {
        val at = Instant.fromEpochSeconds(1_797_811_200)
        dao.upsertCategory(category("c1"))
        dao.upsertCategory(category("c2"))
        dao.upsertCategory(category("c3", parentId = "c1"))
        dao.upsertAsset(asset("a1", categoryId = "c1"))

        assertEquals(1, dao.moveAsset(me, "a1", "c2", at))
        assertEquals("c2", dao.getAsset(me, "a1")!!.categoryId)
        assertEquals(1, dao.reassignAssets(me, "c2", null, at))
        assertNull(dao.getAsset(me, "a1")!!.categoryId)
        assertEquals(1, dao.reparentChildren(me, "c1", "c2", at))
        assertEquals("c2", dao.getCategory(me, "c3")!!.parentId)
        assertEquals(0, dao.moveAsset(other, "a1", "c1", at))
    }

    @Test
    fun `a name read straight from the table is ciphertext, and opens only in its own row`(): Unit = runBlocking {
        dao.upsertAsset(asset("a1").copy(name = "2014 Toyota Corolla", serialNumber = "AHTBB3JE500012345"))
        dao.upsertAsset(asset("a2"))

        val raw = db.rawAssetDao().getAsset(me, "a1")!!
        assertNotEquals("2014 Toyota Corolla", raw.name)
        assertTrue("Toyota" !in raw.name && "AHTBB3" !in raw.serialNumber!!, "plaintext at rest")
        assertTrue("9500000" !in raw.estimateMinor!!, "a value at rest in the clear")
        assertEquals("2014 Toyota Corolla", dao.getAsset(me, "a1")!!.name)

        // The same ciphertext moved to another row does not open.
        val a2 = db.rawAssetDao().getAsset(me, "a2")!!
        db.rawAssetDao().upsertAsset(a2.copy(name = raw.name))
        assertFails { dao.getAsset(me, "a2") }
    }

    @Test
    fun `upserting with another owner's primary key aborts and leaves the original row intact`(): Unit = runBlocking {
        dao.insertAsset(asset("a1").copy(name = "Owner One Asset"))
        dao.insertCategory(category("c1").copy(name = "Owner One Category"))
        dao.insertLabel(AssetLabel(id = "l1", ownerPubKey = me, name = "Owner One Label"))
        dao.addLabel(AssetLabelRelation("a1", "l1"))

        assertFails { dao.upsertAsset(asset("a1", owner = other).copy(name = "Hijacked")) }
        assertFails { dao.upsertCategory(category("c1", owner = other).copy(name = "Hijacked")) }
        assertFails { dao.upsertLabel(AssetLabel(id = "l1", ownerPubKey = other, name = "Hijacked")) }
        assertEquals(0, dao.removeLabel(other, "a1", "l1"))

        assertEquals("Owner One Asset", dao.getAsset(me, "a1")!!.name)
        assertEquals("Owner One Category", dao.getCategory(me, "c1")!!.name)
        assertEquals(listOf("Owner One Label"), dao.getLabels(me).map { it.name })
        assertEquals(1, dao.getLabelRelations(me).size)
    }
}
