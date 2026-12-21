package ist.civil.compose.nostr.frost

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoomSignatureCheckTest {
    private val room = KeyPair()
    private val roomId = room.pubKey.toHexKey()

    private fun event() = signedTestEvent(
        signer = room,
        kind = GovernanceStatementEvent.KIND,
        tags = arrayOf(arrayOf("d", roomId), arrayOf("epoch", "7")),
        content = "governance payload",
    )

    @Test
    fun validRoomSignatureAndUppercaseRoomIdAreAccepted() {
        assertTrue(RoomSignatureCheck.isSignedByRoom(event(), roomId))
        assertTrue(RoomSignatureCheck.isSignedByRoom(event(), roomId.uppercase()))
    }

    @Test
    fun wrongSignerAndCrossRoomReplayAreRejected() {
        val forged = signedTestEvent(KeyPair(), GovernanceStatementEvent.KIND, content = "forged")

        assertFalse(RoomSignatureCheck.isSignedByRoom(forged, roomId))
        assertFalse(RoomSignatureCheck.isSignedByRoom(event(), KeyPair().pubKey.toHexKey()))
    }

    @Test
    fun tamperingWithEverySignedFieldIsRejected() {
        val original = event()
        val tampered = listOf(
            copyEvent(original, id = "0".repeat(64)),
            copyEvent(original, createdAt = original.createdAt + 1),
            copyEvent(original, kind = original.kind + 1),
            copyEvent(original, tags = arrayOf(arrayOf("d", roomId), arrayOf("epoch", "8"))),
            copyEvent(original, content = "changed"),
            copyEvent(original, sig = "f".repeat(128)),
        )

        tampered.forEach { assertFalse(RoomSignatureCheck.isSignedByRoom(it, roomId)) }
    }

    @Test
    fun malformedHexAndMissingSignatureFailClosed() {
        val original = event()
        val malformed = listOf(
            copyEvent(original, id = "not-hex"),
            copyEvent(original, sig = ""),
            copyEvent(original, sig = "xyz"),
            copyEvent(original, pubKey = "not-a-key"),
            Event(original.id, original.pubKey, original.createdAt, original.kind, original.tags, original.content, "00"),
        )

        malformed.forEach { assertFalse(RoomSignatureCheck.isSignedByRoom(it, roomId)) }
        assertFalse(RoomSignatureCheck.isSignedByRoom(original, "not-a-room"))
    }
}
