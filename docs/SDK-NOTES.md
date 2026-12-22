# VITURE Glasses SDK 2.4.0 — what it gives us (and what it does not)

Source: `VITURE_XR_Glasses_SDK_for_Android/` (headers, Doxygen docs, Kotlin+JNI demo).

## Shape of the SDK

- Native **C API** (`libglasses.so`, arm64-v8a + armeabi-v7a). No Kotlin/Java wrapper is shipped;
  the demo app talks to it through a hand-written JNI bridge (`glasses_bridge.cpp`).
- Two extra libraries ship alongside: `libcarina_vio.so` (Luma Ultra 6DoF only, loaded with
  `dlopen` at runtime, so it can be omitted) and `libcloud_protocol.so` (usage reporter for
  partners, optional). For Beast we only need `libglasses.so` (~2 MB).
- Requires **NDK 27.3** + CMake 3.22 and a 16 KB page-size link flag (`-Wl,-z,max-page-size=16384`).
- Demo targets `compileSdk 36.1`, `minSdk 33`, AGP 9.1.

## Android integration model

- The glasses are a USB device, VID `0x35CA`. Beast PIDs: `0x1201`, `0x1211`.
- The app enumerates via `UsbManager`, asks the user for USB permission, opens a
  `UsbDeviceConnection`, and hands its file descriptor to
  `xr_device_provider_create(product_id, fd)`.
- Lifecycle is strict: `create → initialize → start → (use) → stop → shutdown → destroy`.
- The video signal is **not** handled by the SDK: Android sees the Beast as a normal external
  display (DisplayPort Alt Mode). Anything we draw goes through `DisplayManager` /
  `Presentation` / activities launched on that display, exactly like any HDMI screen.
- The SDK owns the HID control interface while connected. Expect SpaceWalker and our app to
  fight over it if both run at once.

## Beast-specific capabilities (Gen2, "native DOF" device)

| Capability | API | Notes |
|---|---|---|
| Bypass vs native mode | `native_get_mode` / `native_set_mode` | Bypass = dumb monitor. Native = glasses firmware does 3DoF tracking and reprojection. |
| Head tracking in glasses | `native_set_dof(VITURE_NATIVE_DOF_0 / _3 / _SMOOTH_FOLLOW)` | This is SpaceWalker's "pinned 3DoF" and "Ambient/smooth follow" modes, done in firmware, for free, for the whole display. |
| Recenter | `native_recenter_dof` | |
| Virtual screen size | `native_set_display_size` (5 steps) | Native mode only. |
| Virtual screen distance | `native_set_display_distance` (1..9; 10 fails with "usb exec error" on firmware 20.0.01.026) | Native mode only. |
| Side mode | `native_set_side_mode` | Shifts the image to one side (glanceable HUD). |
| 2D / 3D SBS | `native_switch_dimension`, `native_set_display_mode` | |
| Brightness | `get/set_brightness_level` (0..8) | |
| Volume | `get/set_volume_level` (0..15) | |
| Electrochromic film | `get/set_film_mode` (0.0..1.0 → 9 tint steps) | |
| Wear detection | `get_wear_status` + `VITURE_CALLBACK_ID_WEAR_STATUS` | Needs recent glasses firmware. Great trigger for "glasses taken off → pause / lock". |
| Raw IMU (host-side) | `open_imu(RAW, freq)`, up to 1000 Hz | For our own renderer in bypass mode. |
| Pose IMU (host-side) | `open_imu(POSE, freq)` | Gen2 pose stream requires firmware update (SDK 2.4.0 notes). |
| Pass-through camera | `xr_camera_provider_*` (UVC, needs CAMERA permission) | Not needed for this project. |
| State callback | `register_state_callback` | Brightness/volume/mode/film/DoF/wear changes made with the glasses' buttons. |

## Beast hardware facts that matter for us (web research, Sept 2026)

- Panel: 1920x1200 per eye micro-OLED, up to 120 Hz, 58° FOV (VITURE's figure; XR Space measured about 50°). Shipped at 1080p; the April 2026
  firmware unlocked 1200p.
- Stock EDID exposes exactly three modes to the host: 1920x1080@60 (default), 1920x1080@120 and
  3840x1080@60 (32:9 "UltraWide"). The active mode is chosen on the glasses' OSD (long-press L+) or
  over USB. Changing it re-trains the DisplayPort link (short blackout).
- "VisionPair" on-glasses 3DoF: Anchor, Smooth Follow, 0DoF, UltraWide, Side Mode, screen size and
  distance are all computed on the glasses. R1 single-tap cycles modes, long-press recenters. No
  6DoF on this hardware.
- Camera: front RGB UVC (PID 0x6368), 1920x1080@30 MJPEG.
- Android phones drive the Beast at 1080p@60 by default; "up to 1200p & 120 Hz in Android mode".

## Licensing

`android/LICENSE`: proprietary to VITURE Inc.; copying, modification, distribution or use is
prohibited "unless explicitly permitted by a written agreement with VITURE Inc.". Bundled third
party: FlatBuffers, OpenCV 4.2, HIDAPI, yaml-cpp. Consequence: building and running the app on
your own phone is one thing, redistributing the `.so` inside an APK needs VITURE's agreement
(published contact: dev@viture.com). There is no official GitHub org; the SDK comes from
viture.com/developer.

## Known Beast firmware limits (from SDK release notes 2.3.0 / 2.4.0)

- Bypass mode: only `VITURE_DISPLAY_MODE_3840_1200_90HZ` is accepted by `set_display_mode`.
- Native mode: only `VITURE_NATIVE_DISPLAY_MODE_3D_SBS_3840_1200_60HZ` and
  `VITURE_NATIVE_DISPLAY_MODE_1920_1200_60HZ` are accepted. Ultrawide constants exist but are
  "reserved for future firmware".
- IMU pose callback historically did not fire on Beast (raw only); 2.4.0 adds Gen2 pose with a
  firmware update. Verify on the actual unit.
- The official developer page (viture.com/developer/glasses-sdk/glasses, read 2026-10-29) is more
  generous than the 2.3 notes: it marks the Beast as supporting native 0x31 1080p60, 0x33 1080p120,
  0x34 1200p60, 0x36 1200p120, 0x37/0x3A 3D SBS and 0x3D/0x40 UltraWide. Which of these this
  unit's firmware actually takes is recorded in [SDK-VERIFICATION.md](SDK-VERIFICATION.md)
  (Settings › Diagnostics & logs › Glasses SDK checks › Try display mode).
- Unused SDK surface worth knowing about: raw IMU stream up to 1000 Hz, duty-cycle brightness
  (`get/set_duty_cycle`), pass-through camera (UVC 0C45:6368, 1080p30 MJPEG), SDK log hook. Not in the SDK at all: colour profiles, auto-brightness, auto-shutdown, spatial
  audio, button remap, firmware update, battery, follow speed.

## Implications for XR Buddy

1. **Spatial modes are a solved problem.** "Pin in place (3DoF)" and "Ambient/follow" map 1:1 to
   `native_set_dof`. No rendering code required, and it applies to *any* app shown on the
   glasses, so it does not fight the "full compatibility" goal.
2. **Multi-screen workspace needs a renderer of its own.** XR Space renders one
   Android display per app into a texture and composes them with the head pose from the host IMU.
   The shell owns those displays, so third-party apps can be launched into them (see
   [DESIGN.md](DESIGN.md)).
3. **Immersive 3D (AI 2D→3D)** is a media pipeline unrelated to the SDK: AI 3D runs on the phone. Local SBS
   video is covered by the app's own player and the 3D SBS canvas (`native_set_display_mode(0x3A)`).
4. Everything else in the wish list (trackpad, screen off, launching any app, landscape
   resolution) is an **Android platform** problem, not a glasses problem.
