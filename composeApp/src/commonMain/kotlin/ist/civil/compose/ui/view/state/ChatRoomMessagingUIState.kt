package ist.civil.compose.ui.view.state

import ist.civil.compose.database.model.intermdiate.LocalChatRoom
import ist.civil.compose.managers.PromotionManager

sealed interface ChatRoomMessagingUIState {
    data class Loaded(
        val localChatRoom: LocalChatRoom,
        val promotionOffer: PromotionManager.Offer? = null,
    ): ChatRoomMessagingUIState

    data class Error(
        val message: String
    ): ChatRoomMessagingUIState
    data object Loading: ChatRoomMessagingUIState
    data object InitiatingNewChat: ChatRoomMessagingUIState
}
