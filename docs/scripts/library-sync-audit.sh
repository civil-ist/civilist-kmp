#!/usr/bin/env bash
#
# That civil.ist resolves what giza-kmp was built and tested against (giza-kmp's
# docs/library/adopting.md, step 1):
#
#   - gradle/magpie.lock is the submodule's. quartz, marmot-kmp, mls-kmp and crypto-kmp resolve only
#     through Magpie, and a frozen lock that disagrees with the library's either fails resolution or
#     pins a version the library was not tested on.
#   - gradle/libs.versions.toml is the submodule's. Kotlin, Compose Multiplatform and AGP move in
#     lockstep with the library (giza-library.md, constraint 5): a klib built by one Kotlin does not
#     link under another.
#
#   docs/scripts/library-sync-audit.sh           reports
#   docs/scripts/library-sync-audit.sh --check   and exits 1 on a difference
#
# After bumping the submodule: cp giza-kmp/gradle/{magpie.lock,libs.versions.toml} gradle/

set -uo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/../.." || exit 1

CHECK=0
[[ "${1:-}" == "--check" ]] && CHECK=1

if [[ ! -f giza-kmp/settings.gradle.kts ]]; then
    echo "giza-kmp/ is empty: git submodule update --init --recursive" >&2
    exit $CHECK
fi

failed=0
for file in gradle/magpie.lock gradle/libs.versions.toml; do
    if cmp -s "$file" "giza-kmp/$file"; then
        echo "$file: matches giza-kmp"
    else
        echo "$file: differs from giza-kmp/$file"
        diff -u "giza-kmp/$file" "$file" | head -40 | sed 's/^/  /'
        failed=1
    fi
done

if (( CHECK && failed )); then
    echo "Copy them from the submodule: cp giza-kmp/gradle/{magpie.lock,libs.versions.toml} gradle/" >&2
    exit 1
fi
exit 0
