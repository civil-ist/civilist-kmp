package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import ist.civil.compose.database.model.GoalAction

/** The words [asText] needs, from the string catalogue, so the text reads in the person's language. */
data class GoalTextWords(
    /** Each takes the value: "Why: %1$s" and so on. */
    val why: (String) -> String,
    val measure: (String) -> String,
    val serves: (String) -> String,
    val obstacles: (String) -> String,
    val byDate: (String) -> String,
    /** An action and its kind's words: "%1$s (%2$s)". */
    val withKind: (String, String) -> String,
    val task: String,
    val taskDone: String,
    val routine: String,
)

/**
 * A goal as plain text, for the person to put where they choose (docs/harada-method.md, Phase 8,
 * O4): the goal and its prompts, then each pillar with its actions in the list view's order, tasks
 * and routines marked. Empty slots are left out. Nothing here sends it anywhere.
 */
fun Ow64Outline.asText(words: GoalTextWords): String = buildString {
    appendLine(goal.title)
    goal.targetDate?.let { appendLine(words.byDate(it)) }
    goal.why?.let { appendLine(words.why(it)) }
    goal.measure?.let { appendLine(words.measure(it)) }
    goal.serves?.let { appendLine(words.serves(it)) }
    goal.obstacles?.let { appendLine(words.obstacles(it)) }
    for (node in pillars) {
        val pillar = node.pillar ?: continue
        appendLine()
        appendLine("${node.position + 1}. ${pillar.title}")
        for (slot in node.actions) {
            val action = slot.action ?: continue
            appendLine("   - ${action.shown(words)}")
        }
    }
}.trimEnd() + "\n"

private fun GoalAction.shown(words: GoalTextWords): String = when (kind) {
    ActionKind.IDEA -> title
    ActionKind.TASK -> words.withKind(title, if (doneOn != null) words.taskDone else words.task)
    ActionKind.ROUTINE -> words.withKind(title, words.routine)
}
