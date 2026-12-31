# XREAL One series protocol

How XR Buddy talks to XREAL One series glasses: brightness, lens tint, 2D/3D and the motion sensor.
Implemented in `glasses-sdk` (`XrealProtocol.kt` the bytes, `XrealLink.kt` the control connection,
`XrealNetwork.kt` the phone's side of the network, `XrealGlasses.kt` the `XrGlasses` implementation).

**Not verified on real glasses.** Nobody on the project has a pair. The layouts come from two public
projects that describe the protocol, both under the MIT licence:
[one-xr](https://github.com/Skarian/one-xr) (© 2026 Neil Skaria) and
[xr-tools](https://github.com/0xcaff/xr-tools) (© 2025-2026 Martin Charles). XR Buddy has no code and
no data of theirs, and nothing of XREAL's SDK. What was checked, and how, is in "What is known and what
is not" below.

The Air series (Air, Air 2, Air 2 Pro, Air 2 Ultra) uses another protocol, over HID, and is not
implemented: XR Buddy treats these glasses as display-only.

## Transport

The glasses are a USB network adapter (CDC ECM or NCM) to the phone, next to their DisplayPort
picture and their sound. Android brings the network up as it does for any adapter; no USB
permission is asked.

| What | Value |
|---|---|
| USB vendor | `0x3318` |
| USB product | One `0x0438`, One Pro `0x0436`; another product of the vendor with a CDC ECM or NCM interface is taken as a One model |
| USB product, not confirmed | One `0x0437`, One Pro `0x0435`, 1S `0x043D` `0x043E`, One Pro+ `0x0443` `0x0444`, R1 `0x1D9C` `0x1D9D` `0x1E74` (as vendor `0x3318` or ASUS, `0x0B05`). They only name a pair that has the network interface: `0x0437` and `0x0435` are also the One's and the One Pro's firmware recovery mode |
| Left out | Aura `0x0439` `0x043A`: not known to speak this protocol |
| Address of the glasses | `169.254.2.1` |
| Control | TCP port 52999 |
| Motion sensor | TCP port 52998: the reports start with the connection, nothing is asked |

Only the sockets to the glasses are bound to their network (`Network.getSocketFactory`). The process
is not, so the app and the phone keep their own network and their internet. XR Buddy finds the
network by its address, its transport and its routes (`XrealNetwork.rank`), and waits up to 15 s
from the plug-in for it. A wired network with no address or route of the glasses (a dock's, for example)
is tried only after that wait.

XR Buddy targets Android 16 (API 36). An app that targets API 37 needs Android's local network
permission for these sockets.

## Messages

Everything on both ports has the same frame, big endian:

| Offset | Size | Field |
|---|---|---|
| 0 | 2 | message id |
| 2 | 4 | length of what follows |
| 6 | n | body |

### Control

The body starts with a transaction number (4 bytes, big endian). In a request its top bit is set; the
reply has the same id and the same number, without that bit. A message that answers no request is
counted by its id and not used.

After the transaction number, the body is in the wire format of protocol buffers:

| | Bytes |
|---|---|
| Request, ask for a value | `18 00` |
| Request, set a number | `1A <length> 08 <varint>` |
| Reply | `22 <length>`, then the fields below |
| Reply field `08` | status, varint; absent or 0 = done |
| Reply field `10` | a number, varint; absent = 0 |
| Reply field `12` | text: length, UTF-8 |

| Id | What | Value |
|---|---|---|
| `0x271D` | read the firmware's version | text |
| `0x272D` | read the version of the display chip's firmware | text |
| `0x271F` | read the factory configuration | text, JSON of some hundred kB |
| `0x271C` | set the brightness | 0 to 9 |
| `0x2727` | set the lens tint | 0 clear, 1 medium, 2 dark |
| `0x2822` | set what the video input is | 0 one picture, 1 side-by-side 3D |
| `0x28A6` | read the picture stabilizer | 0 off, 1 on |
| `0x28A7` | set the picture stabilizer | 0 off, 1 on |

XR Buddy sends one request at a time. Its brightness has 9 steps and its tint 9, as on the VITURE
Beast: they are mapped to the 10 and 3 levels of these glasses (`XrealProtocol.brightness`,
`dimmer`; only step 0 is clear).

Known in the public descriptions and not used: the scene mode (`0x2829`), the wear sensor
(`0x2718`, `0x2719`), the display's resolution (`0x275E`, `0x275F`, described there as not
reliable) and the button events (`0x272E`).

### Motion sensor

About 1000 motion reports a second, with magnetometer reports among them. The id is `0x2836`
(`0x2736` on an older firmware), the length 128. The body is little endian:

| Offset | Size | Field |
|---|---|---|
| 0x08 | 8 | time in ns, on the glasses' clock |
| 0x18 | 4 | type: `0x0B` gyroscope and accelerometer, `0x04` magnetometer |
| 0x1C | 3 × f32 | gyroscope, rad/s |
| 0x28 | 3 × f32 | accelerometer, m/s² |
| 0x34 | 3 × f32 | magnetometer |
| 0x40 | f32 | temperature, °C |
| 0x45 | 3 | number of the report |

XR Buddy makes one sample of two reports (their mean, 500 Hz): no part of a turn is lost. A report with a
value beyond the sensor's range (35 rad/s, 160 m/s²) or that is not a number is left out and counted.

## The factory configuration

XR Buddy reads these fields and ignores the rest. A field that is missing or makes no sense is left
out, and the device report says which.

| Field | Used for |
|---|---|
| `FSN` | the serial number. Only its SHA-256 is kept, to store the calibration of this pair. It is not logged and not in the device report |
| `glasses_version` | the device report |
| `IMU.device_1.gyro_bias_temp_data` | the gyroscope's bias by temperature |
| `IMU.device_1.accel_bias` | the accelerometer's bias |
| `display.target_q_left_display`, `target_q_right_display` | how the sensor leans against the picture: quaternion x, y, z, w, from the picture's frame to the sensor's |
| `display.k_left_display`, `k_right_display`, `resolution` | the field of view |

The picture's frame is x right, y down, z forward. The sensor leans about 35.6° about x against it.
XR Buddy takes the bias off, turns the sample by the pair's own lean (35.6° when it is not given) and
then maps the picture's axes to the app's: `1,-2,-3`. An owner can store other axes for a pair with
"Check head tracking" ([SUPPORTED-DEVICES.md](SUPPORTED-DEVICES.md)).

## What XR Buddy does with it

- **Connection.** It opens when a control or the motion sensor needs it, and closes after 15 s
  without use. When it does not open or ends by itself, XR Buddy tries again up to 3 times, after 1, 2
  and 3 s. A connection that lasted 30 s starts this count anew. When a
  request has no answer, XR Buddy asks for the firmware's version: with no answer to that either, it
  closes the connection and opens a new one.
- **2D and 3D.** After `0x2822`, the phone's display must show the other picture within 10 s. If it
  does not, the glasses are set back to one picture and the session leaves the 3D mode, with the
  reason. The check goes on when the glasses leave USB and are back within 10 s, and the way back to one
  picture is sent again until the glasses answer. Ultrawide is chosen with the glasses' buttons.
- **The glasses' own tracking.** Follow and Anchor can't be read or set. With Anchor, XR Space's
  windows would move twice, so Settings › XR Space and a notice ask for Follow. The picture
  stabilizer is turned off while the motion sensor is read, and turned on again after it when it
  was on; this is kept on record, so a crash does not lose it.
- **Privacy.** The configuration is never logged. Of the texts the glasses give, only the two
  firmware versions are in the log and the device report.

## What is known and what is not

Checked:
- The motion reports of a public recording from a One Pro (27,946 reports) go through XR Buddy's own
  code with none lost or odd. The accelerometer reads 0.987 g, gravity is 11° from up, and
  the gyroscope and the accelerometer agree on the axes. So the units and the axes fit that
  recording.
- Unit tests cover the messages, the configuration, the stream and the control connection.
  `tools/xreal-sim`, a program that stands in for the glasses, is there to try the whole app. Both
  follow this document, so they can't show that the document is right.

Only a pair can tell:
- whether each phone brings the glasses' network up, and keeps its own internet;
- whether every firmware, and the 1S, speaks this protocol;
- whether the phone's display follows the 2D/3D switch;
- which way the windows move, and how fast, on a head;
- how the screen size of Follow changes the field of view: the configuration gives the one of the whole panel.

The device report has a section for each of these
([TESTING-OTHER-DEVICES.md](TESTING-OTHER-DEVICES.md)).
