package mobi.giza.compose.database.model

import androidx.room3.Entity

@Entity(primaryKeys = ["ownerPublicKey", "name"])
data class MarmotDeviceGroupBlob(
    val ownerPublicKey: String,
    val name: String,
    val bytes: ByteArray,
)

@Entity(primaryKeys = ["ownerPublicKey", "nostrGroupId"])
data class MarmotDeviceGroupState(
    val ownerPublicKey: String,
    val nostrGroupId: String,
    val state: ByteArray? = null,
    val senderRatchet: ByteArray? = null,
    val convergenceWindow: ByteArray? = null,
)

@Entity(primaryKeys = ["ownerPublicKey", "nostrGroupId", "epoch"])
data class MarmotDeviceGroupRetainedEpoch(
    val ownerPublicKey: String,
    val nostrGroupId: String,
    val epoch: Long,
    val record: ByteArray,
)
