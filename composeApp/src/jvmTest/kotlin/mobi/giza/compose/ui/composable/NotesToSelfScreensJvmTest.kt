package mobi.giza.compose.ui.composable

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import kotlin.test.Test
import kotlin.test.assertEquals
import mobi.giza.compose.database.model.ChatMessage
import mobi.giza.compose.database.model.ChatMessageNostrEventRelation
import mobi.giza.compose.database.model.ChatRoom
import mobi.giza.compose.database.model.intermdiate.LocalChatMessage
import mobi.giza.compose.database.model.intermdiate.LocalChatRoom
import mobi.giza.compose.nostr.NotesToSelf
import mobi.giza.compose.repository.ChatRepository
import mobi.giza.compose.repository.NostrRepository
import mobi.giza.compose.ui.composable.navigation.routes.DisappearingMessagesRoute
import mobi.giza.compose.ui.composable.navigation.routes.Route
import mobi.giza.compose.ui.composable.widgets.ProvideSnackbarHost
import mobi.giza.compose.ui.composable.widgets.chat.MessageInfoSheetContent
import mobi.giza.compose.ui.theme.GizaTheme
import mobi.giza.compose.ui.view.state.ChatRoomDetailUIState

/** docs/notes-to-self.md, Phase 3: what the notes room's screens show, and what they leave out. */
@OptIn(ExperimentalTestApi::class)
class NotesToSelfScreensJvmTest {

    private val user = KeyPair().pubKey.toHexKey()
    private val notesRoomId = NotesToSelf.roomIdFor(user)
    private val notesRoom = LocalChatRoom(
        chatRoom = ChatRoom(id = notesRoomId, userPublicKey = user, subject = null, description = null, mlsGroupState = null),
    )

    @Test
    fun `the notes room's details are its expiry and where notes are kept, and nothing of a group`() {
        var opened: Route? = null
        runDesktopComposeUiTest(width = 400, height = 1200) {
            setContent {
                GizaTheme {
                    ProvideSnackbarHost {
                        Box(modifier = Modifier.fillMaxSize()) {
                            ChatRoomDetailScreen(
                                activeUserPublicKey = user,
                                chatRoomId = notesRoomId,
                                relayHint = null,
                                initialChatRoomDetailUIState = ChatRoomDetailUIState.Loaded(localChatRoom = notesRoom),
                                nostrRepository = NostrRepository.NO_OP_NOSTR_REPOSITORY,
                                chatRepository = ChatRepository.NO_OP_CHAT_REPOSITORY,
                                onNavigateToRoute = { opened = it },
                                onPopBackToRoute = {},
                                onNavigateBack = {},
                            )
                        }
                    }
                }
            }

            onNodeWithText("Notes to self").assertIsDisplayed()
            onNodeWithText("Where notes are kept").assertIsDisplayed()
            assertEquals(0, onAllNodesWithTextCount("Members"))
            assertEquals(0, onAllNodesWithTextCount("Leave group"))

            onNodeWithText("Disappearing messages").assertIsDisplayed().performClick()
            assertEquals(DisappearingMessagesRoute(user, notesRoomId), opened)
        }
    }

    @Test
    fun `a note's info says saved and lists no recipients`() {
        val note = LocalChatMessage(
            chatMessage = ChatMessage(
                id = 1,
                senderPublicKey = user,
                isUserMessage = true,
                giftWrapPayloadId = "p".repeat(64),
                marmotGroupEventId = null,
                marmotInnerEventId = null,
                chatRoomId = notesRoomId,
                content = "milk",
            ),
            profile = null,
            // Written on another device and fetched from a relay.
            chatMessageNostrEventRelation = ChatMessageNostrEventRelation(chatMessageId = 1, nostrEventId = "w".repeat(64)),
        )
        runDesktopComposeUiTest(width = 400, height = 1200) {
            setContent {
                GizaTheme {
                    MessageInfoSheetContent(message = note, nameFor = { it }, onSendAgain = {}, isNotesToSelf = true)
                }
            }

            onNodeWithText("Saved").assertIsDisplayed()
            assertEquals(0, onAllNodesWithTextCount("Recipients"))
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithTextCount(text: String): Int =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().size
}
