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
import ist.civil.compose.assets.AssetDraft
import ist.civil.compose.assets.AssetLocale
import ist.civil.compose.assets.TreeRow
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.repository.LabelEntry
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate

/** The asset edit form (docs/asset-management.md, Phase 4). */
sealed interface EditAssetUIState {
    data object Loading : EditAssetUIState

    /** The asset to edit is not in this profile's register. */
    data object Missing : EditAssetUIState

    data class Editing(
        val isNew: Boolean,
        val draft: AssetDraft,
        val categories: List<TreeRow>,
        val labels: List<LabelEntry>,
        val today: LocalDate,
        val decimalSeparator: Char,
        val saving: Boolean = false,
        /** Whether the active profile signs through another app (D5). */
        val remoteSigner: Boolean = false,
    ) : EditAssetUIState {
        val problems get() = draft.problems(today, decimalSeparator)
        val canSave get() = !saving && draft.canSave(today, decimalSeparator)
        val canSign get() = !saving && draft.canSign(today, decimalSeparator)
    }
}

/** What saving did. */
sealed interface SaveOutcome {
    /** Saved, and signed if it was asked to be. */
    data class Saved(val assetId: String, val signed: Boolean) : SaveOutcome

    /** Saved, but the signer did not sign: [reason] says why. The asset is not lost. */
    data class SavedNotSigned(val assetId: String, val reason: String) : SaveOutcome

    data class Failed(val reason: String) : SaveOutcome
}

class EditAssetViewModel(
    private val assetId: String?,
    private val assetRepository: AssetRepository,
    private val attestor: AssetAttestor,
    private val decimalSeparator: Char,
    private val isRemoteSigner: () -> Boolean = { false },
    private val clock: Clock = Clock.System,
    initialUIState: EditAssetUIState = EditAssetUIState.Loading,
) : ViewModel() {
    var uiState: EditAssetUIState by mutableStateOf(initialUIState)
        private set

    private var createdAt = clock.now()

    fun initiate(initialCategoryId: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val register = assetRepository.register()
            val today = AssetLocale.today(clock)
            val existing = assetId?.let { register.asset(it) }
            if (assetId != null && existing == null) {
                uiState = EditAssetUIState.Missing
                return@launch
            }
            existing?.let { createdAt = it.createdAt }
            val lastCurrency = register.assets.maxByOrNull { it.updatedAt }?.estimate?.currency ?: "ZAR"
            val draft = existing?.let { AssetDraft.from(it, register.labelIdsByAsset[it.id].orEmpty(), decimalSeparator) }
                ?: AssetDraft(
                    estimateCurrency = lastCurrency,
                    purchaseCurrency = lastCurrency,
                    categoryId = initialCategoryId?.takeIf { register.tree.node(it) != null },
                )
            uiState = EditAssetUIState.Editing(
                isNew = existing == null,
                draft = draft,
                categories = register.tree.rows(),
                labels = register.labels,
                today = today,
                decimalSeparator = decimalSeparator,
                remoteSigner = isRemoteSigner(),
            )
        }
    }

    fun update(change: (AssetDraft, LocalDate) -> AssetDraft) {
        val editing = uiState as? EditAssetUIState.Editing ?: return
        if (editing.saving) return
        uiState = editing.copy(draft = change(editing.draft, editing.today))
    }

    /** A label made from inside the form, put straight on the asset. */
    fun createLabel(name: String) {
        if (name.isBlank()) return
        val current = uiState as? EditAssetUIState.Editing ?: return
        if (current.saving) return
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) { assetRepository.createLabel(name) }
            val labels = withContext(Dispatchers.IO) { assetRepository.register().labels }
            val editing = uiState as? EditAssetUIState.Editing ?: return@launch
            uiState = if (editing.saving) {
                editing.copy(labels = labels)
            } else {
                editing.copy(labels = labels, draft = editing.draft.copy(labelIds = editing.draft.labelIds + id))
            }
        }
    }

    fun save(sign: Boolean, onDone: (SaveOutcome) -> Unit) {
        val editing = uiState as? EditAssetUIState.Editing ?: return
        if (if (sign) !editing.canSign else !editing.canSave) return
        uiState = editing.copy(saving = true)
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val owner = assetRepository.ownerPubKey ?: return@withContext SaveOutcome.Failed("No profile is open")
                val id = assetId ?: assetRepository.newId()
                val record = editing.draft.toRecord(id, owner, createdAt, clock.now(), editing.today, editing.decimalSeparator)
                try {
                    assetRepository.saveAsset(record, editing.draft.labelIds)
                } catch (e: Exception) {
                    return@withContext SaveOutcome.Failed(e.message ?: "The asset could not be saved")
                }
                if (!sign) return@withContext SaveOutcome.Saved(id, signed = false)
                runCatching { attestor.sign(record) }.fold(
                    onSuccess = { SaveOutcome.Saved(id, signed = true) },
                    onFailure = { SaveOutcome.SavedNotSigned(id, it.message ?: "The signer did not sign") },
                )
            }
            (uiState as? EditAssetUIState.Editing)?.let { uiState = it.copy(saving = false) }
            onDone(outcome)
        }
    }

    companion object {
        fun factory(
            assetId: String?,
            assetRepository: AssetRepository,
            attestor: AssetAttestor,
            decimalSeparator: Char,
            isRemoteSigner: () -> Boolean = { false },
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { EditAssetViewModel(assetId, assetRepository, attestor, decimalSeparator, isRemoteSigner) }
        }
    }
}
