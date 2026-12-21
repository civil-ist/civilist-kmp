package ist.civil.compose.ui.view.state

import com.vitorpamplona.quartz.nip01Core.core.HexKey

abstract class WriteNewNoteUIState {
    data object Loading: WriteNewNoteUIState()

    data object Error: WriteNewNoteUIState()

    data class InputPrompt(
        val localProfile: ist.civil.compose.database.model.intermdiate.LocalProfileWithFollowing,
        val inReplyToNostrEvent: ist.civil.compose.database.model.intermdiate.LocalNostrEvent? = null,
        val quotedNostrEvent: ist.civil.compose.database.model.intermdiate.LocalNostrEvent? = null,
        val replayToId: HexKey? = null,
    ): WriteNewNoteUIState()

    data class ConfirmNote(
        val localProfile: ist.civil.compose.database.model.intermdiate.LocalProfileWithFollowing,
        val inReplyToNostrEvent: ist.civil.compose.database.model.intermdiate.LocalNostrEvent? = null,
        val quotedNostrEvent: ist.civil.compose.database.model.intermdiate.LocalNostrEvent? = null,
        val text: String,
    ) : WriteNewNoteUIState()

}