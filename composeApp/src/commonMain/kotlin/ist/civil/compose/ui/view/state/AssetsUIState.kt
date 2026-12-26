package ist.civil.compose.ui.view.state

import ist.civil.compose.assets.AssetRecord
import ist.civil.compose.assets.AttestationStatus
import ist.civil.compose.assets.CategoryCount
import ist.civil.compose.assets.TreeRow
import ist.civil.compose.database.model.AssetAttestation
import ist.civil.compose.repository.AssetRegister
import ist.civil.compose.repository.LabelEntry

/** Which part of the register the list shows. */
sealed interface CategoryFilter {
    data object All : CategoryFilter
    data object Uncategorised : CategoryFilter
    data class In(val categoryId: String) : CategoryFilter
}

/** One asset in a list: what it is, how it is filed, and where its signature stands. */
data class AssetRow(
    val asset: AssetRecord,
    val labels: List<LabelEntry>,
    val status: AttestationStatus,
)

/** A category in the tree on the assets screen, with its counts (docs/asset-management.md, D15). */
data class CategoryRow(
    val row: TreeRow,
    val count: CategoryCount,
)

/** A person's register (docs/asset-management.md, Phase 4). */
sealed interface AssetsUIState {
    data object Loading : AssetsUIState

    data class Error(val message: String) : AssetsUIState

    data class Loaded(
        val register: AssetRegister,
        val categories: List<CategoryRow>,
        val uncategorised: CategoryCount,
        val assets: List<AssetRow>,
        val labels: List<LabelEntry>,
        val labelCounts: Map<String, Int>,
        val filter: CategoryFilter,
        val selectedLabels: Set<String>,
    ) : AssetsUIState {
        /** Nothing recorded at all, as opposed to nothing in the chosen part. */
        val isEmpty: Boolean get() = register.assets.isEmpty() && register.categories.isEmpty()
    }
}

/** One asset's page. */
sealed interface AssetUIState {
    data object Loading : AssetUIState

    /** The asset is not in this profile's register: deleted, or another profile's. */
    data object Missing : AssetUIState

    data class Loaded(
        val asset: AssetRecord,
        val path: List<String>,
        val labels: List<LabelEntry>,
        val status: AttestationStatus,
        /** Newest first. */
        val history: List<AssetAttestation>,
        /** Every category, for moving the asset. */
        val categories: List<TreeRow> = emptyList(),
        val signing: Boolean = false,
    ) : AssetUIState
}
