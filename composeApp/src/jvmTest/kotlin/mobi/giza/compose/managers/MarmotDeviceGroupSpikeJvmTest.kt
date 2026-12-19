package mobi.giza.compose.managers

import androidx.room3.Room
import com.vitorpamplona.marmot.appComponents.DeviceTagV1
import com.vitorpamplona.marmot.client.MarmotIngestResult
import com.vitorpamplona.marmot.client.MarmotManager
import com.vitorpamplona.marmot.client.MarmotPublisher
import com.vitorpamplona.marmot.client.ingest
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupTrust
import com.vitorpamplona.marmot.features.devicePairing.ExistingDevicePairing
import com.vitorpamplona.marmot.features.devicePairing.NewDevicePairing
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageUtils
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import java.io.File
import java.nio.file.Files
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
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
import mobi.giza.compose.security.DatabaseSecretCipher
import mobi.giza.compose.security.DatabaseSecretDecryptionException
import mobi.giza.compose.security.DatabaseSecretKeySource
import fr.acinq.phoenix.security.JvmKeyStore
import fr.acinq.phoenix.security.keyStoreEncryption
import okio.Path.Companion.toPath

@OptIn(ExperimentalEncodingApi::class)
class MarmotDeviceGroupSpikeJvmTest {
    private val databases = mutableListOf<GizaDatabase>()

    @AfterTest
    fun closeDatabases() = databases.forEach { it.close() }

    private inner class Device(
        keys: KeyPair,
        database: GizaDatabase? = null,
    ) {
        val db = (database ?: getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())).also { databases += it }
        val stores = DeviceGroupStores(db, keys.pubKey.toHexKey())
        lateinit var manager: MarmotManager
            private set
        val engine = MarmotEngine(
            database = db,
            restorePreflight = stores::preflightRecovery,
            managerFactory = { _, obligations ->
            MarmotManager(
                signer = NostrSignerInternal(keys),
                store = stores.mls,
                messageStore = null,
                keyPackageStore = stores.keyPackageRotation,
                publisher = MarmotPublisher { _, _ -> true },
                publishObligationStore = obligations,
                deviceGroupConfig = stores.config(listOf("wss://relay.invalid")),
            ).also { manager = it }
        })
        val groups get() = manager.deviceGroups!!

        suspend fun slot(): String = manager.keyPackageRotationManager.getOrCreateSlotDTag(KeyPackageUtils.PRIMARY_SLOT)
    }

    private fun persistentDevice(keys: KeyPair, directory: File): Device {
        directory.mkdirs()
        val sharedStore = File(directory.parentFile, "keystore.properties")
        if (sharedStore.isFile) {
            sharedStore.copyTo(File(directory, "keystore.properties"), overwrite = true)
        }
        val database = getRoomDatabase(
            Room.databaseBuilder<GizaDatabase>(name = File(directory, "aux.db").absolutePath),
            DatabaseSecretKeySource.PlatformKeyStore(directory.absolutePath.toPath()),
        )
        return Device(keys, database)
    }

    private data class LinkedDevices(
        val groupId: String,
        val epochAuthenticator: ByteArray,
        val aSlot: String,
        val bSlot: String,
    )

    private suspend fun linkDevices(a: Device, b: Device, now: Long): LinkedDevices {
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
        val authenticator = assertNotNull(a.manager.groupManager.getGroup(founding.nostrGroupId)).epochAuthenticator
        return LinkedDevices(founding.nostrGroupId, authenticator, aSlot, bSlot)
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

        a.engine.ensureRestored()
        b.engine.ensureRestored()
        a.groups.start()
        b.groups.start()
        val linked = linkDevices(a, b, now)
        val founding = linked.groupId
        val aSlot = linked.aSlot
        val bSlot = linked.bSlot

        val groupA = assertNotNull(a.manager.groupManager.getGroup(founding))
        val groupB = assertNotNull(b.manager.groupManager.getGroup(founding))
        assertEquals(groupA.epoch, groupB.epoch)
        assertContentEquals(groupA.epochAuthenticator, groupB.epochAuthenticator)
        assertEquals(a.groups.roster(), b.groups.roster())
        assertEquals(
            setOf(DeviceTagV1.Claim.Device(aSlot), DeviceTagV1.Claim.Device(bSlot)),
            a.groups.claims(founding).toSet(),
        )
        assertEquals(DeviceGroupTrust.Outcome.MADE, a.groups.trust().approvals.single().outcome)
        assertFalse(b.groups.firstCommitDue())
        assertTrue(a.db.marmotPublishObligationDao().getAll().isEmpty())
        assertTrue(b.db.marmotPublishObligationDao().getAll().isEmpty())
    }

    @Test
    fun deviceLinkAndSecretsSurviveFileBackedReopenWithoutCreatingRooms() = runBlocking {
        val directory = Files.createTempDirectory("giza-device-restart").toFile()
        JvmKeyStore.unlock("giza-device-restart".toCharArray(), directory)
        keyStoreEncryption("PHOENIX_KEY_NO_AUTH", byteArrayOf(0))
        try {
            val account = KeyPair()
            val a = persistentDevice(account, directory.resolve("a"))
            val b = persistentDevice(account, directory.resolve("b"))
            val now = 1_800_000_000L
            a.engine.ensureRestored()
            b.engine.ensureRestored()
            a.groups.start()
            b.groups.start()
            val linked = linkDevices(a, b, now)
            val groupId = linked.groupId
            val groupBefore = assertNotNull(a.manager.groupManager.getGroup(groupId))
            val epochBefore = groupBefore.epoch
            val rosterBefore = a.groups.roster()
            val claimsBefore = a.groups.claims(groupId).toSet()
            val owner = account.pubKey.toHexKey()

            val rawState = assertNotNull(a.db.rawMarmotDeviceGroupStateDao().get(owner, groupId))
            assertTrue(DatabaseSecretCipher.isEncryptedBytes(assertNotNull(rawState.state)))
            assertTrue(DatabaseSecretCipher.isEncryptedBytes(assertNotNull(rawState.convergenceWindow)))
            val rawTrust = assertNotNull(a.db.rawMarmotDeviceGroupBlobDao().get(owner, "trust"))
            assertTrue(DatabaseSecretCipher.isEncryptedBytes(rawTrust.bytes))
            a.db.rawMarmotDeviceGroupBlobDao().upsert(rawTrust.copy(name = "tampered"))
            assertFailsWith<DatabaseSecretDecryptionException> {
                a.db.marmotDeviceGroupBlobDao().get(owner, "tampered")
            }
            assertTrue(a.db.chatRoomDao().getChatRoomListByUserPublicKey(owner).isEmpty())
            assertTrue(RoomMlsGroupStateStore(a.db).listGroups().isEmpty())

            a.db.close()
            b.db.close()

            val reopenedA = persistentDevice(account, directory.resolve("a"))
            val reopenedB = persistentDevice(account, directory.resolve("b"))
            reopenedA.engine.ensureRestored()
            reopenedB.engine.ensureRestored()
            reopenedA.groups.start()
            reopenedB.groups.start()

            assertEquals(linked.aSlot, reopenedA.slot())
            assertEquals(linked.bSlot, reopenedB.slot())
            assertEquals(DeviceGroupTrust.Outcome.MADE, reopenedA.groups.trust().approvals.single().outcome)
            assertEquals(rosterBefore, reopenedA.groups.roster())
            assertEquals(claimsBefore, reopenedA.groups.claims(groupId).toSet())
            assertContentEquals(
                linked.epochAuthenticator,
                assertNotNull(reopenedA.manager.groupManager.getGroup(groupId)).epochAuthenticator,
            )
            assertFalse(reopenedB.groups.firstCommitDue())
            assertTrue(reopenedA.db.chatRoomDao().getChatRoomListByUserPublicKey(owner).isEmpty())
            assertTrue(RoomMlsGroupStateStore(reopenedA.db).listGroups().isEmpty())

            val update = assertNotNull(
                reopenedA.groups.applyStaged(reopenedA.groups.stageAnnouncement("a1".repeat(32))).event,
            )
            assertIs<MarmotIngestResult.Commit>(reopenedB.manager.ingest(update.signedEvent))
            val afterA = assertNotNull(reopenedA.manager.groupManager.getGroup(groupId))
            val afterB = assertNotNull(reopenedB.manager.groupManager.getGroup(groupId))
            assertTrue(afterA.epoch > epochBefore)
            assertEquals(afterA.epoch, afterB.epoch)
            assertContentEquals(afterA.epochAuthenticator, afterB.epochAuthenticator)
            assertTrue(reopenedA.db.marmotPublishObligationDao().getAll().isEmpty())
            assertTrue(reopenedB.db.marmotPublishObligationDao().getAll().isEmpty())
            assertTrue(reopenedA.db.chatRoomDao().getChatRoomListByUserPublicKey(owner).isEmpty())
            assertTrue(RoomMlsGroupStateStore(reopenedA.db).listGroups().isEmpty())
        } finally {
            databases.forEach { it.close() }
            JvmKeyStore.lock()
            directory.deleteRecursively()
        }
    }

    @Test
    fun corruptRotationSnapshotFailsBeforeStartupCanReplaceIt() = runBlocking {
        val directory = Files.createTempDirectory("giza-device-corrupt-rotation").toFile()
        JvmKeyStore.unlock("giza-device-corrupt-rotation".toCharArray(), directory)
        keyStoreEncryption("PHOENIX_KEY_NO_AUTH", byteArrayOf(0))
        try {
            val account = KeyPair()
            val a = persistentDevice(account, directory.resolve("a"))
            val b = persistentDevice(account, directory.resolve("b"))
            val now = 1_800_000_000L
            a.engine.ensureRestored()
            b.engine.ensureRestored()
            a.groups.start()
            b.groups.start()
            linkDevices(a, b, now)
            val owner = account.pubKey.toHexKey()
            val raw = assertNotNull(a.db.rawMarmotDeviceGroupBlobDao().get(owner, "key_package_rotation"))
            val corrupted = raw.bytes.copyOf(raw.bytes.size - 1)
            a.db.rawMarmotDeviceGroupBlobDao().upsert(raw.copy(bytes = corrupted))
            a.db.close()
            b.db.close()

            val reopened = persistentDevice(account, directory.resolve("a"))
            assertFailsWith<Exception> { reopened.engine.ensureRestored() }
            val after = assertNotNull(reopened.db.rawMarmotDeviceGroupBlobDao().get(owner, "key_package_rotation"))
            assertContentEquals(corrupted, after.bytes, "startup replaced the corrupt snapshot instead of failing closed")
        } finally {
            databases.forEach { it.close() }
            JvmKeyStore.lock()
            directory.deleteRecursively()
        }
    }
}
