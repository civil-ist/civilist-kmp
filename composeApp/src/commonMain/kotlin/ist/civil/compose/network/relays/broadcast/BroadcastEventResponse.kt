package ist.civil.compose.network.relays.broadcast

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class BroadcastEventResponse(
    @SerialName("event_id") val eventId: String,
    val responses: List<List<String>> = emptyList(),
)
