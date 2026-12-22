package mobi.giza.compose.database.repository

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.crypto.EventHasher
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.model.ChatRoom
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.database.model.Profile
import mobi.giza.compose.database.model.intermdiate.LocalChatRoom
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
}
