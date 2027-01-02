# Building and how it works

## Modules

| Module | What it is |
|---|---|
| `app` | Phone UI (Compose), session state machine, Glasses Home, trackpad, lock mode, SBS player, depth models, foreground service |
| `shell` | Shizuku `UserService` running as the shell uid: input injection per display, `wm` / `am` / `settings` commands, SurfaceControl panel power. AIDL contract in `IShellService.aidl` |
| `glasses-sdk` | `GlassesController` over a `VitureLink`: XR Buddy's own USB protocol for VITURE Gen1 and Gen2 glasses (`HidLink`, see [VITURE-PROTOCOL.md](VITURE-PROTOCOL.md)) or, when present, a JNI bridge over VITURE's `libglasses` 2.4.0 (`SdkLink`). `XrealGlasses`: XREAL One series glasses over their USB network ([XREAL-PROTOCOL.md](XREAL-PROTOCOL.md)), not verified on real glasses. Also the `XrGlasses` interface and the display-only implementation for other glasses |
| `moonlight` | The Moonlight / Artemis client, built as a library from the `third_party/artemis` submodule (a fork of [ClassicOldSong/moonlight-android](https://github.com/ClassicOldSong/moonlight-android), GPL-3.0) |

## Requirements

- Android Studio 2025.3+ / AGP 9.1 (built-in Kotlin), JDK 21, NDK 27.3.13750724, CMake 3.22.1.
- Clone with submodules: `git clone --recursive`, or `git submodule update --init --recursive` in an
  existing checkout (Artemis has nested submodules of its own).
- VITURE's proprietary `libglasses.so` is **optional** and not committed. Without it the build drives
  VITURE glasses other than the Luma Ultra with XR Buddy's own protocol (the Beast is verified, the
  other models are untested); the Luma Ultra is display-only. Camera peek uses XR Buddy's own UVC
  capture. With it, copy the library from the VITURE Android SDK zip to
  `glasses-sdk/src/main/jniLibs/arm64-v8a/libglasses.so` and its `include/*.h` to
  `glasses-sdk/src/main/cpp/include/` (both git-ignored); the JNI bridge is then built and the SDK is
  used by default ([TROUBLESHOOTING.md](TROUBLESHOOTING.md) has the steps for users). After adding
  or removing the SDK files, delete `glasses-sdk/.cxx` (CMake caches the choice). The diag
  `glasses:link:hid|sdk|auto` switches between the two at the next connect.
- On the phone: [Shizuku](https://github.com/RikkaApps/Shizuku/releases) started via Wireless debugging.

## Build and install

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat :app:assembleDebug
adb install -r -t app\build\outputs\apk\debug\app-debug.apk
```

The debug build is `dev.nargarnd.xrbuddy.debug`, named "XR Buddy debug": it installs next to the
release (`dev.nargarnd.xrbuddy`) and keeps its own settings and setup (Shizuku, the volume-keys
service). Only one of the two drives the glasses at a time (`session/SiblingBuild.kt`):

- A build holds the glasses from a session start until Stop or an unplug, across the restarts in
  between (canvas switches).
- On plug-in only the release starts by itself. The debug build starts when asked (Start, diag
  `start`, the smoke test) and takes the glasses from the release, which stops its session.
- The release never takes them back: while the debug build holds them its Start is greyed out with
  the reason, and it doesn't start by itself. Stop the debug session to use the release again.
- The build that doesn't hold the glasses opens no USB link to them (its commands would fail, or
  take the interface from the other build), from its first moment until the other build answers.
  A link it opened while it was allowed (its main screen reads the glasses' values) is closed as
  soon as it learns that the other build took the glasses, before it answers the other build.
- A build asks the other one only while the other's process runs, which the shell tells (`pidof`).
  Asking would start a stopped build, and it could then start a session. A stopped build counts as
  not holding the glasses. Without Shizuku in the asking build the shell can't tell, and it asks.
- Diag `sibling` logs what each build says, whether the other build runs (`running=`), and how long
  that check took.

The glasses occupy the only USB-C port, so adb runs over Wireless debugging (`adb pair`, `adb connect`;
`adb mdns services` shows the phone's current port). If HyperOS rejects `adb install`, enable
Developer options → "Install via USB", or push the APK to `/sdcard/Download` and install it from the
file manager.

## Lint

```powershell
.\gradlew.bat :app:lintDebug :glasses-sdk:lintDebug :shell:lintDebug
```

CI runs these three tasks, and an error fails them. Every check that Android's lint has on by default runs, but the ones
that `lint.xml` turns off, with the reason next to each; `shell` also turns off the ones on hidden
APIs in its `build.gradle.kts`. `app/lint-baseline.xml` holds the entries from before the checks were
turned on: they are not reported. Do not add a new entry to it. Correct the code, or suppress that one
place with `@SuppressLint` and the reason. After you correct an old entry, write the baseline again with
`.\gradlew.bat :app:updateLintBaselineDebug`, and check that the diff only removes entries.
`moonlight` is not checked: its code comes from the Artemis fork.

## Release builds

`:app:assembleRelease` signs with the key named in `keystore.properties` at the repository root
(git-ignored; the keystore itself lives outside the repo). Without that file the APK is unsigned.

```
storeFile=C:/path/to/xrbuddy-release.jks
storePassword=...
keyAlias=xrbuddy
keyPassword=...
```

A release build stops while VITURE's `libglasses.so` is in `glasses-sdk`, so a published APK can't
carry the proprietary SDK: move it and `glasses-sdk/src/main/cpp/include/` aside and delete
`glasses-sdk/.cxx` first. `-PwithVitureSdk` lets a private release build keep it. The diag receiver
only answers in debug builds.

The APK carries Google's two LiteRT libraries for Qualcomm NPUs (`libLiteRtDispatch_Qualcomm.so`,
`libLiteRtCompilerPlugin_Qualcomm.so`, Apache-2.0), but never Qualcomm's own QNN runtime: its
licence doesn't fit GPL-3.0. Users who want AI 3D on the NPU supply it themselves (Settings › 3D ›
Faster AI 3D on the NPU), and every build fails if a `libQnn*.so` reaches its native
libraries.

## AI 3D on the Snapdragon NPU

`media/depth/NpuRuntime` sets up Qualcomm's runtime once, from `qnn-runtime-<version>.aar` (Maven
Central), downloaded by the app with Android's download manager or picked by the user:

1. The file's SHA-256 must be in `NpuRuntime.RELEASES`, before anything in it is opened: native
   code in the app's process could use its Shizuku connection. A new release needs a test on a phone
   and its hash added there.
2. The libraries for the chip's Hexagon version go to `no_backup/npu/<version>/` with Google's two,
   copied from the APK: LiteRT takes one folder for both. `NpuRuntime.HEXAGON` gives the version by
   the start of `Build.SOC_MODEL`, from the chips in LiteRT's `supported_soc.csv` (four of them,
   SM8950, SM8975, CQ8845 and CQ8850, from LiteRT's main branch only; the setup's test decides). A
   chip that is not in it gets a reason, and AI 3D stays on the GPU.
3. Both depth models are compiled for the NPU into LiteRT's compile cache (`no_backup/npu-cache`,
   environment option 18, `kLiteRtEnvOptionTagCompilerCacheDir`, set through the native call behind
   `Environment.create` because the Kotlin API doesn't name it), and each model's output is
   compared with the CPU's on a fixed picture (the CPU, not the GPU: on the Galaxy Tab S8 the GPU
   gave a flat output in this test). Only then is the setup recorded: a setup cut short
   is resumed from a finished download, or cleaned up at the next start.

`DepthEngine` then runs on the NPU when its model is compiled for this runtime, phone build and app
build, and its cache file is there. Otherwise (after a system or app update) it starts on the GPU,
compiles in the background and switches (`Depth: switched to the NPU`); any NPU error falls back to
the GPU. If the compile-cache option can't be set (a LiteRT update), the NPU isn't used at all:
compiling at every start would hold up depth for about 9 s. On the POCO F8 Ultra (SM8850) the
compile cache keeps 112 MB, and the model runs in 25–27 ms against 34–35 ms on the GPU.

An input equal to one of the last two, value for value, skips the model: `DepthEngine` keeps the last
two inputs with their outputs (`SameInputs`) and normalises the kept output again, so the map and the
normaliser's smoothing are what the model run would give. On the 3D desktop that is a caret that
blinks between two states, or an app that redraws without a change; a page that doesn't change gives
no new frames at all. A skipped input holds the engine as long as the last model run did, so an app
that posts unchanged frames at the display rate doesn't feed it faster than the model would. The
last two inputs and outputs take about 5 MB more per engine (video model). Measured on the POCO F8
Ultra (GPU):

- Settings on the 3D desktop, caret blinking in the search field: every input (about 2.7 a second)
  matched; GPU load 30–32 % with the model run, 24–26 % with it skipped. Scrolling: 8 of 496 matched.
  A film: none.
- A still picture at 60 fps in AI 3D (every input matches), debug build: the model on every input
  17 inputs/s and 848 ms of app CPU per second; skipped without the hold 42/s and 1090 ms; with it
  21/s and 830 ms.
- Comparing two equal inputs (504 K values, the whole array): 91 µs in `dalvikvm`. A debuggable
  build runs it far slower (14.5 ms), so its prep stage and `sbs:depth`'s "comparing" time
  overstate the cost; an input that differs stops at its first different value.

Diag `sbs:depthsame:0` runs the model on equal inputs too and checks that it gives the kept output
again (`sbs:depth` reports it, per accelerator: 0 of 556 differed on the POCO's GPU).

## AI 3D: unusable depth maps

A GPU or its driver can give a depth map that is not usable: values that are not numbers (NaN,
infinite), or one value for all pixels (#196, a PowerVR GPU with a beta driver). Then Weak, Medium
and Strong all give the same flat picture.

`DepthNormalizer` does not use values that are not numbers for the range. It puts NaN on the
screen plane and the infinities at the ends. A map with no usable range goes to the screen plane (level 128). The range of
the map before it stays as it was. The finite check is in the sampling pass that was there before:
there is no new pass over the map.

`DepthEngine` checks each map of a model run after the normaliser (`checkMap`). A kept output used
again for an equal input (`SameInputs`) is not checked: on a still picture, one odd output would
otherwise count many times. A map is unusable when:

- more than 1 in 1,000 sampled values are not numbers. A working model never gives one.
- it has no usable range and its input has detail: the luma of the input samples has a standard
  deviation of 10 levels or more (`hasDetail`, in the scene-cut pass). A black frame or a fade can
  thus not start a fallback. On the PC's CPU the bundled models give a range of 0.08 of the value
  size or more, also for a grey or black picture; the limit is 0.0001 (`DepthNormalizer.FLAT`).

After 5 unusable maps in a row from the same model, the model in use runs once on the fixed test
picture of the NPU setup (about 0.1 s). If that map is usable, the film caused the alarm: the log
says `… the picture caused it; no fallback`, and that model is not checked again. If not, the
engine falls back, one log line per step:

1. The NPU goes to the GPU, as after an NPU error.
2. The GPU at LiteRT's default precision goes to the GPU in fp32
   (`GpuOptions(precision = FP32)`). Before the swap, the new model runs once on the test picture
   (`Depth: test picture on GPU (fp32): usable (… ms)`).
3. Then the CPU, also checked on the test picture. A CPU slower than 100 ms per map greys out the
   3D modes, as before.
4. With no path left (the CPU, the reference, fails the test picture too), the engine stops, puts a
   flat map in place of the last one, and the 3D modes are greyed out with the reason, unless the
   NPU is set up and has the model compiled. The SBS player shows the reason and plays the film flat.

`DepthPerf` keeps the step for this phone build and app build, so the next start begins on the
path that worked. A system update or an app update tries the GPU again. Diag `depthperf:reset`
forgets the step and the speed measures. A model that is not the bundled planar one (a debug
override) always passes the test picture, so unusable maps never make it fall back; failed runs
(below) do.

The device report (and diag `depth`) shows the path of the last AI 3D run, the GPU precision, the
last raw map's min and max, the count of sampled values that are not numbers, the unusable maps,
the fallbacks taken, the stored step and the GL renderer and version.

A run that fails with an error instead of giving a map (#249) counts apart (`FailedRuns`). On the NPU
the GPU takes over at the first one. Elsewhere five in a row start one step: first a model that still
runs on the test picture goes on; at the next five the model is compiled anew; at the next five the
next path takes over, with the same test. Only 300 good runs in a row start this again from the first
step, so a model that breaks again after each compile does move on. The next path holds until the app
restarts and is not stored, as an error may come from something that passes (no memory). The log has
the 1st, 2nd, 4th, 8th… failed run, and the report their number.

Diag `depth:badmap:<nan|inf|const|fail>[:<gpu|gpu32|cpu>]` makes the model give unusable maps on a phone
where it works: `nan` all values, `inf` every 50th value, `const` one value; with `fail` the runs fail. It applies to the NPU
and to each path up to the one given (`gpu32` when not given), also to the test picture. `gpu`
shows the fp32 recovery, `gpu32` the CPU fallback, `cpu` the 3D greyed out. A fallback is kept in
memory only when any map of its run was corrupted or the switch is on, and the engine does not
record its speed then. A change of the switch clears the kept outputs. `depth:badmap:off` stops it and
forgets that fallback; stop and start AI 3D to go back to the first path.

Costs in normal use: no extra work at load. Per map, about 10,000 additions for `hasDetail` and a
few field writes. The normaliser does one comparison more per sampled value and one pass fewer (the
min and max are now in the sampling pass): on the PC's JVM, 255 µs per video map against 261 µs
before. Not measured on the phone yet.

## XR Space: what it costs

Measured with the Beast lying still and debug builds. The tools: `space:perf` (the renderer's
own GPU time per frame, p50 / p95), kgsl `gpubusy` (the whole GPU), `space:mtp` (from the
head-tracker sample to the display) and `power` (battery current, off the charger). The details
are in [SDK-VERIFICATION.md](SDK-VERIFICATION.md).

| | POCO F8 Ultra (Android 17, overlay host) | Galaxy Tab S8 (Android 15, activity host) |
|---|---|---|
| Build, head-tracking link | With VITURE's SDK (SDK link) | Without the SDK (HID) |
| Frames per second | 120 | 120 (the tablet's screen held at 120 Hz while the space is open; 60 without) |
| Renderer GPU time, 0 / 1 / 4 / 6 windows, p50 | 0.03 / 0.77 / 1.05 / 0.88 ms | At 120 frames/s: 0.56 ms with 1. At 60: 0.03 / 1.06 / 1.06 / 1.06 ms |
| Renderer GPU time, 1 / 4 / 6 windows, p95 | 1.13 / 1.43 / 0.91 ms | At 120 frames/s: 0.57 ms with 1. At 60: 1.07 / 1.07 / 1.07 ms |
| Whole GPU busy, plain session / 1 / 4 / 6 windows | 19 / 30 / 54 / 55 % (one window redraws all the time) | 0 / 8 / 8 / 8 % (still pages) |
| Battery current, plain session / 0 / 1 / 4 / 6 windows | 1099 / 1111 / 1135 / 1207 / 1225 mA: about +0.5 W for six | Not measured (on USB power) |
| Sample to display (`space:mtp`, p50), prediction on | 25.8 ms; the pose is predicted 25 ms ahead | 23–31 ms, p95 47–55 ms; the 25 ms prediction covers it (64–80 ms with the tablet's screen at 60 Hz, #93) |
| Sample to display, prediction off | 25.3–25.8 ms (build without the SDK) | Not measured at 120 frames/s (at 60: 79 ms; the prediction changes what is drawn, not the delay) |
| Heading drift, glasses lying still | Within 0.1° in 173 s with four windows | 0.0° in 10 min and in 30 min with four windows |
| Heading drift, 10 min of use (worn) | Not measured | Not measured |
| Temperature, 30 min with four windows | Not measured | Battery 30.4 → 32.1 °C, skin 35.0 → 35.6 °C, SoC 37 °C (on USB power) |

The cells marked "Not measured" are in the manual test of #78. A head that lies still lets the head tracker learn
the gyroscope's bias, so the drift of glasses lying still is the best case.

Windows outside the view cost the renderer almost nothing: their new frames are taken, but nothing is
copied or shaded. On the POCO with four or six windows, most of
the whole GPU's load is Android composing each window's display. A window whose app redraws all the
time (a video, a compass) costs most. On the Tab S8 with still pages, the renderer is most of it.
The controls of mockup 2A add 0.06 ms per frame (POCO).

## How a session works

1. Glasses plugged in → external display appears → `SessionManager` waits for the Shizuku service.
2. `DisplayConfig` sets the density (240 by default) and letterboxing on the glasses display and
   journals the previous values, when apps run on that display. Where they can't (Android 17 without
   desktop mode), the glasses display is left as it is: nothing on it depends on its density. The
   virtual work display is created at the chosen density instead, and gets the letterbox setting.
   What Android did with that setting is kept per Android build: a session skips the commands whose
   result is known, and where Android keeps its own value (Android 17) the setting is greyed out.
   The previous density comes from `wm density -d` from Android 16. Up to Android 15 that command
   answers for the phone's own screen whatever display is asked for (an AOSP bug, fixed in Android
   16), so there the display's `init=` and `base=` in `dumpsys window displays` are read instead.
3. `GlassesController` puts the Beast into native mode, applies the chosen canvas and refresh rate,
   on-glasses 3DoF, and recenters.
4. `GlassesHomeActivity` is launched on the glasses display and stays resident (without a task there
   HyperOS mirrors the phone). Apps start from it with `am start --display N` through the shell service.
   XR Buddy starts Glasses Home itself, never through the shell: it is not exported, and Android
   refuses `am start` of an activity that is not exported. The launch tells Glasses Home the display
   it is for. Some phones open it on their own display, with no error (probably the Galaxy Z Flip6,
   whose USB-C output only mirrors the phone, #197). This counts as a refusal of the glasses display:
   - Glasses Home that opens on another display tells the session; on the phone's display it also
     closes. When Android refuses the start, the same applies. Glasses Home must be on its display
     2 s after the session start, as an activity or as a task (`am stack list`: Android does not
     create an activity that a film or XR Space covers); the check waits while the screen is off or
     the phone is locked. Not there, it is launched once more; after 2 s more it counts as opened
     nowhere.
   - A report counts only when its display was there when it came, and when 2 s later the same
     session runs on the same plug of the glasses: a HyperOS re-plug brings the display back under
     the same id, and Glasses Home passes through the phone's display meanwhile.
   - A session with apps on the glasses display records the refusal for this Android build
     (`HomeRefusal`, like the letterbox check) and restarts once on the work display (step 5), as on
     the Honor Magic V3. The log says `Glasses display N refuses apps: …`. A session on the work
     display whose Glasses Home goes elsewhere too stops with the reason, as Stop does (the glasses
     are let go, XR Space closes): no loop of restarts.
   - Settings › Advanced › Glasses picture shows the refusal and opens the choice of picture below
     Android 17; "Try the glasses display again" forgets it (a running session restarts). A system
     update tries the glasses display again. The device report's `Glasses picture:` line gives
     `homeRefused=` and `inUse=`. Diag `home`, `home:simulate-refused`, `home:clear`.
5. Where apps can't run on the glasses display (Android 17 without desktop mode, or a recorded
   refusal), they run on a
   virtual work display that an overlay window (`RendererOverlay`) shows on the glasses. That costs a
   second composition: the virtual display composes its apps, then the glasses compose the overlay.
   Settings › Advanced › Glasses picture (`PicturePath`) chooses how the picture gets there:
   - **Auto** (default): apps on the glasses display where the phone allows it, else the work display
     shown as a mirror.
   - **Mirror**: always the work display, shown as a mirror of its windows. The shell service asks the
     window manager for a mirror of the work display (`IWindowManager.mirrorDisplay`, shell holds
     `READ_FRAME_BUFFER`); the overlay puts it on top of its view, over an opaque black backdrop, so
     the glasses compose the apps' own buffers in one pass. Where the phone refuses the mirror, the
     composed picture stays, and later starts don't ask again until the app starts again (each
     refusal holds the start for up to 1 s). Settings › Advanced › Glasses picture is for Android 17
     and later, and for a phone whose glasses display refused Glasses Home (step 4).
   - **Work display**: always the composed work display, two compositions.

   Between the work display and its mirror the switch is live; to or from apps on the glasses display
   the session restarts and reopens its apps. Measured with Perfetto on an Honor Magic V3 (Android 17)
   with the Beast at 1920x1200 @120 Hz, a 60 fps video, from the video buffer latched to the glasses'
   present (about 355 frames each):

   | Picture path | Median | p95 | Max |
   |---|---|---|---|
   | Work display (composed) | 12.6 ms | 14.2 ms | 15.4 ms |
   | Mirror | 3.4 ms | 4.8 ms | 6.7 ms |
   | Apps on the glasses display | 4.1 ms | 5.0 ms | 5.7 ms |

   The mirror saves one refresh (about 9 ms at 120 Hz, 17 ms at 60 Hz) and is as fast as apps on the
   glasses display. The AI 3D desktop and the HUD keep their own renderer: the mirror is for the plain
   work display only. Diag `picture`.
6. `GlassesAudio` makes the glasses' DisplayPort audio Android's preferred output for media, through
   the shell service (shell holds `MODIFY_AUDIO_ROUTING`), when the glasses offer it: their USB audio
   crackles on some phones. It is removed 5 s after the session ends. Diag `audio`.
7. Unplugging or stopping restores everything from the journal; a stale journal is restored on the
   next start. A restart on the same glasses (a mode switch re-plugs or replaces the display) keeps
   the configuration and the journal: WindowManager keeps a display's density and letterbox setting
   per unique id, so setting them again would only make the apps there reconfigure twice.
8. The foreground service stays up while the glasses are on USB, so a display re-plug (canvas or
   refresh change) resumes the session by itself. On Android 17 (HyperOS) such a re-plug lasts
   about 1.1 s and the display comes back under the same id: `GlassesDisplayMonitor` reports it as
   the same display with a higher `plug` count, and the session restarts on that. Should a canvas
   switch bring no display event at all, the session restarts 4 s after the glasses report the new
   canvas, when its look no longer fits. One UI (Galaxy Tab S8) replaces the glasses display with a
   new one under a new id, and moves the apps on it to the tablet's screen. So every mode switch
   (Standard, Wide, 3D, HUD, 120 Hz) lists the apps open on the glasses before its command goes out
   (`Mode switch: will reopen …`) and reopens them on the new display once the session runs
   (`Mode switch: reopened N app(s)`).

   `RestartGuard` stops a session that restarts itself again and again (#193). It counts each
   restart that the session does by itself: the display re-plugged or replaced in the same size
   and refresh rate, the display gone with the glasses still on USB, a canvas change with no
   display event, a lost renderer, a new shell service, a failed start tried again. It does not
   count a display that comes back in another mode (a mode pick, the glasses' own 2D/3D button),
   nor the restarts in the 20 s after the app asks the glasses for a canvas or a refresh rate.
   Each counted restart is logged (`Session restart counted: …`). The fifth in 60 s stops the
   session: the log shows `Session restart loop: <causes>`, the state is Error with the reason,
   and the session does not start by itself until the glasses are unplugged for 5 s or the user taps
   Start or Connect. A 3D desktop or HUD that loses its renderer 3 times in 60 s is turned off;
   the plain work display has nothing to fall back to, so the session stops with the reason. Diag
   `loop`; the device report has the same line (`Restart guard:`).

   A phone may not show 3840x1200 at 60 Hz (#199). After it sends a 3840-wide mode to the Beast,
   `GlassesController` compares the glasses display with it (width, height and rate), from 3 s on.
   When another size stays for 8 s, or no display comes back for 20 s, it sends 3840x1080 and stays
   there; when that is not shown either, the glasses go back to Standard and Wide (or 3D) is greyed
   out with the reason until the glasses are unplugged for 5 s or the user taps Start. The rules are
   in `WideTries`; after an unplug or a Start 3840x1200 is tried again. `UnshownModes` remembers a mode
   not shown at two plug-ins, per phone build and glasses model, and only Start or Connect tries it again; a mode the phone showed once is never remembered as not shown, and is sent once more
   before 3840x1080, as the miss is then a stalled switch of the glasses. Log: `… not shown by this
   phone (the display is …; it offers …)`. Diag `loop:unshown:<1200|both|gone|off>` plays such a phone.
9. The shell service runs in its own process (`<package>:shell`). When that process dies,
   `ShellClient` binds the service again (state `Binding`, then `Ready` with the new service), and a
   running session restarts on it: the work display belonged to the old process, so its apps are back
   on the phone and can be opened on the glasses again. A service that dies three times in a row
   within 10 s of its bind is left down (state `Failed`, `RebindPolicy`); opening XR Buddy on the
   phone or starting a session binds it again, the guided setup's check every second does not. A
   service bound again does not start a session the user stopped (`ShellReady`). A call to a service
   that dies under it is logged and dropped, not thrown (`ShellClient.call`). To try it:
   `adb shell 'kill $(pidof dev.nargarnd.xrbuddy.debug:shell)'`; the log shows
   `Shell service disconnected; binding it again`, `Shell service bound`, then
   `Shell service ready: <restart|autostart|nothing> (before: …, session: …)`.
10. XR Space (`space/`) is a layer on top of what the session
    shows, not a display mode. `SessionManager.openSpace` starts the app's own head tracking
    (`HeadTracking`, which turns the glasses' head tracking off) and shows a host on the glasses
    display (`SpaceRules.host`). Where apps run on a work display (Android 17 phones without
    desktop mode), it is an overlay window (`SpaceOverlay`) above the work display's; the work
    display keeps running unseen with its mirror held off. Where apps run on the glasses display
    (Android 15 and 16, and Android 17 phones with desktop mode), it is a black activity there
    (`XrSpaceActivity`) above Glasses Home. Both hold a `SpaceView`, which draws the scene turned by
    the head pose predicted as far ahead as a frame takes to reach the glasses at the display's
    rate: 1.8 frames plus 10 ms (`SpaceRules.leadNs`), 25 ms at 120 Hz and 40 ms at 60 Hz. The
    values are fitted on the activity host with the phone's screen held at its fastest rate; the
    overlay host at 120 Hz has the same delay. SurfaceFlinger paces the activity host by the phone's
    own screen, so while it is open `PeakRefresh` holds that screen at its fastest rate through the
    shell (`min_refresh_rate`, the setting of Developer options › Force peak refresh rate; One UI
    ignores a window's or a surface's frame rate while an external display is on); this overrides a
    60 Hz choice of the user's while the space is open. The value it had goes to a journal first (the
    global setting `xr_buddy_min_refresh_was`, which both builds see) and comes back when the space
    closes or its host closes for a restart; after a process died, when the shell service is next
    ready (until then the screen stays fast). At 60 Hz each frame waits about four times as long (the
    Galaxy Tab S8: 64–80 ms instead of 23–31 ms, #93).
    - The space draws one picture for both eyes, so it needs a 2D canvas. When the glasses are in
      3D SBS that the app did not ask for (their display-mode button or menu, which can not be
      turned off on the Beast; #102) and the space opens or comes back with the session, it asks
      the glasses for Standard first (`SpaceRules.on3D`). The glasses take no mode while their own
      switch settles, and the app does not know when it began, so the request goes out 3 s later,
      and again 6 s after that when the display is still 3D SBS. A film or the 3D desktop started
      in that time keeps its 3D: the space does not open then. The session start can get there
      first: when the mode that the Beast reads back does not fit the display, it sends the
      preferred mode through 60 Hz, once for each connection (`GlassesController`'s stale read-back
      check). After the re-plug the space comes back with its windows (an open goes on as it was
      asked, with Restore last space), and its status line says "XR Space needs 2D: the glasses
      are back in 2D" at each return until 10 s after the last request (20 s at least). When the session starts on 3D SBS
      again within 20 s of that switch, or no re-plug comes in 20 s, the space closes and keeps its
      windows: no loop of re-plugs, and no space left half open. The space decides by the display's
      width, because the mode that the glasses read back lags the re-plug.
    - Each window is an app on a shell-owned display of its own (`SpaceDisplay`, 1600x900), drawn
      into a `SurfaceTexture` that the space owns (`SpaceSurfaces`), not the view: the textures are
      attached to each new view's GL context and detached before it goes, so the displays keep their
      surfaces across a host that closes and comes back. Only windows with a new frame are latched.
    - A window is a flat rectangle facing the wearer at its direction, sized so that at scale 1 one
      pixel of the app is one pixel of the glasses at its centre (`SpaceCamera`, the field of view
      from the model table). Below scale 0.8 it is drawn through a mipmapped copy, or minified text
      shimmers; at 1 and above with a light sharpen. The copy is made only while the window is in the picture. A dead zone holds the picture while the head only
      trembles (within 6 px) and pulls it along beyond; while the head is still, the focused window
      at scale 1 is shifted onto whole pixels. The shader (`SpaceShaders`) adds rounded corners, the
      focus border and 80 % for windows without focus, and leaves the app's colours as they are.
      `tools/space-sim` runs it on a PC.
    - The controls of mockup 2A (`SpaceChrome`): Compose draws the status line, the handle bars and
      the dock, with `XrTheme`, on a small virtual display of the app's own; its texture holds the
      parts (`SpaceChromeAtlas`), drawn with the texture's alpha. A handle bar lies in its
      window's plane, under it; the dock is world-anchored 17° below the horizon straight ahead and
      shows Glasses Home's favourites, Moonlight, then "+" and Recenter; the status line is fixed on
      the picture. While tracking is paused the dock is fixed on the picture too, at its bottom
      edge, at 0.6 of its size and over the windows (not while a close menu is open): the frozen
      picture can leave the dock out of reach otherwise. Recenter while paused shows the new
      straight ahead in the frozen picture. While a window's picture (its four corners as
      projected) lies under the status line's pill, the line is drawn at 30 % opacity; a notice
      ("Close a window first") stays at full opacity. An empty space shows the hint "Open an app
      from the dock below, or with +" above the middle of the picture; it gives way to the dock
      when the head looks down at it. Each window whose picture is out of view has a marker at the
      edge toward it (`SpaceMarkers`): its app's icon in a circle and an arrow, moved apart when
      two point the same way, not while tracking is paused. A click on a marker brings its window
      to where the head looks, as a double tap on its chip does.
    - Windows (`space/windows/`): `SpaceWindows` opens an app in a window: a display at 200 dpi,
      no soft keyboard there, kept awake; the app's picture-in-picture off (`PipGuard`: the value it
      had goes to a journal first and comes back when the window closes, or at the next start after a
      process died); the app started with `am start --activity-clear-task` on the window's
      display, looked for every 100 ms up to 500 ms (it counts when seen twice in a row) and tried
      once more (`SpaceLaunch`). When the space must close while it opens the last space's windows, it
      stops between two of them, and the next open goes on with the rest. An app that runs already on
      another display (the phone, the glasses' own, another window) comes in as `SpaceWindows.Arrival` says. From
      the dock, the picker or the trackpad the window asks first (`SpaceAskActivity`, a task of its
      own on the window's display): "Move it here" moves the app's root task to the window's display
      with `am display move-stack`, as it is (the same process and screens; the app is laid out
      again for the new size and keeps what it keeps through a configuration change); "Start fresh"
      force-stops it and starts it new. A task that shares its root task (split screen) or is not
      full screen (picture-in-picture, a floating window) can't move: the question greys "Move it
      here" and says why. Restore last space, an app that left its window and the app windows made
      again after the shell service died move without asking (a window that still asked asks
      again). A move that can't be done or does not arrive within about 2 s never falls back to a
      fresh start: the app stays where it was. The answered window closes; Restore and a window
      made again leave that window out; a window whose app left says "App left the window". A
      window that still asks is not kept for Restore. A new window goes to the next free place of a ring at the horizon
      (`SpacePlacement`: 3.5° apart, to the right of the window looked at). At most 6. A window
      closes with its app moved to the phone, or with the app stopped. An app window that draws
      nothing for 2 s is checked: an app that left is started there once more, then its handle bar
      says "App left the window". The app windows of each pair of glasses are kept (`SpaceStore`)
      for "Resume"; if the shell service's process dies, the windows are made again in their places.
      The dock's "+" opens the app picker in a window (`SpaceHomeActivity`, a task of its own): the
      search and one grid of the apps across the window, with as many 120 dp columns as fit and
      names on two lines (#150); a pick opens the app in its place.
    - Moonlight in a window (`SpaceWindows.Content.Moonlight`): the dock's Moonlight button opens
      XR Buddy's Moonlight library (`MoonlightActivity`) on a window's display, or gives its window
      the focus. Moonlight's screens are one task, so a Moonlight that runs on the glasses' own
      display closes first (a stream there disconnects; the game goes on, on the PC). A game
      streams in the same window: the stream activity is told the window's display
      (`Game.EXTRA_DISPLAY_ID`), so it asks the PC for the window's size and rate (1600x900 at the
      glasses' rate) whatever Moonlight's resolution and frame rate settings say, and has no
      picture-in-picture; with Artemis' "Fully External Display Mode" on, which picks a display
      itself, the library refuses to start a stream in a window and says why. The space's
      pointer moves the PC's pointer (an absolute position, also from an external mouse); an
      external keyboard goes to the stream while its window has the focus. The window does not
      turn upright, closes at once from its handle bar (no "Move to phone"), is not kept for
      Restore, and closes on an Exit: `MoonlightScreens` closes the task before its display goes,
      and if the task still comes to the phone it closes there, and its window with it. Its task
      is not in the phone's Recents. A window is 914 to 1600 dp wide by Text size: below 1100 dp
      the library has less margin, a narrower left column and as many tiles a row as fit. The
      in-stream menu does not follow Text size in a window: it is laid out as on a screen 1280 dp
      wide, the share of the picture it has in a full-screen stream (the stream's picture fills the
      window at any Text size). A session restart ends the stream (the
      stream activity does not outlive a display that is off); the library stays in its window.
    - The pointer (`space/input/SpacePointer`): while the space is open the trackpad drives it
      instead of the display's `PointerController` (both are a `PointerSink`), and the display's
      own cursor is hidden. The cursor is a point on the picture; each event turns it into a ray
      from the pose the view drew last (`SpaceCamera.ray`) and finds what it meets
      (`SpaceCamera.hitPlane`): the close menu, then each window from the top (its handles, its
      handle bar, its corners, its content), then the dock. Content gets mouse events on its
      window's display (hover, click, scroll, a drag after a long press); keys and typed text go to
      the focused window's display. A long press on the handle bar grabs the window (two fingers
      resize it meanwhile); on a corner, it resizes the window; Rotate turns its display between
      1600x900 and 900x1600; Close opens a menu: "Move to phone" or "Close app". The dock's apps
      open in windows, "+" opens the picker, Recenter recenters (also the notification's Recenter).
    - The way in (mockup 1C): Glasses Home shows Moonlight and XR Space as two rows of one stack
      (`LaunchStack`, `LaunchRow`). The XR Space row says "Ready" (with the windows the last space
      had), why it can't open (greyed), or "Running" (a tap brings the space back in front); a tap
      opens it (`SessionManager.spaceEntry`, `spaceEntryTapped`). When only the display mode is in
      the way (HUD, the 3D desktop, the Wide canvas) and Standard can be shown, the row says
      "Switches to Standard, then opens" and a tap does both (#147).
    - On the phone (mockups 3A, 4B, 5A): while the space is open the trackpad shows its own layout
      (`trackpad/SpaceTrackpad`): the tracking state, Exit space and Lock at the top; a chip per
      window (tap: focus; double tap: bring it to where the head looks); the trackpad; Type,
      Glasses, Space and XR Buddy; then Back, Recenter and Apps; three fingers recenter. Apps opens
      the app picker in a window, as the dock's "+" does. Space opens Settings › XR Space above
      the trackpad (`MainLaunch.Above`), so Back returns to the trackpad. Settings › XR Space
      (`ui/SpaceSettingsScreen`, `SpaceSettings` under `space_*` keys): Calibrate sensor (a
      three-step screen: the sensor's rate, 5 s of resting drift with a progress ring, then look
      ahead), Pause tracking (while the space is open; not kept), Text size (the windows' density,
      applied at once), Restore last space (on: the space opens with the windows it had), and,
      under Advanced on the same screen: ring height, tilt, pointer speed in the space.

    While it is open the other display modes are greyed out ("Exit XR Space first"); the
    120 Hz switch stays. A session restart (a re-plug, the shell service started again) closes only
    the host and brings it back, with the tracker still running. Exit (and a failure that closes the
    space while the session goes on) stops the tracker and keeps the windows: each display turns off
    and lets its wake lock go, and its app stays in it as it was until the space opens again
    (`SpaceWindows.park`). A stop or an unplug closes the space, releases the windows (their apps
    move to the phone) and gives the glasses their own head tracking back. It can't open without head tracking
    (no motion sensor the app can read, the Wide canvas, no USB control link), or while HUD, the 3D
    desktop or a film runs. Diag `space:open`, `space:exit`, `space:state`; for the windows
    `space:entry[:tap]`, `space:open:<app>`, `space:open:home`, `space:open:moonlight`, `space:close`, `space:layout`, `space:resume`; for the
    pointer `space:where`, `space:move`, `space:click`, `space:drag`, `space:scroll`, `space:resize`,
    `space:key`, `space:type`, `space:grab`, `space:scale`, `space:rotate`; for the
    renderer `space:text`, `space:fov`, `space:perf`, `space:mtp`, `space:chrome`, `space:dock` ([SDK-VERIFICATION.md](SDK-VERIFICATION.md)).
11. An external mouse and keyboard (Bluetooth, or USB on a hub) go to the glasses during a session
    (`input/ExternalInput`). Passthrough is on when the session starts. The switch on the trackpad
    screen and Ctrl+Alt+Esc on the keyboard give them back to the phone and take them again; the
    session's end gives them back. Keys held on the glasses are let go then. The session
    notification says where they are; a tap on it opens the trackpad screen.
    - The way in: the key service (`KeyAccessibilityService`) filters every key, also while the
      phone is locked or another app is in front. While passthrough is on and a mouse is there, it
      also asks for the mouse's events (`AccessibilityServiceInfo.motionEventSources`, Android 14),
      and the phone does not get them. With the key service off, the trackpad screen captures the
      mouse (pointer capture) and reads the keyboard while it is in front, and says why it does
      not do more. Only the events of external devices count: not the phone's own, not the
      glasses' (VITURE's vendor id), not a game controller's.
    - The mouse moves the session's pointer (`PointerSink`), at Settings › Trackpad › Mouse speed,
      from its relative movement (`AXIS_RELATIVE_X/Y`), so the phone's screen edge does not stop
      it. `MouseGestures` turns the buttons into the trackpad's gestures: left click; a left press
      that moves more than 6 px or stays down 500 ms is a drag; right is a secondary click (the
      context menu), middle a tertiary click. The wheel scrolls both ways at the scroll speed. The
      side buttons come as Back and Forward keys. In XR Space the mouse moves the space's pointer.
    - The keys go to the display of what has the focus on the glasses (`PointerSink.keyDisplayId`:
      the glasses' or the 3D desktop's display, in XR Space the focused window's), with their meta
      state, through `IShellService.injectKeyAction`. `KeyRouting` keeps the volume, media and
      power keys on the phone (unlock, calls) and sends each key up where it went down. Android
      gives an injected key the virtual keyboard's US key map, so `LayoutFix` sends the US keys of
      the character that the keyboard's own layout types (a Spanish Shift+2 types `"`), and joins
      dead keys to the next character; the dead ^, ` and ~ give their ASCII characters. A character
      that the US map does not have (ñ, á, €) can't be sent as keys and is dropped; the characters
      around it still go. Shortcuts (Ctrl, Meta or left Alt held) go as they are. The
      key service takes the system's key repeat away, so XR Buddy repeats a held key itself, after
      the system's delays; if the system repeats it anyway, XR Buddy stops its own repeat.
    - A Moonlight stream on the glasses' display gets the mouse and keys directly (Artemis runs
      in this process): relative moves, buttons and whole wheel notches through `Game`'s mouse
      calls, and the keys through its own key handling, which keeps the PC's layout. While
      Moonlight's input grab is off, the keys it does not take go to the apps on its display. A
      keyboard or mouse that goes away lets go of all that is held on the glasses. In XR Space
      the keys reach a stream in the focused window the same way; the mouse stays the space's
      pointer there.

    Diag `input` (the state, the path, the devices and what was forwarded, with no key names) and
    `input:on`, `input:off`, `input:toggle`. The device report lists the path and the number of
    external mice and keyboards.
12. While nobody wears the glasses, the screen protection (`ScreenProtection`) holds a black window over
    the picture, and `Unseen` tells the views that draw for the glasses to rest. The 3D desktop and HUD
    take a frame of their virtual display every 500 ms, XR Space draws every 500 ms, and AI 3D runs no
    model, also in a film. A film takes all its frames, because its decoder waits for the view. Apps,
    films and streams go on. When the glasses are put on, the views draw first; the black window goes
    when each has a new picture (with AI 3D, one with a new depth map), or after 300 ms. A dimmed or dark
    screen stops nothing: the look for a moving picture needs the frames.

The SBS player's decoders (`media/SbsRenderers`) are the phone's own first, then FFmpeg's from
[NextLib](https://github.com/anilbeesetti/nextlib) (`nextlib-media3ext`: GPL-3.0, FFmpeg built as
LGPL-3.0+). FFmpeg plays only a video whose codec or profile no phone decoder lists: H.264 10-bit
("Hi10P"), 4:2:2 and 4:4:4, MPEG-2 on phones without an MPEG-2 decoder. A video that a phone decoder
lists but exceeds its limits (a level, a size, a frame rate) stays on that decoder, as it did
without FFmpeg: FFmpeg says "handled" for every size, so `SbsRenderers` lowers its answer to
"exceeds capabilities" for such a video, and the first renderer wins the tie. FFmpeg's audio
renderer plays what the phone's audio decoders refuse (DTS, TrueHD, ALAC). FFmpeg writes its
frames into the same `Surface` as a hardware decoder. It adds 13.1 MB of native libraries to the
arm64 APK. The NextLib version must match the Media3 version (`1.11.1-0.19.0` for Media3 1.11.1):
update both together. NextLib's own renderer factory is not used, because it replaces Media3's
subtitle renderer with its own. Diag
`sbs:decoders` logs the decoders that play a film. The measurements (CPU, battery, heat on the
POCO F8 Ultra) are on issue #89.

With no session, the video page's "Start session and play" (`SbsSession.startWithSession`, diag
`sbs:startplay[:<path>]`) starts one first, and the film only once the session is Active; a session
that fails to start says why on the video page, and the glasses stay as they are.

A film starts in this order (`media/SbsSession`): the player reads the file's header and lists its
tracks; when no decoder plays the video's codec (the phone's or FFmpeg's), or the player fails, the
video page ("Play a video") says why and nothing else happens. A film chosen while another plays is checked in the same way, and stops. Only then do the glasses switch to 3D SBS
and does the AI 3D depth engine start. A player error after that stops the film, puts the canvas
back and says why on the video page. The glasses get only the newest of several canvas requests
(`GlassesController.setCanvas`): an older one is skipped, also when it asks for the same canvas.

## Debugging over adb (debug builds)

```powershell
adb shell am broadcast -n dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver -a dev.nargarnd.xrbuddy.DIAG --es check info
adb logcat --pid=$(adb shell pidof dev.nargarnd.xrbuddy.debug) -s XrBuddy
```

The class name is written out: the debug build's id has the `.debug` suffix, its classes don't. Both
builds log under the tag `XrBuddy`, so `--pid` keeps the debug build's lines only; the release's
are `adb logcat --pid=$(adb shell pidof dev.nargarnd.xrbuddy) -s XrBuddy`. Test clips go in the debug
build's own storage, `/data/user/0/dev.nargarnd.xrbuddy.debug/files/test/`.

The list of checks (display-mode probes, IMU tests, canvas, presets, SBS playback) is in
[SDK-VERIFICATION.md](SDK-VERIFICATION.md). The regression smoke test and how changes for other
hardware are checked are in [TESTING-OTHER-DEVICES.md](TESTING-OTHER-DEVICES.md).

## UI

"Calm cockpit": one hero card with the primary action on the phone, Setup and Settings behind rows
(Settings is a list of subsections: 3D, App tour, Camera, Diagnostics & logs, Display, HUD, Session,
Sound, Trackpad, XR Space, then Advanced; `ui/SettingsNav.kt`), three big navigation circles on the
trackpad, clock and running list on the left of Glasses Home. Mockups in `docs/design/`; palette and shared controls in
`app/src/main/java/dev/nargarnd/xrbuddy/ui/theme/XrTheme.kt`.

The session remotes (`ui/theme/RemoteScaffold`, #143): the trackpad, the film remote and the
XR Space remote share one layout, so a place learned on one holds on the others while the user
looks at the glasses. At the top the status, what ends the activity (Stop film, Exit space) and
Lock, away from the thumb; then the surface (a panel opens at its bottom and never covers the
rows under it); one line for a "press again" or the reason of a greyed control; four tools with
labels; then Back, the main action (Glasses Home, Play/Pause, Recenter) and a list (running
apps, tracks, apps), always in those places. A tap with two fingers is Back and with three the
centre button on every surface; one finger does nothing on the film remote. Each button gives
haptic feedback, the centre button and the exit their own.

A window wider than high, lower than 600 dp and at least 600 dp wide (a phone held sideways, a
handheld console: `RemoteLayout.isWide`, #189) has the same parts in other places, so that the
surface keeps most of the screen: the four tools in a column on the left; Back, the main action
and the list in a column on the right, from the top; the status, XR Space's windows, the exit
and Lock in a row above the surface, where they are next to Back; the line over the top of the
surface. Diag `remote`.

The trackpad (`TrackpadActivity`) is in the main screen's task, above it, so Recents shows one
XR Buddy card; the activities on the glasses have tasks of their own and are not in Recents. Back
from the trackpad shows the main screen, and the trackpad closes when the session ends. The
trackpad is `singleTask`: it opens once, and opening it closes the screens above it. `MainActivity` is `singleTop`, because a `singleTask` start would close
the trackpad above it (`ui/MainLaunch.kt`):
- A screen that the trackpad opens (XR Buddy app, Calibrate, the video page when a film stops) is
  a new `MainActivity` above the trackpad. Back from that screen closes it.
- The launcher icon or a USB attach into the running task brings the task to the front as it was.
  When the task's first start was another intent (a USB attach, the tile), Android starts a
  `MainActivity` for it, which closes at once: the task shows what was in front. It closes only
  when the task's base activity is an XR Buddy activity and the task has more than one activity
  (`ActivityManager.AppTask`). Some phones
  start an app from the launcher with another app's activity at the root of its task: the main
  screen then shows. The log says which (`Main screen: … activities: Main|Duplicate|Above`).
- Android sends the USB attach of VITURE glasses to `UsbAttachActivity`, which has no window and
  a task of its own. With no session, or after `RestartGuard` stopped it, it passes the attach to
  `MainActivity`, as above. While a session runs, starts, stops or restarts, it only gives the
  glasses to the controller (`USB attached during a session: …`): some phones enumerate the USB
  link again at each display re-plug, and the main screen must not come to the front each time.

An uncaught exception is written to `last-crash.txt` in the app's no-backup files
(`util/CrashRecord`), then Android's handler closes the app. At the next start the app also reads
Android's record of how its last process ended (`ApplicationExitInfo`): a native crash, an "app not
responding" or a crash that the handler did not write gets a record too. Paths in shared storage
(only their extension is kept) and IPv4 addresses are removed from the error. The main screen then
shows "XR Buddy closed last time" with Copy and Dismiss, and no tour starts while it shows. The
record is also in the device report and in Settings › Diagnostics & logs.

The phone screens have tours (package `tour`): the first time a screen opens, popups show one at
a time, each pointing at one control (`TourSpotlight` in `XrTheme.kt`). A step says only what the
screen does not say already (a control with no label, a gesture, an effect that is hard to guess),
in 120 characters at most. A screen whose controls all explain themselves has no tour.
- A step has an id (`<tour>.<control>`), and `TourStore` keeps the ids that were seen. A step that
  an update adds shows alone on a screen whose tour was seen. Change a step's id when its meaning
  changes; a changed text with the same id does not show again.
- A control is marked with `Modifier.tourAnchor(id)` inside the screen's `TourHost`. A step waits
  until its control is on the screen, and scrolls it into view first. Between two steps the screen
  stays dim and takes no taps.
- A tour waits while a dialog has the focus (a permission request, the app's own dialogs), during
  the guided setup, while a film plays, and while XR Space asks its question.
- The film remote's tour pauses the film when the film starts, and plays it again when the tour
  ends or is skipped.
- Settings › App tour: Skip all remaining tours, Reset all tours.
- The screens on the glasses have no tour. Glasses Home shows one coach card at the first session
  (`HomeCoach`, kept as `Tours.HOME_COACH` with the seen steps): how the phone moves the pointer,
  under the pointer's start, clear of the launch rows. The first click on anything closes it for
  good; Skip all stops it and Reset all brings it back. It does not show in XR Space's app picker.
  In the HUD look it has a frame on the background colour.

The first lock explains the unlock first (`LockExplainDialog`): the phone locks on "Got it". The
notification and the tile open the trackpad for that (`TrackpadActivity.lockIntent`). Only Reset all
tours shows the explanation again.

More: [DESIGN.md](DESIGN.md) · [SDK-NOTES.md](SDK-NOTES.md) · [SUPPORTED-DEVICES.md](SUPPORTED-DEVICES.md) · [Issues](https://github.com/Nargarnd/XR-Buddy/issues)
