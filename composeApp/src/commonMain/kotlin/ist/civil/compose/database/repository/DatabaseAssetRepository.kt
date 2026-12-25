package ist.civil.compose.database.repository

import com.vitorpamplona.quartz.nip01Core.core.HexKey
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.crypto.random.RandomInstance
import ist.civil.compose.assets.AssetRecord
import ist.civil.compose.assets.CategoryNode
import ist.civil.compose.assets.CategoryTree
import ist.civil.compose.assets.DeletePlan
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.model.AssetCategory
import ist.civil.compose.database.model.AssetLabel
import ist.civil.compose.database.model.AssetLabelRelation
import ist.civil.compose.identity.Identity
import ist.civil.compose.repository.AssetRegister
import ist.civil.compose.repository.AssetRepository
import ist.civil.compose.repository.LabelEntry
import kotlin.time.Clock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** The register of assets in `civilist-product.db` (docs/asset-management.md, Phase 2). */
class DatabaseAssetRepository(
    private val database: CivilistProductDatabase,
    private val activeIdentity: StateFlow<Identity?>,
    private val clock: Clock = Clock.System,
) : AssetRepository {
    private val dao get() = database.assetDao()

    override val ownerPubKey: HexKey? get() = activeIdentity.value?.nostrPublicKey

    private fun owner(): HexKey = ownerPubKey ?: throw IllegalStateException("No profile is open")

    /** Opens the cipher before a transaction, so nothing inside one has to open a reader. */
    private suspend fun ready() {
        database.secretCipherHolder.ensureReady(database)
    }

    private suspend fun <T> transaction(owner: HexKey, block: suspend () -> T): T =
        database.withWriteTransaction(owner, block = block)

    override fun newId(): String = RandomInstance.bytes(32).toHexKey()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeRegister(): Flow<AssetRegister> =
        activeIdentity.map { it?.nostrPublicKey }.flatMapLatest { owner ->
            if (owner == null) {
                flowOf(AssetRegister(ownerPubKey = null))
            } else {
                combine(
                    dao.observeAssets(owner),
                    dao.observeCategories(owner),
                    dao.observeLabels(owner),
                    dao.observeLabelRelations(owner),
                    dao.observeAttestations(owner),
                ) { assets, categories, labels, relations, attestations ->
                    AssetRegister(
                        ownerPubKey = owner,
                        assets = assets.map { AssetRecord.fromEntity(it) }.sortedBy { it.name.lowercase() },
                        categories = categories.map { CategoryNode(it.id, it.name, it.parentId, it.position) },
                        labels = labels.map { LabelEntry(it.id, it.name) }.sortedBy { it.name.lowercase() },
                        labelIdsByAsset = relations.groupBy({ it.assetId }, { it.labelId }).mapValues { it.value.toSet() },
                        attestationsByAsset = attestations.groupBy { it.assetId },
                    )
                }
            }
        }

    override suspend fun register(): AssetRegister {
        val owner = ownerPubKey ?: return AssetRegister(ownerPubKey = null)
        ready()
        return AssetRegister(
            ownerPubKey = owner,
            assets = dao.getAssets(owner).map { AssetRecord.fromEntity(it) }.sortedBy { it.name.lowercase() },
            categories = dao.getCategories(owner).map { CategoryNode(it.id, it.name, it.parentId, it.position) },
            labels = dao.getLabels(owner).map { LabelEntry(it.id, it.name) }.sortedBy { it.name.lowercase() },
            labelIdsByAsset = dao.getLabelRelations(owner).groupBy({ it.assetId }, { it.labelId }).mapValues { it.value.toSet() },
            attestationsByAsset = dao.getAssets(owner).associate { it.id to dao.getAttestations(owner, it.id) }.filterValues { it.isNotEmpty() },
        )
    }

    private suspend fun tree(owner: HexKey): CategoryTree = CategoryTree(
        dao.getCategories(owner).map { CategoryNode(it.id, it.name, it.parentId, it.position) },
        dao.getAssets(owner).map { ist.civil.compose.assets.AssetPlacement(it.id, it.categoryId, it.quantity.toIntOrNull() ?: 1) },
    )

    override suspend fun saveAsset(record: AssetRecord, labelIds: Set<String>) {
        val owner = owner()
        require(record.ownerPubKey == owner) { "an asset is saved into its owner's register only" }
        transaction(owner) {
            val existing = dao.getAsset(owner, record.id)
            val categoryId = record.categoryId?.takeIf { dao.getCategory(owner, it) != null }
            val entity = record.copy(categoryId = categoryId, createdAt = existing?.createdAt ?: record.createdAt).toEntity()
            if (existing == null) {
                dao.insertAsset(entity)
            } else {
                dao.upsertAsset(entity)
            }
            replaceLabels(owner, record.id, labelIds)
        }
    }

    private suspend fun replaceLabels(owner: HexKey, assetId: String, labelIds: Set<String>) {
        val known = dao.getLabels(owner).map { it.id }.toSet()
        val current = dao.getLabelRelations(owner).filter { it.assetId == assetId }.map { it.labelId }.toSet()
        val wanted = labelIds intersect known
        (current - wanted).forEach { dao.removeLabel(owner, assetId, it) }
        (wanted - current).forEach { dao.addLabel(AssetLabelRelation(assetId, it)) }
    }

    override suspend fun deleteAsset(assetId: String): Boolean {
        val owner = owner()
        return transaction(owner) { dao.deleteAsset(owner, assetId) > 0 }
    }

    override suspend fun moveAsset(assetId: String, categoryId: String?): Boolean {
        val owner = owner()
        return transaction(owner) {
            if (categoryId != null && dao.getCategory(owner, categoryId) == null) return@transaction false
            dao.moveAsset(owner, assetId, categoryId, clock.now()) > 0
        }
    }

    override suspend fun createCategory(name: String, parentId: String?): String {
        val owner = owner()
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "a category has a name" }
        val id = newId()
        transaction(owner) {
            val parent = parentId?.takeIf { dao.getCategory(owner, it) != null }
            val now = clock.now()
            dao.insertCategory(
                AssetCategory(
                    id = id,
                    ownerPubKey = owner,
                    name = trimmed,
                    parentId = parent,
                    position = tree(owner).nextPosition(parent),
                    createdAt = now,
                    updatedAt = now,
                ),
            )
        }
        return id
    }

    override suspend fun renameCategory(categoryId: String, name: String): Boolean {
        val owner = owner()
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        return transaction(owner) {
            val existing = dao.getCategory(owner, categoryId) ?: return@transaction false
            dao.upsertCategory(existing.copy(name = trimmed, updatedAt = clock.now()))
            true
        }
    }

    override suspend fun moveCategory(categoryId: String, newParent: String?): Boolean {
        val owner = owner()
        return transaction(owner) {
            val tree = tree(owner)
            if (!tree.canMove(categoryId, newParent)) return@transaction false
            if (tree.parentOf(categoryId) == newParent) return@transaction true
            dao.moveCategory(owner, categoryId, newParent, tree.nextPosition(newParent), clock.now()) > 0
        }
    }

    override suspend fun deleteCategory(categoryId: String): DeletePlan? {
        val owner = owner()
        return transaction(owner) {
            val plan = tree(owner).deletePlan(categoryId) ?: return@transaction null
            val now = clock.now()
            dao.reassignAssets(owner, categoryId, plan.movesTo, now)
            dao.reparentChildren(owner, categoryId, plan.movesTo, now)
            dao.deleteCategory(owner, categoryId)
            plan
        }
    }

    override suspend fun createLabel(name: String): String {
        val owner = owner()
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "a label has a name" }
        val id = newId()
        transaction(owner) {
            dao.insertLabel(AssetLabel(id = id, ownerPubKey = owner, name = trimmed, createdAt = clock.now()))
        }
        return id
    }

    override suspend fun renameLabel(labelId: String, name: String): Boolean {
        val owner = owner()
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        return transaction(owner) {
            val existing = dao.getLabels(owner).firstOrNull { it.id == labelId } ?: return@transaction false
            dao.upsertLabel(existing.copy(name = trimmed))
            true
        }
    }

    override suspend fun deleteLabel(labelId: String): Boolean {
        val owner = owner()
        return transaction(owner) { dao.deleteLabel(owner, labelId) > 0 }
    }

    override suspend fun setLabels(assetId: String, labelIds: Set<String>) {
        val owner = owner()
        transaction(owner) {
            if (dao.getAsset(owner, assetId) == null) return@transaction
            replaceLabels(owner, assetId, labelIds)
        }
    }
}
