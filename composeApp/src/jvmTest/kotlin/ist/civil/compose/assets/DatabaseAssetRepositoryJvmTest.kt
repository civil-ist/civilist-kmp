package ist.civil.compose.assets

import androidx.room3.Room
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.repository.DatabaseAssetRepository
import mobi.giza.compose.identity.Identity
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate

/** docs/asset-management.md, Phase 2: the register against a real database. */
class DatabaseAssetRepositoryJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())

    @AfterTest
    fun closeDb() = db.close()

    private val me = AssetTestSupport.signingIdentity("me")
    private val other = AssetTestSupport.signingIdentity("other")
    private val active = MutableStateFlow<Identity?>(me)
    private val repository = DatabaseAssetRepository(db, active)

    private val now = Instant.fromEpochSeconds(1_797_811_200)
    private val today = LocalDate(2026, 12, 21)

    private suspend fun add(name: String, categoryId: String? = null, quantity: Int = 1, labels: Set<String> = emptySet()): String {
        val id = repository.newId()
        repository.saveAsset(
            AssetDraft(name = name, quantity = quantity.toString(), estimateAmount = "100", categoryId = categoryId)
                .toRecord(id, me.nostrPublicKey, now, now, today),
            labels,
        )
        return id
    }

    @Test
    fun `an asset saves with its labels, and comes back typed`(): Unit = runBlocking {
        val insured = repository.createLabel("Insured")
        val id = add("Corolla", labels = setOf(insured, "no-such-label"))

        val register = repository.observeRegister().first()
        val corolla = register.asset(id)!!
        assertEquals("Corolla", corolla.name)
        assertEquals(Money(10_000, "ZAR"), corolla.estimate)
        assertEquals(listOf("Insured"), register.labelsOf(id).map { it.name })
        assertEquals(mapOf(insured to 1), register.labelCounts())
    }

    @Test
    fun `counts follow moves, and a move into its own subtree is refused`(): Unit = runBlocking {
        val home = repository.createCategory("Home", null)
        val kitchen = repository.createCategory("Kitchen", home)
        val small = repository.createCategory("Small appliances", kitchen)
        val vehicles = repository.createCategory("Vehicles", null)
        add("Kettle", small)
        add("Chairs", kitchen, quantity = 4)
        val corolla = add("Corolla", vehicles)

        assertEquals(CategoryCount(0, 2, 5), repository.register().tree.counts()[home])

        assertFalse(repository.moveCategory(home, small), "a category moved under its own descendant")
        assertTrue(repository.moveCategory(kitchen, vehicles))
        val moved = repository.register().tree.counts()
        assertEquals(CategoryCount(0, 0, 0), moved[home])
        assertEquals(CategoryCount(1, 3, 6), moved[vehicles])

        assertTrue(repository.moveAsset(corolla, null))
        assertEquals(1, repository.register().tree.counts()[null]!!.total)
        assertFalse(repository.moveAsset(corolla, "no-such-category"))
    }

    @Test
    fun `deleting a category moves its contents up and deletes no asset`(): Unit = runBlocking {
        val home = repository.createCategory("Home", null)
        val kitchen = repository.createCategory("Kitchen", home)
        val small = repository.createCategory("Small", kitchen)
        add("Chairs", kitchen)
        add("Kettle", small)
        val before = repository.register().tree.counts()[home]

        val plan = repository.deleteCategory(kitchen)!!
        assertEquals(home, plan.movesTo)
        assertEquals(1, plan.assetsMoved)
        assertEquals(1, plan.subCategoriesMoved)

        val register = repository.register()
        assertEquals(2, register.assets.size)
        // Kitchen's own asset is now filed directly in Home; Home's totals do not move.
        val after = register.tree.counts()[home]!!
        assertEquals(before!!.total, after.total)
        assertEquals(before.units, after.units)
        assertEquals(1, after.direct)
        assertEquals(home, register.tree.parentOf(small))

        // A top-level category's contents go to the top and to Uncategorised.
        repository.deleteCategory(home)
        val top = repository.register()
        assertEquals(2, top.assets.size)
        assertEquals(1, top.tree.counts()[null]!!.total)
        assertNull(top.tree.parentOf(small))
    }

    @Test
    fun `deleting a label leaves the assets that carried it`(): Unit = runBlocking {
        val insured = repository.createLabel("Insured")
        val a = add("A", labels = setOf(insured))
        add("B", labels = setOf(insured))
        assertTrue(repository.deleteLabel(insured))
        val register = repository.register()
        assertEquals(2, register.assets.size)
        assertEquals(emptyList(), register.labelsOf(a))
    }

    @Test
    fun `each profile sees and writes only its own register`(): Unit = runBlocking {
        val mine = add("Mine")
        val category = repository.createCategory("Mine", null)

        active.value = other
        assertEquals(emptyList(), repository.register().assets)
        assertEquals(emptyList(), repository.observeRegister().first().assets)
        assertFalse(repository.deleteAsset(mine))
        assertFalse(repository.renameCategory(category, "Theirs"))
        assertFailsWith<IllegalArgumentException> {
            repository.saveAsset(
                AssetDraft(name = "Forged", estimateAmount = "1").toRecord(repository.newId(), me.nostrPublicKey, now, now, today),
                emptySet(),
            )
        }

        active.value = me
        assertEquals(listOf("Mine"), repository.register().assets.map { it.name })
        assertEquals(listOf("Mine"), repository.register().categories.map { it.name })

        active.value = null
        assertNull(repository.observeRegister().first().ownerPubKey)
    }

    @Test
    fun `saving with another profile's existing asset id fails and does not overwrite`(): Unit = runBlocking {
        val label = repository.createLabel("Insured")
        val mine = add("Original Corolla", labels = setOf(label))

        active.value = other
        assertFails {
            repository.saveAsset(
                AssetDraft(name = "Overwritten", estimateAmount = "1")
                    .toRecord(mine, other.nostrPublicKey, now, now, today),
                emptySet(),
            )
        }

        active.value = me
        val register = repository.register()
        assertEquals("Original Corolla", register.asset(mine)!!.name)
        assertEquals(listOf("Insured"), register.labelsOf(mine).map { it.name })
    }
}
