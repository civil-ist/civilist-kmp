package ist.civil.compose.assets

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.Event
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.repository.DatabaseAssetRepository
import ist.civil.compose.identity.Identity
import ist.civil.compose.ui.composable.showsAssetsRow
import ist.civil.compose.ui.view.model.AssetViewModel
import ist.civil.compose.ui.view.model.AssetsViewModel
import ist.civil.compose.ui.view.model.EditAssetUIState
import ist.civil.compose.ui.view.model.EditAssetViewModel
import ist.civil.compose.ui.view.model.SaveOutcome
import ist.civil.compose.ui.view.state.AssetUIState
import ist.civil.compose.ui.view.state.AssetsUIState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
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

/**
 * docs/asset-management.md, Phase 4: the assets screens' view models on a real database, from
 * adding an asset to signing it again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AssetScreensJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())
    private val me = AssetTestSupport.signingIdentity("screens")
    private val active = MutableStateFlow<Identity?>(me)
    private val repository = DatabaseAssetRepository(db, active)
    private val attestor = AssetAttestor(db, active)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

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

    private suspend fun EditAssetViewModel.saveAndWait(sign: Boolean): SaveOutcome {
        val outcome = CompletableDeferred<SaveOutcome>()
        save(sign) { outcome.complete(it) }
        return withTimeout(10_000) { outcome.await() }
    }

    @Test
    fun `add an asset with every field, sign it, revalue it, sign it again`(): Unit = runBlocking {
        val editor = EditAssetViewModel(null, repository, attestor, decimalSeparator = '.').also { it.initiate() }
        eventually({ editor.uiState as? EditAssetUIState.Editing }) { true }
        editor.update { d, today ->
            d.copy(
                name = "2014 Toyota Corolla",
                description = "Silver, 1.6",
                manufacturer = "Toyota",
                model = "Corolla 1.6 Prestige",
                serialNumber = "AHTBB3JE500012345",
                customFields = listOf(CustomField("Registration", "CA 123-456")),
                purchaseAmount = "210000",
                purchasedOn = kotlinx.datetime.LocalDate(2014, 3, 8),
                purchasedFrom = "a dealer in Bellville",
            ).withEstimateAmount("95000", today)
        }
        val saved = assertIs<SaveOutcome.Saved>(editor.saveAndWait(sign = true))
        assertTrue(saved.signed)

        val page = AssetViewModel(saved.assetId, repository, attestor).also { it.initiate() }
        val loaded = eventually({ page.uiState as? AssetUIState.Loaded }) { it.history.size == 1 }
        assertEquals(AttestationStatus.Signed, loaded.status)
        // What was stored is what the plan's example says, field for field.
        assertEquals(AssetContent.of(loaded.asset), Event.fromJson(loaded.history.single().signedEventJson).content)

        // Revalue: the date follows the estimate to today, and the badge says changed.
        val reeditor = EditAssetViewModel(saved.assetId, repository, attestor, decimalSeparator = '.').also { it.initiate() }
        val editing = eventually({ reeditor.uiState as? EditAssetUIState.Editing }) { true }
        reeditor.update { d, today -> d.withEstimateAmount("90000", today) }
        assertEquals(editing.today, (reeditor.uiState as EditAssetUIState.Editing).draft.estimatedOn)
        assertIs<SaveOutcome.Saved>(reeditor.saveAndWait(sign = false))
        eventually({ page.uiState as? AssetUIState.Loaded }) { it.status == AttestationStatus.ChangedSinceSigned }

        val signedAgain = CompletableDeferred<String?>()
        page.sign { signedAgain.complete(it) }
        assertEquals(null, withTimeout(10_000) { signedAgain.await() })
        val after = eventually({ page.uiState as? AssetUIState.Loaded }) { it.history.size == 2 }
        assertEquals(AttestationStatus.Signed, after.status)
        assertTrue(after.history[0].signedAt >= after.history[1].signedAt, "newest first")
    }

    @Test
    fun `an asset with no estimate saves, and cannot be signed`(): Unit = runBlocking {
        val editor = EditAssetViewModel(null, repository, attestor, decimalSeparator = '.').also { it.initiate() }
        eventually({ editor.uiState as? EditAssetUIState.Editing }) { true }
        editor.update { d, _ -> d.copy(name = "Painting") }
        val editing = editor.uiState as EditAssetUIState.Editing
        assertTrue(editing.canSave)
        assertFalse(editing.canSign)
        val saved = assertIs<SaveOutcome.Saved>(editor.saveAndWait(sign = false))
        assertFalse(saved.signed)

        val list = AssetsViewModel(repository).also { it.initiate() }
        val loaded = eventually({ list.uiState as? AssetsUIState.Loaded }) { it.assets.isNotEmpty() }
        assertEquals(AttestationStatus.NotSigned, loaded.assets.single().status)
    }

    @Test
    fun `a set of four is one row that says so`(): Unit = runBlocking {
        val editor = EditAssetViewModel(null, repository, attestor, decimalSeparator = ',').also { it.initiate() }
        eventually({ editor.uiState as? EditAssetUIState.Editing }) { true }
        editor.update { d, today -> d.copy(name = "Dining chair", quantity = "4").withEstimateAmount("2 000,50", today) }
        assertIs<SaveOutcome.Saved>(editor.saveAndWait(sign = true))

        val list = AssetsViewModel(repository).also { it.initiate() }
        val row = eventually({ list.uiState as? AssetsUIState.Loaded }) { it.assets.isNotEmpty() }.assets.single()
        assertEquals(4, row.asset.quantity)
        assertEquals(Money(200_050, "ZAR"), row.asset.estimate)
        assertEquals(4, (list.uiState as AssetsUIState.Loaded).uncategorised.units)
    }

    @Test
    fun `the profile screen offers assets only to a profile that can sign`() {
        assertTrue(showsAssetsRow(canSign = true))
        assertFalse(showsAssetsRow(canSign = false))
    }

    @Test
    fun `a deleted asset's page says it is gone`(): Unit = runBlocking {
        val editor = EditAssetViewModel(null, repository, attestor, decimalSeparator = '.').also { it.initiate() }
        eventually({ editor.uiState as? EditAssetUIState.Editing }) { true }
        editor.update { d, _ -> d.copy(name = "Kettle") }
        val saved = assertIs<SaveOutcome.Saved>(editor.saveAndWait(sign = false))
        val page = AssetViewModel(saved.assetId, repository, attestor).also { it.initiate() }
        eventually({ page.uiState as? AssetUIState.Loaded }) { true }
        val deleted = CompletableDeferred<Unit>()
        page.delete { deleted.complete(Unit) }
        withTimeout(10_000) { deleted.await() }
        assertEquals(AssetUIState.Missing, eventually({ page.uiState }) { it == AssetUIState.Missing })
    }
}
