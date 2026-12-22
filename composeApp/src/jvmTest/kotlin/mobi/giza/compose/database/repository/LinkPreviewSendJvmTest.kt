package mobi.giza.compose.database.repository

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.signers.EventTemplate
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerSync
import com.vitorpamplona.quartz.nip01Core.tags.people.PTag
import com.vitorpamplona.quartz.nip59Giftwrap.rumors.RumorAssembler
import com.vitorpamplona.quartz.nip59Giftwrap.seals.SealEvent
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import com.vitorpamplona.quartz.utils.TimeUtils
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.model.ChatRoom
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.database.model.Participant
import mobi.giza.compose.database.model.Profile
import mobi.giza.compose.database.model.intermdiate.LocalChatRoom
import mobi.giza.compose.database.model.intermdiate.LocalParticipant
import mobi.giza.compose.nostr.DisappearingMessages
import mobi.giza.compose.nostr.LinkPreviews

/**
 * docs/link-previews.md, Phase 5: the preview the composer made goes into the rumor, before the
 * expiry and before the hash, and the sender's own line shows it. Also the identity's setting.
 */
class LinkPreviewSendJvmTest {

    private val db: GizaDatabase = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())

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
        val payload = assertNotNull(db.giftWrapPayloadDao().getById(line.chatMessage.giftWrapPayloadId!!))
        val senderSigner = NostrSignerSync(senderKeys)
        val rumor = RumorAssembler.assembleRumor<com.vitorpamplona.quartz.nip01Core.core.Event>(
            pubKey = senderHex,
            ev = EventTemplate(
                createdAt = payload.createdAt.epochSeconds,
                kind = payload.kind,
                tags = payload.tags,
                content = payload.content,
            ),
        )
        val seal = senderSigner.sign<SealEvent>(
            createdAt = TimeUtils.randomWithTwoDays(),
            kind = SealEvent.KIND,
            tags = emptyArray(),
            content = senderSigner.nip44Encrypt(rumor.toJson(), bobHex),
        )
        val wrapCreatedAt = TimeUtils.randomWithTwoDays()
        val rumorExpiry = DisappearingMessages.expirationOf(payload.tags, payload.createdAt.epochSeconds)
        val wrapExpiry = DisappearingMessages.wrapExpiration(rumorExpiry, payload.createdAt.epochSeconds, wrapCreatedAt)
        val wrapper = NostrSignerSync(KeyPair())
        val wrap = wrapper.signNormal<GiftWrapEvent>(
            createdAt = wrapCreatedAt,
            kind = GiftWrapEvent.KIND,
            tags = listOfNotNull(
                PTag.assemble(bobHex, NormalizedRelayUrl(longHint)),
                wrapExpiry?.let { arrayOf(DisappearingMessages.TAG, it.toString()) },
            ).toTypedArray(),
            content = wrapper.nip44Encrypt(seal.toJson(), bobHex),
        )
        val wrapBytes = wrap.toJson().encodeToByteArray().size
        assertTrue(wrapBytes <= LinkPreviews.NIP17_WRAP_BUDGET_BYTES, "wrap was $wrapBytes bytes")
    }
}
