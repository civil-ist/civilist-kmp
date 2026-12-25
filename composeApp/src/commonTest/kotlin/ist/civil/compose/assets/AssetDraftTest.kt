package ist.civil.compose.assets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate

/** docs/asset-management.md, Phase 2: what the edit form checks before it saves or signs. */
class AssetDraftTest {
    private val today = LocalDate(2026, 12, 21)
    private val now = Instant.fromEpochSeconds(1_797_811_200)
    private val owner = "a".repeat(64)

    private val good = AssetDraft(name = "Corolla", estimateAmount = "95000", estimateCurrency = "ZAR")

    @Test
    fun `a complete draft can be signed`() {
        assertEquals(emptyList(), good.problems(today))
        assertTrue(good.canSign(today))
    }

    @Test
    fun `each check, in the order the form shows them`() {
        assertEquals(listOf(DraftProblem.NameMissing), good.copy(name = " ").problems(today))
        assertEquals(listOf(DraftProblem.QuantityInvalid), good.copy(quantity = "0").problems(today))
        assertEquals(listOf(DraftProblem.QuantityInvalid), good.copy(quantity = "1.5").problems(today))
        assertEquals(listOf(DraftProblem.EstimateInvalid), good.copy(estimateAmount = "9.5.0").problems(today))
        assertEquals(listOf(DraftProblem.EstimateInFuture), good.copy(estimatedOn = LocalDate(2027, 1, 1)).problems(today))
        assertEquals(listOf(DraftProblem.PurchaseInvalid), good.copy(purchaseAmount = "lots").problems(today))
        assertEquals(listOf(DraftProblem.PurchaseInFuture), good.copy(purchasedOn = LocalDate(2027, 1, 1)).problems(today))
    }

    @Test
    fun `a draft with no estimate saves but cannot be signed`() {
        val draft = good.copy(estimateAmount = "")
        assertEquals(listOf(DraftProblem.EstimateMissing), draft.problems(today))
        assertTrue(draft.canSave(today))
        assertFalse(draft.canSign(today))
        val record = draft.toRecord("id", owner, now, now, today)
        assertNull(record.estimate)
        assertNull(record.estimatedOn)
        assertFalse(record.canSign)
    }

    @Test
    fun `the record is trimmed, empty fields are null, and nameless custom fields are dropped`() {
        val record = good.copy(
            description = "  ",
            serialNumber = " AHT123 ",
            customFields = listOf(CustomField("Registration", "CA 1"), CustomField(" ", "x"), CustomField("Registration", "CA 2")),
            purchasedOn = LocalDate(2014, 3, 8),
        ).toRecord("id", owner, now, now, today)
        assertNull(record.description)
        assertEquals("AHT123", record.serialNumber)
        assertEquals(listOf(CustomField("Registration", "CA 1"), CustomField("Registration", "CA 2")), record.customFields)
        assertEquals(Money(9_500_000, "ZAR"), record.estimate)
        assertEquals(today, record.estimatedOn, "an estimate with no date is dated today")
        assertNull(record.purchase, "a purchase with only a date has no amount")
        assertEquals(LocalDate(2014, 3, 8), record.purchasedOn)
    }

    @Test
    fun `changing the estimate moves an untouched date to today, and a chosen one stays`() {
        val old = LocalDate(2025, 6, 1)
        val untouched = good.copy(estimatedOn = old).withEstimateAmount("100000", today)
        assertEquals(today, untouched.estimatedOn)

        val chosen = good.withEstimatedOn(old).withEstimateAmount("100000", today)
        assertEquals(old, chosen.estimatedOn)
    }

    @Test
    fun `a saved asset comes back into the form as it was`() {
        val record = good.copy(quantity = "4", purchaseAmount = "210000", purchaseCurrency = "USD")
            .toRecord("id", owner, now, now, today)
        val draft = AssetDraft.from(record, setOf("l1"), decimalSeparator = ',')
        assertEquals("95000,00", draft.estimateAmount)
        assertEquals("4", draft.quantity)
        assertEquals("USD", draft.purchaseCurrency)
        assertEquals(setOf("l1"), draft.labelIds)
        assertEquals(record.copy(updatedAt = now), draft.toRecord("id", owner, now, now, today, ','))
    }
}
