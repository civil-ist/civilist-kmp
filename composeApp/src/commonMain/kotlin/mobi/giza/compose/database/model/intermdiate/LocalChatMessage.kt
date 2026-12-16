package mobi.giza.compose.database.model.intermdiate

import androidx.room3.Embedded
import androidx.room3.Junction
import androidx.room3.Relation
import mobi.giza.compose.database.model.BroadcastStatus
import mobi.giza.compose.nostr.DeliveryStatus

data class LocalChatMessage(
    @Embedded val chatMessage: mobi.giza.compose.database.model.ChatMessage,

    @Relation(
        parentColumns = ["senderPublicKey"],
        entityColumns = ["publicKey"]
    )
    val profile: mobi.giza.compose.database.model.Profile?,

    @Relation(
        parentColumns = ["id"],
        entityColumns = ["chatMessageId"]
    )
    val chatMessageBroadcastNostrEventReceiptRelation: mobi.giza.compose.database.model.ChatMessageBroadcastNostrEventReceiptRelation? = null,

    /** Every relay acknowledgement of this message's events, one per event and relay. */
    @Relation(
        parentColumns = ["id"],
        entityColumns = ["id"],
        associateBy = Junction(
            value = mobi.giza.compose.database.model.ChatMessageBroadcastNostrEventReceiptRelation::class,
            parentColumns = ["chatMessageId"],
            entityColumns = ["broadcastNostrEventReceiptId"],
        )
    )
    val broadcastNostrEventReceipts: List<mobi.giza.compose.database.model.BroadcastNostrEventReceipt> = emptyList(),


    @Relation(
        parentColumns = ["id"],
        entityColumns = ["chatMessageId"]
    )
    val chatMessageBroadcastNostrEventRequestRelation: mobi.giza.compose.database.model.ChatMessageBroadcastNostrEventRequestRelation? = null,

    @Relation(
        parentColumns = ["id"],
        entityColumns = ["id"],
        associateBy = Junction(
            value = mobi.giza.compose.database.model.ChatMessageBroadcastNostrEventRequestRelation::class,
            parentColumns = ["chatMessageId"],
            entityColumns = ["broadcastNostrEventRequestId"],
        )
    )
    val broadcastNostrEventRequests: List<mobi.giza.compose.database.model.BroadcastNostrEventRequest> = emptyList(),

    @Relation(
        parentColumns = ["id"],
        entityColumns = ["chatMessageId"]
    )
    val chatMessageNostrEventRelation: mobi.giza.compose.database.model.ChatMessageNostrEventRelation? = null,

    /** Who a message this device sent was for, never the sender (docs/delivery-receipts.md, D3). */
    @Relation(
        parentColumns = ["id"],
        entityColumns = ["chatMessageId"]
    )
    val recipients: List<mobi.giza.compose.database.model.ChatMessageRecipient> = emptyList(),
) {
    /**
     * True when no relay accepted this message and every queued broadcast request ended in a
     * terminal [BroadcastStatus.REJECTED] refusal (e.g., `blocked:`, `invalid:`, `restricted:`).
     */
    val isBroadcastRejectedEverywhere: Boolean
        get() = chatMessageBroadcastNostrEventReceiptRelation == null &&
            broadcastNostrEventRequests.isNotEmpty() &&
            broadcastNostrEventRequests.all { it.status == BroadcastStatus.REJECTED }

    /** What the bubble shows under a message this device sent (docs/delivery-receipts.md, D1). */
    val deliveryStatus: DeliveryStatus
        get() = DeliveryStatus.of(
            recipients = recipients.map {
                DeliveryStatus.Recipient(it.recipientPublicKey, it.wrapNostrEventId, confirmed = it.confirmedAt != null)
            },
            sharedEventId = chatMessage.marmotGroupEventId,
            acceptedEventIds = broadcastNostrEventReceipts
                .filter { it.isAccepted }
                .mapTo(HashSet()) { it.nostrEventId },
            attempts = broadcastNostrEventRequests.map { DeliveryStatus.Attempt(it.nostrEventId, it.status) },
        )
}
