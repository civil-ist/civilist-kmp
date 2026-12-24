package ist.civil.compose.ui.view.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.assets.AssetAttestor
import ist.civil.compose.assets.CategoryCount
import ist.civil.compose.repository.AssetRegister
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.ui.view.state.AssetRow
import ist.civil.compose.ui.view.state.AssetsUIState
import ist.civil.compose.ui.view.state.CategoryFilter
import ist.civil.compose.ui.view.state.CategoryRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * A person's register, watched for as long as the screen lives (docs/asset-management.md,
 * Phase 4), with the category and labels the list is narrowed to.
 */
class AssetsViewModel(
    private val assetRepository: AssetRepository,
    initialUIState: AssetsUIState = AssetsUIState.Loading,
) : ViewModel() {
    var uiState: AssetsUIState by mutableStateOf(initialUIState)
        private set

    private var register: AssetRegister? = null
    private var filter: CategoryFilter = CategoryFilter.All
    private var selectedLabels: Set<String> = emptySet()
    private var watching: Job? = null

    fun initiate() {
        watching?.cancel()
        uiState = AssetsUIState.Loading
        watching = viewModelScope.launch(Dispatchers.IO) {
            assetRepository.observeRegister()
                .catch { uiState = AssetsUIState.Error(it.message ?: "The register could not be read") }
                .collect { next ->
                    register = next
                    publish()
                }
        }
    }

    /** Looks again after an error. */
    fun reload() = initiate()

    fun selectCategory(next: CategoryFilter) {
        filter = next
        publish()
    }

    fun toggleLabel(labelId: String) {
        selectedLabels = if (labelId in selectedLabels) selectedLabels - labelId else selectedLabels + labelId
        publish()
    }

    fun clearLabels() {
        selectedLabels = emptySet()
        publish()
    }

    private fun publish() {
        val register = register ?: return
        val tree = register.tree
        val counts = tree.counts()

        // A category or label that has gone since it was chosen stops narrowing the list.
        val current = filter
        if (current is CategoryFilter.In && tree.node(current.categoryId) == null) filter = CategoryFilter.All
        selectedLabels = selectedLabels.filterTo(HashSet()) { id -> register.labels.any { it.id == id } }

        val inCategory: Set<String>? = when (val f = filter) {
            CategoryFilter.All -> null
            CategoryFilter.Uncategorised -> tree.assetsUnder(null)
            is CategoryFilter.In -> tree.assetsUnder(f.categoryId)
        }
        val rows = register.assets
            .filter { inCategory == null || it.id in inCategory }
            .filter { asset -> register.labelIdsByAsset[asset.id].orEmpty().containsAll(selectedLabels) }
            .map { asset ->
                AssetRow(
                    asset = asset,
                    labels = register.labelsOf(asset.id),
                    status = AssetAttestor.status(asset, register.attestationsByAsset[asset.id].orEmpty()),
                )
            }

        uiState = AssetsUIState.Loaded(
            register = register,
            categories = tree.rows().map { CategoryRow(it, counts[it.node.id] ?: CategoryCount(0, 0, 0)) },
            uncategorised = counts[null] ?: CategoryCount(0, 0, 0),
            assets = rows,
            labels = register.labels,
            labelCounts = register.labelCounts(),
            filter = filter,
            selectedLabels = selectedLabels,
        )
    }

    companion object {
        fun factory(
            assetRepository: AssetRepository,
            initialUIState: AssetsUIState = AssetsUIState.Loading,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { AssetsViewModel(assetRepository, initialUIState) }
        }
    }
}
