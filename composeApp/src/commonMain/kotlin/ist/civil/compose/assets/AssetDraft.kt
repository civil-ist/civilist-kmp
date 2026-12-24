package ist.civil.compose.assets

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlin.time.Instant
import kotlinx.datetime.LocalDate

/** What is wrong with a draft, in the order the form shows them. */
enum class DraftProblem {
    /** Every asset has a name. */
    NameMissing,

    /** A quantity is a whole number from 1. */
    QuantityInvalid,

    /** An estimate was typed that is not an amount of its currency. */
    EstimateInvalid,

    /** An estimate's date is after today. */
    EstimateInFuture,

    /** A purchase price was typed that is not an amount of its currency. */
    PurchaseInvalid,

    /** A purchase date is after today. */
    PurchaseInFuture,

    /** Nothing says what the asset is worth, so it can be saved but not signed (D14). */
    EstimateMissing,
}

/**
 * The asset edit form's state, as a person typed it, and the checks it has to pass
 * (docs/asset-management.md, Phase 2).
 *
 * Amounts stay text until they are checked, because what a person types in the middle of typing
 * is rarely an amount. [estimatedOnSetByHand] records whether the estimate's date was chosen, so
 * that changing the estimate moves an untouched date to today (Phase 4): an estimate typed in 2028
 * that still says 2026 would make the signature lie.
 */
data class AssetDraft(
    val name: String = "",
    val description: String = "",
    val manufacturer: String = "",
    val model: String = "",
    val serialNumber: String = "",
    val customFields: List<CustomField> = emptyList(),
    val quantity: String = "1",
    val estimateAmount: String = "",
    val estimateCurrency: String = "ZAR",
    val estimatedOn: LocalDate? = null,
    val estimatedOnSetByHand: Boolean = false,
    val purchaseAmount: String = "",
    val purchaseCurrency: String = "ZAR",
    val purchasedOn: LocalDate? = null,
    val purchasedFrom: String = "",
    val categoryId: String? = null,
    val labelIds: Set<String> = emptySet(),
) {
    private fun quantityValue(): Int? = quantity.trim().toIntOrNull()?.takeIf { it >= 1 }

    private fun estimateValue(decimalSeparator: Char): Money? =
        estimateAmount.takeIf { it.isNotBlank() }?.let { Money.parse(it, estimateCurrency, decimalSeparator) }

    private fun purchaseValue(decimalSeparator: Char): Money? =
        purchaseAmount.takeIf { it.isNotBlank() }?.let { Money.parse(it, purchaseCurrency, decimalSeparator) }

    /** Everything wrong with this draft. Empty means it can be signed. */
    fun problems(today: LocalDate, decimalSeparator: Char = '.'): List<DraftProblem> = buildList {
        if (name.isBlank()) add(DraftProblem.NameMissing)
        if (quantityValue() == null) add(DraftProblem.QuantityInvalid)
        if (estimateAmount.isNotBlank() && estimateValue(decimalSeparator) == null) add(DraftProblem.EstimateInvalid)
        if (estimatedOn != null && estimatedOn > today) add(DraftProblem.EstimateInFuture)
        if (purchaseAmount.isNotBlank() && purchaseValue(decimalSeparator) == null) add(DraftProblem.PurchaseInvalid)
        if (purchasedOn != null && purchasedOn > today) add(DraftProblem.PurchaseInFuture)
        if (estimateAmount.isBlank()) add(DraftProblem.EstimateMissing)
    }

    /** A draft can be saved with no estimate; nothing else may be wrong with it. */
    fun canSave(today: LocalDate, decimalSeparator: Char = '.'): Boolean =
        problems(today, decimalSeparator).all { it == DraftProblem.EstimateMissing }

    fun canSign(today: LocalDate, decimalSeparator: Char = '.'): Boolean = problems(today, decimalSeparator).isEmpty()

    /** The estimate was changed: an untouched date follows it to today. */
    fun withEstimateAmount(amount: String, today: LocalDate): AssetDraft =
        copy(estimateAmount = amount, estimatedOn = if (estimatedOnSetByHand) estimatedOn else today)

    fun withEstimateCurrency(currency: String, today: LocalDate): AssetDraft =
        copy(estimateCurrency = currency, estimatedOn = if (estimatedOnSetByHand) estimatedOn else today)

    fun withEstimatedOn(date: LocalDate?): AssetDraft = copy(estimatedOn = date, estimatedOnSetByHand = date != null)

    /**
     * The record this draft saves as. Throws if [canSave] is false. Custom fields with an empty
     * name are dropped; two with the same name are kept, because two registrations is a real case.
     */
    fun toRecord(
        id: String,
        ownerPubKey: HexKey,
        createdAt: Instant,
        now: Instant,
        today: LocalDate,
        decimalSeparator: Char = '.',
    ): AssetRecord {
        check(canSave(today, decimalSeparator)) { "this draft cannot be saved: ${problems(today, decimalSeparator)}" }
        val estimate = estimateValue(decimalSeparator)
        return AssetRecord(
            id = id,
            ownerPubKey = ownerPubKey,
            name = name.trim(),
            description = description.trim().ifEmpty { null },
            manufacturer = manufacturer.trim().ifEmpty { null },
            model = model.trim().ifEmpty { null },
            serialNumber = serialNumber.trim().ifEmpty { null },
            customFields = customFields
                .map { CustomField(it.name.trim(), it.value.trim()) }
                .filter { it.name.isNotEmpty() },
            quantity = quantityValue()!!,
            estimate = estimate,
            estimatedOn = if (estimate != null) estimatedOn ?: today else null,
            purchase = purchaseValue(decimalSeparator),
            purchasedOn = purchasedOn,
            purchasedFrom = purchasedFrom.trim().ifEmpty { null },
            categoryId = categoryId,
            createdAt = createdAt,
            updatedAt = now,
        )
    }

    companion object {
        /** The form filled in from a saved asset, for editing it. */
        fun from(record: AssetRecord, labelIds: Set<String>, decimalSeparator: Char = '.'): AssetDraft = AssetDraft(
            name = record.name,
            description = record.description.orEmpty(),
            manufacturer = record.manufacturer.orEmpty(),
            model = record.model.orEmpty(),
            serialNumber = record.serialNumber.orEmpty(),
            customFields = record.customFields,
            quantity = record.quantity.toString(),
            estimateAmount = record.estimate?.canonical()?.replace('.', decimalSeparator).orEmpty(),
            estimateCurrency = record.estimate?.currency ?: "ZAR",
            estimatedOn = record.estimatedOn,
            // A saved date was chosen, by hand or by the save before; editing the estimate moves it.
            estimatedOnSetByHand = false,
            purchaseAmount = record.purchase?.canonical()?.replace('.', decimalSeparator).orEmpty(),
            purchaseCurrency = record.purchase?.currency ?: record.estimate?.currency ?: "ZAR",
            purchasedOn = record.purchasedOn,
            purchasedFrom = record.purchasedFrom.orEmpty(),
            categoryId = record.categoryId,
            labelIds = labelIds,
        )
    }
}
