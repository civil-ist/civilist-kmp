package ist.civil.compose.assets

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** docs/asset-management.md, Phase 2: the tree, its counts, and the moves that keep it a tree. */
class CategoryTreeTest {
    // Home > Kitchen > Appliances > Small > Coffee, and Vehicles > Cars beside it.
    private val categories = listOf(
        CategoryNode("home", "Home", null, 0),
        CategoryNode("kitchen", "Kitchen", "home", 0),
        CategoryNode("appliances", "Appliances", "kitchen", 0),
        CategoryNode("small", "Small", "appliances", 0),
        CategoryNode("coffee", "Coffee", "small", 0),
        CategoryNode("vehicles", "Vehicles", null, 1),
        CategoryNode("cars", "Cars", "vehicles", 0),
    )

    private val assets = listOf(
        AssetPlacement("grinder", "coffee"),
        AssetPlacement("kettle", "small"),
        AssetPlacement("chairs", "kitchen", quantity = 4),
        AssetPlacement("corolla", "cars"),
        AssetPlacement("bakkie", "vehicles"),
        AssetPlacement("painting", null),
        AssetPlacement("lost", "no-such-category"),
    )

    private val tree = CategoryTree(categories, assets)

    @Test
    fun `counts include every level below`() {
        val counts = tree.counts()
        assertEquals(CategoryCount(direct = 0, total = 3, units = 6), counts["home"])
        assertEquals(CategoryCount(direct = 1, total = 3, units = 6), counts["kitchen"])
        assertEquals(CategoryCount(direct = 1, total = 2, units = 2), counts["small"])
        assertEquals(CategoryCount(direct = 1, total = 1, units = 1), counts["coffee"])
        assertEquals(CategoryCount(direct = 1, total = 2, units = 2), counts["vehicles"])
        // An asset in a category the tree does not know counts as uncategorised.
        assertEquals(CategoryCount(direct = 2, total = 2, units = 2), counts[null])
    }

    @Test
    fun `four chairs in one row are one asset and four units`() {
        val counts = CategoryTree(categories, listOf(AssetPlacement("chairs", "kitchen", 4))).counts()
        assertEquals(1, counts["kitchen"]!!.total)
        assertEquals(4, counts["kitchen"]!!.units)
    }

    @Test
    fun `a move that would make a loop is refused`() {
        assertFalse(tree.canMove("kitchen", "kitchen"))
        assertFalse(tree.canMove("kitchen", "coffee"))
        assertFalse(tree.canMove("home", "small"))
        assertTrue(tree.canMove("kitchen", "vehicles"))
        assertTrue(tree.canMove("coffee", null))
        assertFalse(tree.canMove("kitchen", "no-such-category"))
        assertEquals(
            listOf("vehicles", "cars"),
            tree.moveTargets("home").map { it.node.id },
            "a category's own subtree is never offered",
        )
    }

    @Test
    fun `deleting a middle category moves its contents up, and the totals above do not change`() {
        val plan = tree.deletePlan("appliances")!!
        assertEquals("kitchen", plan.movesTo)
        assertEquals(0, plan.assetsMoved)
        assertEquals(1, plan.subCategoriesMoved)

        val after = CategoryTree(
            categories.filter { it.id != "appliances" }.map { if (it.parentId == "appliances") it.copy(parentId = "kitchen") else it },
            assets,
        )
        assertEquals(tree.counts()["home"], after.counts()["home"])
        assertEquals(tree.counts()["kitchen"], after.counts()["kitchen"])
        assertEquals(listOf("Home", "Kitchen", "Small", "Coffee"), after.pathOf("coffee"))
    }

    @Test
    fun `a top-level category's contents go to the top and to uncategorised`() {
        val plan = tree.deletePlan("vehicles")!!
        assertEquals(null, plan.movesTo)
        assertEquals(1, plan.assetsMoved)
        assertEquals(1, plan.subCategoriesMoved)
    }

    @Test
    fun `rows are depth first, and paths read from the root`() {
        assertEquals(
            listOf("home" to 0, "kitchen" to 1, "appliances" to 2, "small" to 3, "coffee" to 4, "vehicles" to 0, "cars" to 1),
            tree.rows().map { it.node.id to it.depth },
        )
        assertEquals(listOf("Vehicles", "Cars"), tree.pathOf("cars"))
        assertEquals(setOf("grinder", "kettle", "chairs"), tree.assetsUnder("kitchen"))
        assertEquals(setOf("painting", "lost"), tree.assetsUnder(null))
    }

    @Test
    fun `a cycle written by hand is broken, not walked forever`() {
        val looped = CategoryTree(
            listOf(CategoryNode("a", "A", "b"), CategoryNode("b", "B", "a"), CategoryNode("c", "C", "missing")),
            listOf(AssetPlacement("x", "a")),
        )
        assertEquals(3, looped.rows().size, "every category is still shown once")
        assertEquals(1, looped.counts()["a"]!!.total)
        assertEquals(null, looped.parentOf("c"), "a missing parent is the top level")
    }
}
