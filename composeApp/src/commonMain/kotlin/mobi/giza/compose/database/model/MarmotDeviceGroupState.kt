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

/**
 * Retained former-epoch secrets for one owner's hidden device group.
 *
 * Primary key `(ownerPublicKey, nostrGroupId, epoch)` relies on Giza's single-branch linear epoch
 * retention invariant (matching [MarmotRetainedEpochSecret]): only the winning branch's epoch window
 * is retained via whole-window replacement in `DeviceGroupStores.mls.saveRetainedEpochs`, and
 * `ownerPublicKey` / `nostrGroupId` are canonicalized to lowercase hex.
 */
@Entity(primaryKeys = ["ownerPublicKey", "nostrGroupId", "epoch"])
data class MarmotDeviceGroupRetainedEpoch(
    val ownerPublicKey: String,
    val nostrGroupId: String,
    val epoch: Long,
    val record: ByteArray,
)
