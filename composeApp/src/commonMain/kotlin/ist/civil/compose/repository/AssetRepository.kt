package ist.civil.compose.repository

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.assets.AssetPlacement
import ist.civil.compose.assets.AssetRecord
import ist.civil.compose.assets.CategoryNode
import ist.civil.compose.assets.CategoryTree
import ist.civil.compose.assets.DeletePlan
import ist.civil.compose.database.model.AssetAttestation
import kotlinx.coroutines.flow.Flow

/** A label in a person's register. */
data class LabelEntry(val id: String, val name: String)

/**
 * Everything in one person's register at one moment (docs/asset-management.md), opened and typed.
 * The screens read this and nothing else.
 */
data class AssetRegister(
    val ownerPubKey: HexKey?,
    val assets: List<AssetRecord> = emptyList(),
    val categories: List<CategoryNode> = emptyList(),
    val labels: List<LabelEntry> = emptyList(),
    val labelIdsByAsset: Map<String, Set<String>> = emptyMap(),
    /** Newest first. */
    val attestationsByAsset: Map<String, List<AssetAttestation>> = emptyMap(),
) {
    val tree: CategoryTree by lazy {
        CategoryTree(categories, assets.map { AssetPlacement(it.id, it.categoryId, it.quantity) })
    }

    fun asset(id: String): AssetRecord? = assets.firstOrNull { it.id == id }

    fun labelsOf(assetId: String): List<LabelEntry> {
        val ids = labelIdsByAsset[assetId].orEmpty()
        return labels.filter { it.id in ids }.sortedBy { it.name.lowercase() }
    }

    /** How many assets carry each label. */
    fun labelCounts(): Map<String, Int> =
        labelIdsByAsset.values.flatten().groupingBy { it }.eachCount()
}

/**
 * A person's register of assets, always the active profile's (docs/asset-management.md, Phase 2).
 *
 * Every write takes the owner from the active identity, never from an argument a screen passes,
 * so no screen can write into another profile's register.
 */
interface AssetRepository {
    /** The active profile's key, or null when none is open. */
    val ownerPubKey: HexKey?

    fun observeRegister(): Flow<AssetRegister>

    suspend fun register(): AssetRegister

    /** A fresh row id: 32 random bytes, hex, made before the insert so the cipher can bind it (D12). */
    fun newId(): String

    /** Saves an asset and sets its labels to exactly [labelIds], in one transaction. */
    suspend fun saveAsset(record: AssetRecord, labelIds: Set<String>)

    suspend fun deleteAsset(assetId: String): Boolean

    /** Files an asset in [categoryId], or *Uncategorised* for null. Not signed (D2). */
    suspend fun moveAsset(assetId: String, categoryId: String?): Boolean

    /** Adds a category at the end of [parentId]'s children, and returns its id. */
    suspend fun createCategory(name: String, parentId: String?): String

    suspend fun renameCategory(categoryId: String, name: String): Boolean

    /** Moves a category under [newParent] (null is the top level). False if that would make a loop. */
    suspend fun moveCategory(categoryId: String, newParent: String?): Boolean

    /** Deletes a category, moving its sub-categories and assets up first (D10). Null if unknown. */
    suspend fun deleteCategory(categoryId: String): DeletePlan?

    suspend fun createLabel(name: String): String

    suspend fun renameLabel(labelId: String, name: String): Boolean

    /** Deletes a label, and takes it off every asset. The assets stay. */
    suspend fun deleteLabel(labelId: String): Boolean

    suspend fun setLabels(assetId: String, labelIds: Set<String>)
}
