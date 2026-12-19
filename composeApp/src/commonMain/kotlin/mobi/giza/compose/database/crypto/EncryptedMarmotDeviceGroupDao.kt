package mobi.giza.compose.database.crypto

import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.dao.MarmotDeviceGroupBlobDao
import mobi.giza.compose.database.dao.MarmotDeviceGroupRetainedEpochDao
import mobi.giza.compose.database.dao.MarmotDeviceGroupStateDao
import mobi.giza.compose.database.model.MarmotDeviceGroupBlob
import mobi.giza.compose.database.model.MarmotDeviceGroupRetainedEpoch
import mobi.giza.compose.database.model.MarmotDeviceGroupState
import mobi.giza.compose.security.DatabaseSecretCipher

private object DeviceGroupSecretCodec {
    fun encryptBlob(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupBlob) = row.copy(
        bytes = cipher.encryptBytes(row.bytes, "MarmotDeviceGroupBlob", "bytes", "${row.ownerPublicKey}:${row.name}"),
    )

    fun decryptBlob(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupBlob) = row.copy(
        bytes = cipher.decryptBytes(row.bytes, "MarmotDeviceGroupBlob", "bytes", "${row.ownerPublicKey}:${row.name}"),
    )

    fun encryptState(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupState): MarmotDeviceGroupState {
        val key = "${row.ownerPublicKey}:${row.nostrGroupId}"
        return row.copy(
            state = row.state?.let { cipher.encryptBytes(it, "MarmotDeviceGroupState", "state", key) },
            senderRatchet = row.senderRatchet?.let { cipher.encryptBytes(it, "MarmotDeviceGroupState", "senderRatchet", key) },
            convergenceWindow = row.convergenceWindow?.let { cipher.encryptBytes(it, "MarmotDeviceGroupState", "convergenceWindow", key) },
        )
    }

    fun decryptState(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupState): MarmotDeviceGroupState {
        val key = "${row.ownerPublicKey}:${row.nostrGroupId}"
        return row.copy(
            state = row.state?.let { cipher.decryptBytes(it, "MarmotDeviceGroupState", "state", key) },
            senderRatchet = row.senderRatchet?.let { cipher.decryptBytes(it, "MarmotDeviceGroupState", "senderRatchet", key) },
            convergenceWindow = row.convergenceWindow?.let { cipher.decryptBytes(it, "MarmotDeviceGroupState", "convergenceWindow", key) },
        )
    }

    fun encryptRetained(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupRetainedEpoch) = row.copy(
        record = cipher.encryptBytes(
            row.record,
            "MarmotDeviceGroupRetainedEpoch",
            "record",
            "${row.ownerPublicKey}:${row.nostrGroupId}:${row.epoch}",
        ),
    )

    fun decryptRetained(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupRetainedEpoch) = row.copy(
        record = cipher.decryptBytes(
            row.record,
            "MarmotDeviceGroupRetainedEpoch",
            "record",
            "${row.ownerPublicKey}:${row.nostrGroupId}:${row.epoch}",
        ),
    )
}

internal class EncryptedMarmotDeviceGroupBlobDao(
    private val database: GizaDatabase,
    private val delegate: MarmotDeviceGroupBlobDao,
    private val holder: DatabaseSecretCipherHolder,
) : MarmotDeviceGroupBlobDao by delegate {
    override suspend fun get(ownerPublicKey: String, name: String): MarmotDeviceGroupBlob? =
        delegate.get(ownerPublicKey, name)?.let { DeviceGroupSecretCodec.decryptBlob(holder.requireCipher(), it) }

    override suspend fun upsert(row: MarmotDeviceGroupBlob) =
        delegate.upsert(DeviceGroupSecretCodec.encryptBlob(holder.ensureReady(database), row))

    override suspend fun delete(ownerPublicKey: String, name: String) {
        delegate.delete(ownerPublicKey, name)
        database.scrubFreedPages()
    }
}

internal class EncryptedMarmotDeviceGroupStateDao(
    private val database: GizaDatabase,
    private val delegate: MarmotDeviceGroupStateDao,
    private val holder: DatabaseSecretCipherHolder,
) : MarmotDeviceGroupStateDao by delegate {
    override suspend fun insertIfAbsent(row: MarmotDeviceGroupState) =
        delegate.insertIfAbsent(DeviceGroupSecretCodec.encryptState(holder.ensureReady(database), row))

    override suspend fun updateState(ownerPublicKey: String, nostrGroupId: String, state: ByteArray) {
        val row = DeviceGroupSecretCodec.encryptState(
            holder.ensureReady(database),
            MarmotDeviceGroupState(ownerPublicKey, nostrGroupId, state = state),
        )
        delegate.updateState(ownerPublicKey, nostrGroupId, requireNotNull(row.state))
    }

    override suspend fun updateSenderRatchet(ownerPublicKey: String, nostrGroupId: String, record: ByteArray) {
        val row = DeviceGroupSecretCodec.encryptState(
            holder.ensureReady(database),
            MarmotDeviceGroupState(ownerPublicKey, nostrGroupId, senderRatchet = record),
        )
        delegate.updateSenderRatchet(ownerPublicKey, nostrGroupId, requireNotNull(row.senderRatchet))
    }

    override suspend fun updateConvergenceWindow(ownerPublicKey: String, nostrGroupId: String, window: ByteArray) {
        val row = DeviceGroupSecretCodec.encryptState(
            holder.ensureReady(database),
            MarmotDeviceGroupState(ownerPublicKey, nostrGroupId, convergenceWindow = window),
        )
        delegate.updateConvergenceWindow(ownerPublicKey, nostrGroupId, requireNotNull(row.convergenceWindow))
    }

    override suspend fun get(ownerPublicKey: String, nostrGroupId: String): MarmotDeviceGroupState? =
        delegate.get(ownerPublicKey, nostrGroupId)?.let { DeviceGroupSecretCodec.decryptState(holder.requireCipher(), it) }

    override suspend fun delete(ownerPublicKey: String, nostrGroupId: String) {
        delegate.delete(ownerPublicKey, nostrGroupId)
        database.scrubFreedPages()
    }
}

internal class EncryptedMarmotDeviceGroupRetainedEpochDao(
    private val database: GizaDatabase,
    private val delegate: MarmotDeviceGroupRetainedEpochDao,
    private val holder: DatabaseSecretCipherHolder,
) : MarmotDeviceGroupRetainedEpochDao by delegate {
    override suspend fun upsert(row: MarmotDeviceGroupRetainedEpoch) =
        delegate.upsert(DeviceGroupSecretCodec.encryptRetained(holder.ensureReady(database), row))

    override suspend fun get(ownerPublicKey: String, nostrGroupId: String): List<MarmotDeviceGroupRetainedEpoch> =
        delegate.get(ownerPublicKey, nostrGroupId).map { DeviceGroupSecretCodec.decryptRetained(holder.requireCipher(), it) }

    override suspend fun delete(ownerPublicKey: String, nostrGroupId: String) {
        delegate.delete(ownerPublicKey, nostrGroupId)
        database.scrubFreedPages()
    }
}
