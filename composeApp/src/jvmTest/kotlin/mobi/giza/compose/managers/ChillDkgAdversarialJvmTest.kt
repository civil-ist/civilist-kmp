package mobi.giza.compose.managers

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.hexToByteArray
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.crypto.Nip01Crypto
import kotlin.random.Random
import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.model.ChatRoom
import mobi.giza.compose.database.model.DkgParticipantMessage
import mobi.giza.compose.database.model.DkgSession
import mobi.giza.compose.database.model.GiftWrapPayload
import mobi.giza.compose.database.model.types.DkgApprovalStep
import mobi.giza.compose.database.model.types.DkgRitualStage
import mobi.giza.compose.database.model.types.FrostSigningStage
import mobi.giza.compose.extensions.toHex
import mobi.giza.compose.nostr.dkg.DkgRitualEvents
import mobi.giza.compose.nostr.dkg.tags.DkgKeyPackageTag
import mobi.giza.compose.nostr.dkg.tags.DkgSessionIdTag
import mobi.giza.compose.nostr.dkg.tags.DkgThresholdTag

class ChillDkgAdversarialJvmTest {

    @Test
    fun `shuffled duplicated and interleaved rounds make one key that signs`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3, subject = "Ekklesia").use { network ->
            val ceremony = network.propose(threshold = 2)
            val key = complete(network, ceremony.id, random = Random(41), duplicate = true)

            assertRealFrostSignature(network, ceremony.id, key)
        }
    }

    @Test
    fun `conflicting round 1 and round 2 payloads keep the first state`(): Unit = runBlocking {
        listOf(DkgRitualEvents.ROUND_1, DkgRitualEvents.ROUND_2).forEach { kind ->
            CeremonyNetwork.nip17(size = 3).use { network ->
                val ceremony = network.propose(threshold = 2)
                network.deliverUntilQuiet()
                joinAll(network, ceremony.id)
                waitUntilAllQueued(network, ceremony.id, kind)

                val sender = network.devices[1]
                val receiver = network.coordinator
                val original = network.sent(sender, kind)
                    .single { DkgRitualEvents.parseSessionId(it.tags) == ceremony.id }
                ingress(network, receiver, original)
                val before = snapshot(receiver, ceremony.id)

                val conflicting = rewrite(original, content = flipLastByte(original.content))
                ingress(network, receiver, conflicting)

                assertEquals(before, snapshot(receiver, ceremony.id), "kind $kind replaced first-seen state")
                assertEquals(
                    original.content,
                    receiver.db.dkgSessionDao()
                        .getMessage(ceremony.id, kind, sender.publicKey)?.payload,
                )

                network.deliverUntilQuiet()
                assertOneKey(network, ceremony.id)
            }
        }
    }

    @Test
    fun `messages from a nonparticipant change nothing`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3).use { network ->
            val ceremony = network.propose(threshold = 2)
            network.deliverUntilQuiet()
            val receiver = network.devices[1]
            val outsider = KeyPair()
            val before = snapshot(receiver, ceremony.id)

            (DkgRitualEvents.ALL - DkgRitualEvents.PROPOSAL).sorted().forEach { kind ->
                val content = when (kind) {
                    DkgRitualEvents.HOST_KEY ->
                        ChillDkgRitualManager.deriveHostPublicKey(outsider.privKey!!).value.toHex()
                    DkgRitualEvents.FAILURE -> "an outsider cannot end this"
                    else -> "00"
                }
                ingress(
                    network,
                    receiver,
                    ritualEvent(
                        pubKey = outsider.pubKey.toHexKey(),
                        kind = kind,
                        tags = DkgRitualEvents.assembleTags(ceremony.id),
                        content = content,
                    ),
                )
                assertEquals(before, snapshot(receiver, ceremony.id), "kind $kind mutated the ceremony")
            }
        }
    }

    @Test
    fun `a message for an unknown session changes nothing`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3).use { network ->
            val ceremony = network.propose(threshold = 2)
            network.deliverUntilQuiet()
            val receiver = network.devices[1]
            val before = snapshot(receiver, ceremony.id)
            val unknownId = "ef".repeat(32)

            ingress(
                network,
                receiver,
                ritualEvent(
                    pubKey = network.coordinator.publicKey,
                    kind = DkgRitualEvents.HOST_KEY,
                    tags = DkgRitualEvents.assembleTags(unknownId),
                    content = ceremony.hostPublicKey,
                ),
            )

            assertNull(network.session(receiver, unknownId))
            assertTrue(messages(receiver, unknownId).isEmpty())
            assertEquals(before, snapshot(receiver, ceremony.id))
        }
    }

    @Ignore("POTENTIAL BUG: processRitualPayload does not check that the ingress room owns the session")
    @Test
    fun `a host key arriving through the wrong room changes nothing`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3).use { network ->
            val ceremony = network.propose(threshold = 2)
            network.deliverUntilQuiet()
            val receiver = network.devices[1]
            val otherRoomId = "ab".repeat(32)
            receiver.db.chatRoomDao().upsert(
                ChatRoom(
                    id = otherRoomId,
                    userPublicKey = receiver.publicKey,
                    subject = "Another room",
                    description = null,
                    mlsGroupState = null,
                ),
            )
            val before = snapshot(receiver, ceremony.id)

            ingress(
                network,
                receiver,
                ritualEvent(
                    pubKey = receiver.publicKey,
                    kind = DkgRitualEvents.HOST_KEY,
                    tags = DkgRitualEvents.assembleTags(ceremony.id),
                    content = ChillDkgRitualManager.deriveHostPublicKey(receiver.privateKey).value.toHex(),
                ),
                roomId = otherRoomId,
            )

            assertEquals(before, snapshot(receiver, ceremony.id))
        }
    }

    @Ignore("POTENTIAL BUG: a local HOST_KEY is stored without checking it against the session host public key")
    @Test
    fun `a mismatched local host key changes nothing`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3).use { network ->
            val ceremony = network.propose(threshold = 2)
            network.deliverUntilQuiet()
            val receiver = network.devices[1]
            val before = snapshot(receiver, ceremony.id)
            val wrongHost = ChillDkgRitualManager.deriveHostPublicKey(network.coordinator.privateKey)
                .value.toHex()

            ingress(
                network,
                receiver,
                ritualEvent(
                    pubKey = receiver.publicKey,
                    kind = DkgRitualEvents.HOST_KEY,
                    tags = DkgRitualEvents.assembleTags(ceremony.id),
                    content = wrongHost,
                ),
            )

            assertEquals(before, snapshot(receiver, ceremony.id))
        }
    }

    @Ignore("POTENTIAL BUG: a HOST_KEY with a malformed dkg_kp tag is stored as though the tag were absent")
    @Test
    fun `a malformed KeyPackage pin changes nothing`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3).use { network ->
            val ceremony = network.propose(threshold = 2)
            network.deliverUntilQuiet()
            val receiver = network.devices[1]
            val before = snapshot(receiver, ceremony.id)
            val ownHost = ChillDkgRitualManager.deriveHostPublicKey(receiver.privateKey).value.toHex()

            ingress(
                network,
                receiver,
                ritualEvent(
                    pubKey = receiver.publicKey,
                    kind = DkgRitualEvents.HOST_KEY,
                    tags = DkgRitualEvents.assembleTags(ceremony.id) +
                        arrayOf(DkgKeyPackageTag.TAG_NAME, "not-a-key-package"),
                    content = ownHost,
                ),
            )

            assertEquals(before, snapshot(receiver, ceremony.id))
        }
    }

    @Test
    fun `two named ceremonies running concurrently stay independent`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3, subject = "Members").use { network ->
            val ekklesia = network.propose(threshold = 2, subject = "Ekklesia")
            val agora = network.propose(threshold = 2, subject = "Agora")
            assertNotEquals(ekklesia.id, agora.id)
            val random = Random(73)

            network.deliverUntilQuiet(random)
            network.devices.forEach { device ->
                join(device, agora.id)
                join(device, ekklesia.id)
            }
            network.deliverUntilQuiet(random)

            val ekklesiaKey = assertOneKey(network, ekklesia.id)
            val agoraKey = assertOneKey(network, agora.id)
            assertNotEquals(ekklesiaKey, agoraKey)
            network.devices.forEach { device ->
                val first = assertNotNull(network.session(device, ekklesia.id))
                val second = assertNotNull(network.session(device, agora.id))
                assertNotEquals(first.round1Random, second.round1Random)
                assertNotEquals(first.secretShare, second.secretShare)
                assertEquals(
                    setOf(ekklesia.id, agora.id),
                    device.db.dkgSessionDao().getOwnSessionsForChatRoom(network.roomId).map { it.id }.toSet(),
                )
            }
        }
    }

    @Test
    fun `two named ceremonies running sequentially stay independent`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3, subject = "Ekklesia").use { network ->
            val ekklesia = network.propose(threshold = 2)
            val ekklesiaKey = complete(network, ekklesia.id, random = Random(81))
            val completed = network.devices.associateWith { device ->
                assertNotNull(network.session(device, ekklesia.id))
            }

            val agora = network.propose(threshold = 3, subject = "Agora")
            val agoraKey = complete(network, agora.id, random = Random(82))

            assertNotEquals(ekklesiaKey, agoraKey)
            network.devices.forEach { device ->
                assertEquals(completed.getValue(device), network.session(device, ekklesia.id))
                assertEquals(3, network.session(device, agora.id)?.threshold)
            }
        }
    }

    @Test
    fun `abandon resume and restart are idempotent`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3, subject = "Ekklesia").use { network ->
            val first = network.propose(threshold = 2)
            assertEquals(first.id, network.propose(threshold = 2).id)
            assertEquals(1, network.sent(network.coordinator, DkgRitualEvents.PROPOSAL).size)
            network.deliverUntilQuiet()
            joinAll(network, first.id)
            network.deliver()
            val abandoning = network.devices[1]
            assertTrue(network.sent(abandoning, DkgRitualEvents.ROUND_1).isNotEmpty())

            assertTrue(
                ChillDkgRitualManager.abandon(
                    abandoning.db,
                    network.room(abandoning),
                    first.id,
                ),
            )
            assertFalse(
                ChillDkgRitualManager.abandon(
                    abandoning.db,
                    network.room(abandoning),
                    first.id,
                ),
            )
            assertEquals(0, network.resume(abandoning))
            network.deliverUntilQuiet()

            val failed = network.devices.associateWith { device ->
                val session = assertNotNull(network.session(device, first.id))
                assertEquals(DkgRitualStage.FAILED, session.stage)
                assertNull(session.thresholdPublicKey)
                assertNull(session.secretShare)
                session
            }
            val failure = network.sent(abandoning, DkgRitualEvents.FAILURE)
                .single { DkgRitualEvents.parseSessionId(it.tags) == first.id }
            network.devices.filter { it !== abandoning }.forEach { device ->
                process(network, device, failure)
            }
            network.devices.forEach { device ->
                assertEquals(0, network.resume(device))
                assertEquals(failed.getValue(device), network.session(device, first.id))
            }

            val restarted = network.propose(threshold = 2)
            assertNotEquals(first.id, restarted.id)
            complete(network, restarted.id, random = Random(91))
            network.devices.forEach { device ->
                assertEquals(failed.getValue(device), network.session(device, first.id))
            }
        }
    }

    @Ignore("POTENTIAL BUG: a late participant FAILURE moves a COMPLETE ceremony to FAILED")
    @Test
    fun `a completed share survives a late failure`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 2).use { network ->
            val ceremony = network.propose(threshold = 2)
            complete(network, ceremony.id)
            val receiver = network.coordinator
            val before = snapshot(receiver, ceremony.id)

            assertFalse(
                ChillDkgRitualManager.abandon(receiver.db, network.room(receiver), ceremony.id),
            )
            assertEquals(0, network.resume(receiver))
            ingress(
                network,
                receiver,
                ritualEvent(
                    pubKey = network.devices[1].publicKey,
                    kind = DkgRitualEvents.FAILURE,
                    tags = DkgRitualEvents.assembleTags(ceremony.id),
                    content = "late abandonment",
                ),
            )

            assertEquals(before, snapshot(receiver, ceremony.id))
            assertEquals(before.session?.secretShare, network.session(receiver, ceremony.id)?.secretShare)
        }
    }

    @Test
    fun `local thresholds below two or above the roster are refused`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3).use { network ->
            listOf(-1, 0, 1, 4).forEach { threshold ->
                assertFailsWith<IllegalArgumentException> { network.propose(threshold = threshold) }
                assertTrue(
                    network.coordinator.db.dkgSessionDao()
                        .getOwnSessionsForChatRoom(network.roomId)
                        .isEmpty(),
                )
                assertTrue(
                    DkgRitualEvents.ALL.all { kind ->
                        network.sent(network.coordinator, kind).isEmpty()
                    },
                )
            }
        }
    }

    @Test
    fun `inbound thresholds below two or above the roster are refused`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3).use { network ->
            network.propose(threshold = 2)
            val template = network.sent(network.coordinator, DkgRitualEvents.PROPOSAL).single()
            val receiver = network.devices[1]
            val invalidId = "cd".repeat(32)

            listOf(-1, 0, 1, 4).forEach { threshold ->
                val tags = replaceTag(
                    replaceTag(template.tags, DkgSessionIdTag.TAG_NAME, invalidId),
                    DkgThresholdTag.TAG_NAME,
                    threshold.toString(),
                )
                ingress(network, receiver, rewrite(template, tags = tags))
                assertNull(network.session(receiver, invalidId), "threshold $threshold was accepted")
                assertTrue(messages(receiver, invalidId).isEmpty())
            }
        }
    }

    @Ignore("POTENTIAL BUG: acceptProposal deduplicates repeated p-tags instead of refusing the proposal")
    @Test
    fun `duplicate proposal participants are refused`(): Unit = runBlocking {
        CeremonyNetwork.nip17(size = 3).use { network ->
            network.propose(threshold = 2)
            val template = network.sent(network.coordinator, DkgRitualEvents.PROPOSAL).single()
            val receiver = network.devices[1]
            val duplicate = template.tags.single {
                it.size > 1 && it[0] == "p" && it[1].equals(receiver.publicKey, ignoreCase = true)
            }
            val duplicateId = "dc".repeat(32)
            val tags = replaceTag(template.tags, DkgSessionIdTag.TAG_NAME, duplicateId) + duplicate

            ingress(network, receiver, rewrite(template, tags = tags))

            assertNull(network.session(receiver, duplicateId))
            assertTrue(messages(receiver, duplicateId).isEmpty())
        }
    }

    @Test
    fun `a two-of-two ceremony completes`(): Unit = runBlocking {
        assertBoundary(size = 2, threshold = 2)
    }

    @Test
    fun `a three-of-five ceremony completes`(): Unit = runBlocking {
        assertBoundary(size = 5, threshold = 3)
    }

    private suspend fun assertBoundary(size: Int, threshold: Int) {
        CeremonyNetwork.nip17(size = size).use { network ->
            val ceremony = network.propose(threshold = threshold)
            complete(network, ceremony.id, random = Random(100 + size))
            network.devices.forEach { device ->
                assertEquals(threshold, network.session(device, ceremony.id)?.threshold)
                assertEquals(size, network.session(device, ceremony.id)?.participantCount)
            }
        }
    }

    private suspend fun complete(
        network: CeremonyNetwork,
        sessionId: String,
        random: Random = Random(7),
        duplicate: Boolean = false,
    ): String {
        deliver(network, random, duplicate)
        joinAll(network, sessionId)
        deliver(network, random, duplicate)
        return assertOneKey(network, sessionId)
    }

    private suspend fun deliver(network: CeremonyNetwork, random: Random, duplicate: Boolean) {
        if (!duplicate) {
            network.deliverUntilQuiet(random)
            return
        }

        repeat(50) {
            val queued = network.devices.flatMap { sender ->
                DkgRitualEvents.ALL.sorted().flatMap { kind ->
                    network.sent(sender, kind).map { event -> sender to event }
                }
            }
            val moved = network.deliver(random)
            queued.shuffled(random).forEach { (sender, event) ->
                network.devices.filter { it !== sender }.forEach { receiver ->
                    process(network, receiver, event)
                }
            }
            if (moved == 0) return
        }
        error("The duplicated delivery network did not become quiet")
    }

    private suspend fun waitUntilAllQueued(
        network: CeremonyNetwork,
        sessionId: String,
        kind: Int,
    ) {
        repeat(12) {
            val queued = network.devices.all { device ->
                network.sent(device, kind).any {
                    DkgRitualEvents.parseSessionId(it.tags) == sessionId
                }
            }
            if (queued) return
            check(network.deliver() > 0) { "No messages remained before kind $kind was queued" }
        }
        error("Kind $kind was not queued by every participant")
    }

    private suspend fun joinAll(network: CeremonyNetwork, sessionId: String) {
        network.devices.forEach { join(it, sessionId) }
    }

    private suspend fun join(device: CeremonyNetwork.Device, sessionId: String) {
        val database = device.db
        val session = database.dkgSessionDao().getSessionById(sessionId) ?: return
        if (ChillDkgRitualManager.pendingApproval(database, session) == DkgApprovalStep.HOST_KEY) {
            ChillDkgRitualManager.approve(
                database = database,
                localChatRoom = checkNotNull(database.chatRoomDao().findChatRoomById(session.chatRoomId)),
                sessionId = sessionId,
                step = DkgApprovalStep.HOST_KEY,
                nostrPrivateKey = device.privateKey,
            )
        }
    }

    private suspend fun assertOneKey(network: CeremonyNetwork, sessionId: String): String {
        val sessions = network.devices.map { device ->
            assertNotNull(network.session(device, sessionId), "$device has no ceremony")
        }
        sessions.forEach { session ->
            assertEquals(DkgRitualStage.COMPLETE, session.stage, session.failureReason)
            assertNotNull(session.secretShare)
        }
        assertEquals(sessions.size, sessions.map { it.secretShare }.toSet().size)
        assertEquals(1, sessions.map { it.publicShares }.toSet().size)
        return sessions.map { assertNotNull(it.thresholdPublicKey) }.toSet().single()
    }

    private suspend fun assertRealFrostSignature(
        network: CeremonyNetwork,
        ceremonyId: String,
        thresholdPublicKey: String,
    ) {
        val coordinator = network.coordinator
        val key = assertNotNull(network.session(coordinator, ceremonyId))
        val signing = FrostSigningManager.proposeSigning(
            database = coordinator.db,
            localChatRoom = network.room(coordinator),
            userPublicKey = coordinator.publicKey,
            kind = 1,
            tags = emptyArray(),
            content = "A deterministic post",
            key = key,
            createdAt = 1_700_000_100,
        )
        network.deliverUntilQuiet(Random(111))
        network.devices.drop(1).forEach { device ->
            assertNotNull(device.db.frostSigningSessionDao().getSessionById(signing.id))
            FrostSigningManager.approve(device.db, network.room(device), signing.id)
        }
        network.deliverUntilQuiet(Random(112))

        val roomId = SharedKeyDerivation.marmotGroupId(thresholdPublicKey)
        network.devices.forEach { device ->
            val stored = assertNotNull(device.db.frostSigningSessionDao().getSessionById(signing.id))
            assertEquals(FrostSigningStage.COMPLETE, stored.stage, "$device: ${stored.failureReason}")
            val item = device.db.frostSigningSessionDao().getItems(signing.id).single()
            val signature = assertNotNull(item.signature)
            assertTrue(
                Nip01Crypto.verify(
                    signature.hexToByteArray(),
                    item.eventId.hexToByteArray(),
                    roomId.hexToByteArray(),
                ),
                "$device holds an invalid FROST signature",
            )
        }
    }

    private data class Snapshot(
        val session: DkgSession?,
        val messages: List<DkgParticipantMessage>,
    )

    private suspend fun snapshot(device: CeremonyNetwork.Device, sessionId: String) = Snapshot(
        session = device.db.dkgSessionDao().getSessionById(sessionId),
        messages = messages(device, sessionId),
    )

    private suspend fun messages(
        device: CeremonyNetwork.Device,
        sessionId: String,
    ): List<DkgParticipantMessage> = DkgRitualEvents.ALL.sorted().flatMap { kind ->
        device.db.dkgSessionDao().getMessagesByKind(sessionId, kind)
    }

    private suspend fun process(
        network: CeremonyNetwork,
        receiver: CeremonyNetwork.Device,
        event: Event,
    ) {
        check(network.transport == CeremonyNetwork.Transport.NIP17)
        ChillDkgRitualManager.processRitualPayload(
            database = receiver.db,
            localChatRoom = network.room(receiver),
            innerEvent = event,
            userPublicKey = receiver.publicKey,
            nostrPrivateKey = receiver.privateKey,
        )
    }

    private suspend fun ingress(
        network: CeremonyNetwork,
        receiver: CeremonyNetwork.Device,
        event: Event,
        roomId: String = network.roomId,
    ) {
        check(network.transport == CeremonyNetwork.Transport.NIP17)
        receiver.db.giftWrapPayloadDao().upsert(
            GiftWrapPayload(
                id = event.id,
                publicKey = event.pubKey,
                chatRoomId = roomId,
                kind = event.kind,
                tags = event.tags,
                content = event.content,
                createdAt = Instant.fromEpochSeconds(event.createdAt),
            ),
        )
        ChillDkgRitualManager.processRitualPayload(
            database = receiver.db,
            localChatRoom = checkNotNull(receiver.db.chatRoomDao().findChatRoomById(roomId)),
            innerEvent = event,
            userPublicKey = receiver.publicKey,
            nostrPrivateKey = receiver.privateKey,
        )
    }

    private fun ritualEvent(
        pubKey: HexKey,
        kind: Int,
        tags: Array<Array<String>>,
        content: String,
        createdAt: Long = 1_700_000_000L + kind,
    ): Event {
        val id = EventHasher.hashId(
            pubKey = pubKey,
            createdAt = createdAt,
            kind = kind,
            tags = tags,
            content = content,
        )
        return Event(id, pubKey, createdAt, kind, tags, content, "")
    }

    private fun rewrite(
        event: Event,
        tags: Array<Array<String>> = event.tags,
        content: String = event.content,
    ): Event = ritualEvent(event.pubKey, event.kind, tags, content, event.createdAt)

    private fun replaceTag(
        tags: Array<Array<String>>,
        name: String,
        value: String,
    ): Array<Array<String>> = tags.filterNot { it.firstOrNull() == name }.toTypedArray() + arrayOf(name, value)

    private fun flipLastByte(hex: String): String {
        val last = hex.takeLast(2).toInt(16) xor 1
        return hex.dropLast(2) + last.toString(16).padStart(2, '0')
    }
}
