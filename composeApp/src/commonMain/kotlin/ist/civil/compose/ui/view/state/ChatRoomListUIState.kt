package ist.civil.compose.ui.view.state

sealed interface ChatRoomListUIState {
    data class Loaded(
        val chatRoomList: List<ist.civil.compose.database.model.intermdiate.LocalChatRoom>,
        /** Rooms with unread lines, by room id. A room absent here has none. */
        val unread: Map<String, ist.civil.compose.database.dao.RoomUnread> = emptyMap(),
    ): ChatRoomListUIState

    data object Error: ChatRoomListUIState
    data object Loading: ChatRoomListUIState
}
