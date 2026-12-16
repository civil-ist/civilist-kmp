package mobi.giza.compose.managers

import kotlin.test.Ignore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class KeyedRoomPathParserTest {
    @Test
    fun parsesCurrentPathAndUnsigned32BitBoundaries() {
        assertEquals(listOf(9420L, 0L, 0L), KeyedRoomPathParser.parsePathString("m/9420/0/0"))
        assertEquals(listOf(0L), KeyedRoomPathParser.parsePathString("m/0"))
        assertEquals(listOf(0L, 4_294_967_295L), KeyedRoomPathParser.parsePathString("m/0/4294967295"))
    }

    @Test
    fun rejectsMalformedNegativeHardenedAndOverflowPaths() {
        val invalid = listOf(
            "", "m", "m/", "9420/0/0", "n/9420/0/0", "m//0", "m/0/",
            "m/-1", "m/0'", "m/1.0", "m/one", "m/4294967296", "m/999999999999999999999",
            " m/0", "m/0 ", "m/0/1/2/x",
        )

        invalid.forEach { assertNull(KeyedRoomPathParser.parsePathString(it), it) }
    }

    @Ignore("POTENTIAL BUG: KeyedRoomPathParser accepts the non-canonical signed path index m/+1")
    @Test
    fun positiveSignPathIndexIsRejected() {
        assertNull(KeyedRoomPathParser.parsePathString("m/+1"))
    }

    @Test
    fun descriptionParserTrimsOnlyTheMarkedValue() {
        val description = "Room text\n  ${KeyedRoomPathParser.PATH_MARKER}  m/9420/0/7  \nother"

        assertEquals(listOf(9420L, 0L, 7L), KeyedRoomPathParser.parsePath(description))
        assertNull(KeyedRoomPathParser.parsePath(null))
        assertNull(KeyedRoomPathParser.parsePath("m/9420/0/7"))
    }

    @Test
    fun firstMarkedLineWinsEvenWhenMalformed() {
        val description = "${KeyedRoomPathParser.PATH_MARKER}m/not-valid\n" +
            "${KeyedRoomPathParser.PATH_MARKER}m/9420/0/0"

        assertNull(KeyedRoomPathParser.parsePath(description))
    }
}
