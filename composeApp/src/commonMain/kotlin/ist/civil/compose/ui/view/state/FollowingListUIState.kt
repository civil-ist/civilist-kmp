package ist.civil.compose.ui.view.state

sealed interface FollowingListUIState {
    data class Loaded(
        val following: List<ist.civil.compose.database.model.Profile>
    ): FollowingListUIState

    data object Error: FollowingListUIState
    data object Loading: FollowingListUIState
}

