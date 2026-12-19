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
WDA_PORT="${WDA_PORT:-8100}"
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

if [ ! -d "$WDA_DIR/.git" ]; then
  echo "Cloning WebDriverAgent into $WDA_DIR..."
  mkdir -p "$(dirname "$WDA_DIR")"
  if command -v git >/dev/null 2>&1; then
    git clone --depth 1 "$WDA_REPO" "$WDA_DIR"
  else
    nix shell nixpkgs#git -c git clone --depth 1 "$WDA_REPO" "$WDA_DIR"
  fi
fi

IPROXY_PID=""
cleanup() {
  if [ -n "$IPROXY_PID" ] && kill -0 "$IPROXY_PID" 2>/dev/null; then
    kill "$IPROXY_PID" 2>/dev/null || true
  fi
}
trap cleanup EXIT INT TERM

if command -v iproxy >/dev/null 2>&1; then
  iproxy "$WDA_PORT" 8100 -u "$IOS_UDID" >/tmp/giza-wda-iproxy.log 2>&1 &
  IPROXY_PID=$!
else
  nix shell nixpkgs#libusbmuxd -c iproxy "$WDA_PORT" 8100 -u "$IOS_UDID" >/tmp/giza-wda-iproxy.log 2>&1 &
  IPROXY_PID=$!
fi

echo "Started iproxy on 127.0.0.1:$WDA_PORT -> device $IOS_UDID:8100 (pid=$IPROXY_PID)"
echo "Starting WebDriverAgentRunner (bundle=$WDA_BUNDLE_ID team=$TEAM_ID)..."

cd "$WDA_DIR"
exec xcodebuild test \
  -project WebDriverAgent.xcodeproj \
  -scheme WebDriverAgentRunner \
  -destination "id=$IOS_UDID" \
  -derivedDataPath "$DERIVED_DATA" \
  -allowProvisioningUpdates \
  DEVELOPMENT_TEAM="$TEAM_ID" \
  PRODUCT_BUNDLE_IDENTIFIER="$WDA_BUNDLE_ID"
