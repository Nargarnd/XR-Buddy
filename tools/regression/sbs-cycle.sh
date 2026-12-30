#!/usr/bin/env bash
# Stress test: opens and closes the SBS player in quick cycles, so canvas switches
# overlap, then checks that the glasses display does not keep re-plugging on its own and that the
# session is back in the display mode it started from.
#
#   ANDROID_SERIAL=<serial> tools/regression/sbs-cycle.sh [cycles] [open_s] [closed_s] [mode]
#
#   cycles    how many open/close cycles (default 6)
#   open_s    seconds between opening the player and closing it (default 1.0)
#   closed_s  seconds between closing it and opening it again (default 0.5)
#   mode      display mode to start from: standard (default), wide, desktop3d, hud
#
# Needs what smoke.sh needs: glasses plugged in, Shizuku running, a debug build, the test clip
# files/test/mono.mp4 in the app's private storage. Like smoke.sh it turns the phone's "stay awake"
# on for the run and off at the end, whatever it was before. The session comes back in the mode it started
# from (the player restores it), and the script then stops it, as smoke.sh does (KEEP_SESSION=1 leaves it). If it reports a loop, stop the player (diag sbs:stop); if the display
# keeps re-plugging, unplug the glasses. It tests the debug build (XRBUDDY_PKG names another), which
# installs next to the release; see smoke.sh.
set -u
export MSYS_NO_PATHCONV=1
CYCLES=${1:-6}; OPEN=${2:-1.0}; CLOSED=${3:-0.5}; MODE=${4:-standard}
SETTLE=25    # seconds the last canvas switches get to finish
WATCH=20     # seconds the display must then stay put
PKG=${XRBUDDY_PKG:-dev.nargarnd.xrbuddy.debug}
CLIP=/data/user/0/$PKG/files/test/mono.mp4

send() { adb shell am broadcast -a dev.nargarnd.xrbuddy.DIAG -n "$PKG/dev.nargarnd.xrbuddy.session.DiagReceiver" --es check "'$1'" < /dev/null > /dev/null; }
wake() { adb shell input keyevent KEYCODE_WAKEUP < /dev/null; }
# Seconds since the epoch on the phone, so marks and log lines share a clock.
now() { adb shell date +%s.%N < /dev/null | tr -d '\r' | cut -c1-14; }

LOG=$(mktemp); LOGCAT=; SYSLOG=
# KEEP_LOG=1 keeps the log of a passing run too.
trap 'kill $LOGCAT $SYSLOG 2>/dev/null; [ -n "${KEEP_LOG:-}" ] && cp "$LOG" "$LOG.keep" && echo "      log kept in $LOG.keep"; rm -f "$LOG"; send oled:pause:0; if [ -z "${KEEP_SESSION:-}" ]; then send stop; echo "The session is stopped. Unplug the glasses if you are done."; fi; adb shell svc power stayon false < /dev/null' EXIT
wake; adb shell svc power stayon true < /dev/null
# The broadcast starts the app if it isn't running: its process id is needed below.
send oled:pause:15; send state; sleep 2
PID=$(adb shell pidof "$PKG" < /dev/null | tr -d '\r')
if [ -z "$PID" ]; then echo "FAIL  $PKG is not running"; exit 1; fi
adb logcat -c < /dev/null
# The app's own log (only this build: both builds log under XrBuddy), and the system's word on the
# logical display (added / removed).
adb logcat -v epoch --pid="$PID" -s XrBuddy:I < /dev/null >> "$LOG" &
LOGCAT=$!
adb logcat -v epoch -s DisplayManagerService:I < /dev/null >> "$LOG" &
SYSLOG=$!

# With the release installed the debug build doesn't start by itself: start it (no-op if running).
send start; sleep 10
send "show:$MODE"; sleep 12
send state; sleep 1
if ! grep -q "session state = Active" "$LOG"; then echo "FAIL  no active session to test on"; exit 1; fi
mode_of() { grep -oE "display mode = [A-Za-z0-9]+" "$LOG" | tail -1 | cut -d' ' -f4; }
started=$(mode_of)

removed() { grep -c "Logical display removed" "$LOG"; }
before=$(removed)
for ((i = 1; i <= CYCLES; i++)); do
  wake
  send "sbs:file:$CLIP"; sleep "$OPEN"
  send sbs:stop;         sleep "$CLOSED"
done
last=$(now)
cycling=$(( $(removed) - before ))
echo "      $CYCLES cycles (open $OPEN s, closed $CLOSED s) from $MODE: $cycling display removals while cycling"

sleep "$SETTLE"; wake
settled=$(now)
sleep "$WATCH"
send state; send display; sleep 2
kill $LOGCAT $SYSLOG 2>/dev/null

# Removals after the settle time: nobody asked for those.
late=$(awk -v t="$settled" '/Logical display removed/ { if ($1 + 0 > t + 0) n++ } END { print n + 0 }' "$LOG")
settling=$(awk -v a="$last" -v b="$settled" '/Logical display removed/ { if ($1 + 0 > a + 0 && $1 + 0 <= b + 0) n++ } END { print n + 0 }' "$LOG")
state=$(grep "session state = " "$LOG" | tail -1 | sed 's/.*session state = //' | cut -d';' -f1,2)
display=$(grep -E "Glasses display: " "$LOG" | tail -1 | sed 's/.*Glasses display: //')
echo "      $settling removals in the $SETTLE s after the last command, $late in the $WATCH s after that"
echo "      session: ${state:-unknown}"
echo "      display: ${display:-unknown}"
if [ "$late" -gt 0 ]; then
  echo "FAIL  the display kept re-plugging with no command pending ($late removals in $WATCH s)"
  echo "      log kept in $LOG.keep"; cp "$LOG" "$LOG.keep"
  exit 1
fi
if ! echo "$state" | grep -q "Active"; then
  echo "FAIL  the session did not come back"; echo "      log kept in $LOG.keep"; cp "$LOG" "$LOG.keep"; exit 1
fi
ended=$(mode_of)
if [ "$ended" != "$started" ]; then
  echo "FAIL  started in $started, ended in $ended"; echo "      log kept in $LOG.keep"; cp "$LOG" "$LOG.keep"; exit 1
fi
# The mode is partly a setting; the display's width says whether the glasses' canvas came back too.
width=$(grep -oE "monitor holds id=[0-9]+ [0-9]+x" "$LOG" | tail -1 | grep -oE "[0-9]+x$" | tr -d x)
case "$ended" in Wide|Desktop3D|Game3D) want=3840 ;; *) want=1920 ;; esac
if [ "$width" != "$want" ]; then
  echo "FAIL  back in $ended, but the glasses display is ${width:-unknown} wide (expected $want)"
  echo "      log kept in $LOG.keep"; cp "$LOG" "$LOG.keep"; exit 1
fi
echo "PASS  no re-plug loop, back in $ended at ${width} px wide"
