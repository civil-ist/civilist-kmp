package mobi.giza.compose.managers

import androidx.room3.Room
import com.vitorpamplona.marmot.appComponents.DeviceTagV1
import com.vitorpamplona.marmot.client.MarmotIngestResult
import com.vitorpamplona.marmot.client.MarmotManager
import com.vitorpamplona.marmot.client.MarmotPublisher
import com.vitorpamplona.marmot.client.ingest
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupTrust
import com.vitorpamplona.marmot.features.deviceGroup.InMemoryDeviceGroupTrustStore
import com.vitorpamplona.marmot.features.deviceGroup.InMemoryPrivateKeyPackageStore
import com.vitorpamplona.marmot.features.deviceGroup.MarmotDeviceGroupConfig
import com.vitorpamplona.marmot.features.devicePairing.ExistingDevicePairing
import com.vitorpamplona.marmot.features.devicePairing.NewDevicePairing
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageUtils
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase

@OptIn(ExperimentalEncodingApi::class)
class MarmotDeviceGroupSpikeJvmTest {
    private val databases = mutableListOf<GizaDatabase>()

    @AfterTest
    fun closeDatabases() = databases.forEach { it.close() }

    private inner class Device(keys: KeyPair) {
        val db = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>()).also { databases += it }
        lateinit var manager: MarmotManager
            private set
        val engine = MarmotEngine(db, managerFactory = { store, obligations ->
            MarmotManager(
                signer = NostrSignerInternal(keys),
                store = store,
                messageStore = null,
                keyPackageStore = null,
                publisher = MarmotPublisher { _, _ -> true },
                publishObligationStore = obligations,
                deviceGroupConfig = MarmotDeviceGroupConfig(
                    trustStore = InMemoryDeviceGroupTrustStore(),
                    privateKeyPackageStore = InMemoryPrivateKeyPackageStore(),
                    relays = listOf("wss://relay.invalid"),
                ),
            ).also { manager = it }
        })
        val groups get() = manager.deviceGroups!!

        suspend fun slot(): String = manager.keyPackageRotationManager.getOrCreateSlotDTag(KeyPackageUtils.PRIMARY_SLOT)
    }

    @Test
    fun oneManagerPerEngineLinksTwoDevicesWithoutCompetingWriters() = runBlocking {
        val account = KeyPair()
        val a = Device(account)
        val b = Device(account)
        val now = 1_800_000_000L

        assertSame(a.manager.groupManager, a.engine.groupManager)
        assertSame(a.manager.inboundProcessor, a.engine.inbound)
        assertSame(a.manager.outboundProcessor, a.engine.outbound)
        assertSame(a.manager.publishGate, a.engine.gate)
        assertNotSame(a.manager.groupManager, b.manager.groupManager)

        // Restoration has one owner per engine. The hidden device group remains live-only in
        // this spike: RoomMlsGroupStateStore deliberately declines state without a room row.
        a.engine.ensureRestored()
        b.engine.ensureRestored()
        a.groups.start()
        b.groups.start()

        val kp = b.manager.generateKeyPackageEvent(relays = emptyList())
        val kpBytes = Base64.decode(kp.content)
        val decoded = KeyPackageUtils.decodeKeyPackage(kpBytes)
        assertEquals(1, decoded.cipherSuite)
        val kpRef = decoded.reference().toHexKey()
        val newDevice = NewDevicePairing.start(b.manager.signer.pubKey, kp.id, kpRef, now)
        val existing = ExistingDevicePairing(a.manager.signer.pubKey, a.slot())
        existing.receive(newDevice.requestMessage, now, now)
        val answer = existing.answer(newDevice.sessionId, ExistingDevicePairing.PublishedKeyPackage(kp.id, kpRef), now)
        val reveal = assertIs<NewDevicePairing.Event.Reveal>(newDevice.receive(answer, now)).reveal
        existing.receive(reveal, now, now)
        val (groupId, signatureKey) = a.groups.confirmTarget()
        newDevice.receive(existing.confirmLink(newDevice.sessionId, groupId, signatureKey, now), now)
        val linked = assertIs<NewDevicePairing.Confirmation.Linked>(newDevice.confirmMatch(now))
        b.groups.recordLink(linked.link, now)
        assertIs<ExistingDevicePairing.Event.Linked>(existing.receive(linked.confirm, now, now))

        val aSlot = a.slot()
        val bSlot = b.slot()
        val founding = a.groups.approve(linked.link, kpBytes, bSlot, "B", now)
        val welcome = assertNotNull(a.groups.applyStaged(founding).welcome)
        assertIs<MarmotIngestResult.JoinedGroup>(b.manager.ingest(welcome.giftWrapEvent))
        val firstCommit = assertNotNull(b.groups.applyStaged(b.groups.stageFirstCommit()).event)
        assertIs<MarmotIngestResult.Commit>(a.manager.ingest(firstCommit.signedEvent))

        val groupA = assertNotNull(a.manager.groupManager.getGroup(founding.nostrGroupId))
        val groupB = assertNotNull(b.manager.groupManager.getGroup(founding.nostrGroupId))
        assertEquals(groupA.epoch, groupB.epoch)
        assertContentEquals(groupA.epochAuthenticator, groupB.epochAuthenticator)
        assertEquals(a.groups.roster(), b.groups.roster())
        assertEquals(
            setOf(DeviceTagV1.Claim.Device(aSlot), DeviceTagV1.Claim.Device(bSlot)),
            a.groups.claims(founding.nostrGroupId).toSet(),
        )
        assertEquals(DeviceGroupTrust.Outcome.MADE, a.groups.trust().approvals.single().outcome)
        assertFalse(b.groups.firstCommitDue())
        assertTrue(a.db.marmotPublishObligationDao().getAll().isEmpty())
        assertTrue(b.db.marmotPublishObligationDao().getAll().isEmpty())
    }
}
