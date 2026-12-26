package ist.civil.compose.database.crypto

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.dao.AssetDao
import ist.civil.compose.database.model.Asset
import ist.civil.compose.database.model.AssetAttestation
import ist.civil.compose.database.model.AssetCategory
import ist.civil.compose.database.model.AssetLabel
import ist.civil.compose.database.model.AssetLabelRelation
import mobi.giza.compose.security.DatabaseSecretCipher
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Seals everything a person typed into their register (docs/asset-management.md, D12), bound to
 * table, column and row id so a value cannot be moved to another row or column and still open.
 */
internal object AssetSecretCodec {
    private fun DatabaseSecretCipher.seal(value: String, table: String, column: String, row: String) =
        encryptText(value, table, column, row)

    private fun DatabaseSecretCipher.open(value: String, table: String, column: String, row: String) =
        decryptText(value, table, column, row)

    fun encrypt(cipher: DatabaseSecretCipher, a: Asset): Asset {
        fun s(v: String, c: String) = cipher.seal(v, "Asset", c, a.id)
        fun n(v: String?, c: String) = v?.let { s(it, c) }
        return a.copy(
            name = s(a.name, "name"),
            description = n(a.description, "description"),
            manufacturer = n(a.manufacturer, "manufacturer"),
            model = n(a.model, "model"),
            serialNumber = n(a.serialNumber, "serialNumber"),
            customFields = n(a.customFields, "customFields"),
            quantity = s(a.quantity, "quantity"),
            estimateMinor = n(a.estimateMinor, "estimateMinor"),
            estimateCurrency = n(a.estimateCurrency, "estimateCurrency"),
            estimatedOn = n(a.estimatedOn, "estimatedOn"),
            purchaseMinor = n(a.purchaseMinor, "purchaseMinor"),
            purchaseCurrency = n(a.purchaseCurrency, "purchaseCurrency"),
            purchasedOn = n(a.purchasedOn, "purchasedOn"),
            purchasedFrom = n(a.purchasedFrom, "purchasedFrom"),
        )
    }

    fun decrypt(cipher: DatabaseSecretCipher, a: Asset): Asset {
        fun o(v: String, c: String) = cipher.open(v, "Asset", c, a.id)
        fun n(v: String?, c: String) = v?.let { o(it, c) }
        return a.copy(
            name = o(a.name, "name"),
            description = n(a.description, "description"),
            manufacturer = n(a.manufacturer, "manufacturer"),
            model = n(a.model, "model"),
            serialNumber = n(a.serialNumber, "serialNumber"),
            customFields = n(a.customFields, "customFields"),
            quantity = o(a.quantity, "quantity"),
            estimateMinor = n(a.estimateMinor, "estimateMinor"),
            estimateCurrency = n(a.estimateCurrency, "estimateCurrency"),
            estimatedOn = n(a.estimatedOn, "estimatedOn"),
            purchaseMinor = n(a.purchaseMinor, "purchaseMinor"),
            purchaseCurrency = n(a.purchaseCurrency, "purchaseCurrency"),
            purchasedOn = n(a.purchasedOn, "purchasedOn"),
            purchasedFrom = n(a.purchasedFrom, "purchasedFrom"),
        )
    }

    fun encrypt(cipher: DatabaseSecretCipher, c: AssetCategory) =
        c.copy(name = cipher.seal(c.name, "AssetCategory", "name", c.id))

    fun decrypt(cipher: DatabaseSecretCipher, c: AssetCategory) =
        c.copy(name = cipher.open(c.name, "AssetCategory", "name", c.id))

    fun encrypt(cipher: DatabaseSecretCipher, l: AssetLabel) =
        l.copy(name = cipher.seal(l.name, "AssetLabel", "name", l.id))

    fun decrypt(cipher: DatabaseSecretCipher, l: AssetLabel) =
        l.copy(name = cipher.open(l.name, "AssetLabel", "name", l.id))

    fun encrypt(cipher: DatabaseSecretCipher, t: AssetAttestation) =
        t.copy(signedEventJson = cipher.seal(t.signedEventJson, "AssetAttestation", "signedEventJson", t.eventId))

    fun decrypt(cipher: DatabaseSecretCipher, t: AssetAttestation) =
        t.copy(signedEventJson = cipher.open(t.signedEventJson, "AssetAttestation", "signedEventJson", t.eventId))
}

internal class EncryptedAssetDao(
    private val database: CivilistProductDatabase,
    private val delegate: AssetDao,
    private val holder: ProductDatabaseSecretCipherHolder,
) : AssetDao() {
    private suspend fun sealing() = holder.ensureReady(database)

    override fun observeAssets(owner: HexKey): Flow<List<Asset>> =
        delegate.observeAssets(owner).map { list ->
            val cipher = holder.requireCipher()
            list.map { AssetSecretCodec.decrypt(cipher, it) }
        }

    override suspend fun getAssets(owner: HexKey): List<Asset> {
        val cipher = sealing()
        return delegate.getAssets(owner).map { AssetSecretCodec.decrypt(cipher, it) }
    }

    override suspend fun getAsset(owner: HexKey, id: String): Asset? =
        delegate.getAsset(owner, id)?.let { AssetSecretCodec.decrypt(sealing(), it) }

    override fun observeAsset(owner: HexKey, id: String): Flow<Asset?> =
        delegate.observeAsset(owner, id).map { a -> a?.let { AssetSecretCodec.decrypt(holder.requireCipher(), it) } }

    override suspend fun insertAsset(asset: Asset) =
        database.withWriteTransaction(asset.ownerPubKey) {
            delegate.insertAsset(AssetSecretCodec.encrypt(holder.requireCipher(), asset))
        }

    override suspend fun upsertAsset(asset: Asset) =
        database.withWriteTransaction(asset.ownerPubKey) {
            delegate.upsertAsset(AssetSecretCodec.encrypt(holder.requireCipher(), asset))
        }

    override suspend fun updateAssetOwned(
        id: String,
        ownerPubKey: HexKey,
        name: String,
        description: String?,
        manufacturer: String?,
        model: String?,
        serialNumber: String?,
        customFields: String?,
        quantity: String,
        estimateMinor: String?,
        estimateCurrency: String?,
        estimatedOn: String?,
        purchaseMinor: String?,
        purchaseCurrency: String?,
        purchasedOn: String?,
        purchasedFrom: String?,
        categoryId: String?,
        updatedAt: Instant,
    ): Int = error("EncryptedAssetDao routes writes through upsertAsset/insertAsset")

    override suspend fun deleteAsset(owner: HexKey, id: String): Int =
        database.withWriteTransaction(owner) { delegate.deleteAsset(owner, id) }

    override suspend fun moveAsset(owner: HexKey, id: String, categoryId: String?, at: Instant): Int =
        database.withWriteTransaction(owner) { delegate.moveAsset(owner, id, categoryId, at) }

    override suspend fun reassignAssets(owner: HexKey, from: String, to: String?, at: Instant): Int =
        database.withWriteTransaction(owner) { delegate.reassignAssets(owner, from, to, at) }

    override fun observeCategories(owner: HexKey): Flow<List<AssetCategory>> =
        delegate.observeCategories(owner).map { list ->
            val cipher = holder.requireCipher()
            list.map { AssetSecretCodec.decrypt(cipher, it) }
        }

    override suspend fun getCategories(owner: HexKey): List<AssetCategory> {
        val cipher = sealing()
        return delegate.getCategories(owner).map { AssetSecretCodec.decrypt(cipher, it) }
    }

    override suspend fun getCategory(owner: HexKey, id: String): AssetCategory? =
        delegate.getCategory(owner, id)?.let { AssetSecretCodec.decrypt(sealing(), it) }

    override suspend fun insertCategory(category: AssetCategory) =
        database.withWriteTransaction(category.ownerPubKey) {
            delegate.insertCategory(AssetSecretCodec.encrypt(holder.requireCipher(), category))
        }

    override suspend fun upsertCategory(category: AssetCategory) =
        database.withWriteTransaction(category.ownerPubKey) {
            delegate.upsertCategory(AssetSecretCodec.encrypt(holder.requireCipher(), category))
        }

    override suspend fun updateCategoryOwned(
        id: String,
        ownerPubKey: HexKey,
        name: String,
        parentId: String?,
        position: Int,
        updatedAt: Instant,
    ): Int = error("EncryptedAssetDao routes writes through upsertCategory/insertCategory")

    override suspend fun moveCategory(owner: HexKey, id: String, parentId: String?, position: Int, at: Instant): Int =
        database.withWriteTransaction(owner) { delegate.moveCategory(owner, id, parentId, position, at) }

    override suspend fun reparentChildren(owner: HexKey, from: String, to: String?, at: Instant): Int =
        database.withWriteTransaction(owner) { delegate.reparentChildren(owner, from, to, at) }

    override suspend fun deleteCategory(owner: HexKey, id: String): Int =
        database.withWriteTransaction(owner) { delegate.deleteCategory(owner, id) }

    override fun observeLabels(owner: HexKey): Flow<List<AssetLabel>> =
        delegate.observeLabels(owner).map { list ->
            val cipher = holder.requireCipher()
            list.map { AssetSecretCodec.decrypt(cipher, it) }
        }

    override suspend fun getLabels(owner: HexKey): List<AssetLabel> {
        val cipher = sealing()
        return delegate.getLabels(owner).map { AssetSecretCodec.decrypt(cipher, it) }
    }

    override suspend fun insertLabel(label: AssetLabel) =
        database.withWriteTransaction(label.ownerPubKey) {
            delegate.insertLabel(AssetSecretCodec.encrypt(holder.requireCipher(), label))
        }

    override suspend fun upsertLabel(label: AssetLabel) =
        database.withWriteTransaction(label.ownerPubKey) {
            delegate.upsertLabel(AssetSecretCodec.encrypt(holder.requireCipher(), label))
        }

    override suspend fun updateLabelOwned(
        id: String,
        ownerPubKey: HexKey,
        name: String,
    ): Int = error("EncryptedAssetDao routes writes through upsertLabel/insertLabel")

    override suspend fun deleteLabel(owner: HexKey, id: String): Int =
        database.withWriteTransaction(owner) { delegate.deleteLabel(owner, id) }

    override suspend fun addLabel(relation: AssetLabelRelation) {
        val resolvedOwner = delegate.findAssetOwner(relation.assetId)
        database.withWriteTransaction(owner = resolvedOwner) {
            val inTxOwner = delegate.findAssetOwner(relation.assetId)
            if (inTxOwner != null && resolvedOwner != null && !inTxOwner.equals(resolvedOwner, ignoreCase = true)) {
                throw ist.civil.compose.database.ProductWriteFencedException("Asset owner changed while adding label")
            }
            if (inTxOwner != null && resolvedOwner == null) {
                database.assertOwnerNotFenced(inTxOwner)
            }
            delegate.addLabel(relation)
        }
    }

    override suspend fun removeLabel(owner: HexKey, assetId: String, labelId: String): Int =
        database.withWriteTransaction(owner) { delegate.removeLabel(owner, assetId, labelId) }

    override fun observeLabelRelations(owner: HexKey): Flow<List<AssetLabelRelation>> =
        delegate.observeLabelRelations(owner)

    override suspend fun getLabelRelations(owner: HexKey): List<AssetLabelRelation> = delegate.getLabelRelations(owner)

    override suspend fun insertAttestation(attestation: AssetAttestation) =
        database.withWriteTransaction(attestation.ownerPubKey) {
            delegate.insertAttestation(AssetSecretCodec.encrypt(holder.requireCipher(), attestation))
        }

    override fun observeAttestations(owner: HexKey): Flow<List<AssetAttestation>> =
        delegate.observeAttestations(owner).map { list ->
            val cipher = holder.requireCipher()
            list.map { AssetSecretCodec.decrypt(cipher, it) }
        }

    override suspend fun getAttestations(owner: HexKey, assetId: String): List<AssetAttestation> {
        val cipher = sealing()
        return delegate.getAttestations(owner, assetId).map { AssetSecretCodec.decrypt(cipher, it) }
    }

    override fun observeAttestationsOf(owner: HexKey, assetId: String): Flow<List<AssetAttestation>> =
        delegate.observeAttestationsOf(owner, assetId).map { list ->
            val cipher = holder.requireCipher()
            list.map { AssetSecretCodec.decrypt(cipher, it) }
        }

    override suspend fun findAssetOwner(assetId: String): HexKey? = delegate.findAssetOwner(assetId)

    override suspend fun deleteAllAssets(owner: HexKey): Int =
        database.withWriteTransaction(owner) { delegate.deleteAllAssets(owner) }
    override suspend fun deleteAllCategories(owner: HexKey): Int =
        database.withWriteTransaction(owner) { delegate.deleteAllCategories(owner) }
    override suspend fun deleteAllLabels(owner: HexKey): Int =
        database.withWriteTransaction(owner) { delegate.deleteAllLabels(owner) }
    override suspend fun countAssets(owner: HexKey): Int = delegate.countAssets(owner)
}
