#!/usr/bin/env bash
# Run civil.ist's macOS arm64 JVM, native-JNI and DMG validation lane. The live-relay scenarios
# moved to giza-kmp with the code they cover; its own docs/scripts/macos-desktop-smoke.sh runs them.
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$root"

[[ "$(uname -s)" == "Darwin" ]] || { echo "This smoke requires macOS." >&2; exit 2; }
[[ "$(uname -m)" == "arm64" ]] || { echo "This smoke currently validates macOS arm64 only." >&2; exit 2; }
for tool in java cmake python3; do
    command -v "$tool" >/dev/null || { echo "Missing required tool: $tool" >&2; exit 2; }
done

./gradlew :composeApp:cleanJvmTest :composeApp:jvmTest --console=plain
./gradlew :composeApp:createDistributable :composeApp:packageDmg --console=plain

python3 -E - <<'PY'
import glob
import xml.etree.ElementTree as ET


def totals(pattern):
    paths = glob.glob(pattern)
    assert paths, f"No test reports matched {pattern}"
    result = {key: 0 for key in ("tests", "skipped", "failures", "errors")}
    for path in paths:
        suite = ET.parse(path).getroot()
        for key in result:
            result[key] += int(suite.attrib.get(key, 0))
    return result


jvm = totals("composeApp/build/test-results/jvmTest/TEST-*.xml")
assert jvm["tests"] > 0 and jvm["skipped"] == 0, jvm
assert jvm["failures"] == 0 and jvm["errors"] == 0, jvm

print(f"macOS JVM: {jvm}")
PY

shopt -s nullglob
dmgs=(composeApp/build/compose/binaries/main/dmg/*.dmg)
[[ ${#dmgs[@]} -eq 1 ]] || { echo "Expected exactly one DMG, found ${#dmgs[@]}" >&2; exit 1; }
shasum -a 256 "${dmgs[0]}"
echo "macOS arm64 desktop smoke passed: ${dmgs[0]}"
