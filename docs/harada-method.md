# Goals on a profile: the Harada Method and Open Window 64

A plan for one person to keep their goals on their own profile, on their own device, worked the
way the Harada Method works them:

1. **A goal is one long-term aim, meaningful and specific.** A title, why it matters, how the
   person will know they have reached it, by when, who else it serves, and what stands in their
   way. A profile holds a list of them, and one is the goal they are working on now.
2. **Each goal is an Open Window 64 (OW64).** A 9 × 9 grid with the goal in the middle. The eight
   cells around it are the eight pillars the goal stands on. Each pillar is the middle of its own
   3 × 3 block, and the eight cells around it are eight concrete actions: 64 in all.
3. **Some actions become daily routines, and the person ticks them off and reflects each day.**
   An action can stay an idea, become a one-off task with a done mark, or become a routine with a
   schedule. Routines due today make a check sheet. A short journal entry closes the day.

**Built, Phases 0 to 8, on `CivilistProductDatabase` v2, without a feature flag**, pending the
device run (Phase 10). Phase 9 (reminders) waits on a giza-kmp seam. After the second signed review the whole `jvmTest` is 213/213, 100 of them goals', and
`./gradlew check` is green. Drafted on 2026-12-28 against
`93d8f1ee` (`civilist`), giza-kmp `86bd2b9f`. The owner's decisions O1 to O5 were built as this plan
recommends them: nothing published, nothing signed, export as text by hand, no Today tab, and
reminders left to Phase 9. *What the plan said, and what it turned out to be* records where the
build chose differently.

## The method, as the source tells it

The request linked an X thread (pasted into the conversation, since X would not serve it). In
short: Takashi Harada, a junior high track coach, built the method and took a team from last of
380 schools to first in its region within three years, and kept it there for six more. Shohei
Ohtani filled in a chart with it as a high school freshman, with one goal in the middle: to be the
first draft pick of eight NPB teams. Around it were eight pillars: body, control, sharpness,
speed, pitch variance, personality, karma, and mental toughness. Each pillar broke into eight
actions or routines; under karma he wrote things like respecting umpires, picking up litter,
being positive, and being someone people want to support.

Four things the thread says that the plan takes as requirements:

- **The chart is 64 actions around eight pillars around one goal.** The thread calls it "an 8x8
  grid"; drawn out it is 9 × 9, because each 3 × 3 block repeats its pillar in the middle, and the
  64 are the action cells. The plan draws the 9 × 9 and counts the 64 (*The grid*).
- **Actions are tasks or daily routines.** D7.
- **The method makes you look at your weaknesses, and puts service to others at its heart.**
  Two prompts on the goal itself: *Who else does this serve?* and *What stands in your way?*
  (D16). A pillar like karma, made of how one treats others, is exactly what the grid is for.
- **Daily execution and accountability**: a daily diary and a routine check sheet. Phases 5 and
  6. Accountability here is to oneself, through an honest record; accountability to someone else
  is O1 and *A coach or mentor*.

## Where it stands

| phase | commit | checked |
|---|---|---|
| 0 | `01373ee2` | `GoalPremiseJvmTest` 3/3: a day from an injected clock and zone, a tick's day surviving a change of zone, the cipher on empty and long non-ASCII text bound to its row |
| 1 | `784041dc` | `GoalDaoJvmTest` 7/7, `CivilistProductDatabaseMigrationJvmTest` 1/1 (a sealed v1 register opens at v2), `CivilistProductDatabaseJvmTest` 17/17 with the v2 schema checked; `asset-audit.sh` refuses a network import under `goals/` |
| 2 | `9bdd507f` | `Ow64GridTest` 8/8, `Ow64OutlineTest` 4/4, `RoutineStatsTest` 6/6, `GoalDraftTest` 5/5, `TodaySheetTest` 3/3, `DatabaseGoalRepositoryJvmTest` 10/10 |
| 3 | `c2a777a0` | `GoalScreensJvmTest` 6/6 |
| 4a | `a1a3e35e` | `GoalGridJvmTest` 5/5, one a composition at 360 wide; 6/6 with marking a task done from its sheet |
| 4b | `c6889bcb` | `GoalListJvmTest` 5/5, one a composition at 360 wide |
| 5 | `5b96acd4` | `MonthSheetTest` 2/2, `TodayScreensJvmTest` 3/3 |
| 6 | `3fcb3673` | `JournalScreensJvmTest` 5/5 |
| 7 | `5a714502` | `ForgetGoalsJvmTest` 1/1 through the library's forget path, `GoalPaneJvmTest` 5/5 at 1200 and 400 wide |
| 8 | `85de7517` | `GoalTextTest` 1/1 |
| 9 | not done | O3: needs a giza-kmp seam for a host's scheduled notification first |
| 10 | part | **Android, a moto g 5G (2024), on 2026-12-29**: updating an existing debug install (product database v1 to v2), adding a goal with every prompt, pillars, ideas and routines, the grid, whole grid and list, ticking today, the month sheet, a journal entry, and all of it surviving a force-stop. It found two bugs, fixed in the next commit: system back swallowed in the list view, and the month sheet opening on the 1st. Desktop, iOS, TalkBack and a wide window are not checked |

Paths starting `K/` are under `composeApp/src/commonMain/kotlin/ist/civil/compose/`. Paths
starting `G/` are the library's, under `giza-kmp/`.

Read these first:

- [asset-management.md](./asset-management.md). The register of assets is the template: the same
  database, the same encryption at rest, the same seams into the library, the same shape of
  screens and tests. Where this plan says *as the register does*, that document says how.
- [multiple-profiles.md](./multiple-profiles.md) for why every row carries its owner.
- [material-design-conformance.md](./material-design-conformance.md) for the rules every screen
  follows, and the M3 audit's budgets.

---

## The headline: a goal is private, and stays on the device

A person's goals say what they want, what they fear they lack, and what they do every day. That is
more personal than a register of what they own, and it is just as permanent on a relay. Nothing
about the method needs a network: the person is the audience, and the habit is the point.

So goals live in `CivilistProductDatabase` (`civilist-product.db`), never in the library's
`aux.db` (D4 of giza-library), encrypted at rest field by field with the product database's own
`DatabaseSecretCipher`, the way the register's are (asset-management D12). Nothing under `K/goals/`
imports from the network, the agent bridge or the bunker, and the audit that already holds the
register to that (`docs/scripts/asset-audit.sh`) holds goals to it too (Phase 1).

*On their profile* means the signed-in profile's **Profile** screen, through the library's
`HostProfileAction` seam: a **Goals** row beside **Assets**. It does not mean the person's public
nostr profile (kind 0) or a note on a relay. Publishing a goal is O1, an owner's decision, and the
plan recommends against it.

Nothing is signed (D2). A goal is not a claim to anyone, so a signature would prove nothing anyone
needs proved. This also means read-only (npub) profiles get goals (D3).

## How the method maps onto the app

| the method | here | |
|---|---|---|
| The single long-term goal | `Goal` | a list of them, one marked **Focus** (D1) |
| Its meaning, its measure, its deadline | `why`, `measure`, `targetDate` | all optional except the title (D5) |
| Service to others, and one's weaknesses | `serves`, `obstacles` | optional, but on the form, not hidden (D16) |
| OW64, the 9 × 9 grid | `Ow64Grid`, a pure function from a goal to 81 cells | not stored as a grid: positions are (D6) |
| The same chart as an outline | `Ow64Outline`, a pure function from a goal to a tree | the **List** view, one toggle away from the grid (D17) |
| 8 pillars around the centre | `GoalPillar`, positions 0 to 7 | |
| 64 actions, 8 per pillar | `GoalAction`, positions 0 to 7 within a pillar | |
| Tasks and routines among the actions | `GoalAction.kind`: idea, task or routine | D7 |
| The routine check sheet | `RoutineCheck`, one row per routine per day ticked | the **Today** screen and the month sheet (Phase 5) |
| The daily journal | `JournalEntry`, one per profile per day | Phase 6 |

## What a person sees

From their **Profile** screen, a **Goals** row under **Assets**, for every profile (D3). The row
says *Goals*; giving it the focus goal's title, or *Set your first goal*, as supporting text waits
on a library seam (giza-kmp#199; see *What the plan said*).

**Goals** opens a screen with:

- **Today** at the top, when any routine is due today: *3 of 5 routines done*, which opens the
  check sheet. A journal chip beside it says *Write today's entry* or *Journal written*.
- The focus goal as a card: its title, its target date and how long is left, the grid's
  completeness (*41 of 64 actions*), and this week's routine rate.
- The other active goals, then **Achieved** and **Archived** as collapsed sections.

A floating action button adds a goal. The app bar has **Journal**.

**Adding a goal** is a short form: the goal (required), *Why it matters to you*, *How you'll know
you've reached it*, *By when*, *Who else does this serve?* and *What stands in your way?*. Each
prompt but the first has one line of supporting text saying what it is for, from the method.
**Save** takes the person straight to the empty grid, because
the grid is the method, and a goal with no pillars is only a wish.

**A goal's page** shows its chart one of two ways, chosen by a segmented button under the app
bar: **Grid** and **List** (D17). The choice is remembered for the profile (D18). Switching keeps
the person's place: the block zoomed into in the grid is the pillar opened and scrolled to in the
list, and the other way round.

**The grid** is the OW64. On a phone it opens on the middle block, 3 × 3, readable: the goal
in the centre and the eight pillars around it, each showing how many of its eight actions are
filled in (*Mental toughness · 5/8*). Tapping a pillar zooms to its block: the pillar in the centre and
its eight actions around it. **Whole grid**, in the app bar while the grid is showing, shows all 81 cells, small, for the
picture of it; it scrolls and zooms, and tapping any cell zooms to that cell's block. From
`Breakpoint.Expanded` up the whole grid is the default, with the chosen block's details beside it
(Phase 7).

**The list** is the same chart as an outline, for reading top to bottom, on a narrow phone, or
with a screen reader:

```
#1 pick, 8 teams                                    4 of 64 actions
  ▸ Body                                            0/8
  ▸ Control                                         0/8
  …
  ▾ Karma                                           4/8 · 0 routines
        Respect umpires
        Pick up litter
        Be positive
        Be someone people want to support
        Add action
        Add action
        Add action
        Add action
  ▸ Mental toughness                                0/8
```

The goal is at the top and always open, with its completeness, and its why, measure, who it
serves and what stands in its way under it, folded to one line each. Under it come the eight
pillars in position order. Each opens and closes, and shows how many of its eight actions are
filled in, and how many are routines. Opened, a pillar lists its eight actions in position order,
each with the same mark as in the grid (idea, task, routine). **Expand all** and **Collapse all**
are in the overflow menu. Pillars start closed, and which ones are open is remembered while the
page is, not stored (D19).

Empty slots stay in the list, as in the grid: a missing pillar is an *Add pillar* row with
nothing under it, a missing action an *Add action* row. A chart with gaps should look like one,
in either view.

An empty cell reads *Add pillar* or *Add action*. A block whose pillar is empty offers only
*Add pillar* in its middle: an action belongs to a pillar, in the data as on paper.
A filled action cell carries a small mark for what it is: nothing for an idea, a check box for a
task (filled when done), a repeat mark for a routine.

**Editing a cell**, from either view, opens the same bottom sheet: in the grid by tapping a
cell, in the list by tapping an action row or a pillar's edit button (tapping a pillar row itself
opens or closes it). The sheet has the text, and for an action, **What is it?** with three
choices: *Idea*, *Task*, *Routine*. A task can have a due date. A routine has a
schedule: every day, or chosen days of the week (D8). **Move to…** swaps it with another
position: another pillar's place around the goal, or another action's place in the same pillar.
**Clear** empties the cell; clearing a pillar with actions, or a routine with ticks, says what
will go first (D10).

The goal's overflow menu: **Edit goal**, **Make focus**, **Mark achieved**, **Archive**,
**Delete**.

**Today**, the check sheet: the routines due today across every active goal, grouped by goal, the
focus goal first, each with a check box. Below them, the tasks due today or overdue. A date
switcher moves to earlier days, so a routine forgotten last night can still be ticked (D9); it
stops at today. **This month** opens the month sheet: one row per routine, one column per day, a
tick, a blank, or a dash where the routine was not scheduled, and each row's rate and current
streak at its end.

**Journal**: today's entry first, then earlier days, newest first. An entry has three prompts:
*What went well*, *What to improve*, and *Plan for tomorrow*, and beside them, read-only, how many
of that day's routines were done. One entry per day (D11).

## Decisions

| | decision | why |
|---|---|---|
| D1 | A profile holds **any number of goals**, each with a status: **active**, **achieved** or **archived**. Exactly one active goal can be the **focus**, and the first goal made is the focus until the person chooses another | The request asks for a list. The method asks for one goal. A focus honours both: the list keeps a person's other aims and finished ones, and the focus is the one the profile row, the goals screen and the order of the check sheet put first. Nothing stops two active goals with routines, because people do run two, but the focus makes clear which one they are working |
| D2 | **Nothing is signed** | The register signs because a signed asset is a statement someone else may later check. A goal has no one to show it to, and a self-signed pledge proves only that the key said it. Signing a goal as a commitment is O2 |
| D3 | **Every profile has goals, read-only (npub) profiles too** (`requiresSigning = false`) | Without signing, nothing here needs a key. Rows are scoped by `ownerPubKey`, which a read-only profile has |
| D4 | Everything a person typed is **encrypted at rest** with the product database's `DatabaseSecretCipher`, bound to table, column and row id, as asset-management D12. Ids are generated on the device before the insert | A goal, a pillar called *Confidence after the divorce*, an action, a journal entry: these are the sensitive part. The file itself is not encrypted, only the columns, so a column in the clear is readable from a copied file |
| D5 | **What is in the clear**: ids, owner, status, focus, positions, kind, schedule, the dates of a check and of a journal entry, and created/updated times. A target date and a task's due date are typed, so they are encrypted | The clear columns are what SQL needs to order, scope and key rows. A check's day is the key of its row (D9) and reveals that something was done that day, not what. The days of the week a routine is scheduled say nothing without the routine's text |
| D6 | The grid is **positions, not cells**. A pillar has a position 0 to 7 in its goal, an action 0 to 7 in its pillar, each unique. `Ow64Grid` turns them into 81 cells (*The grid*, below) | Storing 81 cells would store each pillar twice (centre block and its own block), and let the two disagree. Positions make *the pillar in the top-left of the centre is the middle of the top-left block* true by construction |
| D7 | An action's **kind** is *idea* (the default), *task* or *routine*. A task has an optional due date and a `doneOn` date. A routine has a schedule and ticks. Changing a routine to anything else keeps its ticks, its days and the day it first became a routine until the action is cleared, so changing it back loses nothing: its history counts again | Harada's method separates one-off tasks from routines; the request asks for "a handful" of routines chosen from the 64, not all 64 tracked. Most cells stay ideas, the way a grid on paper does |
| D8 | A routine's **schedule** is every day, or a set of weekdays (`Mon…Sun` as a 7-bit mask). Nothing finer | Daily is the method. Weekdays cover *gym on Monday, Wednesday, Friday* without a recurrence engine. A rate counts only scheduled days, so a Saturday off is not a miss |
| D9 | A tick is a **`RoutineCheck(actionId, day)`** row, its presence the tick. `day` is a `LocalDate` in the device's time zone when it was ticked, and is never rewritten. Any past day can be ticked or unticked; a future day never | A check sheet is the person's own honest record, and forgetting to tick before bed is common. Ticking tomorrow is not a record of anything. A trip across time zones does not move yesterday's ticks |
| D10 | **Clearing never surprises.** Clearing a pillar clears its eight actions, and clearing a routine deletes its ticks, and the confirm dialog says so in numbers first: *This clears 6 actions and 41 ticks*. Deleting a goal deletes its pillars, actions and ticks, never its journal entries | Journal entries belong to the day, not the goal (D11), and outlive the goal they talk about. The rest is the goal's own structure |
| D11 | **One journal entry per profile per day**, not per goal | The diary in the method is daily reflection on how the day went. With several goals, an entry per goal per day is a chore nobody keeps. The entry shows the day's routine count across the active goals, as the check sheet counts them. *What went well* comes first on purpose: the thread credits the method with building confidence, and a record of what went right is how a diary does that |
| D12 | A routine's **rate** is ticks over scheduled days in a window (7 and 30 days, never before the routine was made); its **streak** is consecutive scheduled days ticked, ending at the latest scheduled day: today if it is ticked, otherwise the scheduled day before it, since today is not over. Both computed in Kotlin each time, never stored | Stored figures go stale the moment a past day is ticked (D9). One person's routines over a month are hundreds of rows |
| D13 | **No cap on routines**, with a hint past ten: *The method suggests a handful of routines. You have 14.* | The method's point is a small set kept, not a large set dropped. A hard cap would get in the way of someone who knows what they are doing |
| D14 | **Always on, no feature flag** (CLAUDE.md) | |
| D15 | **A cell's text is short**: up to 80 characters, shown in up to four lines in a block and three in the whole grid, with an ellipsis past that and the full text in its sheet. A goal's title up to 120; `why`, `measure`, `serves`, `obstacles` and journal prompts up to 2000 | A grid cell on a phone fits two or three words. Limits are enforced by the draft, not the schema |
| D16 | **Service and weaknesses are two prompts on the goal**: `serves` (*Who else does this serve?*) and `obstacles` (*What stands in your way?*). Optional, but shown open on the form, and the goal's page shows an empty one as a prompt to fill rather than hiding it | The thread puts both at the heart of the method, beside the grid. Making them required would block a person who wants to start with the grid and come back; hiding them behind *More* would make them the part nobody fills in. They are text the person reads back, not fields the app computes with |
| D17 | **Two views of one chart**: **Grid** and **List**, a segmented button under the app bar. Both are drawn from the same `Ow64Chart`, through `Ow64Grid` and `Ow64Outline`; editing, the kinds' marks, the sheet and its **Move to…** are the same in both. Nothing a person can do in one view is missing from the other | The grid is the method's picture: the whole plan at a glance, directions and all. The list is how most people read and edit a plan, and how a screen reader gets through 81 cells without a 9 × 9 table. Two drawings of one model cannot disagree about what is in the chart, and `Ow64OutlineTest` holds them to it |
| D18 | **The view is remembered per profile**, in a `ProductSetting` row (`goals.view` = `grid` or `list`), in the clear. **Grid** until changed | It is a preference, so it lasts across launches, and a profile's preferences go with the profile when it is forgotten, which a row in the product database does for free. A value of `grid` or `list` says nothing about the goals. Grid by default because it is the method; a person who prefers the list switches once |
| D19 | **In the list, pillars start closed**; which are open lives in the view model's saved state for as long as the page does, and is not stored. The goal row is always open. Empty slots are shown, not hidden | Eight closed pillars with their counts are the centre block, as a list: the first thing to see. Storing open/closed for every pillar of every goal is a schema for a habit nobody notices losing. Hiding empty slots would make a chart of 20 actions look finished |

### Owner's decisions

| | question | the plan's recommendation |
|---|---|---|
| O1 | Should a goal ever be **published**, as a note or on the kind 0 profile, for accountability? | **No.** The thread names accountability as the key, but the method's accountability is the daily check sheet and diary, and a coach who reads them; neither needs a relay. Everything here is private. If wanted later, a single **Share goal** that copies the goal's title and grid as text (O4) puts the person in charge of where it goes, without a relay path in the code |
| O2 | Should a goal be **signed as a pledge**, a dated statement in the person's key? | **No.** If yes: a local-only kind 30451 in `LocalOnlyKinds`, beside 30450, under the same guards and audit; signing gated on `LocalCanSign`, so read-only profiles keep goals and lose only the pledge |
| O3 | Should the app **remind** the person to do their routines and write their journal? | **Yes, as Phase 9.** It needs a library seam for a host's scheduled local notification (*Phase 9*), which is a giza-kmp PR first. The reminder never shows a goal's text |
| O4 | **Export**: copy a goal's grid as text, or save it as an image? | Text, by hand, to the clipboard with `ClipboardExpiry` (Phase 8). An image is later |
| O5 | A **Today** item in the navigation bar (`HostTopLevelDestination`) rather than only the profile row? | **Not yet.** The request says *on their profile*. If the check sheet is used daily and the profile row proves a tap too far, the seam exists and the change is small |

## The grid

Blocks of the 9 × 9 are numbered 0 to 8 row by row, and so are the cells inside a block. Block 4
and cell 4 are the middles. Eight positions map to the eight blocks or cells around a middle,
clockwise reading order:

```
P = [0, 1, 2, 3, 5, 6, 7, 8]        position p (0..7) → block or cell P[p]

centre block (4):   cell 4 = the goal;            cell P[p] = pillar p
block P[p]:         cell 4 = pillar p (repeated); cell P[a] = action a of pillar p

row = (block / 3) * 3 + cell / 3
col = (block % 3) * 3 + cell % 3
```

So a pillar sits in the centre block in the same direction as its own block sits in the grid:
pillar 0, top-left of the centre, is the middle of the top-left block. That is how OW64 is drawn
on paper, and it falls out of the positions (D6).

The thread's chart, with its pillars given positions in the order the thread lists them (not
necessarily where they sat on the original sheet). The centre block:

```
Body          Control             Sharpness
Speed         #1 pick, 8 teams    Pitch variance
Personality   Karma               Mental toughness
```

Karma is pillar 6, so it is at (5, 4) in the centre block and in the middle of block `P[6]` = 7,
bottom-middle, at (7, 4). Its first four actions fill that block's top row and left cell:

```
Respect umpires    Pick up litter     Be positive
Be someone people  Karma              ·
want to support
·                  ·                  ·
```

That is (6, 3), (6, 4), (6, 5) and (7, 3); the four empty cells read *Add action*. This chart is
the tests' fixture (Phase 2), because a real chart catches mistakes a chart of `A1`…`H8` hides.

```kotlin
sealed interface Ow64Cell {
    val row: Int; val col: Int
    data class Goal(...)                                              // (4, 4)
    data class Pillar(val position: Int, val pillar: GoalPillar?, val repeated: Boolean, ...)
    data class Action(val pillarPosition: Int, val position: Int, val action: GoalAction?, ...)
}
object Ow64Grid {
    fun cells(chart: Ow64Chart): List<Ow64Cell>                        // 81, row-major
    fun block(chart: Ow64Chart, block: Int): List<Ow64Cell>            // 9, for the zoomed view
    fun completeness(chart: Ow64Chart): Completeness                   // pillars n/8, actions n/64
}

/** The same chart as the List view draws it (D17): the goal, 8 pillar slots, 8 action slots each. */
data class Ow64Outline(val goal: Goal, val pillars: List<PillarNode>)  // always 8, by position
data class PillarNode(
    val position: Int, val pillar: GoalPillar?,                        // null = an Add pillar slot
    val actions: List<ActionSlot>,                                     // 8 if pillar != null, else empty
    val filled: Int, val routines: Int,
)
data class ActionSlot(val position: Int, val action: GoalAction?)      // null = an Add action slot
fun Ow64Chart.outline(): Ow64Outline
```

Both views locate a thing the same way, by (pillar position, action position), so keeping the
person's place across the toggle is a matter of passing that pair: a zoomed block is a pillar
position; an opened, scrolled-to pillar is the same number.

## The data

`CivilistProductDatabase` goes from version **1** to **2**: six new tables, nothing about the
register changes. Every table has `ownerPubKey` and an index on it; every query is scoped to the
active identity's key.

```kotlin
@Entity(indices = [Index("ownerPubKey")])
data class Goal(
    @PrimaryKey val id: String,              // 32 random bytes, hex
    val ownerPubKey: HexKey,
    val title: String,                       // encrypted
    val why: String?,                        // encrypted
    val measure: String?,                    // encrypted: how they'll know
    val serves: String?,                     // encrypted: who else it serves (D16)
    val obstacles: String?,                  // encrypted: what stands in the way (D16)
    val targetDate: String?,                 // encrypted: ISO 8601 date (D5)
    val status: GoalStatus,                  // ACTIVE, ACHIEVED, ARCHIVED
    val isFocus: Boolean,                    // at most one per owner, kept by the repository
    val position: Int,                       // order in the list
    val achievedAt: Instant?,
    val createdAt: Instant, val updatedAt: Instant,
)

@Entity(indices = [Index("ownerPubKey"), Index(value = ["goalId", "position"], unique = true)],
        foreignKeys = [ForeignKey(Goal::class, ["id"], ["goalId"], onDelete = CASCADE)])
data class GoalPillar(
    @PrimaryKey val id: String,
    val ownerPubKey: HexKey,
    val goalId: String,
    val position: Int,                       // 0..7 (D6)
    val title: String,                       // encrypted
    val createdAt: Instant, val updatedAt: Instant,
)

@Entity(indices = [Index("ownerPubKey"), Index(value = ["pillarId", "position"], unique = true)],
        foreignKeys = [ForeignKey(GoalPillar::class, ["id"], ["pillarId"], onDelete = CASCADE)])
data class GoalAction(
    @PrimaryKey val id: String,
    val ownerPubKey: HexKey,
    val pillarId: String,
    val position: Int,                       // 0..7
    val title: String,                       // encrypted
    val kind: ActionKind,                    // IDEA, TASK, ROUTINE (D7)
    val dueOn: String?,                      // encrypted: a task's ISO date
    val doneOn: String?,                     // encrypted: when a task was marked done
    val weekdays: Int?,                      // a routine's 7-bit mask; 0b1111111 = every day (D8)
    val routineSince: String?,               // ISO date the action became a routine, for D12's window
    val createdAt: Instant, val updatedAt: Instant,
)

@Entity(primaryKeys = ["actionId", "day"], indices = [Index("ownerPubKey")],
        foreignKeys = [ForeignKey(GoalAction::class, ["id"], ["actionId"], onDelete = CASCADE)])
data class RoutineCheck(
    val actionId: String,
    val day: String,                         // ISO date, in the clear (D5, D9)
    val ownerPubKey: HexKey,
    val checkedAt: Instant,
)

@Entity(indices = [Index("ownerPubKey"), Index(value = ["ownerPubKey", "day"], unique = true)])
data class JournalEntry(
    @PrimaryKey val id: String,
    val ownerPubKey: HexKey,
    val day: String,                         // ISO date, in the clear (D11)
    val wentWell: String?,                   // encrypted
    val toImprove: String?,                  // encrypted
    val tomorrow: String?,                   // encrypted
    val createdAt: Instant, val updatedAt: Instant,
)

@Entity(primaryKeys = ["ownerPubKey", "key"])
data class ProductSetting(                   // a profile's preferences in civil.ist's own screens
    val ownerPubKey: HexKey,
    val key: String,                         // "goals.view" (D18)
    val value: String,                       // "grid" | "list"; in the clear
    val updatedAt: Instant,
)
```

Notes on the shape:

- **`routineSince` is in the clear**, unlike `dueOn`: it is set by the app, not typed, and D12
  needs it on every rate. It says when an action became a routine, not what it is.
- **The cascades are real here**, unlike the register's categories. A goal's structure has no
  meaning apart from the goal, and D10's dialog speaks before anything is deleted.
- **Swapping two cells** swaps their positions in one transaction, through a temporary position
  (`-1`) so the unique index never sees two at once.
- **The focus is kept by the repository**: making a goal the focus clears the flag on the owner's
  other goals in the same transaction. Achieving or archiving the focus passes it to the next
  active goal in the list, or to none.

## Phases

Each phase ends with `./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:jvmTest`
and `./gradlew :composeApp:m3Audit` green, at the audits' current budgets, and with the asset,
brand and library-sync audits at 0. No `delay()` or `Thread.sleep()` in a test: a clock and a
`TimeZone` are injected everywhere a day is decided.

### Phase 0 — Premises

Tests only. `GoalPremiseJvmTest`:

1. `CivilistProductDatabase` built at v1 from `schemas/…/1.json`, holding an asset, a category
   and an attestation, opens through a Room3 `AutoMigration(1, 2)` on a scratch v2 with one
   new table, and the asset still opens through `EncryptedAssetDao`. This proves the migration
   path before Phase 1 depends on it (the product database has never migrated).
2. A `LocalDate` for "today" from an injected `Clock` and `TimeZone` is the same day at
   23:59 in `Africa/Johannesburg` and a different day at 00:01, and a check made at 23:59 then
   read after a move to `America/New_York` keeps its day (D9).
3. `DatabaseSecretCipher` sealing an empty string and a 2000-character journal entry with
   non-ASCII text round-trips, and a sealed value moved between `JournalEntry` rows fails to
   open.

### Phase 1 — `CivilistProductDatabase` v2

- `K/database/model/`: `Goal`, `GoalPillar`, `GoalAction`, `RoutineCheck`, `JournalEntry`,
  `ProductSetting`, `GoalStatus`, `ActionKind`, with `GizaConverters` or converters of civil.ist's own for the enums.
- `K/database/dao/GoalDao.kt`: flows of the owner's rows and suspend writes. No unscoped read.
  Updates are `WHERE ownerPubKey = :owner AND id = :id`, as `AssetDao.updateAssetOwned` is.
- `K/database/crypto/EncryptedGoalDao.kt`: `GoalSecretCodec` sealing the columns marked
  *encrypted*, on the same `ProductDatabaseSecretCipherHolder` and DEK as the register.
- `K/database/dao/ProductSettingDao.kt`: get, observe and upsert by owner and key.
- `CivilistProductDatabase`: the six entities, `version = 2`,
  `autoMigrations = [AutoMigration(1, 2)]`, the exported `schemas/…/2.json`, `goalDao()`.
- `deleteOwnerInTx` deletes the owner's goals (cascading to pillars, actions and checks),
  journal entries and settings. `deleteAllProductTablesInTx` already deletes every table by name.
- `asset-audit.sh` rule 1 covers `$K/goals` as well as `$K/assets`; its header says why. The
  test file in `docs/scripts/` gains the case.
- Tests: `GoalDaoJvmTest` (owner scoping across two profiles; the cascades; the unique
  positions refuse a second pillar at position 3; a title read straight from SQLite is
  ciphertext). `CivilistProductDatabaseMigrationJvmTest` (a v1 file with a register opens at v2,
  the register intact and still decrypting; Phase 0's scratch test is then deleted).
  `CivilistProductDatabaseJvmTest` extended: `forgetOwner` takes one profile's goals, journal and
  settings and leaves the other's; `wipeData` takes everything.

### Phase 2 — The model, without screens

`K/goals/`, pure Kotlin except the repository:

- `Ow64Grid.kt`: *The grid*. `Ow64Chart(goal, pillars, actions)` assembled from rows.
- `Ow64Outline.kt`: `Ow64Chart.outline()`, the List view's tree (D17).
- `GoalViewSetting.kt`: `GoalView { GRID, LIST }`, read and written through
  `ProductSettingDao` for the active owner; an unknown stored value reads as `GRID`.
- `GoalDraft.kt`, `CellDraft.kt`: the form's checks. A goal needs a title; a target date may
  be in the past (a goal can be late) but the screen says *overdue*; D15's limits; a routine
  needs at least one weekday.
- `RoutineSchedule.kt`: `isDue(action, day)`, from the weekday mask.
- `RoutineStats.kt`: D12's rate and streak from a routine and its checks, given today. The
  window never starts before `routineSince`.
- `TodaySheet.kt`: routines due on a day across active goals, focus first, with their tick; tasks
  due on or before it and not done.
- `GoalRepository` / `DatabaseGoalRepository`: goals (create, edit, focus, achieve, archive,
  restore, delete; goals keep the order they were made in, and reordering them is not built); cells (set, clear, swap, change kind); ticks (tick, untick, refusing
  a future day); journal (upsert by day). Every write takes the owner from the active identity,
  never from an argument, and runs in `withWriteTransaction`, so a forget fences it.
- Tests: `Ow64GridTest`, on the thread's chart in `commonTest`'s `Ow64Fixtures.kt` (all 81
  coordinates; pillar 0 at (3, 3) and (1, 1); pillar 7 at (5, 5) and (7, 7); karma at (5, 4)
  and (7, 4) and *Pick up litter* at (6, 4); action 2 of pillar 5 at (6, 2); completeness 4 of
  64; an empty chart is 81 cells with one goal and the rest empty). `Ow64OutlineTest` (on the
  same fixture: always 8 pillar nodes; karma has 8 slots, 4 filled; an empty pillar slot has no
  action slots; and for every pillar and action, the text at its place in the outline is the text
  of its cell in `Ow64Grid.cells`, so the two views cannot drift apart). `RoutineStatsTest`
  (Mon/Wed/Fri over two weeks with one miss; a streak that ends yesterday still counts, one that ends the day before does not; a routine made on day 10 is not
  missed on day 3). `GoalDraftTest`, `TodaySheetTest`. `DatabaseGoalRepositoryJvmTest` (focus
  moves; achieving the focus passes it on; swapping two actions keeps both; ticking tomorrow is
  refused; the view setting of one profile is not another's; clearing a routine takes its ticks; deleting a goal keeps the journal).

### Phase 3 — The goals list and the goal form

- Routes in `K/ui/composable/navigation/routes/GoalRoutes.kt`: `GoalsRoute`,
  `EditGoalRoute(goalId: String?)`, `GoalRoute(goalId)`, `TodayRoute(day: String?)`,
  `JournalRoute`, `JournalEntryRoute(day)`, each carrying `activeUserPublicKey` as the register's
  do.
- `GoalsViewModel`, `EditGoalViewModel`, with `…UIState` sealed types (Loading, Empty, Error,
  Loaded). `GoalsScreen`, `EditGoalScreen`: pushed screens with `NavigateBackButton`,
  `ScreenStateTransition` and `readableContent()`.
  - Empty: `EmptyState`, *One goal, eight pillars, sixty-four actions. Start with the goal.*
  - The focus card, the other active goals, and the collapsed **Achieved** and **Archived**
    sections.
- The **Goals** row in `CivilistProfileActions`, `requiresSigning = false`, with an icon that
  is not the register's (`Icons.Default.Flag`).
- `goalDestinations` beside `assetDestinations` in `CivilistApp`, and a `CivilistGoals` holder
  beside `CivilistAssets` with the repository, built on the same `ProductDatabaseManager`.
- Strings in `composeResources/values/strings.xml`, sentence case, plurals for counts: *Goals*,
  *Add goal*, *Your goal*, *Why it matters to you*, *How you'll know you've reached it*,
  *By when*, *Who else does this serve?*, *What stands in your way?*, *Focus*, *Make focus*, *Mark achieved*, *Archive*, *Achieved*, *Archived*,
  *%1$d of 64 actions*, *Overdue*, and the rest. No string names the method's author or a
  ballplayer; *Open Window 64* appears once, in the grid's help.
- Tests: `GoalScreensJvmTest` on a real database through the view models: add a goal and land on
  its grid; the first goal is the focus; a second does not take it; **Make focus** moves it;
  **Mark achieved** moves the goal to its section and passes the focus on; a read-only identity
  sees the row.

### Phase 4a — The grid

- `GoalViewModel`, `GoalScreen`: the zoomed 3 × 3 view on compact widths, the centre block
  first; tapping a pillar zooms to its block, back zooms out before it leaves the screen.
  **Whole grid** shows `Ow64Grid.cells` in a custom `Layout` sized to the width, in a
  zoomable, scrollable container.
- `Ow64CellView`: one composable for every cell, its colour role from the theme (goal:
  `primaryContainer`; pillar: `secondaryContainer`, the repeated pillar too; action: `surface`
  with an outline), never a hardcoded colour. Text one line with an ellipsis (D15).
- Semantics: the grid is a collection (`collectionInfo` 9 × 9, `collectionItemInfo` per cell),
  and each cell reads in full: *Pillar 3 of 8, Mental toughness, 6 of 8 actions*; *Action 2 of
  Nutrition, Eat breakfast, daily routine*. The kind's mark is `Decorative`, because the
  description says it.
- `EditCellSheet`: a `ModalBottomSheet` with the text field, the three kinds as a segmented
  button, the due date (`DatePickerDialog`) for a task, the weekday chips for a routine, and
  **Move to…**, a picker of the other seven positions (for a pillar, around the goal; for an
  action, in its pillar), and **Clear** with D10's dialog. In the grid, long-press a cell and tap
  another in the same block is a shortcut for the same swap; **Move to…** is the way that works
  with a screen reader and in the list.
- The routine hint of D13 under the grid when it applies.
- Tests: `GoalGridJvmTest` through the view model, building the thread's chart: fill a pillar and see *1/8* on it in the centre
  block; fill all eight actions and see *8/8*; make an action a Mon/Wed/Fri routine and see it
  on Monday's sheet and not Tuesday's; clear a pillar with five actions and the dialog says five.
  A composition test of the zoomed block at 360 wide reads each cell's description.

### Phase 4b — The list, and the toggle

- The segmented button under `GoalScreen`'s app bar (`SingleChoiceSegmentedButtonRow`, icons
  with labels, *Grid* and *List*), bound to `GoalViewSetting` through `GoalViewModel`.
- `Ow64OutlineView`: a `LazyColumn` in `readableContent()`. The goal row first, then each pillar
  as a row and, when open, its eight action rows, indented by the theme's spacing, never a `.dp`
  literal. The pillar row's whole surface opens and closes it (`.clickable` then
  `minimumInteractiveComponentSize()`), with a trailing edit `IconButton`; an action row's
  surface opens `EditCellSheet`, the same sheet as the grid's.
- Semantics: a pillar row is a `heading()` with `Role.Button` and a `stateDescription` of
  *Expanded* or *Collapsed*; it reads *Pillar 7 of 8, Karma, 4 of 8 actions, collapsed*. An
  action row reads as the grid's cell does: *Action 2 of 8 in Karma, Pick up litter, idea*. The
  chevron is `Decorative`.
- **Expand all** and **Collapse all** in the overflow while the list shows. Open pillars kept in
  the view model's `SavedStateHandle` (D19).
- Keeping the place across the toggle: `GoalViewModel` holds the current pillar position; the
  grid zooms to that block, the list opens that pillar and scrolls it to the top.
- Strings: *Grid*, *List*, *Expand all*, *Collapse all*, *Move to…*, *Expanded*, *Collapsed*,
  and the plurals for *%1$d of 8 actions* and *%1$d routines*.
- Tests: `GoalListJvmTest` through the view model on the thread's chart: switch to List and it
  stays List after the view model is rebuilt and for that profile only; all pillars closed; open
  Karma and see its four actions and four *Add action* slots in order; zoom into Karma's block in
  the grid, switch to List, and Karma is the open pillar; edit an action in the list and the grid
  shows the new text in the same cell; **Move to…** in the list swaps two actions, and both views
  show the swap. A composition test at 360 wide reads a closed and an open pillar's descriptions.

### Phase 5 — Today: the check sheet

- `TodayViewModel`, `TodayScreen`: `TodaySheet` for the chosen day; a check box per routine
  (whole row the target, `minimumInteractiveComponentSize()`); the date switcher back to any
  day and forward to today, never past it (D9).
- `MonthSheetScreen`: rows of routines, columns of days, a tick, a blank or a dash; each row's
  30-day rate and streak. Scrolls sideways on a phone with the routine names pinned.
- The **Today** summary on `GoalsScreen`.
- Tests: `TodayScreensJvmTest` with a fixed clock: tick two of three; move the clock to tomorrow
  and see none ticked; go back a day and untick one; the streak and rate follow; the forward
  arrow is disabled on today.

### Phase 6 — The journal

- `JournalViewModel`, `JournalScreen`, `JournalEntryScreen`: the three prompts, saved as the
  person types (debounced through the view model's own scope, which tests drive with virtual
  time), and the day's routine count beside them.
- The journal chip on `GoalsScreen` and on `TodayScreen`.
- Tests: `JournalScreensJvmTest`: write today's, see it listed; write again the same day and it is
  the same entry; delete a goal and the entry stays; a second profile sees none of it.

### Phase 7 — Wide windows, and forgetting a profile

- From `Breakpoint.Expanded` up, `GoalScreen` shows the whole grid with the chosen block's cells
  in a pane beside it (`listPaneWidthFor`), and `GoalsScreen` puts the list beside the focus
  goal's chart in the profile's chosen view. With the list chosen, `GoalScreen` keeps one column at
  `readableContent()` width; the list does not need a second pane. The pane's `onNavigateBack` is null, as the register's asset pane is. This adds to
  the M3 audit's adaptive floor.
- Forgetting a profile takes its goals and journal, through `ProductLifecycleHooks`, which
  already calls `forgetOwner`: Phase 1 made that delete them. A test the register already has
  (`ForgetRegisterJvmTest`) gains a sibling, `ForgetGoalsJvmTest`, through the library's real
  forget path.
- Tests: `GoalPaneJvmTest` at 1200 and 400 wide, in both views.

### Phase 8 — Export (optional, O4)

- **Copy as text** on a goal: the goal, its why, measure, who it serves and what stands in its
  way, then each pillar with its actions as a list, routines marked: `Ow64Outline`, as text, in
  the List view's order. To the clipboard with `ClipboardExpiry`. Nothing else leaves the app; the
  audit still holds.

### Phase 9 — A daily reminder (optional, O3, two repositories)

The library posts notifications for rooms only: `PlatformNotifier.post` takes a
`RoomNotification`, and a tap is a `NotificationTap(userPublicKey, chatRoomId)`. A host has no
way to post its own, let alone at a time of day.

1. **giza-kmp, a branch from `giza`**: a `HostReminders` seam in `GizaExtensions`: a host
   declares reminders (a key, a local time, a title and text from the host's strings, the route
   key a tap opens), and each platform schedules them (Android `AlarmManager` with exact alarms
   off, so inexact; iOS `UNCalendarNotificationTrigger`; desktop, while running only), on a
   channel of their own the person can turn off. A tap arrives as a host route through the same
   pending-tap path as a room's. Tests in giza-kmp; the canary builds civil.ist against it.
2. **civil.ist, after the bump**: a reminder at a time the person picks on `TodayScreen`, off
   until they choose one. Its text is fixed: *Time for today's routines* and *How did today go?*.
   It never names a goal or a routine, because a lock screen is not private.

### Phase 10 — Device run

- Android, desktop and iOS: add a goal, fill a pillar, make three routines, tick them, write a
  journal entry, cross midnight with the app open, achieve the goal, forget a second profile.
  The whole grid on a small phone and on a desktop window. Toggle to the list and back, and
  relaunch to see the choice kept. TalkBack and VoiceOver through one block of the grid and
  through the list. Desktop has no system back, so every pushed screen's back button is part of the run.
- Update *Where it stands*.

## What the plan said, and what it turned out to be

- **Phase 0's migration premise moved to Phase 1** (`CivilistProductDatabaseMigrationJvmTest`).
  Room's auto-migration reads the exported schemas at compile time, so a scratch database class
  would have tested a different migration. The test builds a real v1 file instead: the persistent
  database seals an asset, then the file is put back to v1 (goal tables dropped, `user_version` 1,
  v1's identity hash) and reopened.
- **The erasure on open had its own list of tables.** `ProductDatabaseSecretCipherHolder` deletes a
  pending owner's rows from `OWNER_TABLES` before Room's DAOs are used, and decides whether the file
  holds rows from `PRODUCT_TABLES`. Both name the goal tables now, children first, as
  `deleteOwnerInTx` does. The plan named only `deleteOwnerInTx`.
- **`asset-audit.sh` has no test file.** The plan said one in `docs/scripts/` gains a case; only the
  brand audit has one. The new rule was checked by hand with a probe file importing `RelayPool`.
- **The profile row has no supporting text.** `HostProfileAction` carries a label and nothing else,
  so the row says *Goals*, not the focus goal's title. Showing it needs a library seam (giza-kmp).
- **D13's hint names the method, not its author**: *The method suggests a handful of routines*.
  Phase 3 says no string names the method's author; the plan's D13 example did.
- **View models expose a `StateFlow`**, collected by the screens, so a test awaits a state on its
  flow instead of polling with `delay`. The journal's save delay is a constructor argument, 0 in
  tests.
- **Strings are in `strings_goals.xml`**, beside the register's `strings.xml`.
- **The device run found two bugs the JVM tests did not.** In the list view, system back did
  nothing: the back handler was on whenever a pillar was the current place, but the list has nothing
  to step out of. `GoalUIState.backStepsOut` now decides both the handler and `stepOut`. And the month
  sheet opened on the 1st, with today off the right edge; `MonthSheet.todayIndex` now scrolls it to
  today. It also found two layout faults, fixed after it: *A daily routine* wrapped to two lines in
  the sheet's segmented button at 720 px wide, so the kinds are one word each (*Idea*, *Task*,
  *Routine*); and the Today card's journal chip squeezed its title, so the chip sits under the
  card's words.
- **A signed review at `dfc91d4` asked for changes**, all made after it:
  - a routine made an idea and a routine again keeps its days and its first day, so its history
    counts again (D7, `DatabaseGoalRepository.setAction`);
  - a journal entry that cannot be read cannot be edited, so a blank form never overwrites the day;
  - leaving an entry waits for a real save, writes typing done during a save, writes on going to the
    background, and asks before leaving unsaved text;
  - the cell sheet stays open, with its draft and the reason, when a save, move or clear fails, and a
    clear whose count fails cannot be confirmed, rather than reporting zero;
  - the goals list, Today and the month sheet follow midnight (`GoalRepository.observeToday`), and
    a sheet on today moves to the new day;
  - the weekly line counts routine days, not routines; an entry with every prompt empty is deleted;
    and `asset-audit.sh` holds all of goals' files to no network import, not only `goals/`.
- **A second signed review, at `f6a802d`, asked for one more change**, made after it with its notes:
  - the cell sheet's draft and its write in flight live in `GoalViewModel` (`CellSheetState`): while a
    write is in flight the sheet takes no edits and no second write, a sheet dismissed meanwhile
    comes back with its draft if the write fails, and an open sheet survives recreation through the
    `SavedStateHandle`. Chart writes run one at a time;
  - the journal list and a goal's page follow midnight too;
  - a journal entry and the goal form belong to the profile open when they were read: if another
    opens under them, nothing typed is written to it;
  - a double tap on back leaves an entry once; a tick on the check sheet that does not land says so;
  - `asset-audit.sh` finds goal files by name (`*Goal*`, `*Journal*`, `Today*`, `MonthSheet*`, the
    `goals/` trees) and fails if the goal trees or known files are missing.
- **A task is marked done from its cell sheet as well as the check sheet.** The check sheet lists
  only tasks that are due, so a task with no due date had no way to be done.

## What this plan does not do

- **Harada's long-term goal form in full.** Beyond what the thread describes, the original asks
  for an analysis of past successes and failures and milestones along the way. `why`, `measure`,
  `serves` and `obstacles` hold the heart of it. If the rest is wanted, it is a few more
  encrypted columns on `Goal` and a longer form, not a new table.
- **A coach or mentor.** The method expects someone to review the sheets. Sharing a goal with one
  person is a question of who can read it, which is the whole question here; it belongs in its
  own plan, like sharing the register.
- **Sync between a person's devices, and backup.** Goals live in `civilist-product.db` on one
  device, like the register. A recovery code restores the key, not the database. The empty state
  does not promise otherwise.
- **Attachments, images in cells, colours per pillar.** Text only.
- **Milestones and sub-goals.** The 64 actions are the method's breakdown; a tree of goals is a
  different method.
- **Scores and charts.** The month sheet's rate and streak are the evaluation the method asks
  for. A chart of rates over a year is easy later from the same rows.
