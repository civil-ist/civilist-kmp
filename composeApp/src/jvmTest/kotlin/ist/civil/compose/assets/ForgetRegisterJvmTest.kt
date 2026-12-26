package ist.civil.compose.assets

import androidx.room3.Room
import mobi.giza.compose.database.GizaDatabase
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import ist.civil.compose.database.repository.DatabaseAssetRepository
import mobi.giza.compose.database.repository.DatabaseNostrRepository
import mobi.giza.compose.identity.Identity
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate

/**
 * docs/asset-management.md, Phase 7: a register is on this device and nowhere else, so forgetting
 * a profile takes it -- and only it. Another profile's register on the same device stays.
 */
class ForgetRegisterJvmTest {
    private val auxDb: GizaDatabase =
        getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())
    private val productDb: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())

    @AfterTest
    fun closeDb() {
        productDb.close()
        auxDb.close()
    }

    private val first = AssetTestSupport.signingIdentity("forget/first")
    private val second = AssetTestSupport.signingIdentity("forget/second")
    private val active = MutableStateFlow<Identity?>(first)
    private val repository = DatabaseAssetRepository(productDb, active)
    private val attestor = AssetAttestor(productDb, active)
    private val now = Instant.fromEpochSeconds(1_797_811_200)

    private suspend fun fill(identity: Identity) {
        active.value = identity
        val home = repository.createCategory("Home", null)
        repository.createCategory("Kitchen", home)
        val label = repository.createLabel("Insured")
        val record = AssetDraft(name = "Kettle", estimateAmount = "100", categoryId = home)
            .toRecord(repository.newId(), identity.nostrPublicKey, now, now, LocalDate(2026, 12, 21))
        repository.saveAsset(record, setOf(label))
        attestor.sign(record)
    }

    @Test
    fun `forgetting the first profile takes its register and leaves the second's`(): Unit = runBlocking {
        fill(first)
        fill(second)

        DatabaseNostrRepository(
            database = auxDb,
            scope = CoroutineScope(Dispatchers.Default),
            activeIdentity = MutableStateFlow(null),
            lifecycleHooks = ist.civil.app.ProductLifecycleHooks { productDb },
        ).forgetLocalAccount(first.nostrPublicKey)

        active.value = first
        val gone = repository.register()
        assertEquals(0, gone.assets.size)
        assertEquals(0, gone.categories.size)
        assertEquals(0, gone.labels.size)
        assertEquals(0, gone.attestationsByAsset.size)

        active.value = second
        val kept = repository.register()
        assertEquals(1, kept.assets.size)
        assertEquals(2, kept.categories.size)
        assertEquals(1, kept.labels.size)
        assertEquals(1, kept.attestationsByAsset.values.single().size)
    }
}
