#!/usr/bin/env bash
#
# That an asset attestation stays on the device: docs/asset-management.md, Phase 3.
#
#   docs/scripts/asset-audit.sh           lists the lines that break a rule
#   docs/scripts/asset-audit.sh --check   and exits 1 if there are any
#
# A person's register of what they own is signed with their key and never sent. Four things
# keep it home, and this is the one that fails the build. Three rules:
#
#  1. nothing under assets/ imports from network/, hermes/ or bunker/ -- civil.ist's or the
#     library's (mobi.giza.compose.*). The code that signs an asset has no way to send one, and
#     should not grow one;
#  2. AssetAttestation is named only where the register is kept and shown: assets/, database/,
#     the register's repository, and the Asset* screens, view models and states. Anywhere else
#     is a path towards somewhere it should not go;
#  3. the kind's number, 30450, is spelled in code only in nostr/LocalOnlyKinds.kt. Everything
#     else says LocalOnlyKinds.ASSET_ATTESTATION, so every use can be found by name. A comment
#     may mention it.
#
# Goals on a profile (docs/harada-method.md) are held to rule 1 too: no goal file -- by name,
# *Goal*, *Journal*, Today*, MonthSheet*, or under a goals/ tree -- imports from network/, hermes/
# or bunker/. A person's goals, routines and journal are as private as their
# register, and the code that keeps them has no way to send them.
#
# The fourth thing is the library's: civil.ist declares the kind local-only to giza-kmp
# (LocalOnlyKinds.HOST_KINDS), and the engine's send paths refuse it. AssetAttestationStaysHomeJvmTest
# checks those.
#
# Needs only bash and git, like the other audits. Untracked files are searched too, so a file
# not yet added is not a file not yet checked. Fails closed on git/grep/missing-tree errors.

set -uo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.." || exit 2

CHECK=0
[[ "${1:-}" == "--check" ]] && CHECK=1

K=composeApp/src/commonMain/kotlin/ist/civil/compose
MAIN=(composeApp/src/commonMain composeApp/src/androidMain composeApp/src/jvmMain composeApp/src/iosMain)

if [[ ! -d "$K/assets" ]]; then
    echo "asset-audit.sh: missing expected directory $K/assets" >&2
    exit 2
fi

run_git_grep() {
    local out rc
    out=$(git grep "$@")
    rc=$?
    if (( rc > 1 )); then
        echo "asset-audit.sh: git grep failed (exit $rc)" >&2
        exit 2
    fi
    printf '%s' "$out"
}

imports=$(run_git_grep --untracked -nE '^import (ist\.civil|mobi\.giza)\.compose\.(network|hermes|bunker)\.' -- "$K/assets") || exit $?
# Goals' own files outside goals/ too: where they are stored, the repository, and their screens and
# view models -- the code that could grow a send path. By name, so a goal file added later is
# covered without editing this list: anything called *Goal*, *Journal*, Today* or MonthSheet*,
# and the goals/ trees.
if [[ ! -d "$K/goals" || ! -d "$K/ui/composable/widgets/goals" ]]; then
    echo "asset-audit.sh: missing expected directory $K/goals or $K/ui/composable/widgets/goals" >&2
    exit 2
fi
GOAL_FILES=(
    "$K/goals"
    "$K/ui/composable/widgets/goals"
    ":(glob)$K/**/*Goal*"
    ":(glob)$K/**/*Journal*"
    ":(glob)$K/**/Today*"
    ":(glob)$K/**/MonthSheet*"
)
# A rule that matches nothing proves nothing: these files are known, and must be found.
for known in database/dao/GoalDao.kt database/repository/DatabaseGoalRepository.kt \
    ui/view/model/JournalViewModel.kt ui/composable/TodayScreen.kt ui/composable/MonthSheetScreen.kt; do
    listed=$(git ls-files --cached --others --exclude-standard -- "${GOAL_FILES[@]}" | grep -cxF "$K/$known")
    if (( listed != 1 )); then
        echo "asset-audit.sh: the goals rule no longer reaches $K/$known" >&2
        exit 2
    fi
done
goal_imports=$(run_git_grep --untracked -nE '^import (ist\.civil|mobi\.giza)\.compose\.(network|hermes|bunker)\.' -- "${GOAL_FILES[@]}") || exit $?

named=$(run_git_grep --untracked -nwE 'AssetAttestation' -- "${MAIN[@]}" \
    ":!$K/assets/*" \
    ":!$K/database/*" \
    ":!$K/repository/AssetRepository.kt" \
    ":!$K/ui/composable/Asset*" \
    ":!$K/ui/view/model/Asset*" \
    ":!$K/ui/view/state/Asset*"
) || exit $?

# The number in code: a line whose text before any // is not a comment, outside LocalOnlyKinds.
kind_matches=$(run_git_grep --untracked -nE '\b30450\b' -- "${MAIN[@]}" ":!$K/nostr/LocalOnlyKinds.kt") || exit $?
kind=""
if [[ -n "$kind_matches" ]]; then
    kind=$(printf '%s\n' "$kind_matches" | grep -vE '^[^:]+:[0-9]+:[[:space:]]*(//|\*|/\*)')
    grep_rc=$?
    if (( grep_rc > 1 )); then
        echo "asset-audit.sh: grep failed while filtering comments (exit $grep_rc)" >&2
        exit 2
    fi
fi

report() {
    local title=$1 lines=$2 n=0
    [[ -n "$lines" ]] && n=$(printf '%s\n' "$lines" | wc -l)
    echo "$title: $n"
    [[ -n "$lines" ]] && printf '%s\n' "$lines" | sed 's/^/  /'
    total=$((total + n))
}

total=0
report "Network imports in assets/" "$imports"
report "Network imports in goals' files" "$goal_imports"
report "AssetAttestation named outside the register" "$named"
report "The attestation kind spelled outside LocalOnlyKinds" "$kind"

if (( CHECK && total > 0 )); then
    echo "An asset attestation never leaves the device, and neither do goals. See docs/asset-management.md and docs/harada-method.md." >&2
    exit 1
fi
exit 0
