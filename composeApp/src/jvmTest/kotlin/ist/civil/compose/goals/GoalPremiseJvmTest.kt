package ist.civil.compose.goals

import mobi.giza.compose.security.DatabaseSecretCipher
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotEquals
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * What goals on a profile assume before anything depends on it (docs/harada-method.md, Phase 0).
 *
 * The migration premise the plan listed first is checked by Phase 1's migration test against the
 * real v2 database rather than a scratch one: Room's auto-migration reads the exported schemas at
 * compile time, so a second throwaway database class would test a different migration.
 */
class GoalPremiseJvmTest {
    private class FixedClock(private val at: Instant) : Clock {
        override fun now(): Instant = at
    }

    private fun today(clock: Clock, zone: TimeZone): LocalDate = clock.now().toLocalDateTime(zone).date

    private val johannesburg = TimeZone.of("Africa/Johannesburg")
    private val newYork = TimeZone.of("America/New_York")

    @Test
    fun `a day is decided by the injected clock and zone, not the wall`() {
        // 23:59 and 00:01 in Johannesburg (UTC+2) on 28 and 29 December 2026.
        val beforeMidnight = FixedClock(Instant.parse("2026-12-28T21:59:00Z"))
        val afterMidnight = FixedClock(Instant.parse("2026-12-28T22:01:00Z"))

        assertEquals(LocalDate(2026, 12, 28), today(beforeMidnight, johannesburg))
        assertEquals(LocalDate(2026, 12, 29), today(afterMidnight, johannesburg))
        assertNotEquals(today(beforeMidnight, johannesburg), today(afterMidnight, johannesburg))
    }

    @Test
    fun `a tick keeps the day it was made in after the person moves zone`() {
        val tickedAt = FixedClock(Instant.parse("2026-12-28T21:59:00Z"))
        val storedDay = today(tickedAt, johannesburg).toString()

        // Read back hours later, on the other side of the Atlantic: the stored day is text, and
        // the reader's zone has nothing to do with it (D9).
        assertEquals("2026-12-28", storedDay)
        assertEquals(LocalDate(2026, 12, 28), LocalDate.parse(storedDay))
        assertEquals(LocalDate(2026, 12, 28), today(FixedClock(Instant.parse("2026-12-29T02:00:00Z")), newYork))
    }

    @Test
    fun `the product cipher seals empty and long non-ASCII text, bound to its row`() {
        val cipher = DatabaseSecretCipher(Random(7).nextBytes(32))
        val long = buildString { while (length < 2000) append("Ōkuma — Bakkie ✓ ") }.take(2000)

        for (text in listOf("", long)) {
            val sealed = cipher.encryptText(text, "JournalEntry", "wentWell", "row-1")
            assertNotEquals(text, sealed)
            assertEquals(text, cipher.decryptText(sealed, "JournalEntry", "wentWell", "row-1"))
            assertFails("a sealed value moved to another row opened") {
                cipher.decryptText(sealed, "JournalEntry", "wentWell", "row-2")
            }
            assertFails("a sealed value moved to another column opened") {
                cipher.decryptText(sealed, "JournalEntry", "toImprove", "row-1")
            }
        }
    }
}
