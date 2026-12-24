package ist.civil.compose.assets

import androidx.room3.Room
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.repository.DatabaseAssetRepository
import ist.civil.compose.identity.Identity
import ist.civil.compose.ui.view.model.AssetViewModel
import ist.civil.compose.ui.view.model.AssetsViewModel
import ist.civil.compose.ui.view.model.CategoriesUIState
import ist.civil.compose.ui.view.model.CategoriesViewModel
import ist.civil.compose.ui.view.state.AssetUIState
import ist.civil.compose.ui.view.state.AssetsUIState
import ist.civil.compose.ui.view.state.CategoryFilter
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate

/** docs/asset-management.md, Phase 5: arranging categories, through the screens' view models. */
@OptIn(ExperimentalCoroutinesApi::class)
class CategoryScreensJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())
    private val me = AssetTestSupport.signingIdentity("categories")
    private val active = MutableStateFlow<Identity?>(me)
    private val repository = DatabaseAssetRepository(db, active)
    private val attestor = AssetAttestor(db, active)
    private val now = Instant.fromEpochSeconds(1_797_811_200)

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        db.close()
    }

    private suspend fun <T> eventually(read: () -> T?, done: (T) -> Boolean): T {
        repeat(500) {
            read()?.takeIf(done)?.let { return it }
            delay(20)
        }
        error("never settled; last seen: ${read()}")
    }

    private suspend fun signedAsset(name: String, categoryId: String): String {
        val id = repository.newId()
        val record = AssetDraft(name = name, estimateAmount = "100", categoryId = categoryId)
            .toRecord(id, me.nostrPublicKey, now, now, LocalDate(2026, 12, 21))
        repository.saveAsset(record, emptySet())
        attestor.sign(record)
        return id
    }

    @Test
    fun `moving cars from vehicles to insured moves the counts and leaves the signatures`(): Unit = runBlocking {
        val vehicles = repository.createCategory("Vehicles", null)
        val insured = repository.createCategory("Insured", null)
        val cars = repository.createCategory("Cars", vehicles)
        val corolla = signedAsset("Corolla", cars)
        signedAsset("Polo", cars)

        val categories = CategoriesViewModel(repository).also { it.initiate() }
        val before = eventually({ categories.uiState as? CategoriesUIState.Loaded }) { it.rows.size == 3 }
        assertEquals(2, before.rows.first { it.row.node.id == vehicles }.count.total)
        assertEquals(0, before.rows.first { it.row.node.id == insured }.count.total)
        // The picker for Vehicles never offers Cars, which is under it.
        assertEquals(listOf(insured), before.moveTargets(vehicles).map { it.node.id })

        val moved = CompletableDeferred<Boolean>()
        categories.move(cars, insured) { moved.complete(it) }
        assertEquals(true, withTimeout(10_000) { moved.await() })
        val after = eventually({ categories.uiState as? CategoriesUIState.Loaded }) { s -> s.rows.first { it.row.node.id == insured }.count.total == 2 }
        assertEquals(0, after.rows.first { it.row.node.id == vehicles }.count.total)

        val page = AssetViewModel(corolla, repository, attestor).also { it.initiate() }
        val loaded = eventually({ page.uiState as? AssetUIState.Loaded }) { it.path.isNotEmpty() }
        assertEquals(listOf("Insured", "Cars"), loaded.path)
        assertEquals(AttestationStatus.Signed, loaded.status)
    }

    @Test
    fun `a move into its own subtree is refused`(): Unit = runBlocking {
        val home = repository.createCategory("Home", null)
        val kitchen = repository.createCategory("Kitchen", home)
        val categories = CategoriesViewModel(repository).also { it.initiate() }
        eventually({ categories.uiState as? CategoriesUIState.Loaded }) { it.rows.size == 2 }
        val moved = CompletableDeferred<Boolean>()
        categories.move(home, kitchen) { moved.complete(it) }
        assertFalse(withTimeout(10_000) { moved.await() })
    }

    @Test
    fun `deleting vehicles leaves its assets uncategorised and deletes none`(): Unit = runBlocking {
        val vehicles = repository.createCategory("Vehicles", null)
        signedAsset("Corolla", vehicles)
        signedAsset("Polo", vehicles)

        val categories = CategoriesViewModel(repository).also { it.initiate() }
        val loaded = eventually({ categories.uiState as? CategoriesUIState.Loaded }) { it.rows.size == 1 }
        val plan = loaded.deletePlan(vehicles)!!
        assertEquals(2, plan.assetsMoved)
        assertEquals(null, plan.movesTo)

        val deleted = CompletableDeferred<Unit>()
        categories.delete(vehicles) { deleted.complete(Unit) }
        withTimeout(10_000) { deleted.await() }

        val list = AssetsViewModel(repository).also { it.initiate() }
        val register = eventually({ list.uiState as? AssetsUIState.Loaded }) { it.categories.isEmpty() && it.assets.size == 2 }
        assertEquals(2, register.uncategorised.total)
        assertEquals(setOf(AttestationStatus.Signed), register.assets.map { it.status }.toSet())
    }

    @Test
    fun `choosing a category narrows the list to it and below`(): Unit = runBlocking {
        val home = repository.createCategory("Home", null)
        val kitchen = repository.createCategory("Kitchen", home)
        val vehicles = repository.createCategory("Vehicles", null)
        signedAsset("Kettle", kitchen)
        signedAsset("Corolla", vehicles)

        val list = AssetsViewModel(repository).also { it.initiate() }
        eventually({ list.uiState as? AssetsUIState.Loaded }) { it.assets.size == 2 }
        list.selectCategory(CategoryFilter.In(home))
        assertEquals(listOf("Kettle"), (list.uiState as AssetsUIState.Loaded).assets.map { it.asset.name })
        list.selectCategory(CategoryFilter.Uncategorised)
        assertEquals(emptyList(), (list.uiState as AssetsUIState.Loaded).assets)
        list.selectCategory(CategoryFilter.All)
        assertEquals(2, (list.uiState as AssetsUIState.Loaded).assets.size)
    }
}
