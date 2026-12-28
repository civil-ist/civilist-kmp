package ist.civil.compose.goals

import ist.civil.compose.database.model.ActionKind
import kotlin.test.Test
import kotlin.test.assertEquals

/** Phase 8: the thread's chart as text, in the list view's order, empty slots left out. */
class GoalTextTest {
    private val words = GoalTextWords(
        why = { "Why: $it" },
        measure = { "You'll know when: $it" },
        serves = { "Serves: $it" },
        obstacles = { "In the way: $it" },
        byDate = { "By $it" },
        withKind = { title, kind -> "$title ($kind)" },
        task = "task",
        taskDone = "task, done",
        routine = "daily routine",
    )

    @Test
    fun `the thread's chart as text`() {
        val goal = Ow64Fixtures.goal().copy(serves = "The team", targetDate = "2029-10-01")
        val actions = Ow64Fixtures.karmaActions().mapIndexed { i, a ->
            when (i) {
                1 -> a.copy(kind = ActionKind.ROUTINE)
                3 -> a.copy(kind = ActionKind.TASK, doneOn = "2026-12-20")
                else -> a
            }
        }
        val pillars = Ow64Fixtures.pillars().filter { it.position in setOf(0, Ow64Fixtures.KARMA) }

        val text = Ow64Chart(goal, pillars, actions).outline().asText(words)

        assertEquals(
            """
            #1 pick, 8 teams
            By 2029-10-01
            Serves: The team

            1. Body

            7. Karma
               - Respect umpires
               - Pick up litter (daily routine)
               - Be positive
               - Be someone people want to support (task, done)
            """.trimIndent() + "\n",
            text,
        )
    }
}
