# Testing without other phones or glasses

XR Buddy is built and verified on one pair of glasses (VITURE Beast) and one phone (POCO F8 Ultra,
HyperOS). This is how changes for other hardware are checked anyway, and how to learn from people
who have it. See [SUPPORTED-DEVICES.md](SUPPORTED-DEVICES.md) for what is expected to work where.

## 1. Nothing broke on the reference devices

After every change to the glasses, display or phone layers:

```bash
ANDROID_SERIAL=<serial> tools/regression/smoke.sh
```

It drives the debug build through its diag broadcasts: session, glasses info, every display mode
(HUD, Wide, 3D, 3D Game, Standard), the SBS player and the camera. On glasses whose motion sensor
the app reads, it also checks the head tracking stream and XR Space. It needs the test clip
`files/test/mono.mp4` in the debug build's storage. After an install
Android asks again for USB access to the camera: accept the dialog on the phone, or the camera step
fails.

## 2. The generic glasses path, on VITURE glasses

The Beast is a USB-C display like any other glasses. Treat it as display-only (no SDK, no controls):

```bash
adb shell am broadcast -a dev.nargarnd.xrbuddy.DIAG -n dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver --es check glasses:generic
```

The `state` diag then says `glasses = display-only`; a session starts without any SDK call, the
trackpad's Wide / 3D / 3D Game are greyed with the reason, and the glasses panel shows the
display-only banner. `glasses:auto` goes back.

## 3. An unknown external display, without glasses

With the glasses unplugged, make Android simulate a second display (Developer options › Simulate
secondary displays, or):

```bash
adb shell settings put global overlay_display_devices 1920x1080/240
```

XR Buddy must not take it over: the phone shows a "New display" card. Answer with the card, or with
the diags `displays:accept`, `displays:reject` and `displays:forget` (forget every answer). Remove it
with `adb shell settings delete global overlay_display_devices`.

## 4. Other phones

- **Android emulator** (an AOSP/Pixel image, Android 15+, arm64 or x86_64 with a matching build):
  add a second display in Extended controls › Displays and run Shizuku through adb. It covers the
  non-Xiaomi phone profile (home-screen apps, no Xiaomi Recents) and the depth model's CPU fallback,
  since the emulator has no OpenCL GPU.
- **Samsung Remote Test Lab**: real Samsung phones in the browser. No glasses, but it shows how
  One UI treats an app with a second display and whether the depth model runs on that GPU.
- **Firebase Test Lab** (robo test): crashes at start-up and on the phone screens across many models.

## 5. How fast the depth model is

The 3D modes are greyed on phones that can only run the depth model slowly on the CPU, or where no
path gives a usable depth map (#196, BUILDING.md › AI 3D: unusable depth maps). To see the
measures, or forget them and the stored fallback after a fix:

```bash
adb shell am broadcast ... --es check depthperf
adb shell am broadcast ... --es check depthperf:reset
```

## 6. XREAL One glasses, without a pair

`tools/xreal-sim/server.py` stands in for the glasses on a PC: the control port, and a motion sensor
on a head that is still or turns (`--motion still|yaw|pitch|roll`). It also fails on purpose:
`--mute` answers nothing, `--refuse` refuses each set command, `--drop <s>` ends each
motion sensor connection after that time, `--silent <s>` stops answering on an open control connection,
`--spike` sends impossible gyroscope values. Diag `xreal:sim:replug[:<ms>]` takes the pair off USB for
a moment. Unplug physical glasses and run the server on the PC:

```bash
python tools/xreal-sim/server.py --motion yaw
```

With the debug build open, use a second terminal. Check `adb logcat -s XrBuddy` for each
reply before sending the next command. A broadcast result alone does not confirm a setting.

```bash
adb reverse tcp:52999 tcp:52999
adb reverse tcp:52998 tcp:52998
diag() {
    adb shell am broadcast -n dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver \
        -a dev.nargarnd.xrbuddy.DIAG --es check "$1"
    sleep 1  # allow the previous setting to settle on the local simulator
}
diag glasses:auto
diag xreal:sim:1s             # xreal:sim selects the original One
diag xreal:bright1s           # opens the link and reads the settings
diag xreal:mode:follow
diag xreal:stabilizer:0
diag xreal:bright1s:13
diag xreal:distance:9
diag xreal:size:130           # screen sync reports 377 inches (450 with --panel-diagonal)
diag xreal:mode:anchor
diag xreal:recenter           # native recenter, one acknowledgement
diag xreal:sim:replug:500     # wait for XREAL 1S on USB again
diag xreal:bright1s           # brightness maximum 9 in Anchor
diag xreal                    # check the model and command replies
diag xreal:mode:follow
diag hostimu:5
sleep 5                       # wait for the stream to end
diag xreal:sim:off
adb reverse --remove tcp:52999
adb reverse --remove tcp:52998
```

Wait for `spatial sync` after changing mode or stabilization, and `screen sync` after
changing distance or size. If the link goes idle, run `diag xreal:bright1s` again.
Stop the server with Ctrl+C. The simulator acknowledges recentering without moving a display.

It follows [XREAL-PROTOCOL.md](XREAL-PROTOCOL.md). It tests XR Buddy's code against that document, not the
document against real glasses, and not the phone's USB network.

## 7. Learning from people with other hardware

Settings › Diagnostics & logs › This phone › **Copy device report** copies what is needed to support a phone or
glasses: the phone profile and SoC, every display's product name and modes, what is on USB, the
glasses layer chosen and its capabilities, why modes are unavailable, how the head tracking stream
did, and the depth model's speed, path and last raw map. No serial numbers. With a report from new glasses:

- add their product name to `session/KnownGlasses.kt` so they start without asking, with
  `wideIsSbs` set from what their 3840-wide output is;
- glasses with a public control SDK get their own `XrGlasses` implementation next to
  `GlassesController`, picked in `GlassesSelector`.

### XREAL One glasses nobody here has

The device report's "XREAL One series" lines, kept after an unplug:

| Line | What it tells |
|---|---|
| `<model> pid …; phase …` | whether the model was recognised, and whether the connection is open |
| `firmware: …`, `dsp firmware: …` | the versions, or how the glasses refused to give them |
| `connection: open over <interface>; … ms` / `failed: …` / `ended: …` | which network was used, and the error when it did not open |
| `brightness: <n>: ok`, `lens tint: …`, `canvas …: …` | the last answer to each command. `taken, but the phone's display did not follow` on a canvas: the 2D/3D command does not re-plug the picture on that firmware |
| `stabilizer read: …`, `stabilizer: …` | whether the picture stabilizer was on, and turned off for the stream |
| `configuration version …; sensor …° against the picture (…); field of view …` | what the factory configuration gave; `assumed` when the pair did not give its lean |
| `messages nobody asked for: …` | ids and counts: button or wear events of a firmware we do not know |
| `Host IMU …`, `stream: …` | the head tracking figures, as on VITURE glasses (below), and the reports lost, odd or skipped |
| `network <interface> […] <- the glasses'` | the phone brought the glasses' network up; without this line it did not |
| `interfaces up: …` | an interface such as `usb0` or `eth0` here with no `<- the glasses'` line: the kernel sees the adapter, Android does not use it |
| `the phone's own network: […] internet works` | the phone kept its internet; `WARNING: it is the glasses'`: it did not |

### Head tracking on a VITURE model nobody here has

The app's head tracking logs enough, in release builds, to tell from a report what the glasses
sent. The device report's "Head tracking" section has the same lines, kept across an app restart:

| Line | What it tells |
|---|---|
| `axes: <axes>, the model's; none stored for these glasses` | the IMU axes in use, and whether the owner stored their own for this pair (#195) |
| `Host IMU stream: <model> pid … (<family>, <packet>), firmware …, link …, report format …` | which glasses and which protocol; "NOT verified" on a model nobody checked |
| `native DoF yes / no …; raw stream asked at <n> Hz (code <c>); before it: …; axes <axes>, the model's / stored for these glasses …` | whether the DoF steps ran, the rate, each rate that was refused or not kept, and the IMU axes the stream reads with |
| `link hid: HID interface …; IMU reports from interface <n>; <n> IMU report(s)` | Gen1: which interface carried the reports |
| `start: 0x…. [..] -> reply 0x…. [..]` or `-> no reply` | how the glasses answered each start command |
| `report: interface <n>: <64 bytes>` | the first 4 reports byte for byte: the layout, the byte order, the time fields |
| `Host IMU figures, first 2 s / last 60 s: …` | the rate and its evenness, lost and out-of-order samples, clock restarts, the glasses' clock against the phone's. The report always has the last minute's; the log gets the first 2 s, then a minute only when something is off in it, and every tenth minute otherwise. Lost samples are counted only where the glasses' own clock times the samples (Gen2) |
| `gyro mean …; accel mean …` | each axis at rest, in the app's frame |
| `accelerometer <x> g; gravity on (x, y, z) …, <n>° from up; temperature …; magnetometer …` | about 1 g when the units are right; about (0, 1, 0) with the glasses level when the axes are right |
| `Host IMU WARNING: …` | a check of the first 2 s failed; the line names the likely cause (below) |
| `odd reports: …` | reports with an unknown id, a wrong length, a checksum that does not match or a value that is not a number: a count of each and the first one byte for byte |
| `hid: unhandled report 0x….: <bytes>` | a report id the model table does not know, logged the first time each id comes |
| `Host IMU ended (<reason>): <n> samples in all, …` | why the stream ended, and its totals |
| `last stop`, `last failure` | what ended the last stream, and the last start that failed, with their age |

What a warning means for the model table (`VitureModels.kt`):
- "no samples in the first 2 s": the start command did nothing, or the reports come under another
  id or on an interface that is not read. The `start:` and `odd reports:` lines say which.
- "the accelerometer reads 9.807 g": the model sends m/s². Set its `accelScale` to 1 / 9.80665.
  Another value: a wrong layout or byte order; compare with the `report:` lines.
- "gravity is on (x, y, z)": the axis mapping is wrong, unless the glasses were not level. The
  three numbers say which of the app's axes got gravity. Only on a model that is not verified.
- "<n> samples a second arrive, <m> were asked for": the model does not keep that rate.

**Check head tracking** (Diagnostics, every build; `space/tracking/HeadCheck.kt`) is what an owner
runs. Its result is in the report under "Check head tracking on <model>: PASSED / FAILED":
- Still part (the glasses lie still for 10 s; the first 2.5 s are not measured, so that the rate
  is settled): 50 samples or more; a rate within 10 % of one the glasses offer; the accelerometer
  within 0.2 g of 1 g; the gyroscope at rest under 0.05 rad/s.
- Three moves with the glasses worn; for each, 2 s to look ahead after "Ready", then 4 s watched: turn left must be a positive turn about the app's
  y, look up about x, tilt to the left shoulder about z, of 15° to 200°. A line that fails names
  what turned ("It turned about -x (look up), expected +y: the axes are wrong in the model table")
  or the sign that is wrong, and a turn of more than 200° says that the gyroscope is in another
  unit. With these three lines the model's `ImuAxes` can be corrected from one report.
- Axes from the moves (`space/tracking/ImuAxesFit.kt`, #195): the axis that turned most in each
  move, with its sign, gives one axis of a mapping. The mapping must be a rotation (each sensor
  axis once, no mirror), and it must put gravity of the still part within 45° of up: two moves
  made the wrong way also give a rotation. Else the line says why there is none. The report has
  it after the moves:
  `axes: in use <axes>, the model's …; from the moves <axes>, the same / not the same`. When it is
  not the same, the result offers "Use these axes for these glasses": the axes are stored for that
  pair only (product id and serial hash, `ImuAxesStore`), the stored bias goes, and the next
  stream reads with them. "Go back to the standard axes" removes them. A model whose every unit
  gives other axes needs its `ImuAxes` corrected; one unit that differs keeps its own.
- The check holds the motion sensor's stream: XR Space is greyed while it runs, and it does not
  start while XR Space is open. A run whose samples stop (an unplug, a session stop) ends with
  that reason and keeps no result.

In a debug build on the Beast, diag `imu_fault:scale`, `imu_fault:axes`, `imu_fault:silent:<hz>`
and `imu_garble:<n>` force these lines, and `axes:set:-1,2,-3` reads the Beast as a unit with a
turned sensor ([SDK-VERIFICATION.md](SDK-VERIFICATION.md)).
