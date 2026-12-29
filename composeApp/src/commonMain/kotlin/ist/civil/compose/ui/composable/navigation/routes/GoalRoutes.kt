package ist.civil.compose.ui.composable.navigation.routes

import kotlinx.serialization.Serializable
import mobi.giza.compose.ui.composable.navigation.routes.Route

/** A person's goals (docs/harada-method.md). */
@Serializable
data class GoalsRoute(
    val activeUserPublicKey: String,
): Route()

/** Adding a goal ([goalId] null), or editing one. */
@Serializable
data class EditGoalRoute(
    val activeUserPublicKey: String,
    val goalId: String? = null,
): Route()

/** One goal's chart, as the grid or the list (Phases 4a and 4b). */
@Serializable
data class GoalRoute(
    val activeUserPublicKey: String,
    val goalId: String,
): Route()

/** The routine check sheet for [day] (ISO 8601), today when null (Phase 5). */
@Serializable
data class TodayRoute(
    val activeUserPublicKey: String,
    val day: String? = null,
): Route()

/** The month sheet: every routine against every day of the month (Phase 5). */
@Serializable
data class MonthSheetRoute(
    val activeUserPublicKey: String,
): Route()

/** The journal, newest first (Phase 6). */
@Serializable
data class JournalRoute(
    val activeUserPublicKey: String,
): Route()

/** One day's journal entry (Phase 6). */
@Serializable
data class JournalEntryRoute(
    val activeUserPublicKey: String,
    val day: String,
): Route()
