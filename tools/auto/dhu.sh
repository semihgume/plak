#!/bin/bash
# Starts the Android Auto Desktop Head Unit (the car-screen simulator) against the phone on adb.
#
#   tools/auto/dhu.sh              a window on the desktop, clickable with the mouse
#   tools/auto/dhu.sh --headless   no window; drive it through the command pipe
#
# Before running: on the phone, Android Auto settings > overflow menu > "Start head unit server"
# (needs Android Auto developer mode; "Unknown sources" must be on for a sideloaded app to show).
# Install the simulator once with: sdkmanager "extras;google;auto"
#
# Console commands go into $DHU_DIR/dhu.in, for example:
#   echo "screenshot /tmp/car.png" > "$DHU_DIR/dhu.in"
#   echo "tap 640 360" > "$DHU_DIR/dhu.in"     (coordinates on the 1280x720 car display)
# Output goes to $DHU_DIR/dhu.log; "Verify returned: ok" means the phone is connected.
set -euo pipefail

SDK="${ANDROID_HOME:-$HOME/Android/Sdk}"
DHU="$SDK/extras/google/auto"
DHU_DIR="${DHU_DIR:-${TMPDIR:-/tmp}/plak-dhu}"
[ -x "$DHU/desktop-head-unit" ] || { echo "Desktop Head Unit not found in $DHU" >&2; exit 1; }

# The binary needs libc++.so.1; if the system has none, the NDK ships one.
LIBS="$DHU"
if ! ldconfig -p | grep -q 'libc++\.so\.1'; then
    NDK_LIB=$(find "$SDK/ndk" -path '*linux-x86_64/lib/libc++.so.1' 2>/dev/null | sort | tail -1)
    [ -n "$NDK_LIB" ] && LIBS="$(dirname "$NDK_LIB"):$LIBS"
fi

mkdir -p "$DHU_DIR"
rm -f "$DHU_DIR/dhu.in"
mkfifo "$DHU_DIR/dhu.in"
adb forward tcp:5277 tcp:5277 >/dev/null
echo "commands: $DHU_DIR/dhu.in   log: $DHU_DIR/dhu.log"
cd "$DHU"
tail -f "$DHU_DIR/dhu.in" | LD_LIBRARY_PATH="$LIBS" ./desktop-head-unit "$@" -c config/default_720p.ini > "$DHU_DIR/dhu.log" 2>&1
