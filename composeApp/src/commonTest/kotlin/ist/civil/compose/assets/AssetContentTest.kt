package ist.civil.compose.assets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import kotlinx.datetime.LocalDate

/**
 * docs/asset-management.md, D3: the canonical content's bytes, pinned. If this test has to change,
 * every signature already on a device reads as changed, and `v` has to move with it.
 */
class AssetContentTest {
    private val at = Instant.fromEpochSeconds(1_797_811_200)

    private val corolla = AssetRecord(
        id = "a".repeat(64),
        ownerPubKey = "b".repeat(64),
        name = "2014 Toyota Corolla",
        description = "Silver, 1.6",
        manufacturer = "Toyota",
        model = "Corolla 1.6 Prestige",
        serialNumber = "AHTBB3JE500012345",
        customFields = listOf(CustomField("Registration", "CA 123-456")),
        quantity = 1,
        estimate = Money(9_500_000, "ZAR"),
        estimatedOn = LocalDate(2026, 12, 21),
        purchase = Money(21_000_000, "ZAR"),
        purchasedOn = LocalDate(2014, 3, 8),
        purchasedFrom = "a dealer in Bellville",
        categoryId = "vehicles",
        createdAt = at,
        updatedAt = at,
    )

    @Test
    fun `the example in the plan, byte for byte`() {
        assertEquals(
            """{"v":1,"name":"2014 Toyota Corolla","description":"Silver, 1.6","manufacturer":"Toyota",""" +
                """"model":"Corolla 1.6 Prestige","serialNumber":"AHTBB3JE500012345",""" +
                """"fields":[{"name":"Registration","value":"CA 123-456"}],"quantity":1,""" +
                """"estimate":{"amount":"95000.00","currency":"ZAR","on":"2026-12-21"},""" +
                """"purchase":{"amount":"210000.00","currency":"ZAR","on":"2014-03-08","from":"a dealer in Bellville"}}""",
            AssetContent.of(corolla),
        )
    }

    @Test
    fun `empty fields are left out, and a purchase with only a date keeps only the date`() {
        val bare = corolla.copy(
            description = null, manufacturer = null, model = null, serialNumber = null, customFields = emptyList(),
            purchase = null, purchasedFrom = null, name = "Ōkuma table", quantity = 4,
        )
        assertEquals(
            """{"v":1,"name":"Ōkuma table","quantity":4,"estimate":{"amount":"95000.00","currency":"ZAR","on":"2026-12-21"},""" +
                """"purchase":{"on":"2014-03-08"}}""",
            AssetContent.of(bare),
        )
        assertEquals(
            """{"v":1,"name":"Ōkuma table","quantity":4,"estimate":{"amount":"95000.00","currency":"ZAR","on":"2026-12-21"}}""",
            AssetContent.of(bare.copy(purchasedOn = null)),
        )
    }

    @Test
    fun `filing is not signed`() {
        assertEquals(AssetContent.of(corolla), AssetContent.of(corolla.copy(categoryId = null)))
    }

    @Test
    fun `an asset with no estimate has no content`() {
        assertFailsWith<IllegalArgumentException> { AssetContent.of(corolla.copy(estimate = null, estimatedOn = null)) }
    }

    @Test
    fun `the estimate reads back out of a signed content`() {
        assertEquals(Money(9_500_000, "ZAR"), AssetContent.estimateOf(AssetContent.of(corolla)))
    }
}
