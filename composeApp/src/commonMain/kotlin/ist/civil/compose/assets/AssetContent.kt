package ist.civil.compose.assets

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The canonical content of an asset attestation (docs/asset-management.md, D2 and D3).
 *
 * The bytes have to be the same for the same asset on any device, on any day, because comparing
 * them is how **Signed** is told from **Changed since signed**. So: keys in the order the classes
 * below declare them, no whitespace, an empty optional field left out rather than written as
 * `null` or `""`, amounts as [Money.canonical] strings, dates as ISO 8601 calendar dates, custom
 * fields in the person's order, and UTF-8 unescaped. `AssetContentTest` pins the bytes; changing
 * anything here makes every existing signature read as changed, and needs `v` to move.
 *
 * What is not here is as deliberate: the category and labels are how the person files an asset,
 * not a claim about it, and are never signed.
 */
object AssetContent {
    const val VERSION = 1

    @Serializable
    internal data class Field(val name: String, val value: String)

    @Serializable
    internal data class Estimate(val amount: String, val currency: String, val on: String)

    @Serializable
    internal data class Purchase(
        val amount: String? = null,
        val currency: String? = null,
        val on: String? = null,
        val from: String? = null,
    )

    @Serializable
    internal data class Body(
        val v: Int,
        val name: String,
        val description: String? = null,
        val manufacturer: String? = null,
        val model: String? = null,
        val serialNumber: String? = null,
        val fields: List<Field>? = null,
        val quantity: Int,
        val estimate: Estimate,
        val purchase: Purchase? = null,
    )

    private val json = Json {
        explicitNulls = false
        encodeDefaults = true
        prettyPrint = false
        ignoreUnknownKeys = false
    }

    private fun String?.orNull(): String? = this?.trim()?.ifEmpty { null }

    /**
     * The content of [asset]'s attestation. Throws for an asset with no estimate, which cannot be
     * signed (D14).
     */
    fun of(asset: AssetRecord): String {
        val estimate = asset.estimate ?: throw IllegalArgumentException("an asset with no estimate cannot be signed")
        val estimatedOn = asset.estimatedOn ?: throw IllegalArgumentException("an estimate is dated")
        val purchase = Purchase(
            amount = asset.purchase?.canonical(),
            currency = asset.purchase?.currency,
            on = asset.purchasedOn?.toString(),
            from = asset.purchasedFrom.orNull(),
        ).takeIf { it.amount != null || it.on != null || it.from != null }
        val body = Body(
            v = VERSION,
            name = asset.name.trim(),
            description = asset.description.orNull(),
            manufacturer = asset.manufacturer.orNull(),
            model = asset.model.orNull(),
            serialNumber = asset.serialNumber.orNull(),
            fields = asset.customFields.map { Field(it.name, it.value) }.takeIf { it.isNotEmpty() },
            quantity = asset.quantity,
            estimate = Estimate(estimate.canonical(), estimate.currency, estimatedOn.toString()),
            purchase = purchase,
        )
        return json.encodeToString(Body.serializer(), body)
    }

    /** What a signed content says, for showing an attestation; null if it is not one of ours. */
    internal fun read(content: String): Body? = runCatching { json.decodeFromString(Body.serializer(), content) }.getOrNull()

    /** The estimate a signed content states, for the asset's history. */
    fun estimateOf(content: String): Money? {
        val estimate = read(content)?.estimate ?: return null
        return Money.fromCanonical(estimate.amount, estimate.currency)
    }
}
