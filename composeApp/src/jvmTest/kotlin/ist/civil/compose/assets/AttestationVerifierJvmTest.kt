package ist.civil.compose.assets

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.repository.DatabaseAssetRepository
import mobi.giza.compose.identity.Identity
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate

/** docs/asset-management.md, Phase 8: checking a signed record that came by hand. */
class AttestationVerifierJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())

    @AfterTest
    fun closeDb() = db.close()

    private val me = AssetTestSupport.signingIdentity("verifier")
    private val active = MutableStateFlow<Identity?>(me)
    private val repository = DatabaseAssetRepository(db, active)
    private val attestor = AssetAttestor(db, active)
    private val now = Instant.fromEpochSeconds(1_797_811_200)

    private fun exported(): String = runBlocking {
        val record = AssetDraft(name = "Gold coins", quantity = "10", estimateAmount = "1.5", estimateCurrency = "XAU", serialNumber = "K-1")
            .toRecord(repository.newId(), me.nostrPublicKey, now, now, LocalDate(2026, 12, 21))
        repository.saveAsset(record, emptySet())
        attestor.sign(record).signedEventJson
    }

    @Test
    fun `an exported record verifies, and says whose and what`() {
        val valid = assertIs<AttestationVerifier.Result.Valid>(AttestationVerifier.check("  " + exported() + "\n"))
        assertEquals(me.nostrPublicKey, valid.pubKey)
        assertEquals("Gold coins", valid.name)
        assertEquals(10, valid.quantity)
        assertEquals(Money(15_000, "XAU"), valid.estimate)
        assertEquals("2026-12-21", valid.estimatedOn)
        assertEquals("K-1", valid.serialNumber)
    }

    @Test
    fun `an edited record does not`() {
        val tampered = exported().replace("Gold coins", "Gold bars")
        assertEquals(AttestationVerifier.Result.SignatureInvalid, AttestationVerifier.check(tampered))
    }

    @Test
    fun `anything else is told apart`(): Unit = runBlocking {
        assertEquals(AttestationVerifier.Result.Unreadable, AttestationVerifier.check("not json"))
        val note = NostrSignerInternal(KeyPair()).sign<Event>(1_797_811_200L, 1, emptyArray(), "hello")
        assertEquals(AttestationVerifier.Result.NotAnAttestation, AttestationVerifier.check(note.toJson()))
        val odd = NostrSignerInternal(KeyPair()).sign<Event>(1_797_811_200L, AssetAttestor.KIND, emptyArray(), "{\"not\":\"ours\"}")
        assertEquals(AttestationVerifier.Result.NotAnAttestation, AttestationVerifier.check(odd.toJson()))
    }
}
