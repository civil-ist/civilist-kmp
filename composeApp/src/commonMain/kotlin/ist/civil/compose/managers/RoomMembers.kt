package ist.civil.compose.managers

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.CivilistDatabase

internal object RoomMembers {
    var override: (suspend (chatRoomId: String) -> Set<HexKey>?)? = null

    suspend fun of(database: CivilistDatabase, chatRoomId: String): Set<HexKey>? {
        val room = database.chatRoomDao().findChatRoomById(chatRoomId) ?: return null
        override?.let { return it(chatRoomId) }
        val group = runCatching { database.marmotEngine.groupFor(room.routingId) }.getOrNull() ?: return null
        return group.currentMemberIdentities().toSet()
    }
}
