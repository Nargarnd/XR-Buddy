# VITURE USB protocols (HidLink)

XR Buddy drives VITURE Gen2 glasses (verified: Beast) with its own implementation of their USB
protocol, `glasses-sdk/.../HidLink.kt`, so that builds and releases need no proprietary code.
VITURE's `libglasses.so` stays optional (`SdkLink`): when a build includes it, it is used by
default, and the diag `glasses:link:hid|sdk|auto` switches at the next connect.

The protocol was worked out, for interoperability, by static analysis of `libglasses.so` 2.4.0
(arm64, Ghidra 12.1.4 headless): its packet builder and parser, its transport and the message ids
of the functions the app calls. No VITURE code is copied. Verified on a VITURE Beast
(fw 20.0.01.026_20260716) on the POCO F8 Ultra.

## Transport

- Gen2 glasses (product 0x1201 Beast, 0x1211) answer on **HID interface 5**: interrupt IN 0x85 and
  OUT 0x04, 64-byte reports.
- The other VITURE models use another interface and, for Gen1, another packet ("Other VITURE
  models" below): implemented from the SDK's per-model branches, not tested on hardware. The Luma
  Ultra is driven through a second library (`libcarina_vio.so`): not implemented.

## Packet (little endian, 64-byte report, zero padded)

| Offset | Size | Field |
|---|---|---|
| 0 | 1 | version, `0x10` (responses: `0x10`–`0xEF`) |
| 1 | 1 | `0x00` in requests; a flag byte in responses |
| 2 | 2 | message id |
| 4 | 2 | payload length |
| 6 | 2 | checksum: 16-bit sum of the payload bytes |
| 8 | n | payload |

- **Reply:** the request id + 0x2000 (get `0x3122` → `0x5122`, set `0x0122` → `0x2122`). Its
  payload starts with a status byte (0 = ok), followed by the value.
- **Report:** sent by the glasses on their own, with an id `0x7xxx`. The first payload byte is the
  value, and the host sends nothing back.

## Commands (Gen2)

The glasses can re-plug the display before acknowledging some commands, so the SDK sends them
without waiting for the reply. HidLink waits briefly for those and treats a missing reply as sent.

| Value | Set (payload) | Get | Report | Verified with HidLink |
|---|---|---|---|---|
| Brightness | 0x0122 `[level, 0]`, 0..8 | 0x3122 | 0x7122 | set, get, report (button) |
| Volume | 0x0201 `[level, 0]` | 0x3201 | 0x7201 | get |
| Native mode | 0x0140 `[mode]` | 0x3140 | | get |
| Display mode (canvas) | 0x0142 `[0x31..0x42]`, no wait | 0x3142 | 0x7142 (bypass: 0x7141) | set (Standard, Wide, 3D), get, report |
| Bypass display mode | | 0x3141 | | |
| DoF | 0x0143 `[0 off, 1 anchor, 2 follow]` | 0x3143 | 0x7143 | set, get |
| Side mode | 0x0144 `[0/1]` | 0x3144 | | set, get |
| Display distance | 0x0127 `[1..9]` (10 is rejected, firmware 20.0.01.026), no wait | 0x3127 | | set, get |
| Display size | 0x0128 `[0..4]`, no wait | 0x3128 | | set, get |
| Lens tint (film) | 0x0330 `[steps 0..8]`, no wait | 0x3330 | 0x7330 (steps) | set, get, report (button) |
| Duty cycle | 0x0125 `[1..99]`, no wait | 0x3125 | | get |
| Recenter | 0x0130 `[0]`, no wait | | | sent |
| Wear sensor | | 0x3321 | 0x7321 | get, report (taken off / put on) |
| Firmware version | | 0x3003 (ASCII after the status) | | get |
| Raw IMU stream | 0x0301 `[2, rate code]` to start, `[0, 0]` to stop | | 0x7309, one sample each | start, stop, samples (below) |

The regression smoke test passes 12/12 on a build with neither `libglasses.so` nor the VITURE
headers (the HID link; camera peek through `UvcCapture`).

## Raw IMU stream (Gen2)

The glasses send their raw IMU over the same HID interface, one sample in each 64-byte report.

- **Start:** `0x0301` with `[2, rate code]`. Rate codes 0 to 4 are 60, 90, 120, 240 and 500 Hz; the
  Beast rejects code 5 (1000 Hz). The reply is `0x2301` with status 0. **Stop:** `0x0301` with
  `[0, 0]`. (Mode 1 instead of 2 asks for the fused pose, reports `0x7308`; through VITURE's SDK
  the Beast's firmware refuses it.)
- **Rate:** the SDK's list of rates for a model is not reliable: it gives 1000 Hz for the Beast. The
  app's head tracking (`GlassesController.openHostImuLocked`) starts at the fastest rate the list
  gives, up to 500 Hz. When the glasses refuse the start, it tries the next slower rate on the
  list. When the stream brings less than half of its samples in the first 2 s, it stops the stream
  and tries the next slower rate.
- **Reports:** id `0x7309`, payload 56 bytes. The checksum in the header is correct on them.
  (VITURE's library also takes `0x6309`; HidLink does the same.)
- A stream stays open when the process that opened it dies. HidLink stops a stream it did not open.
- No command is needed first, and the stream runs in every DoF setting (Off, Anchor, Follow).

Payload of a raw report (offsets from the payload's first byte, little endian):

| Offset | Size | Type | Field |
|---|---|---|---|
| 0 | 4 | uint32 | time of the report, microseconds part |
| 4 | 4 | uint32 | time of the report, milliseconds part (the glasses' uptime) |
| 8 | 2 | uint16 | temperature, in steps of 0.2 °C (HidLink keeps the result within 0..100 °C) |
| 10 | 12 | 3 × float32 | gyroscope x, y, z in **rad/s** |
| 22 | 12 | 3 × float32 | accelerometer x, y, z in **g** |
| 34 | 12 | 3 × float32 | magnetometer x, y, z |
| 46 | 3 | uint24 | age of the sample: microseconds before the report's time |
| 49 | 3 | uint24 | another age in microseconds; not used |
| 52 | 3 | uint24 | age of the last vsync, in microseconds |
| 55 | 1 | | not used |

- **Sample time** in nanoseconds: `milliseconds × 1 000 000 + (microseconds − age of the sample) ×
  1000`. The vsync time is the same with the vsync's age. Both are on the glasses' own clock.
- **Axes** (Beast, as worn): the sensor's **x points to the right, y down and z forward**. The
  accelerometer gives the specific force (at rest, 1 g on the axis that points up, so −1 g on y).
  Found with three quarter turns by hand from the worn pose (below), and kept in
  `VitureModel.imu` (`ImuStream.axes`), which turns a sample into the app's frame (x right, y up, z back).

  | Movement | Gyroscope's integral in the app's frame (x, y, z; rad) | Accelerometer in the held pose (m/s²) |
  |---|---|---|
  | Turn to the left | 0.13, **1.68**, −0.03 | 0.7, **9.7**, −1.4 |
  | Lenses down | **−1.65**, 0.07, −0.03 | −0.8, −0.1, **9.8** |
  | Right side down | 0.05, 0.18, **−1.64** | **−9.8**, −0.2, −0.7 |
- **Checked** on the Beast (fw 20.0.01.026_20260716): the decoded values equal what VITURE's SDK
  gives for the same glasses at rest (gyroscope mean −0.0042 / −0.0062 / 0.0099 against −0.0041 /
  −0.0063 / 0.0099; accelerometer norm 1.0005 on both), the timestamps continue the SDK's, and a
  quarter turn by hand integrates to 1.64 rad (94°). Rates and losses are in
  [SDK-VERIFICATION.md](SDK-VERIFICATION.md).
- **Beast units with a turned sensor** (#195): on one user's Beast, gravity reads 150° from up while
  worn, and Check head tracking's turn and look up fail while the tilt passes. This agrees with a
  sensor turned 180° about the forward axis (x and y reversed): the axes `ImuAxes(-1, 2, -3)` in
  place of `(1, -2, -3)`. Its product id and firmware are not known yet. An open-source driver
  for Linux (XRLinuxDriver, August 2026) saw the same on some Beasts: it first reversed pitch and
  yaw for product id 0x1211, then replaced that rule with invert switches for the user. The
  product id alone does not tell these units apart, so XR Buddy keeps the model's axes, and the
  owner of such a unit stores its own axes from Check head tracking (`ImuAxesStore`, per product
  id and serial hash).

`HidLink.decodeRaw` is this table; `HidLink.openRawStream` and `closeRawStream` are the two commands.

## Not implemented or not verified

- The volume report (0x7201): its id comes from the SDK's parser, but no volume report arrived in
  two listening windows. The glasses' volume buttons may act on the USB audio device only. The
  brightness, tint, wear and display-mode reports did arrive.
- The fused pose stream (start `0x0301 [1, rate code]`, reports `0x7308`): the Beast's firmware
  refuses it through the SDK, so HidLink does not offer it.
- The raw IMU stream of the other models ("Raw IMU stream of the other models" below) is
  implemented from VITURE's library and not verified: no hardware has shown their reports, units
  or axes.
- The glasses' own fused orientation on the other models (reports `0x0308` on Gen1, `0x7308` on the
  Pro 2): not used. It is the fallback to build if an owner's report shows a model whose raw stream
  does not arrive or does not decode (#116).
- The display-mode button lock (the SDK's `set_display_mode_button_enabled`): V1 message 0x2016,
  payload `[0]` (the button works) or `[1]` (the button does nothing); the glasses send an ACK. The
  SDK sends it only to the Luma models (0x1121, 0x1131, 0x1141, 0x1151) and gives NOT_SUPPORTED for
  all other models. There is no Gen2 message, so the button of the Beast and the Pro 2 can not be
  turned off. The SDK's header says the setting is not persistent.
- (Camera peek is not part of this protocol: the camera is a standard UVC device, 0C45:6368,
  isochronous MJPEG 1920x1080 @30. `UvcCapture` negotiates it over Android's USB API and moves the
  isochronous packets in `uvc_capture.cpp` over usbfs. usbfs refuses large iso URBs here with ENOMEM,
  so it keeps 16 URBs of 8 packets in flight.)
- The other VITURE models' commands below are implemented but untested on hardware ([#1](https://github.com/Nargarnd/XR-Buddy/issues/1)).

## Other VITURE models (implemented, untested)

From the SDK's per-model branches; model table in `glasses-sdk/.../VitureModels.kt`. None of
these has been tried on real glasses yet.

| Model | Product ids | Family | HID interface | Native mode |
|---|---|---|---|---|
| Beast | 0x1201, 0x1211 | Gen2 (V2) | 5 | yes (verified) |
| Pro 2 | 0x1301 | Gen2 (V2) | 0 | no |
| One | 0x1011, 0x1013, 0x1017 | Gen1 (V1) | 1 | no |
| Lite | 0x1015, 0x101B | Gen1 (V1) | 1 | no |
| Pro | 0x1019, 0x101D | Gen1 (V1) | 1 | no |
| Luma | 0x1131 | Gen1 (V1) | 1 | no |
| Luma Pro | 0x1121, 0x1141 | Gen1 (V1) | 1 | no |
| Luma Cyber | 0x1151 | Gen1 (V1) | 1 | no |
| Luma Ultra | 0x1101, 0x1104 | Carina | — | not implemented: the SDK drives it through `libcarina_vio` |

**V1 packet** (Gen1, 64-byte report, little endian): `[0..1]` FF FE · `[2..3]` CRC-16/XMODEM
(polynomial 0x1021, initial 0) over bytes 4 to 17 + payload · `[4..5]` payload length + 12 ·
`[6..13]` zero · `[14..15]` message id · `[16..17]` zero · `[18..]` payload. FF FE is the header of
a request only. What the glasses send has the same layout with the header FF FC or FF FD: VITURE's
library accepts a packet whose first byte is FF and whose second byte is FC or FD. The library only
logs a checksum that does not match, and it matches a reply to its request by the exact message id
(Gen2: by the low 12 bits). From static analysis of libglasses 2.4.0; not checked on Gen1 glasses.

**Message ids** (get replies: status byte, then the value):

| Value | Gen1 set / get | Gen2 set / get | Notes |
|---|---|---|---|
| Brightness | 0x0006 / 0x0005 | 0x0122 / 0x3122 | max 6 on One and Lite, 8 elsewhere; payload 2 bytes |
| Volume | 0x0033 / 0x0032 | 0x0201 / 0x3201 | max 8 (Beast 15); payload 2 bytes |
| Tint (film) | 0x000E `[on/off]` / 0x002F | 0x0330 `[steps]` / 0x3330 | none on the Pro 2 |
| Display mode (bypass) | 0x0008 / 0x0007 | 0x0141 / 0x3141 | codes below |
| Duty cycle | 0x000A / 0x0009 | 0x0125 / 0x3125 | |
| Firmware version | 0x0001 | 0x3003 | |
| Serial | 0x0010 | 0x3002 | get only, empty payload; the reply is the status, then the serial in ASCII. The SDK's serial hash (`get_sn_hash`) is SHA-256 of the reply's printable bytes (0x20 to 0x7E), in lower-case hex; `HidLink.snHash` gives the same (verified on the Beast; the Gen1 id is from the library only) |
| Wear sensor | — | 0x3321 | Beast and Pro 2 |

**Bypass display modes** (models without native mode switch the canvas with these):
0x31 1920x1080 @60, 0x32 3840x1080 SBS @60, 0x33 1080 @90, 0x34 1080 @120, 0x35 3840x1080 SBS @90,
0x41 1920x1200 @60, 0x42 3840x1200 SBS @60, 0x43 1200 @90, 0x44 1200 @120, 0x45 3840x1200 SBS @90.
There is no UltraWide. HidLink translates them to and from the native codes the app uses, and picks
the 1080- or 1200-line family from the mode read at connect.

**Reports:** Gen1 0x0301 brightness, 0x0302 display mode, 0x0303 tint, 0x0304 volume, 0x030D
display-mode index (1..4 → 0x31, 0x33, 0x34, 0x32). Gen2 as above.

## Raw IMU stream of the other models (implemented, not verified)

**Nothing in this section is tested on hardware.** Each fact has its source:
- **[2.4.0]**: seen in libglasses 2.4.0 (static analysis with Ghidra, December 2026).
- **[3rd]**: only in an analysis of a third-party driver for VITURE glasses and of the newer SDK
  build that it bundles; the maintainer supplied the analysis. No code from it is in the repository.
- **[inferred]**: follows from the facts; no code shows it.

An owner's report confirms or corrects these ([SUPPORTED-DEVICES.md](SUPPORTED-DEVICES.md)).

### Start and stop

| Family | Models | Start (in this order) | Stop | Source |
|---|---|---|---|---|
| Gen2 | Beast, Pro 2 | `0x0301 [2, rate code]` | `0x0301 [0, 0]` | [2.4.0]; verified on the Beast |
| Gen1 | One, Lite, Pro | `0x18 [rate code]`, then `0x53 [1]` | `0x53 [0]` | [2.4.0] |
| Gen1 | Luma, Luma Pro, Luma Cyber | `0x18 [rate code]`, then `0x15 [2]` | `0x15 [0]` | [2.4.0] |

- The Luma family uses the V1 packet and the Gen1 commands; only its raw start value is different.
- On Gen1 the library sends the second command only when the first one succeeds. `0x15 [1]`
  starts the glasses' own fused pose on every Gen1 model, and `0x15 [0]` stops it [2.4.0].
- The rate codes are the Gen2 ones: 0 to 5 are 60, 90, 120, 240, 500 and 1000 Hz [2.4.0].
- HidLink sends these commands (`HidLink.rawStart`, `rawStop`). On Gen1 it takes a command with no
  reply as sent, and only a refusal (a status that is not 0) as a failure: how these glasses answer
  is not known. A stream that brings no samples is found by the rate check (above).

### Rates per model

What the library's rate check accepts for the raw stream [2.4.0]:

| Model | Raw rate codes | Notes |
|---|---|---|
| Beast | 0 to 5 | the firmware refuses code 5 (verified, #105); the model table gives 0 to 4 |
| Pro 2 | 0 to 5 | pose: 0 to 3 |
| One, Lite, Pro, Luma family | 0 to 4 | pose: 0 to 4 in 2.4.0, 0 to 3 in the newer build [3rd] |
| Luma Ultra | — | the library sends it no IMU command (below) |

The app asks for 500 Hz at most and steps down when the glasses refuse a rate or do not keep it.

### Gen1 reports

The library's V1 parser knows three IMU message ids: `0x0307`, `0x0308` and `0x0309` [2.4.0]. Their
**32-bit floats are big endian**; the other fields of the V1 packet are little endian [2.4.0]. Each
payload fills the V1 report: 46 bytes.

`0x0307`, raw, 46 bytes or more:

| Bytes | Field |
|---|---|
| 0–27 | 7 floats: gyroscope x, y, z, accelerometer x, y, z, temperature [inferred] |
| 28–39 | not read |
| 40–45 | one 48-bit value, probably a time; its unit and byte order are not known |

`0x0309`, raw, 46 bytes or more:

| Bytes | Field |
|---|---|
| 0–35 | 9 floats: gyroscope, accelerometer, magnetometer [inferred] |
| 36–44 | three 24-bit values; their meaning is not known (on Gen2 the same place holds ages in microseconds) |
| 45 | one byte, which the library multiplies by 0.2: the temperature in °C [inferred] |

`0x0308`, the glasses' own fused pose, 36 bytes or more: 3 floats at 0–11 (the library's log calls
them "Euler"), bytes 12–19 not read, 4 floats at 20–35 ("Quat"). Not used by the app.

- **Which model sends which** [inferred]: One, Lite and Pro send `0x0307` (the SDK header's layout
  with no magnetometer); the Luma family sends `0x0309` (its layout with one). HidLink decodes
  either id on any Gen1 model (`HidLink.decodeV1Raw`).
- **Units: not known.** The library does not scale the floats [2.4.0], and the third-party driver
  does not scale them before its fusion [3rd]. The model table takes rad/s and g, as on the Beast
  (`ImuStream.gyroScale`, `accelScale`: both 1). The accelerometer at rest tells: about 1 is g,
  about 9.81 is m/s². A quarter turn tells the gyroscope: 1.57 is rad/s, 90 is deg/s.
- **Time:** the units of the reports' time fields are not known. Each Gen1 sample gets the phone's
  time at its arrival, as the third-party driver does [3rd]; also through VITURE's SDK, whose
  timestamp for these models is no better known.
- **A stream that nobody asked for** (left open by a process that died) is stopped: the raw one
  with the model's stop command, the fused pose with `0x15 [0]`.
- **A report that holds a value that is not a number** is dropped.

### The Pro 2's report

The library's V2 parser needs a `0x0309` payload (report `0x7309`) of 56 bytes or more [2.4.0], the
length the Beast sends. [inferred] The Pro 2 sends the Beast's report, on its HID interface 0.

### HID interface

- 2.4.0 does not show the interface numbers.
- Pro 2: interface 0 [3rd], as in the model table.
- Gen1: the third-party driver opens interface 1 and interface 0, sends commands on one and reads
  64-byte reports on the other; the analysis does not say which is which [3rd]. HidLink sends the
  commands on interface 1 (as for brightness and volume), and reads the reports of both while the
  raw stream is open: it claims interface 0 at the stream's start and gives it back at its stop.
  From interface 0 it takes only the IMU reports. The stream keeps to the interface that gave its
  first raw report, and the log gives that report byte for byte
  (`hid: first IMU report 0x… (46 bytes) on interface n: …`), time fields included.

### Axes (candidates)

2.4.0 shows no remap per model: the SDK's raw callback gives the values in the reports' order. The
third-party driver remaps the gyroscope per model [3rd]: Beast (−g0, −g2, −g1), Pro 2 (g0, g1, g2),
all other models (g1, −g0, g2). If that driver uses one output frame for all models, the Beast's
verified mapping gives these candidates [inferred] for `ImuStream.axes` (the sensor axis, with its
sign, that is the app's x, y and z):

| Models | Candidate | Meaning |
|---|---|---|
| Beast | `ImuAxes(1, -2, -3)` | verified: the sensor's x is right, y down, z forward |
| One, Lite, Pro, Luma family | `ImuAxes(-2, 3, -1)` | the app's x is the sensor's −y, y its z, z its −x |
| Pro 2 | `ImuAxes(-1, 3, 2)` | the app's x is the sensor's −x, y its z, z its y |

They are starting points. With the glasses worn and level, a right mapping reads gravity on the
app's +y, and a turn to the left as a positive rate about y.

### No native DoF

Only the Beast (0x1201, 0x1211) has head tracking of its own that a command sets ("native DoF")
[2.4.0]; a newer SDK build adds 0x1221 [3rd], a model that 2.4.0 and the model table do not know.
The other models do not answer the DoF request, and the third-party driver sends none before it
starts the IMU [3rd]. The app's head tracking starts on them with no DoF step
(`dofSteps`, `GlassesController.openHostImuLocked`).

### Luma Ultra (Carina): no head tracking by the app

- The library loads `libcarina_vio` at run time and takes the poses from it [2.4.0].
- `open_imu` and `close_imu` return −4 for a Carina device and send nothing [2.4.0]. The newer SDK
  build's `close_imu` is said to send `0x0301 [0, 0]` to it [3rd]; not confirmed.
- **Answer:** the Luma Ultra is not in the model table. Its head tracking needs VITURE's Carina
  library, which XR Buddy can not include. This changes only if an owner shows a raw stream over HID.
