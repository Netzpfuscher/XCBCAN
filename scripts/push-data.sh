#!/usr/bin/env bash
set -euo pipefail

# Pushes the external data files the app expects. The app package must already
# be installed and should have been launched once so it has created its data
# directory. Run from the repository root or any other directory.
#
#   ./scripts/push-data.sh
#   PKG=org.netzpfuscher.xcb_can.debug ./scripts/push-data.sh
#   ./scripts/push-data.sh /path/to/ecu.zip
#
# On a multi-user AAOS image, /sdcard can point at user 0 while the driver is
# a different user. If so, set DEST explicitly, for example:
#   DEST=/storage/emulated/10/Android/data/org.netzpfuscher.xcb_can/files/xcb \
#       ./scripts/push-data.sh

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PKG="${PKG:-org.netzpfuscher.xcb_can}"
DEST="${DEST:-/sdcard/Android/data/$PKG/files/xcb}"
ECU_ZIP="${1:-${ECU_ZIP:-}}"

if [[ -z "${ADB:-}" ]]; then
  if command -v adb >/dev/null 2>&1; then
    ADB="adb"
  elif [[ -n "${ANDROID_HOME:-}" && -x "$ANDROID_HOME/platform-tools/adb" ]]; then
    ADB="$ANDROID_HOME/platform-tools/adb"
  elif [[ -x "$HOME/Android/Sdk/platform-tools/adb" ]]; then
    ADB="$HOME/Android/Sdk/platform-tools/adb"
  else
    echo "adb not found. Put it on PATH or set ADB=/path/to/adb." >&2
    exit 1
  fi
fi

"$ADB" wait-for-device

# Do not create the app's data directory as the adb shell user. On modern
# Android the app must own this directory; adb-created folders can be
# unreadable to the app through scoped storage. Launch the app once instead.
if ! "$ADB" shell test -d "$DEST/workspace"; then
  echo "App data folder not found: $DEST" >&2
  echo "Install and launch the app once first, then run this script again." >&2
  exit 1
fi

"$ADB" push "$ROOT/sample-data/megane-etech-xcb.dbc" "$DEST/megane-etech-xcb.dbc"
"$ADB" push "$ROOT/sample-data/live_sample.candump" "$DEST/workspace/live_sample.candump"
"$ADB" push "$ROOT/sample-data/live_sample.blf" "$DEST/workspace/live_sample.blf"

if [[ -n "$ECU_ZIP" ]]; then
  if [[ ! -f "$ECU_ZIP" ]]; then
    echo "ECU archive not found: $ECU_ZIP" >&2
    exit 1
  fi
  "$ADB" push "$ECU_ZIP" "$DEST/ecu.zip"
fi

echo
echo "Data destination: $DEST"
echo "DBC:             $DEST/megane-etech-xcb.dbc"
echo "Workspace:       $DEST/workspace"
if [[ -n "$ECU_ZIP" ]]; then
  echo "ECU archive:     $DEST/ecu.zip (reserved for a future DDT4all module)"
else
  echo "ECU archive:     not pushed (pass a path to ecu.zip as the first argument)"
fi
