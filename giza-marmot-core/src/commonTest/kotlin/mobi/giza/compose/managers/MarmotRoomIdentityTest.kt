package mobi.giza.compose.managers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarmotRoomIdentityTest {
    private val roomId = "ab".repeat(32)

    @Test
    fun describeAndParseRoundTripWhileRetainingDescription() {
        val described = MarmotRoomIdentity.describe("A room", roomId)

        assertEquals(roomId, MarmotRoomIdentity.parse(described))
        assertTrue(described.startsWith("A room\n\n"))
        assertEquals(described, MarmotRoomIdentity.describe(described, roomId))
    }

    @Test
    fun parseNormalizesHexAndWhitespace() {
        assertEquals(roomId, MarmotRoomIdentity.parse("  Room id:  ${roomId.uppercase()}  "))
    }

    @Test
    fun missingAndMalformedIdsAreRejected() {
        val invalid = listOf(
            null, "", "Room id: ", "Room id: xyz", "Room id: ${roomId.dropLast(1)}",
            "Room id: ${roomId}00", "room id: $roomId", "Room id: ${"gg".repeat(32)}",
        )

        invalid.forEach { assertNull(MarmotRoomIdentity.parse(it)) }
    }

    @Test
    fun invalidFirstMarkerShadowsLaterIdentity() {
        val description = "Room id: invalid\nRoom id: $roomId"

        assertNull(MarmotRoomIdentity.parse(description))
    }
}
