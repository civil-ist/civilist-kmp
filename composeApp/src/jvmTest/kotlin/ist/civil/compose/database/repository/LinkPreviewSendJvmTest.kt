package ist.civil.compose.database.repository

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerSync
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import ist.civil.compose.database.CivilistDatabase
import ist.civil.compose.database.builder.getRoomDatabase
import ist.civil.compose.database.model.ChatRoom
import ist.civil.compose.database.model.NostrEvent
import ist.civil.compose.database.model.Participant
import ist.civil.compose.database.model.Profile
import ist.civil.compose.database.model.intermdiate.LocalChatRoom
import ist.civil.compose.database.model.intermdiate.LocalParticipant
import ist.civil.compose.managers.MarmotGroupFactory
import ist.civil.compose.nostr.DisappearingMessages
import ist.civil.compose.nostr.LinkPreviews
import ist.civil.compose.nostr.MarmotProfile

/**
 * docs/link-previews.md, Phase 5: the preview the composer made goes into the rumor, before the
 * expiry and before the hash, and the sender's own line shows it. Also the identity's setting.
 */
class LinkPreviewSendJvmTest {

    private val db: CivilistDatabase = getRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistDatabase>())

    @AfterTest
    fun closeDb() = db.close()

    private val user = KeyPair().pubKey.toHexKey()
    private val roomId = "b".repeat(64)
    private val repository = DatabaseChatRepository(database = db, scope = CoroutineScope(Dispatchers.Unconfined))
    private val url = "https://example.com/article"

    /** A NIP-17 room: no MLS state. */
    private suspend fun room(): LocalChatRoom {
        db.nostrEventDao().upsert(NostrEvent(id = "c".repeat(64), pubKey = user, kind = 0, tags = emptyArray(), content = "{}", sig = "0".repeat(128)))
        db.profileDao().upsert(Profile(publicKey = user, userName = "user", nostrEventId = "c".repeat(64)))
        val chatRoom = ChatRoom(id = roomId, userPublicKey = user, subject = null, description = null, mlsGroupState = null)
        db.chatRoomDao().upsert(chatRoom)
        return LocalChatRoom(chatRoom = chatRoom)
    }

    private suspend fun send(room: LocalChatRoom, text: String, preview: LinkPreviews.LinkPreview?) =
        repository.sendChatMessage(
            text = text,
            localChatRoom = room,
            replyToEventId = null,
            replyToMessageId = null,
            linkPreview = preview,
        )

    @Test
    fun `the preview is signed with the message, before its expiry, and the sender sees it`() = runBlocking<Unit> {
        val room = room()
        send(room, "read $url", LinkPreviews.LinkPreview(url = url, title = "The title", description = "About it"))

        val line = db.chatMessageDao().getChatMessagesByChatRoomId(roomId).single()
        val payload = assertNotNull(db.giftWrapPayloadDao().getById(line.chatMessage.giftWrapPayloadId!!))
        val names = payload.tags.map { it.first() }
        assertTrue(LinkPreviews.TAG in names, "tags: $names")
        assertTrue(names.indexOf(LinkPreviews.TAG) < names.indexOf("expiration"), "the preview goes on before the stamp: $names")
        assertEquals(
            payload.id,
            EventHasher.hashId(pubKey = user, createdAt = payload.createdAt.epochSeconds, kind = payload.kind, tags = payload.tags, content = payload.content),
            "the id the recipient arrives at covers the preview",
        )
        assertEquals("The title", assertNotNull(line.linkPreview).title)
    }

    @Test
    fun `a preview that no longer belongs to the text is not sent`() = runBlocking<Unit> {
        val room = room()
        send(room, "the link was deleted", LinkPreviews.LinkPreview(url = url, title = "Stale"))
        send(room, "and this one had none $url", null)

        db.chatMessageDao().getChatMessagesByChatRoomId(roomId).forEach { line ->
            val payload = assertNotNull(db.giftWrapPayloadDao().getById(line.chatMessage.giftWrapPayloadId!!))
            assertFalse(payload.tags.any { it.first() == LinkPreviews.TAG })
            assertNull(line.linkPreview)
        }
    }

    @Test
    fun `previews are on until turned off, and the notice is answered once`() = runBlocking<Unit> {
        val store = LinkPreviewSettingsStore(db)
        val fresh = store.observe(user).first()
        assertTrue(fresh.generateLinkPreviews, "no row means on")
        assertFalse(fresh.linkPreviewNoticeAnswered)

        store.answerNotice(user, turnOff = false)
        assertTrue(store.get(user).generateLinkPreviews)
        assertTrue(store.get(user).linkPreviewNoticeAnswered)

        store.answerNotice(user, turnOff = true)
        assertFalse(store.get(user).generateLinkPreviews)
        store.setGenerate(user, true)
        assertTrue(store.observe(user).first().generateLinkPreviews)
        assertTrue(store.get(user).linkPreviewNoticeAnswered, "turning it back on does not bring the notice back")
    }

    @Test
    fun `concurrent answerNotice and setGenerate false never restore generateLinkPreviews`() = runBlocking<Unit> {
        val store = LinkPreviewSettingsStore(db)
        repeat(20) { trial ->
            val identity = KeyPair().pubKey.toHexKey()
            coroutineScope {
                val jobs = listOf(
                    async(Dispatchers.IO) { store.setGenerate(identity, false) },
                    async(Dispatchers.IO) { store.answerNotice(identity, turnOff = false) },
                )
                jobs.awaitAll()
            }
            val prefs = store.get(identity)
            assertFalse(prefs.generateLinkPreviews, "trial $trial lost opt-out")
            assertTrue(prefs.linkPreviewNoticeAnswered, "trial $trial lost notice answer")
        }
    }

    private suspend fun sealAndMeasureWraps(chatMessageId: Long, payloadId: String, senderKeys: KeyPair): List<Int> {
        val payload = assertNotNull(db.giftWrapPayloadDao().getById(payloadId))
        repository.sealGiftWrapPayload(payload, NostrSignerSync(senderKeys))
        val wrapIds = db.broadcastNostrEventRequestDao()
            .getByChatMessageId(chatMessageId)
            .map { it.nostrEventId }
            .distinct()
        assertTrue(wrapIds.isNotEmpty(), "expected persisted gift wrap broadcast requests")
        val wrapEvents = db.nostrEventDao().getNostrEventsByIds(wrapIds)
        assertEquals(wrapIds.size, wrapEvents.size, "expected persisted GiftWrapEvent rows")
        return wrapEvents.map { ev ->
            GiftWrapEvent(
                id = ev.id,
                pubKey = ev.pubKey,
                createdAt = ev.createdAt.epochSeconds,
                kind = ev.kind,
                tags = ev.tags,
                content = ev.content,
                sig = ev.sig,
            ).toJson().encodeToByteArray().size
        }
    }

    @Test
    fun `NIP-17 send with long relay hint and disappearing messages stays within 64 KiB wrap budget`() = runBlocking<Unit> {
        val senderKeys = KeyPair()
        val senderHex = senderKeys.pubKey.toHexKey()
        val bobHex = KeyPair().pubKey.toHexKey()
        val longHint = "wss://relay.example/" + "a".repeat(11_000)

        db.nostrEventDao().upsert(NostrEvent(id = "d".repeat(64), pubKey = senderHex, kind = 0, tags = emptyArray(), content = "{}", sig = "0".repeat(128)))
        db.profileDao().upsert(Profile(publicKey = senderHex, userName = "sender", nostrEventId = "d".repeat(64)))
        db.nostrEventDao().upsert(NostrEvent(id = "e".repeat(64), pubKey = bobHex, kind = 0, tags = emptyArray(), content = "{}", sig = "0".repeat(128)))
        db.profileDao().upsert(Profile(publicKey = bobHex, userName = "bob", nostrEventId = "e".repeat(64)))
        val longRoomId = "f".repeat(64)
        val chatRoom = ChatRoom(id = longRoomId, userPublicKey = senderHex, subject = null, description = null, mlsGroupState = null)
        db.chatRoomDao().upsert(chatRoom)
        val bobParticipant = Participant(
            participantPublicKey = bobHex,
            chatRoomId = longRoomId,
            relayHint = longHint,
        )
        db.participantDao().upsert(listOf(bobParticipant))
        DisappearingSettingsStore(db).saveOverride(longRoomId, DisappearingMessages.HOUR)

        val localRoom = LocalChatRoom(
            chatRoom = chatRoom,
            localParticipants = listOf(LocalParticipant(participant = bobParticipant, profile = null)),
        )
        val text = "$url " + "x".repeat(9_100)
        repository.sendChatMessage(
            text = text,
            localChatRoom = localRoom,
            replyToEventId = null,
            replyToMessageId = null,
            linkPreview = LinkPreviews.LinkPreview(url = url, title = "The title", description = "About it"),
        )

        val line = db.chatMessageDao().getChatMessagesByChatRoomId(longRoomId).single()
        val wrapSizes = sealAndMeasureWraps(
            chatMessageId = line.chatMessage.id,
            payloadId = line.chatMessage.giftWrapPayloadId!!,
            senderKeys = senderKeys,
        )
        wrapSizes.forEach { wrapBytes ->
            assertTrue(wrapBytes <= LinkPreviews.NIP17_WRAP_BUDGET_BYTES, "wrap was $wrapBytes bytes")
        }
    }

    @Test
    fun `NIP-17 self-only send with long relay hint and disappearing messages stays within 64 KiB wrap budget`() = runBlocking<Unit> {
        val senderKeys = KeyPair()
        val senderHex = senderKeys.pubKey.toHexKey()
        val longHint = "wss://relay.example/" + "a".repeat(11_000)

        db.nostrEventDao().upsert(NostrEvent(id = "a".repeat(64), pubKey = senderHex, kind = 0, tags = emptyArray(), content = "{}", sig = "0".repeat(128)))
        db.profileDao().upsert(Profile(publicKey = senderHex, userName = "sender", nostrEventId = "a".repeat(64)))
        val selfRoomId = "0".repeat(64)
        val chatRoom = ChatRoom(id = selfRoomId, userPublicKey = senderHex, subject = null, description = null, mlsGroupState = null)
        db.chatRoomDao().upsert(chatRoom)
        val selfParticipant = Participant(
            participantPublicKey = senderHex,
            chatRoomId = selfRoomId,
            relayHint = longHint,
        )
        db.participantDao().upsert(listOf(selfParticipant))
        DisappearingSettingsStore(db).saveOverride(selfRoomId, DisappearingMessages.HOUR)

        val localRoom = LocalChatRoom(
            chatRoom = chatRoom,
            localParticipants = listOf(LocalParticipant(participant = selfParticipant, profile = null)),
        )
        val text = "$url " + "x".repeat(9_100)
        repository.sendChatMessage(
            text = text,
            localChatRoom = localRoom,
            replyToEventId = null,
            replyToMessageId = null,
            linkPreview = LinkPreviews.LinkPreview(url = url, title = "The title", description = "About it"),
        )

        val line = db.chatMessageDao().getChatMessagesByChatRoomId(selfRoomId).single()
        val payload = assertNotNull(db.giftWrapPayloadDao().getById(line.chatMessage.giftWrapPayloadId!!))
        // A room of one addresses its author (docs/notes-to-self.md, D2), long relay hint and all,
        // so the budget below has to hold with that tag in the rumor too.
        assertTrue(
            payload.tags.any { it.firstOrNull() == "p" && it.getOrNull(1)?.equals(senderHex, ignoreCase = true) == true },
            "a self-only rumor names its author",
        )
        val wrapSizes = sealAndMeasureWraps(
            chatMessageId = line.chatMessage.id,
            payloadId = payload.id,
            senderKeys = senderKeys,
        )
        wrapSizes.forEach { wrapBytes ->
            assertTrue(wrapBytes <= LinkPreviews.NIP17_WRAP_BUDGET_BYTES, "self wrap was $wrapBytes bytes")
        }
    }

    @Test
    fun `committed opt-out suppresses cached preview on both NIP-17 and Marmot send paths`() = runBlocking<Unit> {
        val nip17Room = room()
        val store = LinkPreviewSettingsStore(db)
        store.setGenerate(user, false)

        val stalePreview = LinkPreviews.LinkPreview(url = url, title = "Cached preview", description = "Should not send")
        send(nip17Room, "read $url", stalePreview)
        val nip17Line = db.chatMessageDao().getChatMessagesByChatRoomId(roomId).single()
        val nip17Payload = assertNotNull(db.giftWrapPayloadDao().getById(nip17Line.chatMessage.giftWrapPayloadId!!))
        assertFalse(nip17Payload.tags.any { it.first() == LinkPreviews.TAG })
        assertNull(nip17Line.linkPreview)

        val marmotRoomId = "d".repeat(64)
        val created = MarmotGroupFactory.create(
            creator = KeyPair(),
            roomId = marmotRoomId,
            name = "Opt Out Marmot",
            description = null,
            adminPublicKeys = listOf(user),
            relays = listOf("wss://relay.invalid"),
            profile = MarmotProfile.CURRENT,
        )
        val marmotChatRoom = ChatRoom(
            id = marmotRoomId,
            userPublicKey = user,
            subject = "Opt Out Marmot",
            description = null,
            mlsGroupState = created.group.saveState().encodeTls().toHexString(),
        )
        db.chatRoomDao().upsert(marmotChatRoom)
        val marmotLocalRoom = LocalChatRoom(chatRoom = marmotChatRoom)
        send(marmotLocalRoom, "read $url", stalePreview)
        val marmotLine = db.chatMessageDao().getChatMessagesByChatRoomId(marmotRoomId).single()
        val marmotInner = assertNotNull(db.marmotInnerEventDao().getById(marmotLine.chatMessage.marmotInnerEventId!!))
        assertFalse(marmotInner.tags.any { it.first() == LinkPreviews.TAG })
        assertNull(marmotLine.linkPreview)
    }

    @Test
    fun `link preview opt-out store writes complete even if caller job cancels immediately`() = runBlocking<Unit> {
        room()
        val store = LinkPreviewSettingsStore(db)
        val callerScope = CoroutineScope(Dispatchers.IO + Job())
        val writeJob = callerScope.launch {
            store.answerNotice(user, turnOff = true)
        }
        callerScope.cancel()
        writeJob.join()
        val saved = store.get(user)
        assertFalse(saved.generateLinkPreviews)
        assertTrue(saved.linkPreviewNoticeAnswered)
    }
}
