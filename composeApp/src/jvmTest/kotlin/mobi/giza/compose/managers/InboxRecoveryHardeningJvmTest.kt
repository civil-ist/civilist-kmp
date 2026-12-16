package mobi.giza.compose.managers

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.RelayUrlNormalizer
import com.vitorpamplona.quartz.nip01Core.signers.EventTemplate
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerSync
import com.vitorpamplona.quartz.nip59Giftwrap.rumors.RumorAssembler
import com.vitorpamplona.quartz.nip59Giftwrap.seals.SealEvent
import fr.acinq.bitcoin.Crypto
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mobi.giza.compose.database.model.ChatMessage
import mobi.giza.compose.database.model.FrostSigningSession
import mobi.giza.compose.database.model.GroupInboxMessage
import mobi.giza.compose.database.model.InboxKeyCeremonyStage
import mobi.giza.compose.database.model.InboxKeyState
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.database.model.types.FrostSigningStage
import mobi.giza.compose.database.repository.DatabaseGroupInboxRepository
import mobi.giza.compose.repository.GroupInboxRepository
import mobi.giza.compose.nostr.inbox.InboxAnnouncement
import mobi.giza.compose.nostr.inbox.InboxKeyRitualEvents
import mobi.giza.compose.nostr.inbox.InboxSeal
import mobi.giza.compose.nostr.inbox.InboxWire
import mobi.giza.compose.nostr.inbox.InboxWrap

class InboxRecoveryHardeningJvmTest {
    private val harness = GroupInboxHarness()
    private val zola = KeyPair(Crypto.sha256("inbox recovery hardening writer".encodeToByteArray()))

    @AfterTest
    fun close() {
        InboxKeyRitualManager.afterCompletionForTest = null
        harness.close()
    }

    private suspend fun group(): List<GroupInboxHarness.Device> =
        listOf("alice", "bob", "carol").map { harness.device(it) }

    private suspend fun singleSession(device: GroupInboxHarness.Device): FrostSigningSession =
        device.db.frostSigningSessionDao().getSessionsForChatRoom(harness.roomId).single()

    private suspend fun announceFirstKey(alice: GroupInboxHarness.Device, bob: GroupInboxHarness.Device) {
        InboxKeyRitualManager.propose(alice.db, alice.room(), alice.publicKey, alice.secret)
        harness.pump()
        FrostSigningManager.approve(bob.db, bob.room(), singleSession(alice).id)
        harness.pump()
        assertEquals(FrostSigningStage.COMPLETE, singleSession(alice).stage)
        assertEquals(InboxKeyState.ANNOUNCED, alice.keys().single().state)
    }

    private fun mailTo(key: HexKey, text: String): Event {
        val now = Clock.System.now().epochSeconds
        val rumor = RumorAssembler.assembleRumor<Event>(
            pubKey = zola.pubKey.toHexKey(),
            ev = EventTemplate(now, 14, arrayOf(arrayOf("p", harness.roomId)), text),
        )
        val seal = NostrSignerSync(zola).sign<SealEvent>(
            now,
            13,
            emptyArray(),
            InboxWire.encrypt(InboxSeal.rumorJson(rumor), InboxWire.conversationKey(zola.privKey!!, key)),
        )
        return InboxWrap.wrap(seal, harness.roomId, key)
    }

    @Test
    fun `continuously collected routes emit after a signed relays-only update`() = runBlocking {
        val (alice, bob, _) = group()
        announceFirstKey(alice, bob)
        val repository = DatabaseGroupInboxRepository(alice.db, this)
        val latest = MutableStateFlow<GroupInboxRepository.Route?>(null)
        val collector = launch {
            repository.observeRoutes(alice.publicKey).collect { routes ->
                latest.value = routes.singleOrNull()
            }
        }

        try {
            val initial = withTimeout(5_000) { latest.filterNotNull().first() }
            val newRelay = RelayUrlNormalizer.normalize("wss://recovered-inbox-relay.example.com")
            assertFalse(initial.relays.map { it.url }.contains(newRelay.url))
            val previous = alice.db.groupSignedEventDao()
                .getByChatRoomIdAndKind(harness.roomId, InboxAnnouncement.RELAYS_KIND)
                .single()
            val update = FrostSigningManager.proposeSigningBatch(
                alice.db,
                alice.room(),
                alice.publicKey,
                events = listOf(InboxAnnouncement.relaysTemplate(listOf(newRelay), previous.createdAt.epochSeconds + 1)),
            )
            val unsigned = alice.db.frostSigningSessionDao().getItems(update.id).single()
            assertEquals(InboxAnnouncement.RELAYS_KIND, Event.fromJson(unsigned.unsignedEventJson).kind)

            harness.pump()
            FrostSigningManager.approve(bob.db, bob.room(), update.id)
            harness.pump()

            assertEquals(FrostSigningStage.COMPLETE, alice.db.frostSigningSessionDao().getSessionById(update.id)?.stage)
            val emitted = withTimeout(5_000) {
                latest.filterNotNull().first { route -> newRelay.url in route.relays.map { it.url } }
            }
            assertEquals(listOf(newRelay.url), emitted.relays.map { it.url })
        } finally {
            collector.cancelAndJoin()
        }
    }

    @Test
    fun `crash after key and complete commit recovers one announcement without failing the ceremony`() = runBlocking {
        val (alice, bob, _) = group()
        val originalCarried = harness.carried
        harness.carried = originalCarried - InboxKeyRitualEvents.CERTIFICATE
        InboxKeyRitualManager.afterCompletionForTest = {
            throw IllegalStateException("simulated death after the key and COMPLETE commit")
        }
        try {
            val ceremony = InboxKeyRitualManager.propose(alice.db, alice.room(), alice.publicKey, alice.secret)
            runCatching { harness.pump() }
            assertNotNull(alice.keys().singleOrNull())
            assertEquals(InboxKeyCeremonyStage.COMPLETE, alice.ceremony(ceremony.id)?.stage)
            assertTrue(alice.db.frostSigningSessionDao().getSessionsForChatRoom(harness.roomId).isEmpty())
        } finally {
            InboxKeyRitualManager.afterCompletionForTest = null
            harness.carried = originalCarried
        }

        val ceremony = alice.db.inboxKeyDao().getLatestCeremony(harness.roomId, alice.publicKey)!!
        repeat(2) {
            InboxRotation.pass(alice.db, alice.publicKey, alice.secret)
            InboxFollowThrough.resumeCompleted(alice.db, alice.publicKey)
        }
        harness.pump()

        val announcement = singleSession(alice)
        assertEquals(
            listOf(InboxAnnouncement.KEY_KIND, InboxAnnouncement.RELAYS_KIND),
            alice.db.frostSigningSessionDao().getItems(announcement.id).map {
                Event.fromJson(it.unsignedEventJson).kind
            },
        )
        FrostSigningManager.approve(bob.db, bob.room(), announcement.id)
        harness.pump()
        InboxFollowThrough.resumeCompleted(alice.db, alice.publicKey)

        assertEquals(announcement.id, singleSession(alice).id)
        assertEquals(FrostSigningStage.COMPLETE, singleSession(alice).stage)
        assertEquals(InboxKeyCeremonyStage.COMPLETE, alice.ceremony(ceremony.id)?.stage)
        assertEquals(InboxKeyState.ANNOUNCED, alice.keys().single().state)
    }

    @Test
    fun `forget finishes partial erasure and surviving protocol rows cannot restore the old secret`() = runBlocking {
        val (alice, _, _) = group()
        val ceremony = InboxKeyRitualManager.propose(alice.db, alice.room(), alice.publicKey, alice.secret)
        harness.pump()
        val originalKey = alice.keys().single()
        val originalCeremony = assertNotNull(alice.ceremony(ceremony.id))
        assertNotNull(originalKey.secretKey)
        assertNotNull(originalKey.recoveryData)
        assertNotNull(originalCeremony.round1Random)
        assertNotNull(originalCeremony.round2AuxRandom)
        val wrap = mailTo(originalKey.publicKey, "erase this plaintext")
        assertNotNull(GroupInboxManager.receive(alice.db, wrap, alice.publicKey))
        assertEquals(1, alice.db.groupInboxDao().getMessages(harness.roomId).size)
        assertNotNull(alice.db.groupInboxDao().getWrap(wrap.id))

        alice.db.inboxKeyDao().wipeKeyRows(harness.roomId, alice.publicKey, Clock.System.now())
        assertNull(alice.keys().single().secretKey)
        assertNotNull(alice.ceremony(ceremony.id)?.round1Random)
        assertEquals(1, alice.db.groupInboxDao().getMessages(harness.roomId).size)

        GroupInboxManager.forgetIfNotAdmin(alice.db, harness.roomId, alice.publicKey, stillAdmin = false)

        val wipedKey = alice.keys().single()
        val wipedCeremony = assertNotNull(alice.ceremony(ceremony.id))
        assertEquals(InboxKeyState.WIPED, wipedKey.state)
        assertNull(wipedKey.secretKey)
        assertNull(wipedKey.recoveryData)
        assertEquals(originalKey.publicKey, wipedKey.publicKey)
        assertNull(wipedCeremony.round1Random)
        assertNull(wipedCeremony.round2AuxRandom)
        assertEquals(InboxKeyCeremonyStage.COMPLETE, wipedCeremony.stage)
        assertTrue(alice.db.groupInboxDao().getMessages(harness.roomId).isEmpty())
        assertNull(alice.db.groupInboxDao().getWrap(wrap.id))
        assertEquals(1, alice.lines(setOf(ChatMessage.TYPE_INBOX_FORGOTTEN)).size)

        GroupInboxManager.forgetIfNotAdmin(alice.db, harness.roomId, alice.publicKey, stillAdmin = false)
        assertEquals(1, alice.lines(setOf(ChatMessage.TYPE_INBOX_FORGOTTEN)).size)
        assertTrue(alice.db.inboxKeyDao().getMessages(ceremony.id).isNotEmpty())
        val surviving = alice.db.marmotInnerEventDao()
            .getByChatRoomAndKinds(harness.roomId, InboxKeyRitualEvents.ALL.toList())
        assertTrue(surviving.isNotEmpty())
        surviving.forEach { row ->
            InboxKeyRitualManager.process(
                alice.db,
                alice.room(),
                Event(row.id, row.publicKey, row.createdAt.epochSeconds, row.kind, row.tags, row.content, ""),
                alice.publicKey,
                alice.secret,
            )
        }
        assertEquals(0, InboxKeyRitualManager.resumeRunning(alice.db, alice.publicKey, alice.secret))
        InboxFollowThrough.resumeCompleted(alice.db, alice.publicKey)
        assertEquals(0, GroupInboxManager.reopen(alice.db, harness.roomId, alice.publicKey))
        assertNull(GroupInboxManager.receive(alice.db, wrap, alice.publicKey))

        val afterReplay = alice.keys().single()
        assertEquals(originalKey.publicKey, afterReplay.publicKey)
        assertNull(afterReplay.secretKey)
        assertNull(afterReplay.recoveryData)
        assertEquals(InboxKeyState.WIPED, afterReplay.state)
        assertTrue(alice.db.groupInboxDao().getMessages(harness.roomId).isEmpty())
        assertTrue(alice.db.groupInboxDao().getUnopenedWraps(harness.roomId).isEmpty())
        assertEquals(1, alice.lines(setOf(ChatMessage.TYPE_INBOX_FORGOTTEN)).size)
    }

    @Test
    fun `forget finds a first in-flight ceremony and replay cannot derive its key`() = runBlocking {
        val (alice, _, _) = group()
        val ceremony = InboxKeyRitualManager.propose(alice.db, alice.room(), alice.publicKey, alice.secret)
        val running = assertNotNull(alice.ceremony(ceremony.id))
        assertTrue(running.isRunning)
        assertNotNull(running.round1Random)
        assertNotNull(running.round2AuxRandom)
        assertTrue(alice.keys().isEmpty())
        assertTrue(alice.db.groupInboxDao().getMessages(harness.roomId).isEmpty())
        assertTrue(alice.db.groupInboxDao().getUnopenedWraps(harness.roomId).isEmpty())

        GroupInboxManager.forgetIfNotAdmin(alice.db, harness.roomId, alice.publicKey, stillAdmin = false)

        val wiped = assertNotNull(alice.ceremony(ceremony.id))
        assertEquals(InboxKeyCeremonyStage.FAILED, wiped.stage)
        assertNull(wiped.round1Random)
        assertNull(wiped.round2AuxRandom)
        assertTrue(alice.keys().isEmpty())
        assertEquals(1, alice.lines(setOf(ChatMessage.TYPE_INBOX_FORGOTTEN)).size)
        val surviving = alice.db.marmotInnerEventDao()
            .getByChatRoomAndKinds(harness.roomId, InboxKeyRitualEvents.ALL.toList())
        assertTrue(surviving.isNotEmpty())
        surviving.forEach { row ->
            InboxKeyRitualManager.process(
                alice.db,
                alice.room(),
                Event(row.id, row.publicKey, row.createdAt.epochSeconds, row.kind, row.tags, row.content, ""),
                alice.publicKey,
                alice.secret,
            )
        }
        assertEquals(0, InboxKeyRitualManager.resumeRunning(alice.db, alice.publicKey, alice.secret))
        assertTrue(alice.keys().isEmpty())
        assertTrue(alice.db.groupInboxDao().getMessages(harness.roomId).isEmpty())
        assertTrue(alice.db.groupInboxDao().getUnopenedWraps(harness.roomId).isEmpty())
    }

    @Test
    fun `collecting routes reopens pending mail when the sender announcement arrives`() = runBlocking {
        val (alice, _, _) = group()
        InboxKeyRitualManager.propose(alice.db, alice.room(), alice.publicKey, alice.secret)
        harness.pump()
        val inboxKey = alice.keys().single()
        val senderEncryption = KeyPair(Crypto.sha256("pending sender encryption key".encodeToByteArray()))
        val senderEncryptionKey = senderEncryption.pubKey.toHexKey()
        val now = Clock.System.now().epochSeconds
        val rumor = RumorAssembler.assembleRumor<Event>(
            pubKey = zola.pubKey.toHexKey(),
            ev = EventTemplate(now - 60, 14, arrayOf(arrayOf("p", harness.roomId)), "Opened by the arriving announcement"),
        )
        val seal = NostrSignerSync(zola).sign<SealEvent>(
            now - 30,
            13,
            emptyArray(),
            InboxWire.encrypt(
                InboxSeal.rumorJson(rumor),
                InboxWire.conversationKey(senderEncryption.privKey!!, inboxKey.publicKey),
            ),
        )
        val wrap = InboxWrap.wrap(seal, harness.roomId, inboxKey.publicKey)
        val dao = alice.db.groupInboxDao()
        assertNull(GroupInboxManager.receive(alice.db, wrap, alice.publicKey))
        assertNull(assertNotNull(dao.getWrap(wrap.id)).openedGeneration)
        assertTrue(dao.getMessages(harness.roomId).isEmpty())

        val repository = DatabaseGroupInboxRepository(alice.db, this)
        val routes = MutableStateFlow<List<GroupInboxRepository.Route>?>(null)
        val messages = MutableStateFlow<List<GroupInboxMessage>?>(null)
        val routeCollector = launch { repository.observeRoutes(alice.publicKey).collect { routes.value = it } }
        val messageCollector = launch { dao.observeMessages(harness.roomId).collect { messages.value = it } }
        try {
            withTimeout(5_000) { routes.filterNotNull().first { it.singleOrNull() != null } }
            withTimeout(5_000) { messages.filterNotNull().first { it.isEmpty() } }
            val announcement = NostrSignerSync(zola).sign(
                InboxAnnouncement.keyTemplate(senderEncryptionKey, now),
            )

            alice.db.nostrEventDao().upsert(assertNotNull(NostrEvent.fromEvent(announcement)))

            val opened = withTimeout(5_000) {
                messages.filterNotNull().first { rows ->
                    rows.any { Event.fromJson(it.rumorJson).content == "Opened by the arriving announcement" }
                }
            }.single()
            assertEquals(rumor.id, opened.rumorId)
            assertEquals(inboxKey.generation, dao.getWrap(wrap.id)?.openedGeneration)
            assertEquals(0, dao.observeUnopenedCount(harness.roomId).first())
        } finally {
            messageCollector.cancelAndJoin()
            routeCollector.cancelAndJoin()
        }
    }
}
