package ist.civil.compose.assets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** docs/asset-management.md, D6 and D7: amounts are exact, and read the way a person types them. */
class MoneyTest {
    @Test
    fun `the same amount typed two ways is the same value`() {
        val afrikaans = Money.parse("95 000,10", "ZAR", decimalSeparator = ',')
        val english = Money.parse("95,000.10", "ZAR", decimalSeparator = '.')
        assertEquals(Money(9_500_010, "ZAR"), afrikaans)
        assertEquals(afrikaans, english)
        // Both separators present: the last one is the decimal, whatever the locale says.
        assertEquals(afrikaans, Money.parse("95.000,10", "ZAR", decimalSeparator = '.'))
        // Only the other separator: it is grouping.
        assertEquals(Money(9_500_000, "ZAR"), Money.parse("95,000", "ZAR", decimalSeparator = '.'))
    }

    @Test
    fun `the canonical string has exactly the currency's decimals`() {
        assertEquals("95000.00", Money(9_500_000, "ZAR").canonical())
        assertEquals("0.05", Money(5, "ZAR").canonical())
        assertEquals("95000", Money(95_000, "JPY").canonical())
        assertEquals("1.250", Money(1_250, "KWD").canonical())
        assertEquals("0.1000", Money(1_000, "XAU").canonical())
        assertEquals(Money(9_500_000, "ZAR"), Money.fromCanonical("95000.00", "ZAR"))
        assertNull(Money.fromCanonical("95000.0", "ZAR"), "a canonical amount has every decimal")
    }

    @Test
    fun `a currency with no minor unit takes no decimals`() {
        assertEquals(Money(95_000, "JPY"), Money.parse("95000", "JPY"))
        assertNull(Money.parse("95000.5", "JPY"))
        assertNull(Money.parse("1.001", "ZAR"), "more decimals than the currency has")
    }

    @Test
    fun `what is not an amount is refused`() {
        assertNull(Money.parse("", "ZAR"))
        assertNull(Money.parse("abc", "ZAR"))
        assertNull(Money.parse("-5", "ZAR"))
        assertNull(Money.parse("1.2.3", "ZAR"))
        assertNull(Money.parse("100", "BTC"), "no bitcoin denomination (D7)")
        assertNull(Money.parse("9".repeat(16), "ZAR"), "too large to hold exactly")
        assertFailsWith<IllegalArgumentException> { Money(1, "XBT") }
    }

    @Test
    fun `display groups in threes with the reader's separator`() {
        assertEquals("ZAR 95 000,10", Money(9_500_010, "ZAR").display(','))
        assertEquals("JPY 1 000 000", Money(1_000_000, "JPY").display())
        assertEquals("USD 999.99", Money(99_999, "USD").display())
    }
}
