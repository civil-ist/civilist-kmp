package ist.civil.compose.assets

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.signers.NostrSigner
import com.vitorpamplona.quartz.nip57Zaps.PrivateZapEvent
import com.vitorpamplona.quartz.nip57Zaps.ZapRequestEvent
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.ProductWriteFencedException
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.model.AssetAttestation
import ist.civil.compose.database.repository.DatabaseAssetRepository
import mobi.giza.compose.identity.Identity
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate

/** docs/asset-management.md, Phase 3: signing an asset, and every status it can be in. */
class AssetAttestorJvmTest {
    private val db: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())

    @AfterTest
    fun closeDb() = db.close()

    private class SteppingClock(var now: Instant) : Clock {
        override fun now(): Instant = now.also { now += 1.seconds }
    }

    private val me = AssetTestSupport.signingIdentity("attestor")
    private val active = MutableStateFlow<Identity?>(me)
    private val clock = SteppingClock(Instant.fromEpochSeconds(1_797_811_200))
    private val repository = DatabaseAssetRepository(db, active, clock)
    private val attestor = AssetAttestor(db, active, clock)
    private val today = LocalDate(2026, 12, 21)

    private suspend fun saved(draft: AssetDraft = AssetDraft(name = "Corolla", estimateAmount = "95000", serialNumber = "AHT1")): AssetRecord {
        val now = clock.now
        val record = draft.toRecord(repository.newId(), me.nostrPublicKey, now, now, today)
        repository.saveAsset(record, emptySet())
        return record
    }

    private suspend fun status(asset: AssetRecord): AttestationStatus {
        val current = repository.register().asset(asset.id)!!
        return AssetAttestor.status(current, repository.register().attestationsByAsset[asset.id].orEmpty())
    }

    private suspend fun edit(asset: AssetRecord, change: (AssetRecord) -> AssetRecord): AssetRecord =
        change(asset).also { repository.saveAsset(it, emptySet()) }

    @Test
    fun `signed, then each edit that changes what was signed`(): Unit = runBlocking {
        val asset = saved()
        assertEquals(AttestationStatus.NotSigned, status(asset))
        attestor.sign(asset)
        assertEquals(AttestationStatus.Signed, status(asset))

        for (change in listOf<(AssetRecord) -> AssetRecord>(
            { it.copy(estimate = Money(9_000_000, "ZAR")) },
            { it.copy(name = "Toyota Corolla") },
            { it.copy(quantity = 2) },
            { it.copy(purchasedOn = LocalDate(2014, 3, 8)) },
            { it.copy(serialNumber = "AHT2") },
        )) {
            edit(asset, change)
            assertEquals(AttestationStatus.ChangedSinceSigned, status(asset), "after an edit")
            edit(asset) { it }
        }
    }

    @Test
    fun `reordering custom fields is a change`(): Unit = runBlocking {
        val asset = saved(AssetDraft(name = "House", estimateAmount = "1", customFields = listOf(CustomField("Erf", "1"), CustomField("Title", "T2"))))
        attestor.sign(asset)
        edit(asset) { it.copy(customFields = it.customFields.reversed()) }
        assertEquals(AttestationStatus.ChangedSinceSigned, status(asset))
    }

    @Test
    fun `filing and labelling are not`(): Unit = runBlocking {
        val asset = saved()
        attestor.sign(asset)
        val category = repository.createCategory("Vehicles", null)
        val label = repository.createLabel("Insured")
        repository.moveAsset(asset.id, category)
        repository.setLabels(asset.id, setOf(label))
        assertEquals(AttestationStatus.Signed, status(asset))
    }

    @Test
    fun `signing again keeps the history, newest first`(): Unit = runBlocking {
        val asset = saved()
        attestor.sign(asset)
        val revalued = edit(asset) { it.copy(estimate = Money(8_000_000, "ZAR")) }
        attestor.sign(revalued)
        assertEquals(AttestationStatus.Signed, status(asset))
        val history = repository.register().attestationsByAsset[asset.id]!!
        assertEquals(listOf(Money(8_000_000, "ZAR"), Money(9_500_000, "ZAR")), history.map { AssetContent.estimateOf(Event.fromJson(it.signedEventJson).content) })
    }

    @Test
    fun `two signatures in one second are still in order`(): Unit = runBlocking {
        val frozen = object : Clock {
            override fun now() = Instant.fromEpochSeconds(1_797_811_200)
        }
        val sameSecond = AssetAttestor(db, active, frozen)
        val asset = saved()
        sameSecond.sign(asset)
        val revalued = edit(asset) { it.copy(estimate = Money(8_000_000, "ZAR")) }
        sameSecond.sign(revalued)
        assertEquals(AttestationStatus.Signed, status(asset))
        val history = repository.register().attestationsByAsset[asset.id]!!
        assertEquals(2, history.map { it.signedAt }.toSet().size, "each signature has its own second")
    }

    @Test
    fun `an asset with no estimate is refused before the signer is asked`(): Unit = runBlocking {
        val asset = saved(AssetDraft(name = "Painting"))
        assertFailsWith<AssetSigningException> { attestor.sign(asset) }
        assertEquals(AttestationStatus.NotSigned, status(asset))
    }

    @Test
    fun `a read-only profile cannot sign`(): Unit = runBlocking {
        val asset = saved()
        active.value = AssetTestSupport.readOnlyIdentity("attestor")
        assertFailsWith<AssetSigningException> { attestor.sign(asset) }
    }

    @Test
    fun `a signer that declines leaves the asset saved and not signed`(): Unit = runBlocking {
        val asset = saved()
        val declining = object : NostrSigner(me.nostrPublicKey) {
            override fun isWriteable() = true
            override suspend fun <T : Event> sign(createdAt: Long, kind: Int, tags: Array<Array<String>>, content: String): T =
                throw IllegalStateException("declined in the signer app")
            override suspend fun nip04Encrypt(plaintext: String, toPublicKey: HexKey) = throw UnsupportedOperationException()
            override suspend fun nip04Decrypt(ciphertext: String, fromPublicKey: HexKey) = throw UnsupportedOperationException()
            override suspend fun nip44Encrypt(plaintext: String, toPublicKey: HexKey) = throw UnsupportedOperationException()
            override suspend fun nip44Decrypt(ciphertext: String, fromPublicKey: HexKey) = throw UnsupportedOperationException()
            override suspend fun decryptZapEvent(event: ZapRequestEvent): PrivateZapEvent = throw UnsupportedOperationException()
            override suspend fun deriveKey(nonce: HexKey): HexKey = throw UnsupportedOperationException()
            override suspend fun signPsbt(psbtHex: String): String = throw UnsupportedOperationException()
            override fun hasForegroundSupport() = true
        }
        val declined = AssetAttestor(db, MutableStateFlow(AssetTestSupport.remoteIdentity("attestor", declining)), clock)
        val refused = assertFailsWith<AssetSigningException> { declined.sign(asset) }
        assertTrue("declined in the signer app" in refused.message.orEmpty())
        assertEquals(AttestationStatus.NotSigned, status(asset))
        assertEquals(1, repository.register().assets.size)
    }

    @Test
    fun `an attestation altered in the database does not match`(): Unit = runBlocking {
        val asset = saved()
        val good = attestor.sign(asset)
        val tampered = good.signedEventJson.replace("95000.00", "95001.00")
        db.assetDao().insertAttestation(
            AssetAttestation(
                eventId = "f".repeat(64),
                assetId = asset.id,
                ownerPubKey = me.nostrPublicKey,
                signedEventJson = tampered,
                signedAt = good.signedAt + 10.seconds,
            ),
        )
        assertEquals(AttestationStatus.SignatureDoesNotMatch, status(asset))
    }

    @Test
    fun `in-flight sign paused across remote signer is fenced by concurrent forgetOwner`(): Unit = runBlocking {
        val asset = saved()
        val enteredSigner = CompletableDeferred<Unit>()
        val releaseSigner = CompletableDeferred<Unit>()
        val delegate = me.signer!!
        val gatedSigner = object : NostrSigner(me.nostrPublicKey) {
            override fun isWriteable() = true
            override suspend fun <T : Event> sign(createdAt: Long, kind: Int, tags: Array<Array<String>>, content: String): T {
                enteredSigner.complete(Unit)
                releaseSigner.await()
                return delegate.sign(createdAt, kind, tags, content)
            }
            override suspend fun nip04Encrypt(plaintext: String, toPublicKey: HexKey) = throw UnsupportedOperationException()
            override suspend fun nip04Decrypt(ciphertext: String, fromPublicKey: HexKey) = throw UnsupportedOperationException()
            override suspend fun nip44Encrypt(plaintext: String, toPublicKey: HexKey) = throw UnsupportedOperationException()
            override suspend fun nip44Decrypt(ciphertext: String, fromPublicKey: HexKey) = throw UnsupportedOperationException()
            override suspend fun decryptZapEvent(event: ZapRequestEvent): PrivateZapEvent = throw UnsupportedOperationException()
            override suspend fun deriveKey(nonce: HexKey): HexKey = throw UnsupportedOperationException()
            override suspend fun signPsbt(psbtHex: String): String = throw UnsupportedOperationException()
            override fun hasForegroundSupport() = true
        }
        val gatedAttestor = AssetAttestor(db, MutableStateFlow(AssetTestSupport.remoteIdentity("attestor", gatedSigner)), clock)
        val signJob = async(Dispatchers.Default) {
            runCatching { gatedAttestor.sign(asset) }.exceptionOrNull()
        }
        withTimeout(5_000) { enteredSigner.await() }

        db.forgetOwner(me.nostrPublicKey)
        releaseSigner.complete(Unit)

        assertTrue(signJob.await() is ProductWriteFencedException, "in-flight attestation sign must fail with ProductWriteFencedException")
        assertEquals(emptyList(), db.assetDao().getAssets(me.nostrPublicKey))
        assertEquals(emptyList(), db.assetDao().getAttestations(me.nostrPublicKey, asset.id))
    }
}
