#!/usr/bin/env bash
#
# Where the names of the apps civil.ist was forked from may still appear in it:
# docs/civilist-fork.md, Phase 6, and docs/giza-rebrand.md, Phase 6, before it.
#
#   docs/scripts/brand-audit.sh           lists the lines that break either rule
#   docs/scripts/brand-audit.sh --check   and exits 1 if there are any
#
# Both rules cover civil.ist's own code: composeApp, iosApp and the gradle scripts. The library
# in giza-kmp/ is not checked here. It names no app at all, and giza-kmp's own brand audit fails
# its CI if it does. Prose (README.md, CLAUDE.md and docs/) is not checked either: it explains
# the forks, and docs/ records decisions taken while the app was Bennu and then Giza.
#
# Bennu: named in a comment, and nowhere else. A comment can explain the fork. Anything
# else -- a string a person reads, a client tag, an identifier, a package, a derivation tag
# -- is a leftover. There used to be an exception for the twelve `bennu/` derivation tags;
# every one was a wallet's, and they went with the wallets (docs/giza-wallet-removal.md), so
# a `bennu/` tag now is a wallet coming back, and fails like any other leftover.
#
# Giza is the library's name now, so civil.ist's code imports `mobi.giza.*` and calls
# `GizaRuntime`, `GizaApp` and `GizaTheme`, and its build names `giza-kmp` and `mobi.giza:giza-core`.
# Those are identifiers, never shown to anyone. The Giza rule therefore looks only where a person
# could read it: a Kotlin string literal, and anything in an XML resource, a plist, an Xcode
# project or a Swift file outside a comment. The gradle scripts are left to the Bennu rule.
#
# Within those, the same rule as Bennu, with one exception marked where it stands. Some `giza` strings are
# protocol -- tag names Giza peers and the agent bridge read, a value agents.civil.ist is
# sent, the at-rest crypto domains -- and renaming them would cut civil.ist off from Giza or
# be a cryptographic change (docs/civilist-fork.md, the second table). Each is kept under a
# comment that says why:
#
#     // brand-exempt: tag name Giza peers and the agent bridge read (docs/civilist-fork.md)
#     const val TAG_APPROVAL = "giza-approval"
#
# The Giza rule skips test source sets (src/*Test/, src/test/). Tests build but do not ship,
# and a test that checks a protocol string -- a giza-approval tag, an at-rest domain -- has
# to spell it; a display string a test asserts fails the test when the app changes it.
#
# A `brand-exempt:` comment covers the lines after it, up to the next blank line, so a block
# of constants needs one. Last time the kept names lived in an allowlist inside this script,
# and the list was wrong twice before it was right; a reason at the site is reviewed with
# the code it excuses.
#
# Why it exists: civil.ist's own code is small now, but it is where a name a person reads would
# be written by hand -- a launcher's window title, a manifest label -- and this is what fails the
# build when one of them says Giza or Bennu.
#
# Needs only bash, git and awk, so a bare CI runner can run it.

set -uo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../.." || exit 1

CHECK=0
[[ "${1:-}" == "--check" ]] && CHECK=1

PATHS=(composeApp iosApp settings.gradle.kts build.gradle.kts)
GIZA_PATHS=(composeApp iosApp)

# A path that is gone scans as clean, so a missing one is an error, not a pass.
for path in "${PATHS[@]}"; do
    if [[ ! -e "$path" ]]; then
        echo "brand-audit: $path is missing from the checkout" >&2
        exit 2
    fi
done

# Reads whole files, not grep lines, because an exemption and an XML comment both span lines.
# Prints path:line:text for every line naming $name outside a comment and outside an
# exempted block. Exemptions are honoured only when allow_exempt is 1, and test source sets
# are skipped only when skip_tests is 1.
audit() {
    local name=$1 allow_exempt=$2
    local skip_tests=$3 strings_only=$4
    shift 4
    # Fails closed: git grep exits 1 for no match and above 1 for an error, and an error or an awk
    # that fails must not read as a clean tree.
    local files status
    files=$(git grep -lIi "$name" -- "$@")
    status=$?
    if (( status > 1 )); then
        echo "brand-audit: git grep for $name failed (exit $status)" >&2
        return 2
    fi
    [[ -z "$files" ]] && return 0
    while IFS= read -r path; do
        if (( skip_tests )) && [[ "$path" =~ /src/[A-Za-z]*Test/|/src/test/ ]]; then
            continue
        fi
        awk -v path="$path" -v name="$name" -v allow="$allow_exempt" -v strings_only="$strings_only" '
            # What of line is inside a Kotlin string literal, ordinary or raw, read a character at a
            # time. A raw string (""") and a block comment (/* */, which nests) may run over several
            # lines, so in_raw and in_block carry from one line to the next. Outside a string, // ends
            # the line, and a character literal is skipped, so a quote in one opens nothing.
            function kt_strings(line,   out, i, n, c, j) {
                out = ""
                n = length(line)
                i = 1
                while (i <= n) {
                    if (in_raw) {
                        if (substr(line, i, 3) == "\"\"\"") { in_raw = 0; i += 3; continue }
                        out = out substr(line, i, 1); i++; continue
                    }
                    if (in_block) {
                        if (substr(line, i, 2) == "*/") { in_block--; i += 2; continue }
                        if (substr(line, i, 2) == "/*") { in_block++; i += 2; continue }
                        i++; continue
                    }
                    c = substr(line, i, 1)
                    if (substr(line, i, 3) == "\"\"\"") { in_raw = 1; i += 3; continue }
                    if (substr(line, i, 2) == "//") return out
                    if (substr(line, i, 2) == "/*") { in_block = 1; i += 2; continue }
                    if (c == "\"") {
                        # An ordinary string ends on its line, at the first quote no backslash escapes.
                        out = out c; i++
                        while (i <= n) {
                            c = substr(line, i, 1)
                            if (c == "\\") { out = out substr(line, i, 2); i += 2; continue }
                            out = out c; i++
                            if (c == "\"") break
                        }
                        continue
                    }
                    if (c == "\047") {
                        # A character literal, \047 being its quote: one character, or a backslash escape.
                        if (substr(line, i + 1, 1) == "\\") {
                            j = index(substr(line, i + 3), "\047")
                            i = j ? i + 3 + j : n + 1
                        } else {
                            i += 3
                        }
                        continue
                    }
                    i++
                }
                return out
            }
            BEGIN { exempt = 0; xml = 0; in_raw = 0; in_block = 0 }
            {
                is_kt = path ~ /\.kt$/
                was_raw = in_raw
                # Every line goes through, so a raw string is followed even across lines without the name.
                if (strings_only && is_kt) quoted = kt_strings($0)
                code = $0; sub(/^[ \t]+/, "", code)
                if (code == "") { if (!was_raw) exempt = 0; next }
                if (allow && index($0, "brand-exempt:")) { exempt = 1; next }
                lower = tolower($0)
                is_xml = path ~ /\.(xml|plist|xcconfig|pbxproj)$/
                # XML comments, which may run over several lines.
                if (is_xml) {
                    if (xml) { if (index($0, "-->")) xml = 0; next }
                    if (code ~ /^<!--/) { if (!index($0, "-->")) xml = 1; next }
                }
                if (!index(lower, name)) next
                if (exempt) next
                # Comments in Kotlin, Swift, Gradle scripts and pbxproj: //, /* and KDoc lines. Kotlin
                # read for its strings needs none of this: kt_strings already knows its comments.
                if (!was_raw && !(strings_only && is_kt) && path ~ /\.(kt|kts|swift|pbxproj)$/ && (code ~ /^\/\// || code ~ /^\/\*/ || code ~ /^\*/)) next
                # Comments in YAML, shell, Ruby and xcconfig.
                if (path ~ /\.(yml|yaml|sh|rb|xcconfig)$/ && code ~ /^(#|\/\/)/) next
                # The gradle scripts name the library coordinates and paths; the Bennu rule covers them.
                if (strings_only && path ~ /\.kts$/) next
                # In Kotlin, only what is inside a string literal can reach a person.
                if (strings_only && is_kt && !index(tolower(quoted), name)) next
                print path ":" NR ":" $0
            }
        ' "$path" || { echo "brand-audit: awk failed on $path" >&2; return 2; }
    done <<< "$files"
}

# Prints the listing and sets $count.
report() {
    local label=$1 violations=$2
    count=0
    [[ -n "$violations" ]] && count=$(printf '%s\n' "$violations" | wc -l)
    echo "$label: $count"
    if (( count > 0 )); then
        printf '%s\n' "$violations" | sed 's/^/  /'
    fi
}

audit_failed=0
violations=$(audit bennu 0 0 0 "${PATHS[@]}") || audit_failed=1
report "Bennu outside comments" "$violations"
bennu_count=$count
violations=$(audit giza 1 1 1 "${GIZA_PATHS[@]}") || audit_failed=1
report "Giza in civil.ist's strings outside brand-exempt blocks" "$violations"
giza_count=$count

if (( audit_failed )); then
    echo "brand-audit could not scan the tree; the counts above are not a result." >&2
    exit 2
fi

failed=0
if (( CHECK && bennu_count > 0 )); then
    echo "Name it civil.ist. A bennu/ derivation tag is a wallet coming back: see docs/giza-wallet-removal.md." >&2
    failed=1
fi
if (( CHECK && giza_count > 0 )); then
    echo "Name it civil.ist, or, if it is protocol Giza peers read, say so in a brand-exempt: comment above it (docs/civilist-fork.md)." >&2
    failed=1
fi
exit $failed
