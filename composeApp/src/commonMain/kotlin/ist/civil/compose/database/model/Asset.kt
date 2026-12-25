package ist.civil.compose.database.model

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * One thing in a person's register of what they own (docs/asset-management.md).
 *
 * Every field a person typed is sealed at rest by `EncryptedAssetDao` (D12), numbers and dates
 * included, which is why they are all text here: a column of values in the clear is most of what
 * the register has to protect. The typed form is `ist.civil.compose.assets.AssetRecord`.
 *
 * [id] is made on the device before the insert, because the cipher binds each column to the row,
 * and is also the `d` tag of every attestation of this asset.
 *
 * [categoryId] is how the person files it, and is never signed (D2). It is `SET_NULL` so that a
 * category disappearing by any route leaves its assets in *Uncategorised* rather than nowhere.
 */
@Entity(
    foreignKeys = [
        ForeignKey(
            entity = AssetCategory::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index("ownerPubKey"), Index("categoryId")],
)
data class Asset(
    @PrimaryKey
    val id: String,
    val ownerPubKey: HexKey,

    // What it is.
    val name: String,
    val description: String? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    val serialNumber: String? = null,
    /** JSON array of `{name, value}`, in the order the person gave them. */
    val customFields: String? = null,
    /** A whole number from 1, as text. */
    val quantity: String,

    // What it is worth. Null until estimated; an asset without one cannot be signed.
    /** Minor units of [estimateCurrency], a Long as text. */
    val estimateMinor: String? = null,
    val estimateCurrency: String? = null,
    /** ISO 8601 calendar date. */
    val estimatedOn: String? = null,

    // Where it came from. All optional.
    val purchaseMinor: String? = null,
    val purchaseCurrency: String? = null,
    val purchasedOn: String? = null,
    val purchasedFrom: String? = null,

    // How it is filed. Ids only, not sealed and not signed.
    val categoryId: String? = null,

    val createdAt: Instant = Clock.System.now(),
    val updatedAt: Instant = Clock.System.now(),
)

/**
 * A category in a person's register: a node in a tree they arrange themselves.
 *
 * [parentId] has no `ON DELETE` action, so SQLite refuses to delete a category that still has
 * children at the end of the statement. Deleting one goes through the repository, which moves its
 * children and assets up first (D10). A cascade here would delete a subtree, and with it nothing
 * worse than folders -- but `SET_NULL` on [Asset.categoryId] would then scatter the subtree's
 * assets into *Uncategorised* without a word. NO ACTION rather than RESTRICT so that forgetting a
 * profile can delete every category in one statement.
 */
@Entity(
    foreignKeys = [
        ForeignKey(
            entity = AssetCategory::class,
            parentColumns = ["id"],
            childColumns = ["parentId"],
            onDelete = ForeignKey.NO_ACTION,
        ),
    ],
    indices = [Index("ownerPubKey"), Index("parentId")],
)
data class AssetCategory(
    @PrimaryKey
    val id: String,
    val ownerPubKey: HexKey,
    /** Sealed at rest. */
    val name: String,
    /** Null at the top level. */
    val parentId: String? = null,
    /** Order among its siblings. */
    val position: Int = 0,
    val createdAt: Instant = Clock.System.now(),
    val updatedAt: Instant = Clock.System.now(),
)

/** A label in a person's register. Labels cut across the category tree. */
@Entity(indices = [Index("ownerPubKey")])
data class AssetLabel(
    @PrimaryKey
    val id: String,
    val ownerPubKey: HexKey,
    /** Sealed at rest. */
    val name: String,
    val createdAt: Instant = Clock.System.now(),
)

/** An asset carrying a label. Goes with either side. */
@Entity(
    primaryKeys = ["assetId", "labelId"],
    foreignKeys = [
        ForeignKey(
            entity = Asset::class,
            parentColumns = ["id"],
            childColumns = ["assetId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = AssetLabel::class,
            parentColumns = ["id"],
            childColumns = ["labelId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("labelId")],
)
data class AssetLabelRelation(
    val assetId: String,
    val labelId: String,
)

/**
 * A kind 30450 the person signed about an asset, kept whole and never broadcast
 * (docs/asset-management.md, *Why the signed event must never be broadcast*).
 *
 * This is deliberately not a `NostrEvent` row: every path that reaches a relay starts from one,
 * and it lives in `CivilistProductDatabase` (`civilist-product.db`).
 * [signedEventJson] is sealed at rest; verification re-reads exactly the bytes that were signed.
 */
@Entity(
    foreignKeys = [
        ForeignKey(
            entity = Asset::class,
            parentColumns = ["id"],
            childColumns = ["assetId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("assetId"), Index("ownerPubKey")],
)
data class AssetAttestation(
    @PrimaryKey
    val eventId: HexKey,
    val assetId: String,
    val ownerPubKey: HexKey,
    val signedEventJson: String,
    /** The event's `created_at`. */
    val signedAt: Instant,
)

/**
 * Durable maintenance state for `CivilistProductDatabase` so an interrupted or busy-WAL
 * `forgetOwner` / `wipeData` scrub finishes on the next open or operation.
 */
@Entity
data class ProductMaintenanceState(
    @PrimaryKey
    val id: Int = SINGLETON_ID,
    val pendingWalScrub: Int = 0,
) {
    companion object {
        const val SINGLETON_ID: Int = 1
    }
}
