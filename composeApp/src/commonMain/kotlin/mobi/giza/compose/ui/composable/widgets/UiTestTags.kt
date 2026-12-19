package mobi.giza.compose.ui.composable.widgets

/**
 * Stable semantic `Modifier.testTag` identifiers shared across Android, iOS, and Desktop UI
 * automation. Keep values lowercase kebab-case and additive so external harnesses do not break.
 */
object UiTestTags {
    const val PASSPHRASE_INPUT = "passphrase-input"
    const val PASSPHRASE_UNLOCK = "passphrase-unlock"
    const val PASSPHRASE_ERROR = "passphrase-error"

    const val NAVIGATE_BACK = "navigate-back"

    fun navDestination(name: String): String = "nav-${name.lowercase()}"

    const val HOME_NEW_CHAT = "home-new-chat"

    fun homeTab(name: String): String = "home-tab-${name.lowercase()}"

    fun chatRoomItem(chatRoomId: String): String = "chat-room-$chatRoomId"

    const val CHAT_COMPOSER_INPUT = "chat-composer-input"
    const val CHAT_SEND_BUTTON = "chat-send-button"
    const val CHAT_EMOJI_BUTTON = "chat-emoji-button"

    const val THREAD_COMPOSER_INPUT = "thread-composer-input"
    const val THREAD_SEND_BUTTON = "thread-send-button"
    const val THREAD_EMOJI_BUTTON = "thread-emoji-button"

    const val LANDING_SIGN_IN = "landing-sign-in"
    const val LANDING_CREATE_PROFILE = "landing-create-profile"
    const val LANDING_LEARN_MORE = "landing-learn-more"

    const val DKG_APPROVE_BUTTON = "dkg-approve-button"
    const val DKG_NOT_NOW_BUTTON = "dkg-not-now-button"

    const val FROST_APPROVE_BUTTON = "frost-approve-button"
    const val FROST_DECLINE_BUTTON = "frost-decline-button"
}
