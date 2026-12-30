# Troubleshooting

## My VITURE glasses show a picture, but their controls are greyed out

XR Buddy talks to VITURE glasses in one of two ways:

- **XR Buddy's own protocol**, built into every APK. It covers the **VITURE Beast** in full
  (verified): display mode switching, head tracking, brightness, volume, tint, screen size and distance,
  side mode, wear sensor and camera peek. The other models are implemented but untested (table
  below). See [VITURE-PROTOCOL.md](VITURE-PROTOCOL.md).
- **VITURE's SDK** (`libglasses.so`). It covers every VITURE model, but it is proprietary, so it
  can't be shipped in XR Buddy's releases. To use it, build the app yourself with the SDK (below).

Other VITURE models use two older protocol variants. XR Buddy implements them too, from the SDK's
per-model commands, but nobody here could test them on real glasses yet. The Luma Ultra is driven
through a second VITURE library, so without the SDK it is display-only: the controls you change with
the glasses' own buttons appear greyed out. Everything else still works: session, Glasses Home, trackpad, Moonlight, HUD, and
3D when the glasses output side-by-side.

| Model | USB product id | Release APK | Build with VITURE's SDK |
|---|---|---|---|
| Beast | 0x1201 | Full (verified) | Full (verified) |
| Beast (other variant) | 0x1211 | Full (expected, same protocol) | Full |
| Pro 2 | 0x1301 | Brightness, volume, wear sensor, Standard/3D (untested) | Expected |
| One, Lite, Pro | 0x1011–0x101D | Brightness, volume, tint on/off, Standard/3D (untested) | Expected |
| Luma, Luma Pro, Luma Cyber | 0x1121–0x1151 | Brightness, volume, tint on/off, Standard/3D (untested) | Expected |
| Luma Ultra | 0x1101, 0x1104 | Display-only | Expected (6DoF parts unused) |

Only the Beast has on-glasses head tracking, screen size and distance, side mode and UltraWide;
on the other models those stay greyed with either build. XR Space, which tracks the head in the
app, is implemented for every model above but the Luma Ultra, and verified only on the Beast
([SUPPORTED-DEVICES.md](SUPPORTED-DEVICES.md) says how to report how your model does). The untested rows follow VITURE's SDK
command by command; if something misbehaves on yours, a build with the SDK is the fallback.

To see what your build uses, go to Settings › Diagnostics & logs › This phone › **Copy device report**. The line
`Glasses layer:` reads `VITURE (hid, no SDK in this build)`, `VITURE (sdk, ...)` or `display-only`.
If you have one of the untested models, please run Settings › Diagnostics & logs › Check head tracking and send the device report:
it lets your model be verified and fine-tuned in XR Buddy's own protocol.
[SUPPORTED-DEVICES.md](SUPPORTED-DEVICES.md) has the steps.

## Building XR Buddy with VITURE's SDK

The resulting APK contains VITURE's proprietary library. Keep it for your own devices: don't
publish or share it.

1. **Get the SDK.** It comes from VITURE's developer program:
   [VITURE XR Glasses SDK](https://www.viture.com/developer/glasses-sdk/glasses). The page doesn't
   link a download; if you can't find one, ask VITURE at dev@viture.com. You need the Android
   package, with `android/arm64-v8a/libglasses.so` and the `include/` headers. XR Buddy was written
   against SDK 2.4.0.
2. **Copy two things into your checkout.** Both paths are git-ignored, so they can't be committed by
   mistake.
   - `android/arm64-v8a/libglasses.so` → `glasses-sdk/src/main/jniLibs/arm64-v8a/libglasses.so`
   - `include/*.h` → `glasses-sdk/src/main/cpp/include/`
3. **Clear the native build cache.** CMake remembers whether the SDK was there:
   ```powershell
   Remove-Item -Recurse -Force glasses-sdk\.cxx
   ```
4. **Build and install** as usual ([BUILDING.md](BUILDING.md)):
   ```powershell
   .\gradlew.bat :app:assembleDebug
   ```
   ```powershell
   adb install -r -t app\build\outputs\apk\debug\app-debug.apk
   ```
5. **Check.** The device report now says `VITURE (sdk, SDK in this build)`, and your glasses'
   controls are no longer greyed.

A build with the SDK uses it for every VITURE model, the Beast included. On debug builds, the diag
`glasses:link:hid` switches the Beast to XR Buddy's own protocol and `glasses:link:sdk` back.
Camera peek is the exception: it uses XR Buddy's own UVC capture in every build, because the SDK's
camera once crashed the app. `camera:sdk` switches to the SDK's capture and `camera:uvc` back.

To go back to an SDK-free build, delete both copied paths and `glasses-sdk/.cxx`, then build again.

## Other common problems

- **Google Play Protect blocks the install ("App blocked to protect your device").** In many
  countries, Play Protect blocks apps installed from a browser, a messaging app or a file manager
  that include an accessibility service. XR Buddy has one for the volume keys while the phone screen
  is off, an external keyboard and mouse on the glasses, and the trackpad with TalkBack. It filters
  key and mouse events only; it can't read screen content. If the dialog shows **More details ›
  Install anyway**, use it. If it has no Install anyway:
  1. Open the Play Store, tap your profile picture, then **Play Protect › Settings** (gear icon).
  2. Turn off **Scan apps with Play Protect** and install XR Buddy.
  3. Turn the scan on again at once.

  An update of XR Buddy can need the same steps. Work on a fix:
  [#201](https://github.com/Nargarnd/XR-Buddy/issues/201).

- **XR Buddy closes as soon as it opens.** Open XR Buddy again. If the main screen shows "XR Buddy
  closed last time", tap Copy and paste the text into a bug report on GitHub. The text gives the
  app's version, the phone's model, Android version and build, and the error. File paths and
  network addresses are removed from it, but read it before you post it. The same text is in Settings › Diagnostics & logs (Copy last crash) and at the end
  of the device report. If the main screen does not open at all, connect the phone to a computer
  with USB debugging on, open XR Buddy once, and send the output of these two commands:
  ```
  adb shell dumpsys activity exit-info dev.nargarnd.xrbuddy
  adb logcat -b crash -d
  ```
  Also say the phone's Android version, and whether XR Buddy was installed new or as an update.

- **Wide or 3D is greyed: "This phone did not show Wide on the glasses".** Wide and 3D need a picture
  3840 pixels wide at 60 Hz, and some phones can't send it over USB-C. XR Buddy tries 3840×1200, then
  3840×1080, and goes back to Standard when neither shows. Plug the glasses straight into the phone,
  without a hub, then stop the session and tap Start session to try again. If it still fails, please
  send the device report.
- **Wide, 3D and 3D Game are greyed, and the Glasses panel shows a message with Connect.** XR Buddy
  switches VITURE glasses through their USB control link, and the link can't open now. The message
  says why:
  - "Allow USB access to the glasses": the USB permission dialog was not answered, or the answer
    was no. Tap Connect in the Glasses panel and allow it. While Shizuku runs, XR Buddy grants the
    permission itself and no dialog shows; the dialog is the fallback when the shell is not ready.
  - "Plug the glasses in again": the phone sees the glasses' display but not their USB control.
  - "Stop the session in the other XR Buddy build, which has the glasses": the other build (release
    or debug) holds them.

  The SBS player waits for 3D SBS meanwhile; the glasses' own 3D button also works.

- **"Faster AI 3D on the NPU" says the file isn't the one XR Buddy needs.** Only the Qualcomm
  release the app knows is accepted (the popup names it, e.g. `qnn-runtime-2.52.0.aar`). Tap Set up
  › Download, which fetches exactly that file. A changed file or another version is refused before
  anything in it is used (the check is the file's content, not its name), and AI 3D stays on the GPU.
- **"Faster AI 3D on the NPU" says XR Buddy couldn't prepare the NPU.** The model compiled for
  the NPU failed, or its test result didn't match the CPU's. AI 3D stays on the GPU. The line under
  the message, and Settings › Diagnostics & logs › Copy device report (`last setup failure`), say which step failed:
  please add it to a bug report.
- **AI 3D starts on the GPU after a system update.** The NPU model is compiled for one phone build;
  after an update it compiles again in the background (about 15 s) and AI 3D switches to the NPU by
  itself.

- **Nothing happens after a phone restart.** Shizuku stops when the phone restarts. Open Shizuku
  and tap Start, or run the guided setup again (Setup & permissions › Run guided setup). The main
  screen shows "Shizuku stopped · Start it": tap it to open Shizuku.
- **XR Space does not open: "Gravity reads … from up".** Before XR Space opens, XR Buddy checks
  that the motion sensor of the glasses shows gravity from above. Put the glasses on, look ahead
  and try again. If you wear them and it still says so, the motion sensor of your glasses may be
  turned another way than XR Buddy expects for this model: some VITURE Beast units read it turned
  half a turn about the forward axis. Run Settings › Diagnostics & logs › Check head tracking. When
  your moves show other axes, the result offers "Use these axes for these glasses": tap it, then run
  the check again; the three moves now pass, and XR Space opens. Only these glasses keep these
  axes. "Go back to the standard axes" removes them. Then please send the device report, so that
  the model's axes can be corrected if more units do the same.
- **The windows of XR Space move by themselves.** Open Settings › XR Space › Calibrate sensor. It
  takes three steps: the glasses lie still on a table for 5 s, then you put them on and look ahead.
- **An external mouse or keyboard only works while the trackpad screen is open.** Turn on "Volume
  keys while locked" in Setup & permissions. Without it XR Buddy reads them only while the trackpad
  is in front.
- **Some characters do not arrive from an external keyboard.** Characters that a US keyboard can't
  type, such as ñ, á or €, are dropped in the apps on the glasses.
- **The picture on the glasses goes black, dark or dim.** XR Buddy rests the glasses' OLED screen: black 30
  seconds after nobody wears them, dim and then dark with a small clock when nothing happens for a few minutes.
  Touch the trackpad or XR Buddy's screen on the phone, or put the glasses on: the picture comes back. If it goes black while you wear them,
  the wear sensor does not see your face: clean the inside between the lenses. The times and the switch are
  in Settings › Display › Screen protection.
- **Camera peek stays black after installing an update.** Android asks again for USB access to the
  camera after every install. Accept the dialog on the phone.
- **An AYANEO console's screen goes black when the glasses are plugged in.** AYANEO's Android
  turns the console's own screens off while a display is connected, also without XR Buddy. In
  AYANEO's settings, Casting Settings, choose "Display on both handheld and external monitor". Or,
  in XR Buddy, Settings › Display › Keep the console's screen on › Apply (experimental, needs
  Shizuku). Revert puts the console's own setting back: do it before you remove XR Buddy, which
  keeps that value. If the console's setting is 0 already, the button says Reset: it removes the
  setting, and the console's default returns. XR Buddy needs Android 15 or later, so use AYANEO's
  own setting on an older console such as the Pocket DS. Seen on a Pocket DS, from a computer; other
  AYANEO consoles are expected to do the same, and the control itself was not yet tried on a console.
- **Hold Volume Down doesn't unlock the dark phone.** Android dropped the accessibility key filter,
  which happens after an update or a force-stop. XR Buddy re-enables it at the next session start.
  Until then, three fingers held on the screen for 4 s unlock.
- **The guided setup can't turn on "Volume keys while locked".** For an APK installed from outside
  the Play Store, open App info › ⋮ › Allow restricted settings, then try again. To turn it on by
  hand, "Open settings" opens Accessibility: the service is "XR Buddy keys and mouse", under
  Downloaded apps (Installed apps on Samsung). Android lets no app open its own entry there directly.
- **A video does not play.** The video page ("Play a video") says why, in red under the video's name. "This video
  is VC-1, which this phone can't decode" means the file itself: neither the phone's decoders nor
  the FFmpeg decoder in XR Buddy play it. A file of the same film in H.264 or HEVC plays. XR Buddy
  checks a video before the glasses switch to 3D SBS, so a video that can't play leaves the glasses
  as they are.
- **A video uses more battery than others.** The phone's decoders don't play H.264 10-bit
  ("Hi10P"), H.264 4:2:2 or 4:4:4, MPEG-2 video, DTS, TrueHD or ALAC. XR Buddy plays these with
  FFmpeg on the CPU. On the POCO F8 Ultra, a 1080p Hi10P film uses approximately one CPU core and
  5 % more battery current than the same film in 8-bit H.264. An 8-bit H.264 or an HEVC file of
  the same film uses less.
- **Sound through the glasses crackles.** Glasses such as the VITURE Beast have two sound outputs:
  their USB audio and DisplayPort audio over the display link. On the POCO F8 Ultra the Beast's USB
  audio crackles, with or without XR Buddy; its DisplayPort audio is clean. Android plays on the
  one that connected last, which after plugging in is the USB audio. During a session XR Buddy
  asks Android for the DisplayPort audio (Settings › Sound › Sound through the display
  link, on by default). Bluetooth or wired headphones you connect during a session still take the
  sound. A short crackle while the glasses switch mode is expected: the DisplayPort
  audio goes away with the display for about a second. Without a session, switching the glasses'
  mode with their buttons also brings the DisplayPort audio back.
