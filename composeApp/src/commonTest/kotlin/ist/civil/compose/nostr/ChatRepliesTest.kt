package ist.civil.compose.nostr

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import ist.civil.compose.database.model.ChatMessage
import ist.civil.compose.database.model.Profile
import ist.civil.compose.database.model.intermdiate.LocalChatMessage
import ist.civil.compose.ui.emoji.EmojiCatalog

class ChatRepliesTest {

    private val aliceHex = "a".repeat(64)
    private val bobHex = "b".repeat(64)
    private val targetHex = "1".repeat(64)
    private val rootHex = "2".repeat(64)

    private fun message(
        id: Long = 1L,
        sender: String = aliceHex,
        isUserMessage: Boolean = false,
        content: String = "hello",
        innerId: String? = "c".repeat(64),
        payloadId: String? = null,
        replyToEventId: String? = null,
        replyToMessageId: Long? = null,
        threadRootEventId: String? = null,
        messageType: String = ChatMessage.TYPE_MESSAGE,
        createdAtEpochSec: Long = 1_700_000_000L,
    ): ChatMessage = ChatMessage(
        id = id,
        senderPublicKey = sender,
        isUserMessage = isUserMessage,
        giftWrapPayloadId = payloadId,
        marmotGroupEventId = null,
        marmotInnerEventId = innerId,
        chatRoomId = "r".repeat(64),
        replyToMessageId = replyToMessageId,
        replyToEventId = replyToEventId,
        threadRootEventId = threadRootEventId,
        content = content,
        messageType = messageType,
        createdAt = Instant.fromEpochSeconds(createdAtEpochSec),
    )

    @Test
    fun `assembleReplyTags emits normalized NIP-10 reply tag only for valid 64-hex ids`() {
        val tags = ChatReplies.assembleReplyTags(targetHex.uppercase())
        assertEquals(1, tags.size)
        assertEquals(listOf("e", targetHex, "", "reply"), tags.single().toList())

        assertTrue(ChatReplies.assembleReplyTags(null).isEmpty())
        assertTrue(ChatReplies.assembleReplyTags("not-hex").isEmpty())
    }

    @Test
    fun `extractReplyTargetEventId distinguishes reply markers root markers and unmarked tags`() {
        val explicitReply = arrayOf(
            arrayOf("e", rootHex, "", "root"),
            arrayOf("e", targetHex.uppercase(), "", "reply"),
        )
        assertEquals(targetHex, ChatReplies.extractReplyTargetEventId(explicitReply, allowUnmarked = false))
        assertEquals(targetHex, ChatReplies.extractReplyTargetEventId(explicitReply, allowUnmarked = true))

        val rootOnly = arrayOf(
            arrayOf("e", rootHex, "", "root"),
            arrayOf("e", targetHex),
        )
        assertNull(ChatReplies.extractReplyTargetEventId(rootOnly, allowUnmarked = false))
        assertNull(ChatReplies.extractReplyTargetEventId(rootOnly, allowUnmarked = true))

        val unmarkedOnly = arrayOf(arrayOf("e", targetHex.uppercase()))
        assertNull(ChatReplies.extractReplyTargetEventId(unmarkedOnly, allowUnmarked = false))
        assertEquals(targetHex, ChatReplies.extractReplyTargetEventId(unmarkedOnly, allowUnmarked = true))

        val malformed = arrayOf(arrayOf("e", "short", "", "reply"))
        assertNull(ChatReplies.extractReplyTargetEventId(malformed, allowUnmarked = true))
    }

    @Test
    fun `canReplyInline allows standard messages with protocol ids and blocks group DMs`() {
        assertTrue(ChatReplies.canReplyInline(message(innerId = targetHex)))
        assertTrue(ChatReplies.canReplyInline(message(innerId = null, payloadId = targetHex)))
        assertFalse(ChatReplies.canReplyInline(message(innerId = null, payloadId = null)))
        assertFalse(
            ChatReplies.canReplyInline(
                message(innerId = targetHex, messageType = ChatMessage.TYPE_DIRECT_MESSAGE)
            )
        )
    }

    @Test
    fun `formatQuotePreview resolves mentions collapses whitespace and truncates`() {
        val npubToken = ChatMentions.formatMentionToken(bobHex)
        val preview = ChatReplies.formatQuotePreview(
            content = "  Hey   $npubToken\ncheck   this  ",
            resolveName = { if (it.equals(bobHex, ignoreCase = true)) "Bob" else "unknown" },
            maxChars = 14,
        )
        assertEquals("Hey @Bob chec…", preview)
    }

    @Test
    fun `isGroupedContinuation groups same sender within 5 minutes unless broken by reply side or thread`() {
        val older = message(id = 1, sender = aliceHex, createdAtEpochSec = 1000)
        assertTrue(
            ChatReplies.isGroupedContinuation(
                current = message(id = 2, sender = aliceHex.uppercase(), createdAtEpochSec = 1300),
                previousOlder = older,
            )
        )
        assertFalse(
            ChatReplies.isGroupedContinuation(
                current = message(id = 2, sender = aliceHex, createdAtEpochSec = 1301),
                previousOlder = older,
            )
        )
        assertFalse(
            ChatReplies.isGroupedContinuation(
                current = message(id = 2, sender = aliceHex, isUserMessage = true, createdAtEpochSec = 1100),
                previousOlder = older,
            )
        )
        assertFalse(
            ChatReplies.isGroupedContinuation(
                current = message(id = 2, sender = aliceHex, replyToEventId = targetHex, createdAtEpochSec = 1100),
                previousOlder = older,
            )
        )
        assertFalse(
            ChatReplies.isGroupedContinuation(
                current = message(id = 2, sender = aliceHex, threadRootEventId = rootHex, createdAtEpochSec = 1100),
                previousOlder = older,
            )
        )
        assertFalse(
            ChatReplies.isGroupedContinuation(
                current = message(id = 2, sender = bobHex, createdAtEpochSec = 1100),
                previousOlder = older,
            )
        )
    }

    @Test
    fun `matchesSearchQuery matches body resolved mention name and sender display name`() {
        val npubToken = ChatMentions.formatMentionToken(bobHex)
        val item = LocalChatMessage(
            chatMessage = message(sender = aliceHex, content = "ping $npubToken on relay"),
            profile = Profile(publicKey = aliceHex, displayName = "Alice", nostrEventId = "0".repeat(64)),
        )
        val resolver: (String) -> String = { if (it == bobHex) "Bobby" else "Alice" }
        assertTrue(ChatReplies.matchesSearchQuery(item, "RELAY", resolver))
        assertTrue(ChatReplies.matchesSearchQuery(item, "@bobby", resolver))
        assertTrue(ChatReplies.matchesSearchQuery(item, "ali", resolver))
        assertFalse(ChatReplies.matchesSearchQuery(item, "   ", resolver))
        assertFalse(ChatReplies.matchesSearchQuery(item, "missing", resolver))
    }

    @Test
    fun `EmojiCatalog search deduplicates before limiting and shortcode query handles boundaries`() {
        assertTrue(EmojiCatalog.search("", limit = 10).isEmpty())
        val faceMatches = EmojiCatalog.search("face", limit = 8)
        assertEquals(8, faceMatches.size)
        assertEquals(8, faceMatches.map { ChatReactions.emojiKey(it.emoji) }.distinct().size)

        assertNull(EmojiCatalog.activeShortcodeQuery(":a", cursor = 2))
        assertNull(EmojiCatalog.activeShortcodeQuery("foo:smile", cursor = 9))

        val active = assertNotNull(EmojiCatalog.activeShortcodeQuery("hi :roc", cursor = 7))
        assertEquals(3, active.startIndex)
        assertEquals(7, active.endIndexExclusive)
        assertEquals("roc", active.query)

        val candidates = EmojiCatalog.searchShortcodes(active.query, limit = 8)
        assertTrue(candidates.any { it.emoji == "🚀" })
    }
}
