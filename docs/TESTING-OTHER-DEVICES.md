# Testing without other phones or glasses

XR Buddy is built and verified on one pair of glasses (VITURE Beast) and one phone (POCO F8 Ultra,
HyperOS). This is how changes for other hardware are checked anyway, and how to learn from people
who have it. See [SUPPORTED-DEVICES.md](SUPPORTED-DEVICES.md) for what is expected to work where.

## 1. Nothing broke on the reference devices

After every change to the glasses, display or phone layers:

```bash
ANDROID_SERIAL=<serial> tools/regression/smoke.sh
```

It drives the debug build through its diag broadcasts: session, glasses info through the SDK, every
display mode (HUD, Wide, 3D, 3D Game, Standard), the SBS player and the camera. After an install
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

The 3D modes are greyed on phones that can only run the depth model slowly on the CPU. To see the
measures, or forget them after a fix:

```bash
adb shell am broadcast ... --es check depthperf
adb shell am broadcast ... --es check depthperf:reset
```

## 6. Learning from people with other hardware

Settings › Diagnostics & logs › This phone › **Copy device report** copies what is needed to support a phone or
glasses: the phone profile and SoC, every display's product name and modes, what is on USB, the
glasses layer chosen and its capabilities, why modes are unavailable, and the depth model's speed.
No serial numbers. With a report from new glasses:

- add their product name to `session/KnownGlasses.kt` so they start without asking, with
  `wideIsSbs` set from what their 3840-wide output is;
- glasses with a public control SDK get their own `XrGlasses` implementation next to
  `GlassesController`, picked in `GlassesSelector`.
