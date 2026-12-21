package ist.civil.compose.ui.view.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import co.touchlab.kermit.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch

class SearchViewModel(
    initialSearchUIState: ist.civil.compose.ui.view.state.SearchUIState,
    val nostrRepository: ist.civil.compose.repository.NostrRepository,
    val searchRepository: ist.civil.compose.repository.SearchRepository,
): ViewModel() {
    val logger = Logger.withTag(TAG)

    var searchUIState: ist.civil.compose.ui.view.state.SearchUIState by mutableStateOf(initialSearchUIState)
        private set

    var searchableProfiles = mutableStateListOf<ist.civil.compose.database.model.Profile>()
        private set

    var filteredProfiles = mutableStateListOf<ist.civil.compose.database.model.Profile>()
        private set

    var recentSearches = mutableStateListOf<ist.civil.compose.database.model.RecentSearch>()
        private set

    init {
        loadSearchableProfiles()
        loadRecentSearches()
    }

    fun filterLocalProfiles(searchTerm: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val filteredLocalProfiles = nostrRepository.filterProfiles(searchTerm = searchTerm)

            filteredProfiles.clear()
            filteredProfiles.addAll(
                filteredLocalProfiles.map { it.profile }
            )
        }
    }

    fun loadSearchableProfiles() {
        viewModelScope.launch(Dispatchers.IO) {
            searchableProfiles.addAll(
                nostrRepository.searchableProfiles()
            )
        }
    }

    fun loadRecentSearches() {
        viewModelScope.launch(Dispatchers.IO) {
            recentSearches.addAll(
                nostrRepository.getRecentSearches()
            )
        }
    }

    fun removeRecentSearch(recentSearch: ist.civil.compose.database.model.RecentSearch) {
        viewModelScope.launch(Dispatchers.IO) {
            nostrRepository.removeRecentSearch(recentSearch)
            recentSearches.remove(recentSearch)
        }
    }

    companion object {
        const val TAG = "SearchViewModel"

        fun factory(
            initialSearchUIState: ist.civil.compose.ui.view.state.SearchUIState = ist.civil.compose.ui.view.state.SearchUIState.Prompt,
            nostrRepository: ist.civil.compose.repository.NostrRepository,
            searchRepository: ist.civil.compose.repository.SearchRepository,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                SearchViewModel(
                    initialSearchUIState = initialSearchUIState,
                    nostrRepository = nostrRepository,
                    searchRepository = searchRepository
                )
            }
        }
    }
}