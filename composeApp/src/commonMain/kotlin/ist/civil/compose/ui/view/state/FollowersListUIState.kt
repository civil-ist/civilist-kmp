package ist.civil.compose.ui.view.state

sealed interface FollowersListUIState {
    data class Loaded(
        val followers: List<ist.civil.compose.database.model.Profile>
    ): FollowersListUIState

    data object Error: FollowersListUIState
    data object Loading: FollowersListUIState
}

