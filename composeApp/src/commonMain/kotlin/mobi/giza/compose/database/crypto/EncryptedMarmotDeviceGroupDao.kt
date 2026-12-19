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
    fun encryptBlob(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupBlob): MarmotDeviceGroupBlob {
        val owner = row.ownerPublicKey.lowercase()
        return row.copy(
            ownerPublicKey = owner,
            bytes = cipher.encryptBytes(row.bytes, "MarmotDeviceGroupBlob", "bytes", "$owner:${row.name}"),
        )
    }

    fun decryptBlob(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupBlob) = row.copy(
        bytes = cipher.decryptBytes(row.bytes, "MarmotDeviceGroupBlob", "bytes", "${row.ownerPublicKey}:${row.name}"),
    )

    fun encryptState(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupState): MarmotDeviceGroupState {
        val owner = row.ownerPublicKey.lowercase()
        val groupId = row.nostrGroupId.lowercase()
        val key = "$owner:$groupId"
        return row.copy(
            ownerPublicKey = owner,
            nostrGroupId = groupId,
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

    fun encryptRetained(cipher: DatabaseSecretCipher, row: MarmotDeviceGroupRetainedEpoch): MarmotDeviceGroupRetainedEpoch {
        val owner = row.ownerPublicKey.lowercase()
        val groupId = row.nostrGroupId.lowercase()
        return row.copy(
            ownerPublicKey = owner,
            nostrGroupId = groupId,
            record = cipher.encryptBytes(
                row.record,
                "MarmotDeviceGroupRetainedEpoch",
                "record",
                "$owner:$groupId:${row.epoch}",
            ),
        )
    }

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
        delegate.get(ownerPublicKey.lowercase(), name)?.let { DeviceGroupSecretCodec.decryptBlob(holder.requireCipher(), it) }

    override suspend fun upsert(row: MarmotDeviceGroupBlob) =
        delegate.upsert(DeviceGroupSecretCodec.encryptBlob(holder.ensureReady(database), row))

    override suspend fun delete(ownerPublicKey: String, name: String) {
        delegate.delete(ownerPublicKey.lowercase(), name)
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
        delegate.updateState(row.ownerPublicKey, row.nostrGroupId, requireNotNull(row.state))
    }

    override suspend fun updateSenderRatchet(ownerPublicKey: String, nostrGroupId: String, record: ByteArray) {
        val row = DeviceGroupSecretCodec.encryptState(
            holder.ensureReady(database),
            MarmotDeviceGroupState(ownerPublicKey, nostrGroupId, senderRatchet = record),
        )
        delegate.updateSenderRatchet(row.ownerPublicKey, row.nostrGroupId, requireNotNull(row.senderRatchet))
    }

    override suspend fun updateConvergenceWindow(ownerPublicKey: String, nostrGroupId: String, window: ByteArray) {
        val row = DeviceGroupSecretCodec.encryptState(
            holder.ensureReady(database),
            MarmotDeviceGroupState(ownerPublicKey, nostrGroupId, convergenceWindow = window),
        )
        delegate.updateConvergenceWindow(row.ownerPublicKey, row.nostrGroupId, requireNotNull(row.convergenceWindow))
    }

    override suspend fun get(ownerPublicKey: String, nostrGroupId: String): MarmotDeviceGroupState? =
        delegate.get(ownerPublicKey.lowercase(), nostrGroupId.lowercase())
            ?.let { DeviceGroupSecretCodec.decryptState(holder.requireCipher(), it) }

    override suspend fun listGroups(ownerPublicKey: String): List<String> =
        delegate.listGroups(ownerPublicKey.lowercase())

    override fun observeGroups(ownerPublicKey: String) =
        delegate.observeGroups(ownerPublicKey.lowercase())

    override suspend fun delete(ownerPublicKey: String, nostrGroupId: String) {
        delegate.delete(ownerPublicKey.lowercase(), nostrGroupId.lowercase())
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
        delegate.get(ownerPublicKey.lowercase(), nostrGroupId.lowercase())
            .map { DeviceGroupSecretCodec.decryptRetained(holder.requireCipher(), it) }

    override suspend fun getByOwner(ownerPublicKey: String): List<MarmotDeviceGroupRetainedEpoch> =
        delegate.getByOwner(ownerPublicKey.lowercase())
            .map { DeviceGroupSecretCodec.decryptRetained(holder.requireCipher(), it) }

    override suspend fun delete(ownerPublicKey: String, nostrGroupId: String) {
        delegate.delete(ownerPublicKey.lowercase(), nostrGroupId.lowercase())
        database.scrubFreedPages()
    }
}
