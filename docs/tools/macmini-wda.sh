#!/usr/bin/env bash
#
# Launch standalone WebDriverAgent + USB iproxy on macmini for physical iPhone UI automation
# without adding any debug server or socket to the Giza iOS app.
#
# Run inside the unlocked GUI `build` tmux session on macmini (so codesign has keychain access):
#   ssh macmini@192.168.0.129 "nix shell nixpkgs#tmux -c tmux send-keys -t build '~/src/giza-kmp/docs/tools/macmini-wda.sh' C-m"
#
# Required: iPhone unlocked and paired/trusted with macmini.

set -euo pipefail

WDA_DIR="${WDA_DIR:-$HOME/src/WebDriverAgent}"
WDA_REPO="${WDA_REPO:-https://github.com/appium/WebDriverAgent.git}"
WDA_REV="${WDA_REV:-30aac069ecf7891fe1673482d3e962b181e714b5}"
WDA_PORT="${WDA_PORT:-8100}"
WDA_BIND_IP="${WDA_BIND_IP:-127.0.0.1}"
IOS_UDID="${IOS_UDID:-00008101-001E382E0191001E}"
TEAM_ID="${TEAM_ID:-D645592R22}"
WDA_BUNDLE_ID="${WDA_BUNDLE_ID:-ist.civil.wda.runner}"
DERIVED_DATA="${DERIVED_DATA:-$HOME/giza-wda-derived}"

if [ -f /nix/var/nix/profiles/default/etc/profile.d/nix-daemon.sh ]; then
  # shellcheck disable=SC1091
  . /nix/var/nix/profiles/default/etc/profile.d/nix-daemon.sh
fi

if ! command -v xcodebuild >/dev/null 2>&1; then
  echo "Error: xcodebuild not found (must run on macOS)" >&2
  exit 1
fi

run_git() {
  if command -v git >/dev/null 2>&1; then
    git "$@"
  else
    nix shell nixpkgs#git -c git "$@"
  fi
}

case "$WDA_BIND_IP" in
  127.0.0.1|::1) ;;
  *)
    if [ "${WDA_ALLOW_NON_LOOPBACK:-0}" != "1" ]; then
      echo "Error: refusing non-loopback WDA_BIND_IP='$WDA_BIND_IP' (set WDA_ALLOW_NON_LOOPBACK=1 to override)" >&2
      exit 1
    fi
    ;;
esac

if [ ! -d "$WDA_DIR/.git" ]; then
  echo "Cloning WebDriverAgent ($WDA_REV) into $WDA_DIR..."
  mkdir -p "$(dirname "$WDA_DIR")"
  run_git init "$WDA_DIR"
  run_git -C "$WDA_DIR" remote add origin "$WDA_REPO"
  run_git -C "$WDA_DIR" fetch --depth 1 origin "$WDA_REV"
  run_git -C "$WDA_DIR" checkout --detach "$WDA_REV"
else
  actual_rev="$(run_git -C "$WDA_DIR" rev-parse HEAD)"
  if [ "$actual_rev" != "$WDA_REV" ]; then
    if [ -n "$(run_git -C "$WDA_DIR" status --porcelain)" ]; then
      echo "Error: $WDA_DIR has uncommitted changes and is at $actual_rev (expected $WDA_REV)" >&2
      exit 1
    fi
    echo "Checking out pinned WebDriverAgent revision $WDA_REV..."
    run_git -C "$WDA_DIR" fetch --depth 1 origin "$WDA_REV"
    run_git -C "$WDA_DIR" checkout --detach "$WDA_REV"
  fi
fi

actual_rev="$(run_git -C "$WDA_DIR" rev-parse HEAD)"
if [ "$actual_rev" != "$WDA_REV" ]; then
  echo "Error: WebDriverAgent HEAD mismatch ($actual_rev != $WDA_REV)" >&2
  exit 1
fi

IPROXY_PID=""
IPROXY_LOG="$(mktemp -t giza-wda-iproxy.XXXXXX)"
cleanup() {
  if [ -n "$IPROXY_PID" ]; then
    pkill -P "$IPROXY_PID" 2>/dev/null || true
    kill "$IPROXY_PID" 2>/dev/null || true
    wait "$IPROXY_PID" 2>/dev/null || true
  fi
  rm -f "$IPROXY_LOG"
}
trap cleanup EXIT INT TERM

if command -v iproxy >/dev/null 2>&1; then
  iproxy "$WDA_PORT" 8100 -u "$IOS_UDID" >"$IPROXY_LOG" 2>&1 &
  IPROXY_PID=$!
else
  nix shell nixpkgs#libusbmuxd -c iproxy "$WDA_PORT" 8100 -u "$IOS_UDID" >"$IPROXY_LOG" 2>&1 &
  IPROXY_PID=$!
fi

echo "Started iproxy on 127.0.0.1:$WDA_PORT -> device $IOS_UDID:8100 (pid=$IPROXY_PID)"
echo "Starting WebDriverAgentRunner (rev=$WDA_REV bind=$WDA_BIND_IP bundle=$WDA_BUNDLE_ID team=$TEAM_ID)..."

export USE_IP="$WDA_BIND_IP"
export TEST_RUNNER_USE_IP="$WDA_BIND_IP"

cd "$WDA_DIR"
set +e
xcodebuild test \
  -project WebDriverAgent.xcodeproj \
  -scheme WebDriverAgentRunner \
  -destination "id=$IOS_UDID" \
  -derivedDataPath "$DERIVED_DATA" \
  -allowProvisioningUpdates \
  DEVELOPMENT_TEAM="$TEAM_ID" \
  PRODUCT_BUNDLE_IDENTIFIER="$WDA_BUNDLE_ID" \
  USE_IP="$WDA_BIND_IP"
rc=$?
set -e
exit "$rc"
