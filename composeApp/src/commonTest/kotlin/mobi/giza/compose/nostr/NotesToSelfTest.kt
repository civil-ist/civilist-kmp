package mobi.giza.compose.nostr

import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import mobi.giza.compose.database.model.ChatRoom
import mobi.giza.compose.nostr.DisappearingMessages.DAY
import mobi.giza.compose.nostr.DisappearingMessages.HOUR
import mobi.giza.compose.nostr.DisappearingMessages.OFF

/** docs/notes-to-self.md, Phase 1: the pure rules. */
class NotesToSelfTest {

    private val user = KeyPair().pubKey.toHexKey()
    private val alice = KeyPair().pubKey.toHexKey()

    private fun nip17Room(id: String, owner: String = user) =
        ChatRoom(id = id, userPublicKey = owner, subject = null, description = null, mlsGroupState = null)

    @Test
    fun `the notes room is the room of one, the same on every device`() {
        assertEquals(ChatRoom.deriveChatRoomId(setOf(user)), NotesToSelf.roomIdFor(user))
        assertEquals(NotesToSelf.roomIdFor(user), NotesToSelf.roomIdFor(user.uppercase()))
        // Another profile on the same device asks next: the cache must not answer for the first.
        assertEquals(ChatRoom.deriveChatRoomId(setOf(alice)), NotesToSelf.roomIdFor(alice))
        assertEquals(ChatRoom.deriveChatRoomId(setOf(user)), NotesToSelf.roomIdFor(user))
    }

    @Test
    fun `only the owner's room of one is notes`() {
        assertTrue(NotesToSelf.isNotesToSelf(nip17Room(NotesToSelf.roomIdFor(user))))
        assertFalse(NotesToSelf.isNotesToSelf(nip17Room(ChatRoom.deriveChatRoomId(setOf(user, alice)))))
        // Alice's notes room, were it ever on this profile's device, is not this profile's notes.
        assertFalse(NotesToSelf.isNotesToSelf(nip17Room(NotesToSelf.roomIdFor(alice))))
        // A Marmot room is never notes, whatever its id.
        assertFalse(
            NotesToSelf.isNotesToSelf(nip17Room(NotesToSelf.roomIdFor(user)).copy(mlsGroupState = "state"))
        )
    }

    @Test
    fun `a note is addressed to its author, and a conversation to everyone else`() {
        assertEquals(listOf(user), NotesToSelf.receiverKeys(listOf(user), user))
        assertEquals(listOf(user), NotesToSelf.receiverKeys(emptyList(), user))
        assertEquals(listOf(alice), NotesToSelf.receiverKeys(listOf(user, alice), user))
        assertEquals(listOf(alice), NotesToSelf.receiverKeys(listOf(user.uppercase(), alice, alice), user))
    }

    @Test
    fun `notes default to Off, and an override still wins`() {
        assertEquals(OFF, DisappearingMessages.policyFor(null, DAY, isNotesToSelf = true))
        assertEquals(HOUR, DisappearingMessages.policyFor(HOUR, DAY, isNotesToSelf = true))
        assertEquals(DAY, DisappearingMessages.policyFor(null, DAY, isNotesToSelf = false))
    }

    @Test
    fun `the notes room is pinned first and the rest keep their order`() {
        fun room(id: String) = mobi.giza.compose.database.model.intermdiate.LocalChatRoom(chatRoom = nip17Room(id))
        val a = room(ChatRoom.deriveChatRoomId(setOf(user, alice)))
        val b = room("b".repeat(64))
        val notes = room(NotesToSelf.roomIdFor(user))
        assertEquals(listOf(notes, a, b), NotesToSelf.pinnedFirst(listOf(a, b, notes)).toList())
        assertEquals(listOf(a, b), NotesToSelf.pinnedFirst(listOf(a, b)))
    }
}
