package ist.civil.compose.database.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Upsert
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.model.Asset
import ist.civil.compose.database.model.AssetAttestation
import ist.civil.compose.database.model.AssetCategory
import ist.civil.compose.database.model.AssetLabel
import ist.civil.compose.database.model.AssetLabelRelation
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow

/**
 * A person's register of assets (docs/asset-management.md).
 *
 * Every read is scoped by the owner's key, because one database holds every profile on the
 * device (docs/multiple-profiles.md). There is no unscoped read, and no write that could touch
 * another owner's rows. Reached through `EncryptedAssetDao`, which seals and opens the columns a
 * person typed; the raw form is never handed out.
 */
@Dao
abstract class AssetDao {
    // Assets

    @Query("SELECT * FROM Asset WHERE ownerPubKey = :owner")
    abstract fun observeAssets(owner: HexKey): Flow<List<Asset>>

    @Query("SELECT * FROM Asset WHERE ownerPubKey = :owner")
    abstract suspend fun getAssets(owner: HexKey): List<Asset>

    @Query("SELECT * FROM Asset WHERE ownerPubKey = :owner AND id = :id")
    abstract suspend fun getAsset(owner: HexKey, id: String): Asset?

    @Query("SELECT * FROM Asset WHERE ownerPubKey = :owner AND id = :id")
    abstract fun observeAsset(owner: HexKey, id: String): Flow<Asset?>

    @Upsert
    abstract suspend fun upsertAsset(asset: Asset)

    @Query("DELETE FROM Asset WHERE ownerPubKey = :owner AND id = :id")
    abstract suspend fun deleteAsset(owner: HexKey, id: String): Int

    /** Files an asset elsewhere. Not signed, so it touches nothing that is (D2). */
    @Query("UPDATE Asset SET categoryId = :categoryId, updatedAt = :at WHERE ownerPubKey = :owner AND id = :id")
    abstract suspend fun moveAsset(owner: HexKey, id: String, categoryId: String?, at: Instant): Int

    /** Moves every asset filed directly in [from] to [to], for deleting a category (D10). */
    @Query("UPDATE Asset SET categoryId = :to, updatedAt = :at WHERE ownerPubKey = :owner AND categoryId = :from")
    abstract suspend fun reassignAssets(owner: HexKey, from: String, to: String?, at: Instant): Int

    // Categories

    @Query("SELECT * FROM AssetCategory WHERE ownerPubKey = :owner")
    abstract fun observeCategories(owner: HexKey): Flow<List<AssetCategory>>

    @Query("SELECT * FROM AssetCategory WHERE ownerPubKey = :owner")
    abstract suspend fun getCategories(owner: HexKey): List<AssetCategory>

    @Query("SELECT * FROM AssetCategory WHERE ownerPubKey = :owner AND id = :id")
    abstract suspend fun getCategory(owner: HexKey, id: String): AssetCategory?

    @Upsert
    abstract suspend fun upsertCategory(category: AssetCategory)

    @Query("UPDATE AssetCategory SET parentId = :parentId, position = :position, updatedAt = :at WHERE ownerPubKey = :owner AND id = :id")
    abstract suspend fun moveCategory(owner: HexKey, id: String, parentId: String?, position: Int, at: Instant): Int

    /** Moves every direct child of [from] under [to], for deleting a category (D10). */
    @Query("UPDATE AssetCategory SET parentId = :to, updatedAt = :at WHERE ownerPubKey = :owner AND parentId = :from")
    abstract suspend fun reparentChildren(owner: HexKey, from: String, to: String?, at: Instant): Int

    @Query("DELETE FROM AssetCategory WHERE ownerPubKey = :owner AND id = :id")
    abstract suspend fun deleteCategory(owner: HexKey, id: String): Int

    // Labels

    @Query("SELECT * FROM AssetLabel WHERE ownerPubKey = :owner")
    abstract fun observeLabels(owner: HexKey): Flow<List<AssetLabel>>

    @Query("SELECT * FROM AssetLabel WHERE ownerPubKey = :owner")
    abstract suspend fun getLabels(owner: HexKey): List<AssetLabel>

    @Upsert
    abstract suspend fun upsertLabel(label: AssetLabel)

    @Query("DELETE FROM AssetLabel WHERE ownerPubKey = :owner AND id = :id")
    abstract suspend fun deleteLabel(owner: HexKey, id: String): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun addLabel(relation: AssetLabelRelation)

    @Query("DELETE FROM AssetLabelRelation WHERE assetId = :assetId AND labelId = :labelId")
    abstract suspend fun removeLabel(assetId: String, labelId: String): Int

    @Query(
        """
        SELECT r.* FROM AssetLabelRelation r
        JOIN Asset a ON a.id = r.assetId
        WHERE a.ownerPubKey = :owner
        """
    )
    abstract fun observeLabelRelations(owner: HexKey): Flow<List<AssetLabelRelation>>

    @Query(
        """
        SELECT r.* FROM AssetLabelRelation r
        JOIN Asset a ON a.id = r.assetId
        WHERE a.ownerPubKey = :owner
        """
    )
    abstract suspend fun getLabelRelations(owner: HexKey): List<AssetLabelRelation>

    // Attestations

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertAttestation(attestation: AssetAttestation)

    @Query("SELECT * FROM AssetAttestation WHERE ownerPubKey = :owner ORDER BY signedAt DESC")
    abstract fun observeAttestations(owner: HexKey): Flow<List<AssetAttestation>>

    @Query("SELECT * FROM AssetAttestation WHERE ownerPubKey = :owner AND assetId = :assetId ORDER BY signedAt DESC")
    abstract suspend fun getAttestations(owner: HexKey, assetId: String): List<AssetAttestation>

    @Query("SELECT * FROM AssetAttestation WHERE ownerPubKey = :owner AND assetId = :assetId ORDER BY signedAt DESC")
    abstract fun observeAttestationsOf(owner: HexKey, assetId: String): Flow<List<AssetAttestation>>

    // Forgetting a profile

    @Query("DELETE FROM Asset WHERE ownerPubKey = :owner")
    abstract suspend fun deleteAllAssets(owner: HexKey): Int

    @Query("DELETE FROM AssetCategory WHERE ownerPubKey = :owner")
    abstract suspend fun deleteAllCategories(owner: HexKey): Int

    @Query("DELETE FROM AssetLabel WHERE ownerPubKey = :owner")
    abstract suspend fun deleteAllLabels(owner: HexKey): Int

    @Query("SELECT COUNT(*) FROM Asset WHERE ownerPubKey = :owner")
    abstract suspend fun countAssets(owner: HexKey): Int
}
