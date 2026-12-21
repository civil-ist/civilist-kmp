package ist.civil.compose.database.model.intermdiate

import androidx.room3.Embedded
import androidx.room3.Relation
import ist.civil.compose.database.model.NostrEvent
import ist.civil.compose.database.model.Profile

data class LocalProfile(
    @Embedded val nostrEvent: NostrEvent,

    @Relation(
        parentColumns = ["pubKey"],
        entityColumns = ["publicKey"]
    )
    val profile: Profile,
)
