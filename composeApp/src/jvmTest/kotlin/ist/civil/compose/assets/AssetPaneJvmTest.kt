package ist.civil.compose.assets

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.room3.Room
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.repository.DatabaseAssetRepository
import ist.civil.compose.identity.Identity
import ist.civil.compose.ui.composable.AssetsScreen
import ist.civil.compose.ui.composable.navigation.routes.AssetRoute
import ist.civil.compose.ui.composable.navigation.routes.Route
import ist.civil.compose.ui.composable.widgets.ProvideSnackbarHost
import ist.civil.compose.ui.theme.CivilistTheme
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate

/**
 * docs/asset-management.md, Phase 7: from Expanded up the register is two panes, and the asset
 * pane follows the list. Below it, an asset is a route.
 *
 * The assets are told apart by their serial numbers, which only the asset's page shows: the name
 * is on the list row as well.
 */
@OptIn(ExperimentalTestApi::class)
class AssetPaneJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())
    private val me = AssetTestSupport.signingIdentity("pane")
    private val active = MutableStateFlow<Identity?>(me)
    private val repository = DatabaseAssetRepository(db, active)
    private val attestor = AssetAttestor(db, active)
    private val now = Instant.fromEpochSeconds(1_797_811_200)
    private val navigated = mutableListOf<Route>()

    @AfterTest
    fun closeDb() = db.close()

    private fun seed(): Map<String, String> = runBlocking {
        listOf("Corolla" to "AHT-COROLLA", "Polo" to "WVW-POLO").associate { (name, serial) ->
            val id = repository.newId()
            repository.saveAsset(
                AssetDraft(name = name, serialNumber = serial, estimateAmount = "100")
                    .toRecord(id, me.nostrPublicKey, now, now, LocalDate(2026, 12, 21)),
                emptySet(),
            )
            name to id
        }
    }

    @Composable
    private fun Register() {
        CivilistTheme {
            ProvideSnackbarHost {
                AssetsScreen(
                    activeUserPublicKey = me.nostrPublicKey,
                    assetRepository = repository,
                    attestor = attestor,
                    onNavigateToRoute = { navigated += it },
                    onNavigateBack = {},
                )
            }
        }
    }

    private fun ComposeUiTest.open(name: String) {
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(name).fetchSemanticsNodes().isNotEmpty() }
        // The row's text is merged into the list item, under the card that takes the tap: a tap on
        // the name lands on the card.
        onAllNodesWithText(name).onFirst().performClick()
    }

    private fun ComposeUiTest.await(text: String) {
        waitUntil(timeoutMillis = 5_000) { onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText(text).assertIsDisplayed()
    }

    @Test
    fun `in a wide window the pane shows the asset chosen, and then the next one`() = runDesktopComposeUiTest(1200, 900) {
        seed()
        setContent { Register() }

        open("Corolla")
        await("AHT-COROLLA")
        open("Polo")
        await("WVW-POLO")
        onNodeWithText("AHT-COROLLA").assertDoesNotExist()
        assertEquals(emptyList(), navigated, "a wide window opens an asset beside the list, not as a route")
    }

    @Test
    fun `in a narrow window an asset is a route`() = runDesktopComposeUiTest(400, 900) {
        val ids = seed()
        setContent { Register() }

        open("Corolla")
        waitUntil(timeoutMillis = 5_000) { navigated.isNotEmpty() }
        assertEquals(listOf<Route>(AssetRoute(me.nostrPublicKey, ids.getValue("Corolla"))), navigated)
        onNodeWithText("AHT-COROLLA").assertDoesNotExist()
    }
}
