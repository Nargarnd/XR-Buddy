# VITURE SDK verification on this Beast

Which firmware-gated SDK features this unit actually supports. Fill the table from one session
with the tools in **Settings › Diagnostics & logs › Glasses SDK checks** (or over adb, below). Each green row unlocks
the matching [issue](https://github.com/Nargarnd/XR-Buddy/issues).

## What the SDK offers that the app does not use

| Capability | SDK API | Gate |
|---|---|---|
| Host IMU pose stream | `open_imu(POSE)`, float[7] `[roll,pitch,yaw,qw,qx,qy,qz]` NWU + timestamp | 2.3 notes: never fires on Beast; 2.4 needs a firmware update |
| Host IMU raw stream | `open_imu(RAW)`, float[10] gyro/accel/mag/temp + timestamp + vsync | Works at 60 to 500 Hz, with the SDK and without it (`HidLink`, [VITURE-PROTOCOL.md](VITURE-PROTOCOL.md)); results below |
| 3D SBS | `native_set_display_mode(0x3A)` | re-plugs the display like Wide canvas |
| 120 Hz / 1080p native modes | codes 0x31..0x42 | firmware accepts a subset |
| Display-mode callback | state callback id 2 | handled now (`refreshAll`: the values are read again once the switch has settled) |
| Duty cycle | `get/set_duty_cycle` 0..100 | Beast support unknown |
| Pass-through camera | `xr_camera_provider_*`, UVC 0C45:6368, 1080p30 MJPEG | device may not be exposed |
| SDK log hook, sn hash, device type | `set_log_hook`, `get_sn_hash`, `get_device_type` | done (log + "Glasses info") |

Not in the SDK at all: colour profiles, auto-brightness, auto-shutdown, spatial audio, button
remap, firmware update, battery, follow speed, 6DoF (Luma Ultra only).

## Session script (about 20 minutes)

Settings › Advanced: **Glasses USB link = Always**, **Glasses SDK log = Debug**. Keep
Settings › Diagnostics & logs open; tap **Copy** on the log at the end and paste it below the table.

1. Plug in. Expect `Glasses connected … fw= type= sn=` and `Glasses display: … @60.0 Hz`.
2. Press the glasses buttons: brightness, volume, film, long-press L+ for the OSD mode. Expect `glasses callback id=…` lines, including id 2 and the raw id 3 value.
3. Take the glasses off for 5 s and put them back on. Expect id 5 `0` then `1`. **Glasses info** shows the `wear=` read-back.
4. **Try display mode**, one code per tap, let each revert: 1920x1200 @120, 1920x1080 @120, 1920x1080 @60, UltraWide 3840x1200 @120, 3D SBS 3840x1200 @120, 3D SBS 3840x1200 @60, 3D SBS 3840x1080 @60, UltraWide 3840x1080 @60, UltraWide 3840x1200 @60, 1920x1200 @90. Note `set=`, `readback=` and the `Glasses display: … @Hz` line after the re-plug.
5. **Glasses info** shows `duty=`; if it is a percentage, tap **Duty 42** then **Duty 98** and watch the panel.
6. **IMU pose 5 s** and **IMU raw 5 s** (native mode, Anchor). If both report 0 samples, **IMU in bypass** (re-plugs the display).
7. **List USB devices**: look for `0c45:6368`.
8. Audio: 2 minutes of music in a session. Diag `audio` should list the glasses' `hdmi` output as preferred for media (see [TROUBLESHOOTING.md](TROUBLESHOOTING.md), crackling sound); note any crackle.

### Over adb (debug build)

```powershell
adb shell am broadcast -n dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver -a dev.nargarnd.xrbuddy.DIAG --es check info
adb shell am broadcast -n dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver -a dev.nargarnd.xrbuddy.DIAG --es check imu_raw
adb shell am broadcast -n dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver -a dev.nargarnd.xrbuddy.DIAG --es check mode:36
adb logcat --pid=$(adb shell pidof dev.nargarnd.xrbuddy.debug) -s XrBuddy XrBuddyGlasses libglasses
```

Checks: `info`, `imu_pose`, `imu_raw[:<rate code 0..5>[:<seconds>]]` (logs the rate that arrived, the spread of the intervals, lost samples, each axis' mean and spread, and the gyroscope's integral), `imu_stream:<rate code|off>` (leaves the raw stream open beside other commands; `off` logs what arrived), `imu_tap[:<reports>]` (HID link: logs the next reports byte for byte), `space:pose[:<seconds>]` (the head tracker's yaw, pitch and roll twice a second: turn left, look up and tilt toward the left shoulder are positive), `space:drift` (30 s of rest, then how far the heading moves in 60 s; the glasses must lie still), `space:calib` (the manual bias capture: 5 s lying still; `space:calib:forget` drops the stored bias), `space:check:<scale|axes|clock|off>` (from the next open, also on a tracker that runs already: the head tracking check before XR Space opens fails as with a sensor that reads a wrong scale, axes the wrong way, or a clock at the wrong rate; `off` ends it), `space:latency` (how old the newest pose is when read, and the samples' arrival jitter), `space:filter:<fusion|gyro>` (the gyroscope alone, to compare), `space:open` / `space:exit` (XR Space over the session: a world-locked grid while it has no window, a line every 10°, straight ahead and the horizon brighter; the controls of mockup 2A), `space:state` (its host, frames per second and pose, or why it can't open; closed with windows kept since an Exit, it lists them), `space:open:<package[/activity]>[:ask|move|fresh]` (an app in a window of its own, at the next free place of the ring at the horizon; an app that has a window gets the focus instead; the seventh window is refused with "Close a window first" on the status line; an app that runs already on another display makes the window ask, as from the dock, unless `move` or `fresh` says how it comes in), `space:answer:<id|focused>:<move|fresh>` (what the question's buttons do: the app's task moves in as it is, or the app starts fresh), `space:open:home` (the app picker in a window: a tap on an app opens it in the picker's place), `space:open:moonlight` (what the dock's Moonlight button does: XR Buddy's Moonlight library in a window, where a game then streams at the window's size; with a Moonlight window open, that window gets the focus), `space:close:<id|all|newest|focused>[:app|phone]` (a window closes with its app moved to the phone, or stopped; `all` closes each window that way; `newest` the window opened last; `focused` the one with the focus), `space:layout` (every window: its display, place, scale, order, and the apps whose picture-in-picture is off), `space:entry[:tap]` (what Glasses Home's XR Space entry shows: `Ready(lastWindows=n)` (with `refused=…` after a refused open), `Unavailable(reason=…)` or `Running(windows=n)`; `tap` does what a tap on it does), `space:open:bare` (the space without the stored windows Restore last space would reopen; windows kept since an Exit come back; the smoke test runs its XR Space steps only from a closed space with no windows), `space:set:<density|pause|restore|ring|tilt|speed>:<value>` (Settings › XR Space, as the phone sets them; logs the settings), `space:chip:<id>[:here]` (the trackpad's window chip: focus the window, or bring it to where the head looks), `space:resume` (the app windows the space of these glasses had, in their places; they stay kept until their window is closed, also when other windows open first), `space:text[:<scale>]` (a synthetic text page in a window, at a scale from 0.5 to 2.2), `space:scale:<s>` (the newest window's scale), `space:fov:<deg>` (the grid at that diagonal field of view: with the film clear, put a line on a door frame and turn the head; the line stays on the edge only at the true value; `space:fov:off` goes back to the model's), `space:perf[:<seconds>]` (GPU and GL thread time per frame, time between frames, windows with a new frame), `space:mtp` (from the IMU sample to the display, from SurfaceFlinger's frame times), `space:lead:<ms>` (how far ahead the pose is predicted), `space:peak:<on|off>` (from the next open: whether the phone's screen is held at its fastest rate while the space is an activity on the glasses), `space:snap:<on|off>`, `space:hold:<px>` (the dead zone; 0 turns it off), `space:chrome:<on|off>` (the status line, handle bars and dock of mockup 2A; `space:state` says whether they are drawn, how many apps the dock has, whether the empty space's hint shows, whether the status line is faded over a window, and how many windows out of view have a marker at the edge), `space:dock:<degrees below>` (the dock's place below the horizon, to tune), `space:sharpen:<k>`, `space:offset:<pitch>:<roll>`, `space:settings` (what the XR Space trackpad's settings button does: the trackpad comes to the front on the phone, and Settings › XR Space opens above it; Back returns to the trackpad), `space:where` (where each window's centre, grab bar, handles and bottom-right corner, the open close menu's two buttons, the dock's buttons (`dock.app<n>`, `dock.moonlight`, `dock.add`, `dock.recenter`) and the markers of windows out of view (`marker.w<id>`) are on the picture now, in view pixels: the targets for the next checks), `space:move:<x>,<y>` (the space's pointer to that point of the picture; logs what it points at), `space:click:<x>,<y>` (logs whether the shell delivered it; `space:click:newest` or `space:click:focused` brings that window to where the head looks and clicks its centre), `space:drag:<x>,<y>:<x>,<y>` (a long press at the first point, moved to the second, let go: a drag in an app, a grab on a handle bar, a resize on a corner), `space:scroll:<ticks>`, `space:resize:<x>,<y>:<ticks>` (a window held there and scrolled with two fingers), `space:key:<code>`, `space:type:<text>` (to the focused window), `space:grab:<id>:<yaw>,<pitch>` (a window to a place), `space:scale:<id>:<s>`, `space:rotate:<id>`, `tour[:reset|skipall|lock|coach|show:<tour>]` (the phone screens' tours: how many steps were seen, per tour, and whether Glasses Home's coach card was seen; `coach` shows that card again and turns Skip all off; `reset` is Settings › App tour › Reset all tours, `skipall` its Skip all; `lock` shows the unlock explanation before the next lock; `show:<tour>` shows that tour again from its first step and opens its screen: `main`, `sbs`, `setup`, `settings`, `diagnostics`, `settings_display`, `settings_sound`, `space_settings` and `advanced`; `trackpad` and `space` open the trackpad, `film` shows with the next film; each step logs `Tour: <tour> shows <step>`), `crash[:test|forget]` (the crash record: the stored record and whether its notice shows; `test` throws an exception on the main thread, so the app closes and the next start shows "XR Buddy closed last time"; `forget` deletes the record), `language` (the language chosen for the app, those Android gives its process, those the texts outside the screens are read in, and the font size: the first of the third is the chosen one, also after a Stop, when Android can give the process the phone's language only), `input[:<on|off|toggle>]` (the external mouse and keyboard: the state, the path, the devices and what was forwarded, with no key names; or passthrough on, off or the other way), `hostimu[:<seconds>|on|off]` (the app's own head tracking stream, `XrGlasses.openImu`: samples in the app's frame and in m/s², with the glasses' head tracking off while it runs; logs `Host IMU: <n> samples` and the same figures as `imu_raw`), `headcheck[:start|go|cancel]` (Diagnostics › Check head tracking over adb: the last result; `start` runs the still part, 10 s; each `go` watches the move the log asks for, 4 s, in the order turn left, look up, tilt left; the result is logged and kept for the device report), `hostimu:report` (the device report's "Head tracking" lines: the last stream's start, figures, warnings and end, what the link saw, the last stop and the last failure), `axes[:set:<x>,<y>,<z>|clear]` (the IMU axes of the glasses in use, #195: `axes: <axes>, the model's; none stored for these glasses` or `<axes>, stored for these glasses (the model's: …)`; `set` stores a pair's own axes, as "Use these axes for these glasses" in Check head tracking does: each is the sensor's axis 1 to 3 with a sign, and the three must make a rotation (the Beast's are `1,-2,-3`; `set:-1,2,-3` reads the Beast as the turned unit of #195 does, and XR Space then refuses with "Gravity reads … from up"); `clear` goes back to the model's; a change drops the stored bias, is refused while XR Space or Check head tracking runs, and takes effect at the next start of the stream), `imu_fault:<refuse|silent>:<hz>` (from the next start of the app's head tracking: the rates above `<hz>` are refused, or start and send no samples, as with glasses whose firmware does not keep a rate the SDK lists; `imu_fault:scale` reads the accelerometer 9.81 times too large, as if a model sent m/s², and `imu_fault:axes` reads the axes a quarter turn off: each brings its `Host IMU WARNING` line; `imu_fault:off` ends it), `imu_garble:<n|off>` (HID link: every `<n>`th IMU report is damaged before it is read, in turn another id, cut short, a changed byte and a value that is not a number: the `hid: odd reports` line and the report's counts), `imu_bypass`, `duty:<n>`, `mode:<hex>`, `keep`, `standard`,
`oled[:worn:<0|1|auto>|:idle:<seconds|auto>|:shift:<step|auto>|:nosession:<0|1>|:pause[:<minutes>]]` (burn-in protection, #235: logs the settings, whether the glasses are worn, the last input and movement, what is shown now and when that changes, how much the picture changed at the last look, and the pixel shift; `worn` plays the wear sensor, `idle` sets this time for "not worn" and dim and twice it for dark, `shift` plays a step of the pixel shift, `nosession:1` lets a debug build beside the release keep the USB link without a session, `pause` keeps the picture for 10 minutes, or 60 at most, and ends by itself; 0 ends it now), `usb`,
`xreal[:sim[:<host>|:1s[:<host>]|:off|:replug[:<ms>]]|:bright:<0..8>|:tint:<0..8>|:3d:<0|1>]`
(XREAL One series, #210. `xreal` logs the device report. `sim` selects a One and `sim:1s` a 1S.
Use [the simulator](TESTING-OTHER-DEVICES.md#6-xreal-one-glasses-without-a-pair) with `adb reverse`
or supply a host. `sim:replug` keeps the selected model. `sim:off` ends the simulation.),
`xreal:bright1s[:<0..13>]` (without a value, read brightness, mode, stabilization, size and distance),
`xreal:mode:<anchor|follow>`, `xreal:stabilizer:<0|1>` (Follow only),
`xreal:size:<80|90|95|100|130>` (percent at the current distance), `xreal:distance:<1..10>` (whole metres),
`xreal:recenter` (native 1S recenter. Stop head tracking before changing native display settings.),
`lock[:<on|off>]` (Lock mode, #248: locks at once or unlocks, and says which it is; the log has what came of the panel's power calls; kill the shell service in between to see the panel come back on), `vendortip` (closes the phone maker's DisplayPort error tip, Honor's "Easy Projection" dialog, when it has the focus), `usbgrant` (grants the glasses' USB permission through the shell, then logs whether the app holds it), `sdklog:<0..3>`, `link:<ondemand|session|always>`, `connect`, `wear`, `hz120:<0|1>`,
`canvas:<standard|wide|sbs>`, `dof:<0|1|2>`, `side:<0|1>`, `brightness:<n>`, `size:<n>`,
`distance:<n>`, `film:<n>`, `preset:<name>`, `sbs:<play|file:<path>|startplay[:<path>]|pause|seek:<ms>|stop|tracks|audio:<key>|text:<key|off>|subfile:<path>|format:<auto|full|half>|gpuprep:<0|1>|depthredraw:<0|1>|depthoverlap:<0|1>|depthsame:<0|1>|depth>` (depth: the depth curve and the black bars of the AI 3D that runs, a film's or the 3D desktop's, how many inputs were equal to one of the last two, the model runs skipped for them, and the time spent comparing (far longer in a debuggable build, see BUILDING.md); gpuprep: the depth input prepared on the GPU or the CPU; depthredraw:1: a full redraw for every depth map, as before 0.4.0; depthoverlap:0: each map normalised before the model takes the next input, as before 0.4.0; depthsame:0: the model runs on an input equal to one of the last two too, as before (still counted); tracks: the film's audio and subtitle tracks as the film remote lists them, `<group>:<track>` keys, `*` on the ones playing; audio/text pick one by key, text:off hides subtitles; subfile: loads a subtitle file the app can read),
`display`, `state`, `start`, `autostart:<on|off>` (Settings › Session › Start when the glasses connect; off lets a test switch the canvas with no session starting by itself, when none was running), `home[:where|simulate-refused|clear]` (Glasses Home to the front, as the trackpad's Home button, and 1 s later a `home:` line: the display Glasses Home was asked for, the display it is on, the displays of its tasks in `am stack list`, the recorded refusal of the glasses display (#197) and the glasses picture in use; `where` only logs that line; `simulate-refused` makes the next Glasses Home that opens act as if Android opened it on the phone's display: on a session with apps on the glasses display the session records the refusal and restarts on the work display, on a session on the work display it stops with the reason; `clear` forgets the refusal, as Settings › Advanced › Glasses picture does), `tasks` (how many times the running apps were listed with `am stack list` since the app started, and the mean ms per call; debug builds also log each read of Glasses Home's running list), `launch:<package/class>` (starts an app on the session's apps display the way a tap in Glasses Home does, and logs Android's answer; quote a class name with a `$` for both shells, or `$HomeActivity` is lost before the app sees it: `adb shell "am broadcast … --es check 'launch:com.google.android.youtube/.app.honeycomb.Shell\$HomeActivity'"`), `stop` (as the Stop button), `loop[:restart|reset|forget|unshown:<1200|both|gone|off>]` (the guard that stops a session restarting itself again and again, see [BUILDING.md](BUILDING.md): the restarts counted in the last 60 s by cause, whether it stopped the session and why, the display modes sent and not shown since the plug-in, and the modes this phone did not show; `restart` restarts the session as a counted restart of its own, so the fifth in 60 s stops it; `reset` clears the guard as an unplug does; `forget` tries the modes not shown again, as a start by hand does; `unshown` acts as a phone that does not show 3840x1200 (`1200`), any 3840-wide mode (`both`), or that gets no display back for 3840x1200 (`gone`): the glasses do switch, only XR Buddy's check of the display is told otherwise, and what it remembers is kept apart and dropped by `off`), `gc` (ART's garbage counters so far: collections, their time, bytes allocated and freed), `sibling` (whether the release or the debug build holds the glasses;
[BUILDING.md](BUILDING.md)), `audio` (the glasses' sound outputs and the one preferred for media),
`npu[:on|off|download|install:<path>|failtest:<0|1>|recompile|remove|test|test:game]` (AI 3D on the Snapdragon NPU:
state, chip, compiled models, the last setup failure; `install:` takes a file the app can read, such as
`/sdcard/Android/data/dev.nargarnd.xrbuddy.debug/files/qnn-runtime-2.52.0.aar`; `failtest:1` makes
the next setups fail after the NPU has compiled and run the model, as on a phone where the test
doesn't pass; `recompile` forgets the compiled models, so the next AI 3D start runs the
GPU-then-NPU path; `test` runs the setup's check on demand, the video model or the debug override in
`files/models/depth.tflite` (`test:game` the game model) compiled for the NPU and one inference
compared with the CPU's, logged as `NPU test: passed|failed, …`),
`depth[:badmap:<nan|inf|const|fail>[:<gpu|gpu32|cpu>]|:badmap:off]` (AI 3D's depth path, #196: the
device report's line, `AI 3D: last run …`, with the path, the GPU precision, the last raw map's
range and values that are not numbers, the unusable maps, the fallbacks, the stored step and the
GL renderer; `badmap` makes the model give unusable maps (`fail`: makes its runs fail, #249) from the next map, on the NPU and each path
up to the one given, `gpu32` when not given, to show the fallback chain; `off` stops it and forgets
the fallback it caused; see BUILDING.md › AI 3D: unusable depth maps), `depthperf[:reset]` (the
depth model's speed per profile; `reset` also forgets the stored fallback),
`ayaneo[:apply|revert|reset|pretend:<on|off>]` (Settings › Display › Keep the console's screen on, for AYANEO consoles: the console's setting now and XR Buddy's record of the value it had; `apply`, `revert` and `reset` as the setting's buttons; `pretend:on` shows the setting on a phone that is not an AYANEO console), `pointer` (where the trackpad's pointer is on the glasses, to see whether a touch moved it), `remote[:open]` (the session remote on the phone, trackpad, film remote or XR Space remote, and its layout, upright or wide, with the window's size; `open` brings it to the front first and logs a second later), `a11y[:passthrough:<on|off>]` (TalkBack and the trackpad, #172: whether the trackpad's area takes plain touches while explore by touch is on, the area, and whether explore by touch is on; on by default), `cursor[:idlewindow:<transparent|keep|hide>]`
(what the cursor's full-screen window does while the cursor has idled away: transparent, the
default, leaves no layer to compose; keep is the old behaviour; hide also frees its buffers but
shows the next move later), `density:<dpi>` and
`letterbox[:on|off|reset]` (Settings › Display › Density and "Letterbox portrait-only apps", applied at the next
session start; `letterbox` alone says what Android did with that setting on the glasses display and
the work display, and `reset` makes the next session check again),
`shaders[:fail:<plain|depth|hud|off>]` (the shader programs of the 3D views: the last build of each
set, with its time, or why it failed; `fail` breaks a set from the next view on: the plain picture
shows instead of AI 3D or HUD, and a broken plain set leaves the picture black),
`picture[:auto|composed|mirror]` (Settings › Advanced › Glasses picture, see [BUILDING.md](BUILDING.md): sets the
path, live between the work display and its mirror, else with a session restart, and the
`Glasses picture:` line that follows gives the result; alone it logs the path, whether apps run on the
glasses display, and what the mirror did: `on, display N mirrored`, `off`, or why it was refused and
the composed picture kept. After a refusal, later starts skip the mirror until the app starts again or
a glasses picture is chosen).

## Outcome (2026-10-29, driven over adb)

| Question | Result |
|---|---|
| Firmware string | `20.0.01.026_20260716`, SDK 2.4.0, device type 1 (Gen2), sn hash readable |
| Accepted native display modes and achieved Hz | **0x36 1920x1200 @120: Android renders at 120.0 Hz (`renderFrameRate 120.00001`).** Switching to it re-plugs the display, like every mode change (timings below). On Android 16 the display dropped for about 3 s and HyperOS re-added it disabled until confirmed or `cmd display enable-display 2` was run (the app does that). 0x31 1920x1080@60, 0x33 1920x1080@120 (readback only), 0x37 SBS 3840x1080@60, 0x3A SBS 3840x1200@60, 0x3D UltraWide 3840x1080@60, 0x40 UltraWide 3840x1200@60 all accepted; the resolution changes re-plug the display (session restarts). Firm rejections (`usb exec error`): 0x35 1200p90, 0x3C SBS 1200p120, 0x42 UltraWide 1200p120. The display-mode callback confirms a mode 2.5–3 s after the command; a read-back before that can still give the old mode. On firmware 20.0.01.025 the read-back can also stick: it kept giving 0x36 while the display was 3840 wide or 1920 wide at 60 Hz, and the glasses ignored 0x36 (sent again, or after 0x3A) while they believed they were in it. 0x34 still re-plugged them in 1.3 s; 120 Hz came back after the app was reinstalled, which closed its USB link (seen once, not reproduced). On the Beast, which offers one display mode at a time, the app checks every read-back against the width and refresh rate of the phone's display (`GlassesController.fitsDisplay`, `trustedMode`); other models are not checked, as their phone may show another rate than the mode's. It sends another code of the same canvas first, once per mode until the glasses are unplugged or Start or Connect is tapped (`glasses report … already but the display is …; sending … first`), and logs `the glasses stay at …` when that did not help. This is not reset when the USB link opens again: some phones enumerate the link again at each display re-plug, and each detour re-plugged the display again (#193). A session start that sent a mode and, after the settle time, still finds the display in another mode does not send it again until the glasses are unplugged for 5 s, or Start or Connect is tapped (`standard mode: … was sent and the display is still …; not sending it again …`), also when the USB link opens again (`ModeTries`). When the display has the mode's width at another refresh rate, the session counts it once per plug-in for the phone build (`Build.FINGERPRINT`) and the glasses model (`UnshownModes`), but not when this phone showed that mode with these glasses before, and not when the display offers that rate (`Display.getSupportedModes`). After two plug-ins it asks the glasses for 60 Hz and greys out Settings › Display › 120 Hz with `This phone showed the glasses at 60 Hz only. To try 120 Hz again, stop the session and tap Start session.` A start by hand, Connect and diag `loop:forget` forget the count. |
| Display-mode callback (id 2) fires | Yes, on every change. Payload is the **native** code (52 = 0x34, 54 = 0x36, 49 = 0x31, 55 = 0x37, 61 = 0x3D). |
| Film callback raw value (steps or voltage) | **Steps 0..8** (values 6, 7, 8 seen while pressing R+/R-), so `State.film = value` is right. Brightness (id 0: 4..6), volume (id 1: 9..14) and DoF (id 4: 2 Follow, 0 Off, 1 Anchor) all arrive from the physical buttons while the link is held. A long press on R1 (recenter) makes libglasses log `ProtocolParserV2: Payload length invalid: 0`; harmless. |
| Wear status callback / `wear=` read-back | `get_wear_status` answers (0 on the desk). Callback id 5 fires both ways with the link held: `1` on wearing, `0` about 10–20 s after the glasses come off (a 5 s removal is too short to be reported), `1` again on wearing. The wear-off unlock in `SessionManager` is therefore trustworthy with the default "In session" link policy. |
| Duty cycle readable / settable | Readable (38 % at brightness 5). `set_duty_cycle(42)` returns ok but the read-back stays 38 %: no effect. Treat as read-only. |
| IMU pose samples in native mode | 0. `open_imu(POSE)` returns -3 (usb exec error) in native **and** in bypass mode: no fused pose on this firmware. |
| IMU raw samples in native mode / in bypass | 301 samples in 5 s at 60 Hz in both modes. Payload [gyro xyz (rad/s), accel xyz (g), mag xyz, temperature °C] + timestamp + vsync (nanoseconds on the glasses' clock). Rates, losses and what disturbs the stream: "Raw IMU stream" below. |
| Camera UVC device present | **Yes**: `0c45:6368 "USB 2.0 Camera"` enumerates next to the control device (0x1201) and the USB audio devices (Beast speakers + 0x1102 microphone). |
| Camera frame rate and exposure (XR Buddy's UVC capture, diag `camera:info`) | The camera offers MJPEG at 1920x1080 and ten smaller sizes, each at 30/25/20/15/10/5 fps, and no JPEG quality control. Its auto-exposure priority (UVC `CT_AE_PRIORITY_CONTROL`) is 1 by itself: in room light it exposes for 60 ms and gives 16.7 fps. With priority 0 it gives 30 fps and a picture 44 % darker; a gain of 26 (range 0-100) brings the brightness back (mean luma 22.9 at 17 fps, 12.9 at 30 fps, 22.2 at 30 fps with the gain). XR Buddy sets both when the camera starts (Settings › Camera › Smoother camera, diag `camera:smooth:<0|1>`); the camera keeps them after the stream stops. `camera:set:<ae-mode|ae-priority|exposure|gain|power-line|brightness|backlight>:<value>` sets one control. |
| Camera frames damaged on USB | Iso packets fail with status -71 (EPROTO), and the rate follows the brightness of the picture the camera sends, in the same scene: mean luma 17: 4 failed packets a second; 43: 13; 97: 21, which damages 50-60 % of the frames at 30 fps (`JpegCheck` drops them). The packet size (alternate settings of 800, 1600, 2400 and 3072 B per microframe), the frame size (1920x1080, 1280x720, 640x360), the frame rate and the size of the picture on the glasses (small window or full view) change nothing. The capture logs the failed packets once a second (logcat tag `XrBuddyUvc`). The losses fall anywhere in a frame, most damaged frames lose one packet, and a failed packet leaves no data behind (its buffer slot comes back as zeros). The camera's JPEGs have no restart markers, so nothing after the gap can be read: XR Buddy shows the rows above the gap and takes the rows from there down from the frame before (`CameraPeek.patched`, `JpegCheck.rowsBefore`; diag `camera:patch:<0|1>`). In a bright scene that shows 29-30 frames a second where dropping the damaged frames showed 16-17. |
| Audio crackle: In session vs On demand | No crackle noticed with the link held in session (2 min of music) nor on demand. Holding the link is safe; "In session" stays the default. |
| Displays for XR Space windows (diag `space:vd`: creates a shell-owned display with the window flags, then tries each call a window needs and releases it) | POCO F8 Ultra (Android 17, HyperOS) and Galaxy Tab S8 (Android 15, One UI 7): 9 of 9 steps on both. The display's **own focus is in effect** on both (its flags read `0xf88`, which has `FLAG_OWN_FOCUS`, `0x800`). The request for no soft keyboard is made (`setDisplayImePolicy`; the system gives nothing to read back), the display is on after `requestDisplayPower`, a wake lock is held for the display, surface off reads as display off and surface back as on, the resize reads back as 900x1600, and the release also releases the wake lock. Every call refuses a display the service did not create. One difference: a power-off by `requestDisplayPower` turns the display off on Android 17 and has no effect on Android 15; a window is turned off by its surface, which works on both. |

Switching to bypass mode (`native_set_mode(0)`) and back did not re-plug the display.

### Raw IMU stream

POCO F8 Ultra (Android 17) with the Beast (fw 20.0.01.026_20260716), native mode, the glasses
lying still. Diag `imu_raw:<rate code>:<seconds>`. A sample counts as lost when the gap between two
timestamps is more than a period and a half, and no sample stamped out of order fills it.

| Rate asked | Link | DoF | Run | Rate that arrived | Lost samples |
|---|---|---|---|---|---|
| 60 Hz | HID | Anchor | 60 s | 60.4 Hz | 0 of 3621 |
| 90 Hz | HID | Anchor | 10 s | 90.5 Hz | 0 of 905 |
| 120 Hz | HID | Anchor | 60 s | 120.7 Hz | 0 of 7242 |
| 240 Hz | HID | Anchor | 60 s | 241.4 Hz | 2 of 14481 |
| 500 Hz | HID | Anchor | 60 s | 502.8 Hz | 8 of 30169 |
| 500 Hz | HID | Anchor | 5 runs of 30 s | 500.9 to 502.8 Hz | 8, 69, 5, 5 and 74 of about 15080 |
| 500 Hz | HID | Off | 60 s | 501.7 Hz | 100 of 30104 |
| 500 Hz | HID, build without the SDK | Off | 30 s | 502.5 Hz | 15 of 15077 |
| 120 Hz | HID, build without the SDK | Off | 30 s | 120.7 Hz | 0 of 3621 |
| 500 Hz | SDK | Anchor | 30 s | 498.1 Hz | 185 of 14943 |
| 500 Hz | SDK | Off | 30 s | 502.8 Hz | 3 of 15085 |
| 1000 Hz | both | Anchor | | refused (`device rejected` on HID, `usb exec error` from the SDK) | |

- **The two links give the same stream:** the same rates and the same values at rest.
- **Up to 240 Hz nothing is lost** (2 samples in a minute at 240 Hz).
- **At 500 Hz the loss changes from run to run,** from 0.03 % to 1.2 %, with nothing changed
  between the runs. It happens on both links and in both DoF settings, so it is the glasses' own;
  what sets it off was not found. The lost samples are single ones, spread over the run. A few
  samples a minute (0 to 37 in these runs) are stamped earlier than the one before them.
- **At rest** (500 Hz): gyroscope mean −0.004 / −0.006 / 0.010 rad/s (its bias), spread 0.0006 to
  0.0009 rad/s on each axis; accelerometer norm 1.000 g, spread 0.001 to 0.002 g.
- **Intervals at 500 Hz:** mean 1.99 ms, spread 0.03 to 0.26 ms, longest 6 to 8 ms.
- **Unit of the gyroscope:** rad/s. A quarter turn by hand about the vertical axis integrated to
  1.64 rad (94°) after the bias was taken off.
- **Beside other traffic** (diag `imu_stream`, 500 Hz, HID, about 22 s each):

  | Beside | Lost samples |
  |---|---|
  | the camera peek (30 fps, as without the stream) | 9 of 12046 |
  | `info` every 2 s (about ten getters each) | 21 of 12219, every command answered |
  | a switch to Wide and back to Standard | 414 of 11231: about 0.4 s of samples at each switch; the stream then goes on by itself |

- **A stream stays open when its process dies.** After `am force-stop` with the stream open, the
  next process still got the reports. `HidLink` stops such a stream (log `hid: IMU reports with no
  stream open`), within about a second.
- **Head tracking by the app** (`XrGlasses.openImu`, diag `hostimu`), on builds without the SDK
  (HID link), with the POCO F8 Ultra (Android 17) and the Galaxy Tab S8 (Android 15):
  - 5013 samples in 10 s at 500 Hz on the POCO, 5012 on the tablet. The glasses' DoF is Off during
    the run and back to what it was (Anchor) afterwards. On the SDK link (POCO): 2447 in 5 s.
  - The stream and DoF Off hold across a session restart (to HUD and back to Standard; POCO).
  - `hostimu:off` followed at once by `hostimu:on`: every run gets its samples (both devices).
  - A session stop ends the stream and puts Anchor back (tablet).
  - UltraWide is Anchor-only: the stream does not start there (`hostImuUnavailable` says so). A
    switch to UltraWide with the stream open puts Anchor back for as long as that canvas lasts
    (POCO).
  - After `am force-stop` with the stream open, the next process stops the stream and puts the DoF
    back to Anchor, from the value kept on disk (both devices).
  - Not seen, so not checked: a stream that can't start after `openImu` answered true (its
    `onStopped`), and a DoF that the glasses do not confirm.
  - The rate fallback (#105), Galaxy Tab S8 with the Beast, forced with diag `imu_fault`: with no
    fault the stream starts at 500 Hz (996 samples in the first 2 s). With 500 Hz refused
    (`imu_fault:refuse:240`) it starts at 240 Hz (477 samples in 2 s). With no samples above 240 Hz
    (`imu_fault:silent:240`) it stops the 500 Hz stream after 2 s and goes on at 240 Hz; XR Space
    opens over it. With no samples at any rate (`imu_fault:silent:30`) it tries each rate down to
    60 Hz and gives up after 10 s with each rate's result, and the DoF is back at Anchor.
- **Head tracker** (XR Space, `space:*` diag checks), Galaxy Tab S8 (Android 15) with the Beast, build
  without the SDK:
  - **Angles by hand**, three quarter turns from the worn pose (`space:pose`): turn left yaw +98°,
    lenses down pitch −88°, right side down roll −90°. The tilt comes back to the same value
    (2.2° / −0.4°, the glasses lie slightly tipped) after each return.
  - **Drift** (`space:drift`, lying still): 0.12° in 60 s with no stored bias (learned in the
    background within the first 30 s), 0.01° in 60 s starting from the stored one. The gyroscope's
    bias on this unit: −0.0037 / 0.0061 / −0.0097 rad/s (about 0.6 °/s on z), at 41 °C.
  - **Manual capture** (`space:calib`): the same bias, from 2511 samples in 5 s.
  - **Timing** (`space:latency`): 2515 samples in 5 s; the newest pose is 1.6 ms old on average
    when read, 3.7 ms at most; a sample arrives 0.45 ms later than the fastest on average.
  - POCO F8 Ultra (Android 17) with the SDK link: drift 0.12° in 60 s with no stored bias, −0.04°
    from the bias the first run stored; the same bias as on the tablet. About 0.1 % of the samples
    come out of order on the SDK link (counted and dropped; none on HID). A USB re-plug by
    `svc usb enableUsbDataSignal` keeps the glasses powered: the stream comes back with the link and
    the glasses' clock does not restart.
- **XR Space over the session** (`space:open`, `space:exit`, `space:state`), POCO F8 Ultra (Android
  17) with the Beast: the overlay host draws the grid at the display's rate (120 frames/s at 120 Hz,
  60 at 60 Hz). Lines 10° apart lie as far apart as the model's field of view gives at the picture's centre
  (358 px for 58° across the diagonal, 428 px for 50°). The other modes refuse with "Exit XR Space first". It comes back by itself after
  each 120 Hz switch (both directions) and after the shell service is killed, with the tracker
  running throughout; a stop closes it and the glasses' head tracking is back to Anchor. Galaxy Tab
  S8 (Android 15, build without the SDK): the activity host does the same, also across the 120 Hz
  switches where One UI gives the glasses display a new id. SurfaceFlinger paces the app by the
  tablet's own screen (its pacesetter): at that screen's idle 60 Hz it draws 60 frames/s on the
  120 Hz glasses display. A frame rate asked for on the space's surface, the trackpad window's
  preferred mode (120 Hz) and a one-pixel surface on the tablet's screen voting 120 Hz with a new
  frame each vsync all change nothing while the glasses are on (SurfaceFlinger's policy shows
  `HRR=false`); only the screen's minimum rate (`min_refresh_rate`) does: 120 frames/s
  (`PeakRefresh`, below).
- **XR Space renderer**, POCO F8 Ultra (Android 17) with the Beast at 120 Hz, the glasses lying still:
  - Renderer GPU time per frame (`space:perf`, p50 / p95): 0.03 ms with no window, 0.77 / 1.13 ms
    with one, 1.05 / 1.43 ms with four, 0.88 / 0.91 ms with six. Windows outside the view cost nothing.
  - The whole phone's GPU busy (kgsl `gpubusy`, 10 s): 19 % in a plain session, 18 % with the space
    and no window, 30 % with one app window, 54 % with four, 55 % with six (one of them, Compass,
    redraws all the time). The rest is Android composing each window's display.
  - From the IMU sample to the display (`space:mtp`): 25.8 ms p50, 27.6 ms p95; the pose is
    predicted 25 ms ahead (`SpaceRules.leadNs` at 120 Hz). The glasses' panel delay comes on top.
  - No drift under load: the heading stayed within 0.1° for 173 s with four app windows.
  - Battery current (`power`, the phone off its charger, median): 1099 mA in a plain session,
    1111 mA with the space and no window, 1135 mA with one app window, 1207 mA with four, 1225 mA
    with six: about +0.5 W for six windows.
  - The controls of mockup 2A (status line, handle bars, dock) add 0.06 ms of GPU time per frame
    (`space:chrome:off` to compare).
  - Galaxy Tab S8 (Android 15, build without the SDK, activity host): the same picture with the
    controls, 60 frames/s (see the 3b result), renderer GPU 1.16 ms per frame with the text page;
    the dead zone holds the picture 85 % of the time with the glasses lying still.
  - On a PC (`tools/space-sim`), the mipmapped copy halves the shimmer of text at scale 0.5.
- **XR Space on the head** (Beast worn, POCO F8 Ultra):
  - Field of view (`space:fov`, a grid line held on a door edge while the head turns): at 52° the
    line still moves with the head, at 48° against it; 50° is stored for the Beast. VITURE gives 58°.
  - The synthetic text page (`space:text`): comfortable from 16–20 sp at scale 1 (12 sp readable),
    16 sp at 0.8, 20 sp at 0.5, all of it at 1.5; no shimmer in the text at any scale. The 1-pixel
    stripes flickered while the head was held still: the head's tremor moves the picture. The pixel
    snap alone makes it less (worse with `space:snap:off`). A dead zone (`space:hold:<px>`) now holds
    the picture while the head is within 6 px of it and pulls it along beyond, so it never jumps:
    the picture is held 78 % of the time with the head held still (54 % at 3 px), the stripes are
    steadier, and slow turns stay smooth. A version that let go at once and jumped to the head was
    held about as often but showed a small jump at the start of a slow turn.
  - The prediction (25 ms at 120 Hz): the picture stops with the head, no overshoot, and stays fixed
    in the room on slow turns.
  - The status line is readable; the dock at 17° below the horizon is a short look down (20° was
    a little far); the handle bar's icons are clear.
  - With `highp` sampling in the window shader the stripes look about the same: the precision was
    not what made them flicker.
- **XR Space windows**, Galaxy Tab S8 (Android 15, build without the SDK, activity host), driven
  over adb (`space:open:<app>`, `space:close`, `space:layout`, `space:resume`):
  - Three apps open side by side, 40° apart (a 1600-pixel window is 36.5° on the Beast, plus the
    3.5° gap), each to the right of the last; six windows fill the ring and a seventh is refused
    with "Close a window first" on the status line. An app that has a window gets the focus instead
    of a second one.
  - Picture-in-picture: off (`ignore`) while the window is open, then back to what it was: `allow`
    for an app set so by hand, `default` for the others. After a force-stop of XR Buddy with two
    windows open it stays `ignore` until the next start, which puts both back as soon as the shell
    service is ready.
  - "Move to phone" puts the app on the phone's screen; "Close app" stops it. "Resume" after the
    space was closed opens the kept app windows in their places (an app moved to the phone is
    stopped there first, then started in its window). Opening the picker or another app first
    keeps them; a kept place that a window took since goes to the next free place beside it.
  - The shell service's process killed with two windows open: the session restarts on the new
    service and both windows are back in their places 3.4 s later.
  - The app picker (`space:open:home`): the apps in a window, laid out for it; a tap on an app closes
    the picker and opens the app in its place.
  - An app that leaves its window (Back): started there once more; when it leaves again, its handle
    bar says "App left the window" and its last picture is drawn faint. Opening that app again
    starts it in the same window.
  - The last window closed by the user recenters the head pose. Renderer GPU time per frame is
    unchanged (1.06 ms with one window).
- **XR Space pointer**, Galaxy Tab S8 (Android 15, build without the SDK), driven over adb with
  the targets placed by `space:where`:
  - What the cursor points at matches what is drawn: the picture's centre is the window's content,
    the bar's Close is its handle, empty space is empty; a click lands where the cursor's disc is
    drawn, and typed digits reach the focused window (Calculator).
  - A long press on the handle bar grabs the window: moved 300 px right and 100 up, it went 7.0° to
    the right and 2.3° up. Two fingers while it is held resize it (2 ticks: 1.48). A long press on a
    corner resizes it (150 px toward the centre: 0.81). Rotate turns it upright (900x1600 at 0.7)
    and back. Back reaches the app (Calculator left, and was started in its window again).
  - Close opens the menu under the bar; "Move to phone" moves the app to the phone. A click away
    closes the menu.
  - A scroll moves the picker's app grid; a drag inside it is a mouse drag in the app.
  - The dock's "+" opens the picker; Recenter recenters.
  - The handle under the cursor is drawn round and larger; a corner under it shows the resize
    marker. The display's own cursor is hidden while the space is open and back after.
- **XR Space Exit keeps the windows** (#95), POCO F8 Ultra (Android 17, build without the SDK):
  with Calculator and Clock in windows, Exit logged "2 window(s) kept with their apps, their
  displays off"; Calculator's process and its task on its own display stayed; the space displays'
  wake locks went from 2 to 0. Opening the space again brought both windows back in their places,
  Calculator showing the number typed before Exit, and the wake locks back to 2. A session stop
  then released them.
- **XR Space cost and steadiness**, Galaxy Tab S8 (Android 15, build without the SDK, activity host,
  on USB power), the Beast lying still:
  - Renderer GPU time per frame: 0.03 ms with no window, 1.06 / 1.07 ms (p50 / p95) with 1, 4 and
    6 windows; whole GPU busy 8 % with windows (still pages), idle in a plain session.
  - Sample to the display (`space:mtp`, six runs) with the tablet's screen at 60 Hz: p50
    79.0–79.9 ms, p95 about 97 ms, with the prediction (25 ms) on or off: the prediction changes
    what is drawn, not the delay. Of it, 55–62 ms is from the frame being ready to its present
    (SurfaceFlinger's `--latency`): finished frames wait in the queue, and the GL thread waits
    about 14 ms of each 16.7 ms frame for a free buffer.
  - With the tablet's screen held at 120 Hz while the space is open (`PeakRefresh`, #93): p50
    23.2 / 23.8 / 31.0 ms, p95 47–55 ms, 120 frames/s, the GL thread 3.3 ms per frame, ready to
    present 23.9 ms: the 25 ms prediction covers it, as on the POCO. Diag `space:peak:off` gives
    back 64–80 ms. `min_refresh_rate` was unset before, 120.0 while the space was open, unset again
    after Exit; after a force-stop with the space open it was put back at the next start (from the
    journal, once the shell service was ready).
  - The delay by the glasses' rate (`space:mtp`, #100): p50 22.9–34.3 ms at 120 Hz (20 runs, most
    of them at 23, 27 or 31 ms by the queue's phase), 34.0–41.5 ms at 60 Hz (10 runs). The
    prediction (`SpaceRules.leadNs`) is 1.8 frames plus 10 ms: 25 ms at 120 Hz, 40 ms at 60 Hz,
    30 ms at 90 Hz. The Beast refuses 1920x1200 @90 Hz (`mode:35`, `device rejected`), so 90 Hz is
    not measured.
  - 30 minutes with four windows open: the heading stayed at 0.0° (yaw read at 0, 10 and 30 min),
    the renderer's time was the same at the end (1.07 / 1.08 ms), the battery went from 30.4 to
    32.1 °C, the skin from 35.0 to 35.6 °C, the SoC stayed at 37 °C.
- **XR Space checks on the POCO F8 Ultra without the SDK** (debug build, HID link, Android 17):
  `space:vd` 9 of 9; `hostimu` 2496 samples in 5 s (500 Hz) with the glasses' head tracking off;
  `space:drift` 0.13° in 60 s; sample to the display 25.1–25.9 ms p50 with the prediction on or
  off (four runs); the smoke test 19 of 19.
- **Stores per pair of glasses** (#103), Galaxy Tab S8 with the Beast, build without the SDK: the
  HID link reads the serial hash, and it is the same as the SDK's (the key that an SDK build wrote
  on the same tablet). Thus both builds keep the stored bias and the stored space under one key,
  and two pairs of one model keep their own. A bias and a space kept under the model's name
  (`Beast`, by the builds before) move to the serial once: the space at the connect, with its window
  (`space:entry` `Ready(lastWindows=1)`, `space:resume` put it back in its place), the bias when head
  tracking starts. A space with no windows under the serial (an SDK build stores one) counts as
  none; when both keys have windows, both are kept and the serial's is used.
- **XR Space entry in Glasses Home** (mockup 1C), POCO F8 Ultra (Android 17) with the Beast: on
  the glasses the entry shows "Ready", "Ready · last space: 1 window", and "Turn off HUD first"
  (greyed) with HUD on; a tap on it opens the space with the last space's window in its place.
  "Running" can't be seen there (the space's overlay covers Glasses Home while it is open). On the
  Galaxy Tab S8 (Android 15, activity host): "Ready", "Turn off HUD first", a tap that opens the
  space, a tap that resumes the last space's window, and, with Glasses Home brought in front of the
  open space, "Running · 1 window", whose tap brings the space back in front.
- **Head tracking check before XR Space opens** (#101), Galaxy Tab S8 (Android 15, build without the
  SDK) with the Beast lying still: the check passes on the first second of samples (about 490
  samples, accelerometer 1.00 g, gravity 1° from up, the glasses' clock 1.00× the phone's), and the
  space opens about 1 s after head tracking starts. With each fault forced (`space:check:scale`,
  `axes`, `clock`) the space does not open: head tracking stops, the glasses' DoF comes back, the
  Glasses Home entry shows "Didn't open: " and the reason in the warning colour, and the device
  report has the line "XR Space head tracking check: failed: …" with the figures.
- **XR Space and the glasses' display-mode button** (#102), Galaxy Tab S8 (Android 15, build
  without the SDK) with the Beast, the switch sent over HID with the diag's probe (`mode:3a`, 3D SBS
  3840x1200 @60; the probe holds the app's own return to the preferred mode, which a real press
  does not): with the space open and one window, the session restarts on the 3D display and
  switches the glasses back to 1920x1200 @120 at once; the space is back with its window and its
  head tracking about 3.5 s after the switch, at 120 frames/s. An open of the space with the glasses
  in 3D SBS switches them to 2D first, then opens with the kept window, or with the stored one
  (Restore last space). Before this, the space came back on the 3D display and drew one 3840-wide
  picture, so each eye saw another half of it. A real switch through the glasses' menu, POCO
  F8 Ultra (Android 17, overlay host) with three windows: the first switch after a connect came
  back through the session's return to the preferred mode (2D @60, then @120), the space back in
  4.7 s; the second switch on the same connection was not taken back by the session, and XR
  Space's request 3 s after it gave one re-plug to 2D @120, the space back with its windows in
  4.7 s. A request 0.1 s after the switch was ignored by the glasses (the space then closed after
  20 s and kept its windows), so the request waits 3 s. After
  the switch from 3D SBS the Beast reads back UltraWide for a moment on a display 1920 wide; the
  head tracking start now uses the mode checked against the display.
- **XR Space on the phone**, Galaxy Tab S8 (the tablet is the phone here), with the Beast:
  - The trackpad in the space shows the layout of mockup 3A; a tap on a window's chip focuses it,
    a double tap brings it to where the head looks.
  - Calibration (4B): step 1 reads the motion sensor at about 500 Hz; the 5 s measure shows the
    ring and "Still · n s left"; the bias it measured is stored, and Done recenters the space. The
    screen holds head tracking only while it is in front: Home gives the glasses their own head
    tracking back, and coming back takes it again.
  - Settings › XR Space (5A): Pause tracking, Text size (both windows' displays went to 240 dpi and
    back to 200), Restore last space (the space opened with its two windows, one moved to the next
    free place); Advanced: Ring height +10° moved the windows up the picture.
- **Not checked:** the glasses' sound while the stream runs (it needs ears).
- `tools/regression/smoke.sh` passes on the Tab S8 (19/19, build without the SDK). It passed on the
  POCO (18/18, SDK build) before the type step was added. Its XR Space steps:
  - Glasses Home's entry reads Ready.
  - The space opens bare (`space:open:bare`), so a stored space is left whole.
  - Settings opens in a window; a click and typed text go to it. For both, the shell gave no
    error; the step does not check that the app got the text.
  - That window closes, then the space closes.

### Display re-plugs on Android 17 (2026-12-03)

One phone, one firmware: POCO F8 Ultra on Android 17 (HyperOS), Beast firmware as above. Times
from the system log (`SDMHotPlug`, `DisplayManagerService`) and from `XrBuddy`, counted from the
diag command.

- Every display-mode change measured was a DisplayPort re-plug. The link drops 0.1–0.2 s after the
  command and is back 1.0–1.2 s later; the logical display is removed and added again **with the
  same id**. Seen in all 9 switches between 60 and 120 Hz (0x34 ↔ 0x36) captured with the system log, and in each of
  Standard ↔ UltraWide, UltraWide ↔ 3D SBS and 3D SBS → Standard.
- Head tracking makes no difference: 60 ↔ 120 Hz with Anchor, Follow and Off, once in each
  direction, dropped the link for 1.03–1.19 s every time.
- The glasses offer one display mode at a time (`supportedModes` has a single entry), so Android
  cannot change the refresh rate by itself, and the switch is a single command with nothing to
  order differently. No seamless 60 ↔ 120 Hz switch was found.
- An earlier probe (October, Android 16) noted the switch as seamless. The app waits 1.2 s before
  it believes a display is gone, so a re-plug this short showed in its log as nothing but a new
  refresh rate; that probe most likely met the same re-plug.
- The app has the display back 1.4–1.7 s after the command and the restarted session is active at
  2.6–3.1 s.

### Consequences for the roadmap

- 120 Hz at 1200p: **implemented** (Settings › Display › "120 Hz", default on). Applied by the standard mode at session start; the toggle re-plugs the display, the session restarts and brings the open apps back. UltraWide stays at 60.
- Raw IMU is the only host-side motion source, and XR Buddy reads it without VITURE's SDK at up to 500 Hz, in every DoF setting. Head tracking on the phone needs its own fusion and a correction of the gyroscope's bias (about 0.6 °/s at rest on this unit).
- 3D SBS and 1080p canvases are real options with the existing Wide-canvas re-plug path.
- Duty cycle and pose are dead ends on this firmware. The camera is worth a Tier 3 prototype.
