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
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.ui.view.state.AssetUIState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One asset's page (docs/asset-management.md, Phase 4): its fields, its signature, its history. */
class AssetViewModel(
    private val assetId: String,
    private val assetRepository: AssetRepository,
    private val attestor: AssetAttestor,
    initialUIState: AssetUIState = AssetUIState.Loading,
) : ViewModel() {
    var uiState: AssetUIState by mutableStateOf(initialUIState)
        private set

    private var watching: Job? = null

    fun initiate() {
        watching?.cancel()
        watching = viewModelScope.launch(Dispatchers.IO) {
            assetRepository.observeRegister().collect { register ->
                val asset = register.asset(assetId)
                uiState = if (asset == null) {
                    AssetUIState.Missing
                } else {
                    val history = register.attestationsByAsset[assetId].orEmpty().sortedByDescending { it.signedAt }
                    AssetUIState.Loaded(
                        asset = asset,
                        path = asset.categoryId?.let { register.tree.pathOf(it) }.orEmpty(),
                        labels = register.labelsOf(assetId),
                        status = AssetAttestor.status(asset, history),
                        history = history,
                        categories = register.tree.rows(),
                        signing = (uiState as? AssetUIState.Loaded)?.signing ?: false,
                    )
                }
            }
        }
    }

    /** Signs the asset as it is now. [onDone] gets null on success, or why it could not. */
    fun sign(onDone: (String?) -> Unit) {
        val loaded = uiState as? AssetUIState.Loaded ?: return
        if (loaded.signing) return
        uiState = loaded.copy(signing = true)
        viewModelScope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching { attestor.sign(loaded.asset) }.exceptionOrNull()
            }
            (uiState as? AssetUIState.Loaded)?.let { uiState = it.copy(signing = false) }
            onDone(failure?.message)
        }
    }

    fun moveTo(categoryId: String?, onDone: () -> Unit = {}) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { assetRepository.moveAsset(assetId, categoryId) }
            onDone()
        }
    }

    fun delete(onDone: () -> Unit) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { assetRepository.deleteAsset(assetId) }
            onDone()
        }
    }

    companion object {
        fun factory(
            assetId: String,
            assetRepository: AssetRepository,
            attestor: AssetAttestor,
            initialUIState: AssetUIState = AssetUIState.Loading,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { AssetViewModel(assetId, assetRepository, attestor, initialUIState) }
        }
    }
}
