package ist.civil.compose.assets

/** A category as the tree needs it: its place, not its timestamps. */
data class CategoryNode(
    val id: String,
    val name: String,
    val parentId: String?,
    val position: Int = 0,
)

/** Where an asset is filed, and how many of it there are. */
data class AssetPlacement(
    val assetId: String,
    val categoryId: String?,
    val quantity: Int = 1,
)

/**
 * How many assets a category holds (docs/asset-management.md, D15). [direct] are filed in it,
 * [total] are in it or any category below it. [units] is [total]'s quantities summed: four chairs
 * in one row are one asset and four units.
 */
data class CategoryCount(val direct: Int, val total: Int, val units: Int)

/** A category in display order, with how deep it sits. */
data class TreeRow(val node: CategoryNode, val depth: Int)

/** What deleting a category does, stated before it is done (D10). */
data class DeletePlan(
    val categoryId: String,
    /** Where its sub-categories and assets go. Null is the top level, or *Uncategorised*. */
    val movesTo: String?,
    val assetsMoved: Int,
    val subCategoriesMoved: Int,
)

/**
 * A person's categories as a tree, with the counts, moves and paths the screens need
 * (docs/asset-management.md, Phase 2).
 *
 * Built from flat lists and never trusting them: a category whose parent is missing is treated as
 * top level, and a cycle -- which the repository never writes, but a database edited by hand could
 * hold -- is broken where it is found rather than walked forever.
 */
class CategoryTree(categories: List<CategoryNode>, assets: List<AssetPlacement>) {
    private val byId: Map<String, CategoryNode> = categories.associateBy { it.id }
    private val placements = assets

    /** Each category's parent, as the tree uses it: missing parents and cycles cut to the top. */
    private val parentOf: Map<String, String?> = run {
        val parents = HashMap<String, String?>()
        for (node in categories) {
            parents[node.id] = node.parentId?.takeIf { it in byId && it != node.id }
        }
        // Break cycles: walk up from each node, and cut the first edge that returns to the path.
        for (start in categories.map { it.id }) {
            val seen = LinkedHashSet<String>()
            var current: String? = start
            while (current != null) {
                if (!seen.add(current)) {
                    // `current` closes a loop: make the node that pointed to it top level.
                    val last = seen.last()
                    parents[last] = null
                    break
                }
                current = parents[current]
            }
        }
        parents
    }

    private val childrenOf: Map<String?, List<CategoryNode>> =
        categories.groupBy { parentOf[it.id] }
            .mapValues { (_, nodes) -> nodes.sortedWith(compareBy<CategoryNode> { it.position }.thenBy { it.name.lowercase() }.thenBy { it.id }) }

    fun node(id: String): CategoryNode? = byId[id]

    /** The parent the tree places [id] under, after missing parents and cycles are cut. */
    fun parentOf(id: String): String? = parentOf[id]

    fun children(id: String?): List<CategoryNode> = childrenOf[id].orEmpty()

    /** Every category below [id], not including it. */
    fun descendants(id: String): Set<String> {
        val out = LinkedHashSet<String>()
        val stack = ArrayDeque(children(id).map { it.id })
        while (stack.isNotEmpty()) {
            val next = stack.removeLast()
            if (out.add(next)) stack.addAll(children(next).map { it.id })
        }
        return out
    }

    /** The whole tree, depth first, siblings by position then name. */
    fun rows(): List<TreeRow> {
        val out = ArrayList<TreeRow>()
        fun visit(parent: String?, depth: Int) {
            for (child in children(parent)) {
                out += TreeRow(child, depth)
                visit(child.id, depth + 1)
            }
        }
        visit(null, 0)
        return out
    }

    /** The names from the root down to [id], for *Vehicles › Cars*. Empty for an unknown id. */
    fun pathOf(id: String): List<String> {
        val names = ArrayList<String>()
        var current: String? = id
        while (current != null) {
            val node = byId[current] ?: break
            names += node.name
            current = parentOf[current]
        }
        return names.reversed()
    }

    /**
     * Each category's counts, and *Uncategorised*'s under the null key. An asset filed in a
     * category this tree does not know counts as uncategorised, which is where the database's
     * `SET_NULL` would put it.
     */
    fun counts(): Map<String?, CategoryCount> {
        val directCount = HashMap<String?, Int>()
        val directUnits = HashMap<String?, Int>()
        for (p in placements) {
            val key = p.categoryId?.takeIf { it in byId }
            directCount[key] = (directCount[key] ?: 0) + 1
            directUnits[key] = (directUnits[key] ?: 0) + p.quantity
        }
        val out = HashMap<String?, CategoryCount>()
        for (id in byId.keys) {
            val all = descendants(id) + id
            out[id] = CategoryCount(
                direct = directCount[id] ?: 0,
                total = all.sumOf { directCount[it] ?: 0 },
                units = all.sumOf { directUnits[it] ?: 0 },
            )
        }
        val uncategorised = directCount[null] ?: 0
        out[null] = CategoryCount(uncategorised, uncategorised, directUnits[null] ?: 0)
        return out
    }

    /** The assets in [categoryId] or below it; null is *Uncategorised* alone. */
    fun assetsUnder(categoryId: String?): Set<String> {
        if (categoryId == null) return placements.filter { it.categoryId == null || it.categoryId !in byId }.map { it.assetId }.toSet()
        val all = descendants(categoryId) + categoryId
        return placements.filter { it.categoryId in all }.map { it.assetId }.toSet()
    }

    /**
     * Whether [categoryId] can be moved under [newParent] (null is the top level): never under
     * itself or anything below it, which is the only way a tree becomes a loop.
     */
    fun canMove(categoryId: String, newParent: String?): Boolean {
        if (categoryId !in byId) return false
        if (newParent == null) return true
        if (newParent !in byId) return false
        return newParent != categoryId && newParent !in descendants(categoryId)
    }

    /** The places [categoryId] can be moved to, top level first. */
    fun moveTargets(categoryId: String): List<TreeRow> {
        val excluded = descendants(categoryId) + categoryId
        return rows().filter { it.node.id !in excluded }
    }

    /** What deleting [categoryId] moves, and where (D10). */
    fun deletePlan(categoryId: String): DeletePlan? {
        if (categoryId !in byId) return null
        return DeletePlan(
            categoryId = categoryId,
            movesTo = parentOf[categoryId],
            assetsMoved = placements.count { it.categoryId == categoryId },
            subCategoriesMoved = children(categoryId).size,
        )
    }

    /** The position a category takes when it is added or moved to the end of [parentId]'s children. */
    fun nextPosition(parentId: String?): Int = (children(parentId).maxOfOrNull { it.position } ?: -1) + 1
}
