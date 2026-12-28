package ist.civil.compose.goals

/**
 * How a goal's chart is shown (docs/harada-method.md, D17, D18): the OW64 grid, or the same chart as
 * a collapsible list. Remembered per profile in a `ProductSetting`; the grid until changed.
 */
enum class GoalView(val stored: String) {
    GRID("grid"),
    LIST("list");

    companion object {
        const val SETTING_KEY = "goals.view"

        /** An unknown or missing value reads as the grid. */
        fun fromStored(value: String?): GoalView = entries.firstOrNull { it.stored == value } ?: GRID
    }
}
