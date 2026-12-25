#!/usr/bin/env bash
#
# The mechanical part of the civil.ist fork: docs/civilist-fork.md, Phase 3.
#
#   docs/scripts/civilist-rename.sh               moves, then rewrites
#   docs/scripts/civilist-rename.sh --moves-only  moves only (commit 3a)
#
# Moves mobi/giza to ist/civil in every source set of every module, renames the shared
# module directory, the files and the Room schema directory that carry the name, and rewrites
# packages, imports, the Res package, the module paths and the Giza identifiers to match.
#
# Idempotent: on a tree that is already renamed it finds nothing and changes nothing. A fix
# cherry-picked from Giza (Phase 9) arrives under mobi/giza, in giza-marmot-core, and in
# Giza's names; re-running this over it moves and rewrites it the way the fork itself was.
# The headless agent bridge (`:giza-agent-bridge`) lives canonically in Giza and is not
# duplicated in civil.ist.
#
# It finds the source sets rather than listing them. giza-rename.sh listed six, and by the
# time of this fork there were twelve directories across the modules.
#
# What it never touches: user-facing strings and the wire's display names (Phase 4 words
# those by hand), the giza- protocol tags and at-rest domains (docs/civilist-fork.md, the
# second table), anything under lightning-kmp-app/, and the files that name the old
# spellings on purpose: docs/giza-rebrand.md, docs/civilist-fork.md, giza-rename.sh and this.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.." || exit 1

MOVES_ONLY=0
[[ "${1:-}" == "--moves-only" ]] && MOVES_ONLY=1

OLD_SCHEMAS=composeApp/schemas/mobi.giza.compose.database.GizaDatabase
NEW_SCHEMAS=composeApp/schemas/ist.civil.compose.database.CivilistDatabase

conflicts=0

# Moves one file, with git when git knows it. Refuses to overwrite: a file at both paths
# after a cherry-pick is two versions of one file, and which one wins is a person's decision.
move_file() {
    local from=$1 to=$2
    if [[ -e "$to" ]]; then
        echo "civilist-rename: both $from and $to exist; resolve by hand" >&2
        conflicts=$((conflicts + 1))
        return
    fi
    mkdir -p "$(dirname "$to")"
    if git ls-files --error-unmatch "$from" >/dev/null 2>&1; then
        git mv "$from" "$to"
    else
        mv "$from" "$to"
    fi
}

# Moves a whole tree: in one git mv when nothing is there yet, which is the fork itself,
# and file by file when something is, which is a cherry-pick.
move_tree() {
    local from=$1 to=$2
    [[ -d "$from" ]] || return 0
    if [[ ! -e "$to" ]]; then
        mkdir -p "$(dirname "$to")"
        git mv "$from" "$to"
    else
        while IFS= read -r -d '' file; do
            move_file "$file" "$to/${file#"$from"/}"
        done < <(find "$from" -type f -print0)
    fi
    find "$from" -depth -type d -empty -delete 2>/dev/null || true
}

# The shared module first, so the source sets below are found under its new name.
move_tree giza-marmot-core civilist-marmot-core

# Every kotlin/mobi/giza directory git knows, in any module and any source set.
while IFS= read -r root; do
    move_tree "$root/mobi/giza" "$root/ist/civil"
    rmdir "$root/mobi" 2>/dev/null || true
done < <(
    git ls-files -- 'composeApp/src' 'civilist-marmot-core/src' \
        | sed -n 's#^\(.*/kotlin\)/mobi/giza/.*#\1#p' | sort -u
)

# Files whose names carry the brand: GizaDatabase.kt, GizaRuntime.kt and the rest.
while IFS= read -r -d '' file; do
    base=$(basename "$file")
    move_file "$file" "$(dirname "$file")/${base//Giza/Civilist}"
done < <(find composeApp/src civilist-marmot-core/src \
    -type f -name '*Giza*' -not -path '*/build/*' -print0)

# Room names the schema directory after the database class's fully qualified name, so it
# moves with the package and the class together.
move_tree "$OLD_SCHEMAS" "$NEW_SCHEMAS"

if (( MOVES_ONLY )); then
    (( conflicts == 0 )) || exit 1
    exit 0
fi

# The identifiers that carry the name, each as a whole word. Longer names sit in the same
# alternation as their prefixes, and \b on both sides keeps GizaDatabase from matching
# inside GizaDatabaseConstructor.
IDENTS='Database|DatabaseConstructor|DatabaseJvmTest|Runtime|RuntimeJvmTest|Global|Application|App|Converters|NavHost|NavigationSuite|Theme|Shapes|SecVal|HistoryMessageStore'
LOWER_IDENTS='Global|Runtime|PlatformContext|MarmotCore'

# Every text file git knows that still names the old packages, modules or identifiers, but
# for the files that name them on purpose (fork history, rename scripts, and prose docs that
# describe canonical Giza counterparts). The pattern is the replacements' own, so a renamed
# tree matches nothing. `mobi.giza` in prose with no separator after it, and giza.mobi URLs,
# are left for a person to word.
mapfile -t files < <(
    git grep -lIP "mobi\.giza\.|mobi/giza/|\bGiza($IDENTS)\b|\bgiza($LOWER_IDENTS)\b|\bNotYetOnGiza\b|\bdefaultGizaDir\b|\bgiza-marmot-core\b" \
        -- . ':!lightning-kmp-app' ':!CLAUDE.md' ':!docs/giza-rebrand.md' ':!docs/civilist-fork.md' \
        ':!docs/agent-bridge-and-hermes.md' ':!docs/e2e-harness.md' ':!docs/marmot-core.md' \
        ':!docs/scripts/giza-rename.sh' ':!docs/scripts/civilist-rename.sh' || true
)

if (( ${#files[@]} > 0 )); then
    # Each replacement spells civil, and every pattern looks for giza, so no output can be
    # another pattern's input. `giza-agent-bridge` lives canonically in Giza and stays untouched.
    IDENTS="$IDENTS" LOWER_IDENTS="$LOWER_IDENTS" perl -pi -e '
        BEGIN { $i = $ENV{IDENTS}; $l = $ENV{LOWER_IDENTS} }
        s#mobi\.giza\.#ist.civil.#g;
        s#mobi/giza/#ist/civil/#g;
        s#\bGiza($i)\b#Civilist$1#g;
        s#\bgiza($l)\b#civilist$1#g;
        s#\bNotYetOnGiza\b#NotYetOnCivilist#g;
        s#\bdefaultGizaDir\b#defaultCivilistDir#g;
        s#\bgiza-marmot-core\b#civilist-marmot-core#g;
    ' "${files[@]}"
    echo "civilist-rename: rewrote ${#files[@]} files"
fi

(( conflicts == 0 )) || exit 1
