package ist.civil.compose.ui.view.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.repository.LabelEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A label and how many assets carry it. */
data class LabelRow(val label: LabelEntry, val count: Int)

/** A person's labels (docs/asset-management.md, Phase 6). */
sealed interface LabelsUIState {
    data object Loading : LabelsUIState

    data class Error(val message: String) : LabelsUIState

    data class Loaded(val rows: List<LabelRow>) : LabelsUIState
}

class LabelsViewModel(
    private val assetRepository: AssetRepository,
    initialUIState: LabelsUIState = LabelsUIState.Loading,
) : ViewModel() {
    var uiState: LabelsUIState by mutableStateOf(initialUIState)
        private set

    private var watching: Job? = null

    fun initiate() {
        watching?.cancel()
        uiState = LabelsUIState.Loading
        watching = viewModelScope.launch(Dispatchers.IO) {
            assetRepository.observeRegister()
                .catch { uiState = LabelsUIState.Error(it.message ?: "The labels could not be read") }
                .collect { register ->
                    val counts = register.labelCounts()
                    uiState = LabelsUIState.Loaded(register.labels.map { LabelRow(it, counts[it.id] ?: 0) })
                }
        }
    }

    fun reload() = initiate()

    private fun act(block: suspend () -> Unit) {
        viewModelScope.launch { withContext(Dispatchers.IO) { block() } }
    }

    fun create(name: String) = act { assetRepository.createLabel(name) }

    fun rename(labelId: String, name: String) = act { assetRepository.renameLabel(labelId, name) }

    /** Takes the label off every asset; the assets stay. */
    fun delete(labelId: String) = act { assetRepository.deleteLabel(labelId) }

    companion object {
        fun factory(
            assetRepository: AssetRepository,
            initialUIState: LabelsUIState = LabelsUIState.Loading,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { LabelsViewModel(assetRepository, initialUIState) }
        }
    }
}
