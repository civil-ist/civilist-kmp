package mobi.giza.compose.managers

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GovernanceMarkerTest {
    @Test
    fun describeRoundTripsAndReplacesOnlyGovernanceLines() {
        val original = "Room purpose\n\nShared key path: m/9420/0/0"
        val marked = GovernanceMarker.describe(original, 2)
        val replaced = GovernanceMarker.describe(marked, 3)

        assertEquals(2, GovernanceMarker.minimumAdmins(marked))
        assertEquals(3, GovernanceMarker.minimumAdmins(replaced))
        assertEquals(1, replaced.lineSequence().count { it.contains("Changes need the group's signature") })
        assertTrue(replaced.contains("Room purpose"))
        assertTrue(replaced.contains("Shared key path: m/9420/0/0"))
    }

    @Test
    fun absentBlankAndMalformedMarkersHaveNoFloor() {
        val invalid = listOf(
            null, "", "ordinary description",
            "Changes need the group's signature; at least 0 admins.",
            "Changes need the group's signature; at least -1 admins.",
            "Changes need the group's signature; at least 1000 admins.",
            "changes need the group's signature; at least 2 admins.",
            "Changes need the group's signature; at least two admins.",
        )

        invalid.forEach { assertNull(GovernanceMarker.minimumAdmins(it)) }
    }

    @Test
    fun supportedBoundsAndWhitespaceAreParsed() {
        assertEquals(1, GovernanceMarker.minimumAdmins("  Changes need the group's signature; at least 1 admins.  "))
        assertEquals(999, GovernanceMarker.minimumAdmins("Changes need the group's signature; at least 999 admins."))
        assertEquals(2, GovernanceMarker.minimumAdmins("first\r\nChanges need the group's signature; at least 2 admins.\r\nlast"))
    }

    @Test
    fun invalidZeroMarkerFailsClosedInsteadOfSelectingALaterFloor() {
        val description = "Changes need the group's signature; at least 0 admins.\n" +
            "Changes need the group's signature; at least 2 admins."

        assertNull(GovernanceMarker.minimumAdmins(description))
    }
}
