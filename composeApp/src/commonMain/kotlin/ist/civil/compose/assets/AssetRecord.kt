package ist.civil.compose.assets

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.model.Asset
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** A name and a value the person added to an asset: a registration, a title deed reference. */
@Serializable
data class CustomField(val name: String, val value: String)

/**
 * An asset as the app works with it: the typed form of [Asset], whose columns are all text so
 * they can be sealed at rest (docs/asset-management.md, D12).
 *
 * Optional text is null when empty, never `""`, so that the canonical content of D3 has one
 * encoding per asset.
 */
data class AssetRecord(
    val id: String,
    val ownerPubKey: HexKey,
    val name: String,
    val description: String? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    val serialNumber: String? = null,
    val customFields: List<CustomField> = emptyList(),
    val quantity: Int = 1,
    val estimate: Money? = null,
    val estimatedOn: LocalDate? = null,
    val purchase: Money? = null,
    val purchasedOn: LocalDate? = null,
    val purchasedFrom: String? = null,
    val categoryId: String? = null,
    val createdAt: Instant,
    val updatedAt: Instant,
) {
    init {
        require(name.isNotBlank()) { "an asset has a name" }
        require(quantity >= 1) { "an asset's quantity is at least 1" }
    }

    /** An asset can be signed once it says what it is worth (D14). */
    val canSign: Boolean get() = estimate != null && estimatedOn != null

    fun toEntity(): Asset = Asset(
        id = id,
        ownerPubKey = ownerPubKey,
        name = name,
        description = description,
        manufacturer = manufacturer,
        model = model,
        serialNumber = serialNumber,
        customFields = customFields.takeIf { it.isNotEmpty() }?.let { json.encodeToString(fieldsSerializer, it) },
        quantity = quantity.toString(),
        estimateMinor = estimate?.amountMinor?.toString(),
        estimateCurrency = estimate?.currency,
        estimatedOn = estimatedOn?.toString(),
        purchaseMinor = purchase?.amountMinor?.toString(),
        purchaseCurrency = purchase?.currency,
        purchasedOn = purchasedOn?.toString(),
        purchasedFrom = purchasedFrom,
        categoryId = categoryId,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        private val fieldsSerializer = ListSerializer(CustomField.serializer())

        private fun money(minor: String?, currency: String?): Money? {
            if (minor == null || currency == null) return null
            val amount = minor.toLongOrNull() ?: return null
            return runCatching { Money(amount, currency) }.getOrNull()
        }

        fun fromEntity(asset: Asset): AssetRecord = AssetRecord(
            id = asset.id,
            ownerPubKey = asset.ownerPubKey,
            name = asset.name,
            description = asset.description?.ifBlank { null },
            manufacturer = asset.manufacturer?.ifBlank { null },
            model = asset.model?.ifBlank { null },
            serialNumber = asset.serialNumber?.ifBlank { null },
            customFields = asset.customFields?.let { runCatching { json.decodeFromString(fieldsSerializer, it) }.getOrNull() }.orEmpty(),
            quantity = asset.quantity.toIntOrNull()?.coerceAtLeast(1) ?: 1,
            estimate = money(asset.estimateMinor, asset.estimateCurrency),
            estimatedOn = asset.estimatedOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            purchase = money(asset.purchaseMinor, asset.purchaseCurrency),
            purchasedOn = asset.purchasedOn?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
            purchasedFrom = asset.purchasedFrom?.ifBlank { null },
            categoryId = asset.categoryId,
            createdAt = asset.createdAt,
            updatedAt = asset.updatedAt,
        )
    }
}
