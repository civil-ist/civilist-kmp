package ist.civil.compose.ui.view.state

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.model.Profile
import ist.civil.compose.database.model.intermdiate.LocalChatRoom

sealed interface SearchMemberToAddToChatRoomUIState {
    data class Loaded(
        val localChatRoom: LocalChatRoom,
        val contacts: List<Profile>,
        val recentChatPublicKeys: Set<HexKey> = emptySet(),
        val keyPackagePublicKeys: Set<HexKey> = emptySet(),
    ): SearchMemberToAddToChatRoomUIState

    data class Error(
        val message: String
    ): SearchMemberToAddToChatRoomUIState
    data object Loading: SearchMemberToAddToChatRoomUIState
}

