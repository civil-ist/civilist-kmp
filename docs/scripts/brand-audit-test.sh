#!/usr/bin/env bash
#
# brand-audit.sh's own regressions: each case is a Kotlin file put in a throwaway repository, and
# the count the audit reports for it. The cases are the ones its string reader has got wrong or
# could: raw strings over several lines, // and """ inside comments and strings, character literals
# holding a quote, and block comments that open, close or nest in the middle of a line.
#
#   docs/scripts/brand-audit-test.sh [--check]   exits 1 if any case reads wrong, 2 if it cannot run
#
# Run by the brandAudit task, so `./gradlew check` runs it.

set -u

audit=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/brand-audit.sh
[[ -f "$audit" ]] || { echo "brand-audit-test: $audit is missing" >&2; exit 2; }
work=$(mktemp -d) || { echo "brand-audit-test: no temporary directory" >&2; exit 2; }
trap 'rm -rf "$work"' EXIT

failed=0
cases=0

# expect RULE COUNT LINE...: the file is the LINEs; RULE is Giza or Bennu.
expect() {
    local rule=$1 want=$2 got repo
    shift 2
    cases=$((cases + 1))
    repo="$work/$cases"
    mkdir -p "$repo/docs/scripts" "$repo/composeApp" "$repo/iosApp" || exit 2
    cp "$audit" "$repo/docs/scripts/brand-audit.sh" || exit 2
    : > "$repo/settings.gradle.kts"
    : > "$repo/build.gradle.kts"
    : > "$repo/iosApp/.keep"
    printf '%s\n' "$@" > "$repo/composeApp/Case.kt"
    { git -C "$repo" init -q && git -C "$repo" add -A; } || { echo "brand-audit-test: git failed" >&2; exit 2; }
    got=$(bash "$repo/docs/scripts/brand-audit.sh" --check 2>&1 | sed -n "s/^$rule[^:]*: //p")
    if [[ "$got" != "$want" ]]; then
        failed=$((failed + 1))
        echo "brand-audit-test: case $cases: $rule wanted $want, read ${got:-nothing}:"
        printf '    %s\n' "$@"
    fi
}

# Ordinary strings.
expect Giza 1 'val s = "Giza"'
expect Giza 1 'val s = "a // Giza"'
expect Giza 1 'val s = "a \" Giza"'
expect Giza 0 'val s = "\\"; val id = Giza'
expect Giza 0 'val id = Giza // "Giza"'
# Raw strings, over several lines, and what follows one.
expect Giza 1 'val s = """' 'Giza' '"""'
expect Giza 1 'val s = """' '// Giza' '"""'
expect Giza 1 'val s = """' ' * Giza' '"""'
expect Giza 0 'val s = """x"""; val id = Giza'
expect Giza 0 '// a """ then Giza'
expect Giza 0 '/** a """ */' 'val id = Giza'
# Character literals.
expect Giza 1 "val c = '\"'; val s = \"Giza\""
expect Giza 0 "val c = '\"'; val id = Giza"
expect Giza 1 "val c = '\\''; val s = \"Giza\""
expect Giza 0 "val c = '\\''; val id = Giza"
# Block comments: in a line, over lines, nested, and code after one.
expect Giza 1 'val x = 1 /* see // */ ; val s = "Giza"'
expect Giza 0 'val x = 1 /* "Giza" */'
expect Giza 0 'val x = 1 /*' '  "Giza"' '*/'
expect Giza 0 '/* /* */ "Giza" */'
expect Giza 1 '/* /* */ */ val s = "Giza"'
expect Giza 1 '/* note */ val s = "Giza"'
expect Giza 0 '/**' ' * "Giza"' ' */'
# brand-exempt blocks end at a blank line.
expect Giza 0 '// brand-exempt: protocol' 'const val T = "giza-approval"'
expect Giza 1 '// brand-exempt: protocol' 'const val T = "giza-approval"' '' 'val s = "Giza"'
# Bennu: anywhere but a comment.
expect Bennu 1 'val id = Bennu'
expect Bennu 0 '// Bennu, before'

echo "brand-audit-test: $cases cases, $failed wrong"
if [[ "${1:-}" == "--check" ]] && (( failed > 0 )); then
    exit 1
fi
exit 0
