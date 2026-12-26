package ist.civil.compose.ui.view.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.assets.CategoryCount
import ist.civil.compose.assets.CategoryTree
import ist.civil.compose.assets.DeletePlan
import ist.civil.compose.assets.TreeRow
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.ui.view.state.CategoryRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A person's categories, to arrange (docs/asset-management.md, Phase 5). */
sealed interface CategoriesUIState {
    data object Loading : CategoriesUIState

    data class Error(val message: String) : CategoriesUIState

    data class Loaded(
        val tree: CategoryTree,
        val rows: List<CategoryRow>,
    ) : CategoriesUIState {
        /** Where [categoryId] may be moved: anywhere but itself and below it. */
        fun moveTargets(categoryId: String): List<TreeRow> = tree.moveTargets(categoryId)

        fun deletePlan(categoryId: String): DeletePlan? = tree.deletePlan(categoryId)

        /** The name of where a deletion moves things, or null for the top level / Uncategorised. */
        fun nameOf(categoryId: String?): String? = categoryId?.let { tree.node(it)?.name }
    }
}

class CategoriesViewModel(
    private val assetRepository: AssetRepository,
    initialUIState: CategoriesUIState = CategoriesUIState.Loading,
) : ViewModel() {
    var uiState: CategoriesUIState by mutableStateOf(initialUIState)
        private set

    private var watching: Job? = null

    fun initiate() {
        watching?.cancel()
        uiState = CategoriesUIState.Loading
        watching = viewModelScope.launch(Dispatchers.IO) {
            assetRepository.observeRegister()
                .catch { uiState = CategoriesUIState.Error(it.message ?: "The categories could not be read") }
                .collect { register ->
                    val tree = register.tree
                    val counts = tree.counts()
                    uiState = CategoriesUIState.Loaded(
                        tree = tree,
                        rows = tree.rows().map { CategoryRow(it, counts[it.node.id] ?: CategoryCount(0, 0, 0)) },
                    )
                }
        }
    }

    fun reload() = initiate()

    private fun act(block: suspend () -> Unit, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { block() }
            onDone()
        }
    }

    fun create(name: String, parentId: String?, onDone: () -> Unit = {}) =
        act({ assetRepository.createCategory(name, parentId) }, onDone)

    fun rename(categoryId: String, name: String, onDone: () -> Unit = {}) =
        act({ assetRepository.renameCategory(categoryId, name) }, onDone)

    /** [onDone] is told whether it moved: a move into its own subtree never does. */
    fun move(categoryId: String, newParent: String?, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val moved = withContext(Dispatchers.IO) { assetRepository.moveCategory(categoryId, newParent) }
            onDone(moved)
        }
    }

    fun delete(categoryId: String, onDone: () -> Unit = {}) =
        act({ assetRepository.deleteCategory(categoryId) }, onDone)

    companion object {
        fun factory(
            assetRepository: AssetRepository,
            initialUIState: CategoriesUIState = CategoriesUIState.Loading,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { CategoriesViewModel(assetRepository, initialUIState) }
        }
    }
}
