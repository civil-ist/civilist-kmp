package ist.civil.compose.notifications

import ist.civil.compose.resources.Res
import ist.civil.compose.resources.action_mark_read
import ist.civil.compose.resources.action_reply
import ist.civil.compose.resources.action_reply_hint
import ist.civil.compose.resources.notification_channel_group_activity
import ist.civil.compose.resources.notification_channel_group_activity_description
import ist.civil.compose.resources.notification_channel_messages
import ist.civil.compose.resources.notification_channel_messages_description
import ist.civil.compose.resources.notification_channel_needs_you
import ist.civil.compose.resources.notification_channel_needs_you_description
import ist.civil.compose.resources.notification_more
import ist.civil.compose.resources.notification_new_message
import ist.civil.compose.resources.notification_note_to_self
import ist.civil.compose.resources.notification_someone
import ist.civil.compose.resources.notification_you
import org.jetbrains.compose.resources.getString

/** The catalogue's words for notifications, read outside any composition. */
object NotificationResources {

    suspend fun strings(): NotificationStrings {
        val more = getString(Res.string.notification_more)
        return NotificationStrings(
            newMessage = getString(Res.string.notification_new_message),
            noteToSelf = getString(Res.string.notification_note_to_self),
            unknownSender = getString(Res.string.notification_someone),
            moreMessages = { count -> more.replace("%1\$d", count.toString()) },
        )
    }

    suspend fun channelNames(): NotificationChannelNames = NotificationChannelNames(
        messages = getString(Res.string.notification_channel_messages),
        messagesDescription = getString(Res.string.notification_channel_messages_description),
        needsYou = getString(Res.string.notification_channel_needs_you),
        needsYouDescription = getString(Res.string.notification_channel_needs_you_description),
        groupActivity = getString(Res.string.notification_channel_group_activity),
        groupActivityDescription = getString(Res.string.notification_channel_group_activity_description),
        you = getString(Res.string.notification_you),
        newMessage = getString(Res.string.notification_new_message),
        markRead = getString(Res.string.action_mark_read),
        reply = getString(Res.string.action_reply),
        replyHint = getString(Res.string.action_reply_hint),
    )
}
