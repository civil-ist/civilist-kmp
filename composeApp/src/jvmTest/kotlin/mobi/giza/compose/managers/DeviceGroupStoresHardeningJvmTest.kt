package mobi.giza.compose.managers

import androidx.room3.Room
import com.vitorpamplona.marmot.client.MarmotIngestResult
import com.vitorpamplona.marmot.client.MarmotManager
import com.vitorpamplona.marmot.client.MarmotPublisher
import com.vitorpamplona.marmot.client.ingest
import com.vitorpamplona.marmot.features.devicePairing.ExistingDevicePairing
import com.vitorpamplona.marmot.features.devicePairing.NewDevicePairing
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageUtils
import com.vitorpamplona.mls.codec.TlsReader
import com.vitorpamplona.mls.codec.TlsWriter
import com.vitorpamplona.mls.group.OwnSenderRatchet
import com.vitorpamplona.mls.group.RetainedEpochSecrets
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import fr.acinq.phoenix.security.JvmKeyStore
import fr.acinq.phoenix.security.keyStoreEncryption
import java.io.File
import java.nio.file.Files
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.model.MarmotDeviceGroupBlob
import mobi.giza.compose.database.model.MarmotDeviceGroupRetainedEpoch
import mobi.giza.compose.security.DatabaseSecretCipher
import mobi.giza.compose.security.DatabaseSecretDecryptionException
import mobi.giza.compose.security.DatabaseSecretKeySource
import okio.Path.Companion.toPath

@OptIn(ExperimentalEncodingApi::class)
class DeviceGroupStoresHardeningJvmTest {
    private val databases = mutableListOf<GizaDatabase>()

    @AfterTest
    fun closeDatabases() = databases.forEach { it.close() }

    private inner class PersistentDevice(
        val keys: KeyPair,
        val db: GizaDatabase,
        ownerArg: String = keys.pubKey.toHexKey(),
    ) {
        init {
            databases += db
        }

        val stores = DeviceGroupStores(db, ownerArg)
        lateinit var manager: MarmotManager
            private set
        val engine = MarmotEngine(
            database = db,
            deviceStores = stores,
            managerFactory = { store, obligations ->
                MarmotManager(
                    signer = NostrSignerInternal(keys),
                    store = store,
                    messageStore = null,
                    keyPackageStore = stores.keyPackageRotation,
                    publisher = MarmotPublisher { _, _ -> true },
                    publishObligationStore = obligations,
                    deviceGroupConfig = stores.config(listOf("wss://relay.invalid")),
                ).also { manager = it }
            },
        )
        val groups get() = manager.deviceGroups!!

        suspend fun slot(): String = manager.keyPackageRotationManager.getOrCreateSlotDTag(KeyPackageUtils.PRIMARY_SLOT)
    }

    private fun openPersistentDb(directory: File): GizaDatabase {
        directory.mkdirs()
        val sharedStore = File(directory.parentFile, "keystore.properties")
        if (sharedStore.isFile) {
            sharedStore.copyTo(File(directory, "keystore.properties"), overwrite = true)
        }
        return getRoomDatabase(
            Room.databaseBuilder<GizaDatabase>(name = File(directory, "aux.db").absolutePath),
            DatabaseSecretKeySource.PlatformKeyStore(directory.absolutePath.toPath()),
        )
    }

    private suspend fun linkDevices(a: PersistentDevice, b: PersistentDevice, now: Long): String {
        val kp = b.manager.generateKeyPackageEvent(relays = emptyList())
        val kpBytes = Base64.decode(kp.content)
        val decoded = KeyPackageUtils.decodeKeyPackage(kpBytes)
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

        val bSlot = b.slot()
        val founding = a.groups.approve(linked.link, kpBytes, bSlot, "B", now)
        val welcome = assertNotNull(a.groups.applyStaged(founding).welcome)
        assertIs<MarmotIngestResult.JoinedGroup>(b.manager.ingest(welcome.giftWrapEvent))
        val firstCommit = assertNotNull(b.groups.applyStaged(b.groups.stageFirstCommit()).event)
        assertIs<MarmotIngestResult.Commit>(a.manager.ingest(firstCommit.signedEvent))
        val announcement = assertNotNull(a.groups.applyStaged(a.groups.stageAnnouncement("a1".repeat(32))).event)
        assertIs<MarmotIngestResult.Commit>(b.manager.ingest(announcement.signedEvent))
        return founding.nostrGroupId.lowercase()
    }

    private fun retainedBytes(epoch: Long, seed: Byte = epoch.toByte()): ByteArray = TlsWriter().also { writer ->
        RetainedEpochSecrets(
            epoch = epoch,
            senderDataSecret = ByteArray(32) { seed },
            encryptionSecret = ByteArray(32) { (seed + 1).toByte() },
            leafCount = 2,
            exporterSecret = ByteArray(32) { (seed + 2).toByte() },
        ).encodeTls(writer)
    }.toByteArray()

    private fun mutateCiphertextByte(ciphertext: ByteArray): ByteArray = ciphertext.copyOf().also {
        it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte()
    }

    /** Injects a single trailing byte into the first MlsKeyPackage opaque4 entry of [sectionIndex] (0-based: 0 or 4). */
    private fun injectTrailingByteInKeyPackage(snapshot: ByteArray, targetSection: Int): ByteArray {
        val reader = TlsReader(snapshot)
        val writer = TlsWriter()
        writer.putUint16(reader.readUint16())

        fun copyCount(): Int = reader.readUint32().toInt().also { writer.putUint32(it.toLong()) }

        // Section 0: active bundles
        val activeCount = copyCount()
        repeat(activeCount) { idx ->
            writer.putOpaque2(reader.readOpaque2())
            val kpBytes = reader.readOpaque4()
            writer.putOpaque4(if (targetSection == 0 && idx == 0) kpBytes + byteArrayOf(0x7f) else kpBytes)
            repeat(3) { writer.putOpaque2(reader.readOpaque2()) }
        }
        // Section 1: published slots
        repeat(copyCount()) { writer.putOpaque2(reader.readOpaque2()) }
        // Section 2: slot event ids
        repeat(copyCount()) {
            writer.putOpaque2(reader.readOpaque2())
            writer.putOpaque2(reader.readOpaque2())
        }
        // Section 3: slot refs
        repeat(copyCount()) {
            writer.putOpaque2(reader.readOpaque2())
            writer.putOpaque2(reader.readOpaque2())
        }
        // Section 4: previous bundles
        val prevCount = copyCount()
        repeat(prevCount) { idx ->
            writer.putOpaque2(reader.readOpaque2())
            val kpBytes = reader.readOpaque4()
            writer.putOpaque4(if (targetSection == 4 && idx == 0) kpBytes + byteArrayOf(0x7f) else kpBytes)
            repeat(3) { writer.putOpaque2(reader.readOpaque2()) }
        }
        // Section 5: retired packages
        repeat(copyCount()) {
            writer.putOpaque2(reader.readOpaque2())
            writer.putOpaque2(reader.readOpaque2())
            writer.putUint8(reader.readUint8())
            writer.putUint64(reader.readUint64())
        }
        return writer.toByteArray()
    }

    @Test
    fun `preflightRecovery fails closed on corrupt or tampered device-group state and retained epoch rows`() = runBlocking {
        val dir = Files.createTempDirectory("giza-dg-preflight").toFile()
        JvmKeyStore.unlock("giza-dg-preflight".toCharArray(), dir)
        keyStoreEncryption("PHOENIX_KEY_NO_AUTH", byteArrayOf(0))
        try {
            val account = KeyPair()
            val owner = account.pubKey.toHexKey().lowercase()
            val a = PersistentDevice(account, openPersistentDb(dir.resolve("a")))
            val b = PersistentDevice(account, openPersistentDb(dir.resolve("b")))
            a.engine.ensureRestored()
            b.engine.ensureRestored()
            val groupId = linkDevices(a, b, 1_800_000_000L)
            val validSenderRatchet = OwnSenderRatchet(
                epoch = 1L,
                leafIndex = 0,
                treeBinder = ByteArray(32) { 0x01 },
                handshakeSecret = ByteArray(32) { 0x11 },
                handshakeGeneration = 0,
                applicationSecret = ByteArray(32) { 0x22 },
                applicationGeneration = 1,
            ).encodeTls()
            assertNotNull(OwnSenderRatchet.decodeTlsOrNull(validSenderRatchet))
            assertTrue(a.stores.mls.saveSenderRatchet(groupId, validSenderRatchet))
            a.db.close()
            b.db.close()

            val baseRow = PersistentDevice(account, openPersistentDb(dir.resolve("a"))).let { dev ->
                dev.stores.preflightRecovery()
                dev.engine.ensureRestored()
                val rawState = assertNotNull(dev.db.rawMarmotDeviceGroupStateDao().get(owner, groupId))
                val plainState = assertNotNull(dev.db.marmotDeviceGroupStateDao().get(owner, groupId))
                val rawRetained = dev.db.rawMarmotDeviceGroupRetainedEpochDao().get(owner, groupId)
                assertTrue(rawRetained.isNotEmpty())
                dev.db.close()
                Triple(rawState, plainState, rawRetained)
            }
            val (rawState, plainState, rawRetained) = baseRow

            // 1. Corrupt raw state ciphertext fails AEAD authentication on preflightRecovery().
            PersistentDevice(account, openPersistentDb(dir.resolve("a"))).let { dev ->
                dev.db.rawMarmotDeviceGroupStateDao().updateState(owner, groupId, mutateCiphertextByte(assertNotNull(rawState.state)))
                assertFailsWith<DatabaseSecretDecryptionException> { dev.stores.preflightRecovery() }
                dev.db.rawMarmotDeviceGroupStateDao().updateState(owner, groupId, assertNotNull(rawState.state))
                dev.stores.preflightRecovery()
                dev.db.close()
            }

            // 2. Garbage decrypted TLS state bytes fail preflightRecovery() and engine.ensureRestored().
            PersistentDevice(account, openPersistentDb(dir.resolve("a"))).let { dev ->
                dev.db.marmotDeviceGroupStateDao().updateState(owner, groupId, byteArrayOf(0x01, 0x02))
                assertFails { dev.stores.preflightRecovery() }
                assertFails { dev.engine.ensureRestored() }
                dev.db.marmotDeviceGroupStateDao().updateState(owner, groupId, assertNotNull(plainState.state))
                dev.stores.preflightRecovery()
                dev.db.close()
            }

            // 3. Corrupt senderRatchet (tampered ciphertext and corrupt plaintext) fails closed.
            PersistentDevice(account, openPersistentDb(dir.resolve("a"))).let { dev ->
                dev.db.rawMarmotDeviceGroupStateDao().updateSenderRatchet(owner, groupId, mutateCiphertextByte(assertNotNull(rawState.senderRatchet)))
                assertFailsWith<DatabaseSecretDecryptionException> { dev.stores.preflightRecovery() }
                dev.db.marmotDeviceGroupStateDao().updateSenderRatchet(owner, groupId, byteArrayOf(0x01))
                assertFailsWith<IllegalArgumentException> { dev.stores.preflightRecovery() }
                dev.db.marmotDeviceGroupStateDao().updateSenderRatchet(owner, groupId, assertNotNull(plainState.senderRatchet))
                dev.stores.preflightRecovery()
                dev.db.close()
            }

            // 4. Corrupt convergenceWindow (tampered ciphertext and empty payload) fails closed.
            PersistentDevice(account, openPersistentDb(dir.resolve("a"))).let { dev ->
                dev.db.rawMarmotDeviceGroupStateDao().updateConvergenceWindow(
                    owner,
                    groupId,
                    mutateCiphertextByte(assertNotNull(rawState.convergenceWindow)),
                )
                assertFailsWith<DatabaseSecretDecryptionException> { dev.stores.preflightRecovery() }
                dev.db.marmotDeviceGroupStateDao().updateConvergenceWindow(owner, groupId, ByteArray(0))
                assertFailsWith<IllegalArgumentException> { dev.stores.preflightRecovery() }
                dev.db.marmotDeviceGroupStateDao().updateConvergenceWindow(owner, groupId, assertNotNull(plainState.convergenceWindow))
                dev.stores.preflightRecovery()
                dev.db.close()
            }

            // 5. Corrupt/mismatched/trailing retained-epoch rows (including orphaned group rows) fail closed.
            PersistentDevice(account, openPersistentDb(dir.resolve("a"))).let { dev ->
                val targetRetained = rawRetained.first()
                dev.db.rawMarmotDeviceGroupRetainedEpochDao().upsert(targetRetained.copy(record = mutateCiphertextByte(targetRetained.record)))
                assertFailsWith<DatabaseSecretDecryptionException> { dev.stores.preflightRecovery() }
                dev.db.rawMarmotDeviceGroupRetainedEpochDao().upsert(targetRetained)

                // Trailing bytes on decrypted record.
                dev.db.marmotDeviceGroupRetainedEpochDao().upsert(
                    MarmotDeviceGroupRetainedEpoch(owner, groupId, targetRetained.epoch, retainedBytes(targetRetained.epoch) + byteArrayOf(0x55)),
                )
                assertFailsWith<IllegalArgumentException> { dev.stores.preflightRecovery() }

                // Row epoch vs decoded RetainedEpochSecrets.epoch mismatch.
                dev.db.marmotDeviceGroupRetainedEpochDao().upsert(
                    MarmotDeviceGroupRetainedEpoch(owner, groupId, targetRetained.epoch, retainedBytes(targetRetained.epoch + 99)),
                )
                assertFailsWith<IllegalArgumentException> { dev.stores.preflightRecovery() }
                dev.db.rawMarmotDeviceGroupRetainedEpochDao().upsert(targetRetained)
                dev.stores.preflightRecovery()

                // Orphaned retained-epoch row (no MarmotDeviceGroupState row for group) is still validated via getByOwner().
                val orphanGroup = "f".repeat(64)
                dev.db.marmotDeviceGroupRetainedEpochDao().upsert(
                    MarmotDeviceGroupRetainedEpoch(owner, orphanGroup, 7L, byteArrayOf(0x01, 0x02)),
                )
                assertFails { dev.stores.preflightRecovery() }
                dev.db.marmotDeviceGroupRetainedEpochDao().delete(owner, orphanGroup)
                dev.stores.preflightRecovery()
                dev.db.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `validateRotationSnapshot rejects embedded KeyPackage trailing bytes and oversized snapshots`() = runBlocking {
        val dir = Files.createTempDirectory("giza-dg-snapshot").toFile()
        JvmKeyStore.unlock("giza-dg-snapshot".toCharArray(), dir)
        keyStoreEncryption("PHOENIX_KEY_NO_AUTH", byteArrayOf(0))
        try {
            val account = KeyPair()
            val owner = account.pubKey.toHexKey().lowercase()
            val dev = PersistentDevice(account, openPersistentDb(dir.resolve("a")))
            dev.engine.ensureRestored()
            val relay = com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl("wss://relay.invalid")
            dev.manager.generateKeyPackageEvent(relays = listOf(relay))
            dev.manager.generateKeyPackageEvent(relays = listOf(relay))
            val validSnapshot = assertNotNull(dev.stores.keyPackageRotation.load())
            DeviceGroupStores.validateRotationSnapshot(validSnapshot)
            dev.stores.preflightRecovery()

            // Section 0 trailing byte inside embedded MlsKeyPackage slice.
            val badActive = injectTrailingByteInKeyPackage(validSnapshot, targetSection = 0)
            assertFailsWith<IllegalArgumentException> {
                DeviceGroupStores.validateRotationSnapshot(badActive)
            }
            dev.db.marmotDeviceGroupBlobDao().upsert(MarmotDeviceGroupBlob(owner, "key_package_rotation", badActive))
            assertFailsWith<IllegalArgumentException> { dev.stores.preflightRecovery() }

            // Section 4 trailing byte check when previous-bundle list is populated (take section 0 bytes into section 4).
            val withPrevEntry = run {
                val r = TlsReader(validSnapshot)
                val w = TlsWriter()
                w.putUint16(r.readUint16())
                val c0 = r.readUint32().toInt()
                w.putUint32(c0.toLong())
                var firstSlot: Triple<ByteArray, ByteArray, List<ByteArray>>? = null
                repeat(c0) { idx ->
                    val s = r.readOpaque2()
                    val kp = r.readOpaque4()
                    val tail = List(3) { r.readOpaque2() }
                    if (idx == 0) firstSlot = Triple(s, kp, tail)
                    w.putOpaque2(s); w.putOpaque4(kp); tail.forEach { w.putOpaque2(it) }
                }
                repeat(r.readUint32().toInt().also { w.putUint32(it.toLong()) }) { w.putOpaque2(r.readOpaque2()) }
                repeat(r.readUint32().toInt().also { w.putUint32(it.toLong()) }) { w.putOpaque2(r.readOpaque2()); w.putOpaque2(r.readOpaque2()) }
                repeat(r.readUint32().toInt().also { w.putUint32(it.toLong()) }) { w.putOpaque2(r.readOpaque2()); w.putOpaque2(r.readOpaque2()) }
                val c4 = r.readUint32().toInt()
                w.putUint32((c4 + 1).toLong())
                val injected = firstSlot!!
                w.putOpaque2(injected.first)
                w.putOpaque4(injected.second + byteArrayOf(0x7e))
                injected.third.forEach { w.putOpaque2(it) }
                repeat(c4) {
                    w.putOpaque2(r.readOpaque2()); w.putOpaque4(r.readOpaque4())
                    repeat(3) { w.putOpaque2(r.readOpaque2()) }
                }
                repeat(r.readUint32().toInt().also { w.putUint32(it.toLong()) }) {
                    w.putOpaque2(r.readOpaque2()); w.putOpaque2(r.readOpaque2()); w.putUint8(r.readUint8()); w.putUint64(r.readUint64())
                }
                w.toByteArray()
            }
            assertFailsWith<IllegalArgumentException> {
                DeviceGroupStores.validateRotationSnapshot(withPrevEntry)
            }

            // Oversized snapshot bound is enforced before decoding.
            val oversized = ByteArray(DeviceGroupStores.MAX_SNAPSHOT_BYTES + 1)
            assertFailsWith<IllegalArgumentException> {
                DeviceGroupStores.validateRotationSnapshot(oversized)
            }

            dev.db.marmotDeviceGroupBlobDao().upsert(MarmotDeviceGroupBlob(owner, "key_package_rotation", validSnapshot))
            dev.stores.preflightRecovery()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `mixed-case nostrGroupId and ownerPublicKey canonicalize cleanly without duplicate rows or AAD mismatch`() = runBlocking {
        val dir = Files.createTempDirectory("giza-dg-casing").toFile()
        JvmKeyStore.unlock("giza-dg-casing".toCharArray(), dir)
        keyStoreEncryption("PHOENIX_KEY_NO_AUTH", byteArrayOf(0))
        try {
            val account = KeyPair()
            val ownerLower = account.pubKey.toHexKey().lowercase()
            val ownerUpper = ownerLower.uppercase()

            // Create a valid MlsGroupState by linking two devices, then save/query through mixed-case APIs.
            val a = PersistentDevice(account, openPersistentDb(dir.resolve("seed-a")))
            val b = PersistentDevice(account, openPersistentDb(dir.resolve("seed-b")))
            a.engine.ensureRestored()
            b.engine.ensureRestored()
            val realGroupIdLower = linkDevices(a, b, 1_800_000_000L)
            val realGroupState = assertNotNull(a.stores.mls.load(realGroupIdLower))
            val realGroupIdMixed = realGroupIdLower.mapIndexed { idx, ch ->
                if (idx % 2 == 0) ch.uppercaseChar() else ch.lowercaseChar()
            }.joinToString("")
            val realGroupIdUpper = realGroupIdLower.uppercase()
            a.db.close()
            b.db.close()

            val ratchet = OwnSenderRatchet(
                epoch = 1L,
                leafIndex = 0,
                treeBinder = ByteArray(32) { 0x02 },
                handshakeSecret = ByteArray(32) { 0x31 },
                handshakeGeneration = 0,
                applicationSecret = ByteArray(32) { 0x32 },
                applicationGeneration = 1,
            ).encodeTls()

            val dev = PersistentDevice(account, openPersistentDb(dir.resolve("canonical")), ownerArg = ownerUpper)
            val routed = dev.engine.store as RoutedMlsGroupStateStore
            assertEquals(listOf<String>(), dev.stores.mls.listGroups())
            assertEquals(false, routed.isStoredDeviceGroup(realGroupIdUpper))

            routed.save(realGroupIdMixed, realGroupState)
            routed.save(realGroupIdUpper, realGroupState)
            assertTrue(routed.saveSenderRatchet(realGroupIdUpper, ratchet))
            assertTrue(routed.saveConvergenceWindow(realGroupIdMixed, byteArrayOf(1, 2, 3)))
            routed.saveRetainedEpochs(realGroupIdMixed, listOf(retainedBytes(1L), retainedBytes(2L)))
            dev.stores.savePendingLinkWelcome(
                PendingLinkWelcome(
                    eventId = "a".repeat(64),
                    nostrGroupId = realGroupIdUpper,
                    minEpoch = 1L,
                    relays = listOf("wss://relay.invalid"),
                    expiresAt = 1_900_000_000L,
                    eventJson = """{"id":"${"a".repeat(64)}","pubkey":"$ownerLower","created_at":1,"kind":1059,"tags":[],"content":"","sig":"${"0".repeat(128)}"}""",
                ),
            )

            // Verify canonical lowercase PK storage and zero duplicate rows in SQLite.
            assertEquals(listOf(realGroupIdLower), dev.stores.mls.listGroups())
            assertEquals(listOf(realGroupIdLower), dev.db.marmotDeviceGroupStateDao().listGroups(ownerUpper))
            assertTrue(routed.isStoredDeviceGroup(realGroupIdUpper))
            assertTrue(routed.isStoredDeviceGroup(realGroupIdLower))
            val rawState = assertNotNull(dev.db.rawMarmotDeviceGroupStateDao().get(ownerLower, realGroupIdLower))
            assertTrue(DatabaseSecretCipher.isEncryptedBytes(assertNotNull(rawState.state)))
            assertNull(dev.db.rawMarmotDeviceGroupStateDao().get(ownerUpper, realGroupIdUpper))
            val rawEpochs = dev.db.rawMarmotDeviceGroupRetainedEpochDao().getByOwner(ownerLower)
            assertEquals(2, rawEpochs.size)
            assertTrue(rawEpochs.all { it.ownerPublicKey == ownerLower && it.nostrGroupId == realGroupIdLower })

            // Round-trip reads with mixed case succeed and decrypt cleanly across cold DB reopen.
            assertContentEquals(realGroupState, routed.load(realGroupIdLower))
            assertContentEquals(realGroupState, routed.load(realGroupIdUpper))
            assertContentEquals(ratchet, routed.loadSenderRatchet(realGroupIdLower))
            assertContentEquals(byteArrayOf(1, 2, 3), routed.loadConvergenceWindow(realGroupIdUpper))
            assertEquals(2, routed.loadRetainedEpochs(realGroupIdUpper).size)
            assertEquals(realGroupIdLower, dev.stores.loadPendingLinkWelcomes().single().nostrGroupId)
            dev.db.close()

            val reopened = PersistentDevice(account, openPersistentDb(dir.resolve("canonical")), ownerArg = ownerLower)
            reopened.stores.preflightRecovery()
            val reopenedRouted = reopened.engine.store as RoutedMlsGroupStateStore
            assertContentEquals(realGroupState, reopenedRouted.load(realGroupIdUpper))
            assertEquals(2, reopenedRouted.loadRetainedEpochs(realGroupIdMixed).size)
            reopenedRouted.delete(realGroupIdUpper)
            assertNull(reopenedRouted.load(realGroupIdLower))
            assertTrue(reopened.stores.mls.listGroups().isEmpty())
            assertTrue(reopened.db.marmotDeviceGroupRetainedEpochDao().getByOwner(ownerUpper).isEmpty())
            reopened.db.close()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `saveRetainedEpochs rejects trailing bytes and conflicting same-epoch secrets while deduplicating identical entries`() = runBlocking {
        val db = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>()).also { databases += it }
        val owner = "a".repeat(64)
        val groupId = "b".repeat(64)
        val stores = DeviceGroupStores(db, owner)

        val epoch1a = retainedBytes(1L, seed = 0x10)
        val epoch1b = retainedBytes(1L, seed = 0x20)
        val epoch2 = retainedBytes(2L, seed = 0x30)

        // Trailing bytes rejected.
        assertFailsWith<IllegalArgumentException> {
            stores.mls.saveRetainedEpochs(groupId, listOf(epoch1a + byteArrayOf(0x01)))
        }

        // Distinct payloads for the same epoch rejected (conflicting branches cannot silently overwrite one another).
        assertFailsWith<IllegalArgumentException> {
            stores.mls.saveRetainedEpochs(groupId, listOf(epoch1a, epoch1b))
        }

        // Byte-identical duplicates collapse cleanly to one row per epoch.
        stores.mls.saveRetainedEpochs(groupId, listOf(epoch1a, epoch1a, epoch2))
        val firstSaved = stores.mls.loadRetainedEpochs(groupId)
        assertEquals(2, firstSaved.size)
        stores.preflightRecovery()

        // Whole-window replacement overwrites prior epoch rows cleanly on single-branch advance/switch.
        stores.mls.saveRetainedEpochs(groupId, listOf(epoch1b))
        val replaced = stores.mls.loadRetainedEpochs(groupId)
        assertEquals(1, replaced.size)
        assertContentEquals(epoch1b, replaced.single())
        stores.preflightRecovery()
    }
}
