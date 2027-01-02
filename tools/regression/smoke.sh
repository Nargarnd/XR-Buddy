#!/usr/bin/env bash
# Regression smoke test on the reference devices (VITURE Beast on a phone over adb), driven by the
# debug build's diag broadcasts. Run after every change to the glasses / phone layers:
#
#   ANDROID_SERIAL=<serial> tools/regression/smoke.sh
#
# Needs: glasses plugged in, Shizuku running, a debug build installed, the test clip
# files/test/mono.mp4 in the app's private storage. It switches display modes and turns the
# camera on and off. At the end it stops the session, so that no still picture stays on the glasses' OLED
# panels (#235; KEEP_SESSION=1 leaves it running, in the Standard mode), and it pauses the screen protection while it runs. It changes no glasses settings
# (brightness, dimming...), it only reads them; on glasses whose IMU the app can read, it turns
# their head tracking off for 3 s and puts it back, then checks Glasses Home's XR Space entry,
# opens XR Space without the stored windows it would restore, starts Settings on the phone and opens
# it in a window (the window asks, the test answers "Move it here", Settings moves in), clicks and
# types in it, exits (the window is kept) and opens the space again (it comes back), closes Settings' window
# (Settings is stopped), and closes the space. When the space is open or holds windows kept since
# an Exit, those windows are someone's: the XR Space steps are skipped, and the run says so.
#
# The debug build has its own id and installs next to the release; with the release running too,
# the debug build takes the glasses from it when the test starts a session. XRBUDDY_PKG names
# another build to test.
set -u
export MSYS_NO_PATHCONV=1
PASS=0; FAIL=0
PKG=${XRBUDDY_PKG:-dev.nargarnd.xrbuddy.debug}

send() { adb shell am broadcast -a dev.nargarnd.xrbuddy.DIAG -n "$PKG/dev.nargarnd.xrbuddy.session.DiagReceiver" --es check "'$1'" < /dev/null > /dev/null; }
# Both builds log under the tag XrBuddy: only this build's process counts.
logs() {
  local pid; pid=$(adb shell pidof "$PKG" < /dev/null | tr -d '\r')
  [ -n "$pid" ] || return 0
  adb logcat -d --pid="$pid" -s XrBuddy:I < /dev/null | cut -c32- | tr -d '\r'
}

# expect <name> <seconds> <regex>: waits for a matching log line since the last `adb logcat -c`.
expect() {
  local name=$1 secs=$2 re=$3 i
  for ((i = 0; i < secs * 2; i++)); do
    if logs | grep -qE "$re"; then echo "PASS  $name"; PASS=$((PASS + 1)); return 0; fi
    ((i % 20 == 19)) && adb shell input keyevent KEYCODE_WAKEUP < /dev/null
    sleep 0.5
  done
  echo "FAIL  $name   (no log matching: $re)"; FAIL=$((FAIL + 1)); return 1
}

# Every step wakes the phone first: `svc power stayon` only holds while it charges, and a phone
# that dims mid-run turns the glasses display off with it.
step() { adb shell input keyevent KEYCODE_WAKEUP < /dev/null; adb logcat -c < /dev/null; send "$1"; }

adb shell input keyevent KEYCODE_WAKEUP < /dev/null
adb shell svc power stayon true < /dev/null

# Also after Ctrl-C: no session and no pause stay behind (AGENTS.md).
cleanup() {
  send oled:pause:0
  if [ -z "${KEEP_SESSION:-}" ]; then
    send stop
    echo "The session is stopped. Unplug the glasses if you are done: the phone is mirrored on them until they go black."
  fi
  adb shell svc power stayon false < /dev/null
}
trap cleanup EXIT
send oled:pause:15 # no black in the middle of a step; it ends by itself
step state
if ! logs | grep -q "session state = Active"; then
  step connect; sleep 6; step start
fi
for _ in 1 2 3 4 5 6 7 8 9; do step state; sleep 1; logs | grep -q "session state = Active" && break; sleep 4; done
                                expect "session active"         5 "session state = Active"
# The mode the session is in, read now: every step clears the log, so after `info` it is gone.
mode=$(logs | grep -oE "display mode = [A-Za-z0-9]+" | tail -1 | cut -d' ' -f4)
step info;                      expect "glasses info"          15 "Glasses info: .* fw="
hostimu=$(logs | grep -oE "hostImu=(true|false)" | tail -1)

# Every display mode once, ending in Standard; a mode the session is already in logs nothing.
[ "$mode" = Hud ] && { step show:standard; expect "Standard (from HUD)" 40 "Session active on display [0-9]+( \(work display on display [0-9]+\))?$"; }
step show:hud;                  expect "HUD"                   40 "Session active on display [0-9]+ \(HUD on display"
step show:wide;                 expect "Wide (3840x1200)"      40 "Glasses display: .*3840x1200"
                                expect "  session restarted"   40 "Session active on display [0-9]+( \(work display on display [0-9]+\))?$"
step show:desktop3d;            expect "3D desktop"            40 "Session active on display [0-9]+ \(3D desktop on display"
step show:game3d;               expect "3D Game"               40 "3D Game: apps on display"
step show:standard;             expect "Standard"              40 "Session active on display [0-9]+( \(work display on display [0-9]+\))?$"

step "sbs:preview:/data/user/0/$PKG/files/test/mono.mp4"
                                expect "SBS player"            20 "SBS: video "
send sbs:stop; sleep 3

# After an install Android asks again for USB access to the camera: accept it on the phone.
step camera:on;                 sleep 3
logs | grep -q "asking for USB permission" && echo "      (accept the camera's USB permission dialog on the phone)"
                                expect "camera peek"           60 "Camera: streaming on display"
send camera:off; sleep 2

# The app's own head tracking stream, only where the glasses and the link give it.
[ "$hostimu" = "hostImu=true" ] && { step hostimu:3; expect "host IMU"            15 "Host IMU: [1-9][0-9]* samples"; }
# XR Space over the session (it needs that stream), opened and closed. Only from a closed space
# with no windows: an open space, or windows kept since an Exit, belong to the person using it.
space=run
if [ "$hostimu" = "hostImu=true" ]; then
  step space:state; sleep 3
  if ! logs | grep -q "space:state: closed; session"; then
    space=skip
    echo "SKIP  XR Space steps: the space is open or holds windows; close it (and its windows) to run them"
    logs | grep -oE "space:state: .{0,160}" | tail -1 | sed 's/^/      /'
  fi
fi
[ "$hostimu" = "hostImu=true" ] && [ "$space" = run ] && {
  # Glasses Home's XR Space entry says it can open.
  step space:entry;             expect "XR Space entry: Ready" 10 "space:entry: Ready"
  # Bare: without the stored windows Restore last space would reopen.
  step space:open:bare;         expect "XR Space"              15 "XR Space: open \("
  # An app that runs on the phone, in a window: the window asks, and the answer moves it in. Then a
  # click at its centre through the space's pointer, and it closes again. Settings starts on its main
  # page: am start alone brings back the page it had open, and the click would change a setting there.
  adb shell am start -W --display 0 --activity-clear-task -a android.settings.SETTINGS > /dev/null < /dev/null
  step space:open:com.android.settings
                                expect "  window asks"         25 "XR Space: window [0-9]+ asks how com.android.settings comes in"
  step space:answer:focused:move
                                expect "  app moved in"        15 "XR Space: window [0-9]+: com.android.settings on display [0-9]+ \(moved from display"
  step space:click:focused;     expect "  click in the window" 10 "XR Space: click on window [0-9]+ at .*: delivered"
  step space:type:xr;           expect "  text typed"          10 "XR Space: typed 2 character\(s\) into window [0-9]+, display [0-9]+: delivered"
  # Exit keeps the window with its app; opening again brings it back.
  step space:exit;              expect "  window kept on exit" 10 "XR Space: [0-9]+ window\(s\) kept with their apps"
  step space:open:bare;         expect "  window back"         15 "XR Space: [0-9]+ kept window\(s\) back"
  step space:close:focused:app; expect "  window closed"       10 "XR Space: window [0-9]+ closed"
  step space:exit;              expect "  XR Space closed"     10 "XR Space: closed"
}

step state;                     expect "session still active"  10 "session state = Active"

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
