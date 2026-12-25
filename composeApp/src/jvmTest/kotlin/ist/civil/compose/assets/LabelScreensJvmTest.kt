package ist.civil.compose.assets

import androidx.room3.Room
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.repository.DatabaseAssetRepository
import ist.civil.compose.identity.Identity
import ist.civil.compose.ui.view.model.AssetsViewModel
import ist.civil.compose.ui.view.model.EditAssetUIState
import ist.civil.compose.ui.view.model.EditAssetViewModel
import ist.civil.compose.ui.view.model.LabelsUIState
import ist.civil.compose.ui.view.model.LabelsViewModel
import ist.civil.compose.ui.view.state.AssetsUIState
import ist.civil.compose.ui.view.state.CategoryFilter
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.LocalDate

/** docs/asset-management.md, Phase 6: labels, through the screens' view models. */
@OptIn(ExperimentalCoroutinesApi::class)
class LabelScreensJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())
    private val me = AssetTestSupport.signingIdentity("labels")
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

    private suspend fun signedAsset(name: String, labels: Set<String>, categoryId: String? = null): String {
        val id = repository.newId()
        val record = AssetDraft(name = name, estimateAmount = "100", categoryId = categoryId)
            .toRecord(id, me.nostrPublicKey, now, now, LocalDate(2026, 12, 21))
        repository.saveAsset(record, labels)
        attestor.sign(record)
        return id
    }

    @Test
    fun `labels filter the list, several at once mean all of them`(): Unit = runBlocking {
        val insured = repository.createLabel("Insured")
        val beach = repository.createLabel("Beach house")
        val vehicles = repository.createCategory("Vehicles", null)
        signedAsset("Corolla", setOf(insured), vehicles)
        signedAsset("Surfboard", setOf(insured, beach))
        signedAsset("Kettle", emptySet())

        val list = AssetsViewModel(repository).also { it.initiate() }
        val loaded = eventually({ list.uiState as? AssetsUIState.Loaded }) { it.assets.size == 3 }
        assertEquals(mapOf(insured to 2, beach to 1), loaded.labelCounts)

        list.toggleLabel(insured)
        assertEquals(setOf("Corolla", "Surfboard"), (list.uiState as AssetsUIState.Loaded).assets.map { it.asset.name }.toSet())
        list.toggleLabel(beach)
        assertEquals(listOf("Surfboard"), (list.uiState as AssetsUIState.Loaded).assets.map { it.asset.name })
        // With a category as well.
        list.toggleLabel(beach)
        list.selectCategory(CategoryFilter.In(vehicles))
        assertEquals(listOf("Corolla"), (list.uiState as AssetsUIState.Loaded).assets.map { it.asset.name })
        list.clearLabels()
        list.selectCategory(CategoryFilter.All)
        assertEquals(3, (list.uiState as AssetsUIState.Loaded).assets.size)
    }

    @Test
    fun `deleting a label leaves both assets, and both still signed`(): Unit = runBlocking {
        val insured = repository.createLabel("Insured")
        signedAsset("Corolla", setOf(insured))
        signedAsset("Surfboard", setOf(insured))

        val labels = LabelsViewModel(repository).also { it.initiate() }
        val loaded = eventually({ labels.uiState as? LabelsUIState.Loaded }) { it.rows.isNotEmpty() }
        assertEquals(2, loaded.rows.single().count)
        labels.delete(insured)
        eventually({ labels.uiState as? LabelsUIState.Loaded }) { it.rows.isEmpty() }

        val register = repository.register()
        assertEquals(2, register.assets.size)
        assertEquals(
            setOf(AttestationStatus.Signed),
            register.assets.map { AssetAttestor.status(it, register.attestationsByAsset[it.id].orEmpty()) }.toSet(),
        )
    }

    @Test
    fun `a label made inside the form is put on the asset`(): Unit = runBlocking {
        val editor = EditAssetViewModel(null, repository, attestor, decimalSeparator = '.').also { it.initiate() }
        eventually({ editor.uiState as? EditAssetUIState.Editing }) { true }
        editor.createLabel("To sell")
        val editing = eventually({ editor.uiState as? EditAssetUIState.Editing }) { it.labels.isNotEmpty() }
        assertEquals(setOf(editing.labels.single().id), editing.draft.labelIds)
    }
}
