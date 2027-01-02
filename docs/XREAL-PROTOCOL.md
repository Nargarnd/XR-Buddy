# XREAL One series protocol

XR Buddy can change brightness, lens tint and 2D/3D input, and read motion reports.
The USB controller for 1S also exposes native Anchor, Follow and Follow stabilization.
The controller lives in `glasses-sdk`. `XrealProtocol.kt` handles the wire format,
`XrealLink.kt` the control connection, `XrealNetwork.kt` Android networking and `XrealGlasses.kt`
the `XrGlasses` interface.

**Experimental on 1S.** The packet formats follow upstream XR Buddy issue #210 and the public
MIT-licensed projects [one-xr](https://github.com/Skarian/one-xr) (© 2026 Neil Skaria) and
[xr-tools](https://github.com/0xcaff/xr-tools) (© 2025–2026 Martin Charles). See the [1S test notes](XREAL-1S.md).
XR Buddy does not use the XREAL SDK.

## Transport

The glasses expose a USB network adapter alongside DisplayPort and audio. Android configures
the adapter. XR Buddy opens sockets on that network without claiming a USB interface.

| Device | USB identification |
|---|---|
| One and One Pro | Vendor `0x3318`, product `0x0438` and `0x0436` respectively |
| 1S | Vendor `0x3318`, CDC ECM or NCM and product 0x043E (seen on a OnePlus 13) or 0x043D (provisional). Another unlisted product of the same vendor needs both CDC and the complete USB name XREAL 1S or XREAL One S, ignoring case, spaces, underscores and hyphens |
| Other provisional products of `0x3318` | One `0x0437`, One Pro `0x0435`, One Pro+ `0x0443` or `0x0444`. All require CDC ECM or NCM |
| ROG XREAL R1 | Vendor `0x3318` or ASUS `0x0B05`, product `0x1D9C`, `0x1D9D` or `0x1E74`, with CDC ECM or NCM |

On an unlisted XREAL product, CDC and an exact One, One Pro, One Pro+ or ROG XREAL R1
USB product name also identify that model. An unlisted ASUS product does not qualify.

The USB interface class must be 2 and the subclass 6 (ECM) or 13 (NCM) where CDC is required.
The One and One Pro can also use `0x0437` and `0x0435` in recovery. The driver rejects
HID-only variants of these products, any product explicitly labelled recovery or bootloader,
Aura (`0x0439`, `0x043A`) and ambiguous sets of multiple eligible devices. Air models use HID.
A display name alone does not enable control or tracking.

### Network selection

Both TCP sockets use the same Android `Network.getSocketFactory()`. This leaves the phone's
default network unchanged. The control port is 52999. Opening port 52998 starts motion reports.

- A passive callback and a fresh snapshot of Android networks are checked together. If
  there is no eligible endpoint for a physical 1S, the controller requests a non-VPN USB or
  Ethernet network without requiring internet access (CHANGE_NETWORK_STATE). Android decides
  whether to provide it. The request is released on final failure or link teardown. The app
  never binds the process, configures IP addresses or changes the phone's default route.
- `XrealNetwork.peer` requires a wired USB or Ethernet transport with no VPN, a link-local
  IPv4 address with a /16 to /30 prefix and a direct unicast route to a peer in that prefix.
  A default route or a route through a gateway is insufficient.
- The normal address is `169.254.2.1`. For PID `0x043E`, wait for that peer even if the
  auxiliary link gets its address first. If only the auxiliary link is available at the
  deadline, report U3. Other 1S IDs can still use `169.254.1.1` on the `169.254.1.x` link.
- A OnePlus 13 (Android 17) with a single 3318:043E 1S exposed two direct Ethernet
  networks simultaneously. The old uniqueness check failed with U4 before opening TCP.
  For this identity and exactly two distinct networks and interfaces with 169.254.2.10/24
  and 169.254.1.10/24, select 169.254.2.1 for both sockets. Enumeration order and
  interface names do not set priority. Other multiple candidates remain ambiguous.
- The initial wait is up to 15 seconds from
  plug-in, with at least 5 seconds from a later request. The criteria stay the same after the
  wait. Until the deadline the controller rechecks every 1.2 seconds in case a callback
  was missed. A failed connection prints a fresh network summary even on repeated failures.
  U1 means no available wired Android network, U2 no link-local IPv4, U3 no eligible direct
  route, and U4 unresolved ambiguity. These codes precede the TCP handshake.
- A successful nonblank text reply to either firmware query is required before a write or
  motion stream. Without this link the glasses can still show a picture.

The app targets Android 16 (API 36) and declares `INTERNET` and `ACCESS_NETWORK_STATE`.
Check Android's local network permission requirements before raising the target to API 37.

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
| Request, set a float | `1A 05 0D`, then four little-endian IEEE 754 bytes |
| Reply field `15` | finite little-endian float32 |
| Request, native recenter | `1A 00` |

| Id | What | Value |
|---|---|---|
| `0x271D` | read the firmware's version | text |
| `0x272D` | read the version of the display chip's firmware | text |
| `0x271F` | read the factory configuration | text, JSON of some hundred kB |
| `0x271A` | read the number of brightness levels (1S) | count, including the lowest position |
| `0x271B` | read the current brightness (1S) | zero-based position |
| `0x271C` | set the brightness | 0 to 9 on the common path, up to 13 on the test 1S in Follow with stabilization off |
| `0x2726` | read the lens tint (1S) | 0 clear, 1 medium, 2 dark |
| `0x2727` | set the lens tint | 0 clear, 1 medium, 2 dark |
| `0x2822` | set what the video input is | 0 one picture, 1 side-by-side 3D |
| `0x28B5` | read native placement (1S) | 0 Anchor, 1 Follow, 2 Side View |
| `0x282C` | set native placement (1S) | 0 Anchor, 1 Follow |
| `0x28A6` | read the picture stabilizer | 0 off, 1 on |
| `0x28A7` | set the picture stabilizer | 0 off, 1 on |
| `0x289D` / `0x289E` | get / set screen scale | FOV factor (float32). Write 0.80, 0.90, 0.95, 1.00 or 1.30 |
| `0x28A0` / `0x28A1` | get / set virtual screen distance | 1..10 whole metres (float32) |
| `0x28B9` | read virtual screen diagonal | inches, integer or float32 rounded to the nearest inch |
| `0x2827` | recenter the glasses' own screen | empty SET, no GET |

XR Buddy sends one request at a time. Other models and the legacy brightness diagnostic keep
the common range 0..8. On the One series, `XrealProtocol.brightness` maps those steps to
0, 1, 2, 3, 5, 6, 7, 8 and 9. The same mapping preserves existing presets on the 1S.

The 1S sliders use device levels directly. The initial range is 0..9 until the glasses
report a count (2..14) or a level above 9. A cached count can keep the slider stable
during a timeout. Only a fresh count permits a write above 9. While a slider is on a resumed screen, the home card and the sheet
share a single read loop on the control worker. It reads count and position on connection
and schedules another read 300 ms after a successful sample. After misses the interval
backs off to 600, 1200 and then 2400 ms. The last observer leaving or a disconnect cancels
the timer. Read brightness also works as a manual refresh.

A button notification (`0x272E`) can bring the next read forward to about 40 ms after
the event. It carries no brightness level. Reading both values also catches mode changes
without a button notification. Automatic refresh never writes a level. A range change
cancels an old slider gesture. Before a write the driver checks
the count again. It discards an out-of-range slider request. For a saved 1S preset
above the current limit, it applies the maximum that the glasses just reported, or 9 if they
do not report a valid range. It then reads the actual level. For the level
getter, a successful empty reply means zero. Missing readback leaves the displayed value
unconfirmed. A single read timeout does not tear down a working tracking connection.
A new preset carries the exact 1S value separately from its common step.

The [message table](https://github.com/kevindurb/xreal-linux/blob/241b0be3dc74900d0dc52ea06cf6b013c1a49087/docs/xreal-link-messages.md#L325-L327)
identifies the two getters. [One Pro observations](https://github.com/btolfa/xreal-deck/blob/1efb294a500a4e53d16d54d3f0b6fe8fe35d6a10/docs/protocol.md#L67-L77)
describe the current-level reply. Only send GET to the getter IDs. The independent
[display settings](https://tutorials.xreal.com/docs/glasses/one-series/osd/stabilizer/)
can affect the available range. The slider does not change those settings.
The test 1S on firmware 2.1.0.20261111160643 reported counts of 14, 10 and 14 in
sequence. The wearer observed 0..9 in Anchor and in Follow with stabilization on,
and 0..13 only in Follow with stabilization off. Both endpoints of each range read
back correctly. Query the count again after a mode or stabilization change.

The XREAL lens tint slider offers three stops. Clear, medium and dark select the common
preset values 0, 4 and 8, which `XrealProtocol.dimmer` sends as 0, 1 and 2.
Old presets and the tint diagnostic still take 0..8. Only 0 is clear, 1..4 select medium
and 5..8 select dark. A successful write records the corresponding preset value.
The 1S foreground loop also reads the [dimmer getter](https://github.com/btolfa/xreal-deck/blob/1efb294a500a4e53d16d54d3f0b6fe8fe35d6a10/docs/protocol.md#L43-L44)
after the brightness queries. A successful reply with an omitted value means clear.
Invalid or missing replies leave the last value intact and delay further tint reads by
five seconds. A key event can advance the next read, but never selects a level itself.

The 1S panel reads the mode directly on the foreground loop. In Follow it also reads
stabilization. With the panel closed, the driver reads both when the link opens, after a
button notification and after the motion stream stops, because XR Space does not open in
Anchor. While the last mode read is Anchor, it reads again every two seconds. After a read with
no answer it tries three more times.
It never infers placement from brightness. The IDs and values follow
[One Pro traces](https://github.com/btolfa/xreal-deck/blob/1efb294a500a4e53d16d54d3f0b6fe8fe35d6a10/tests/fixtures/one_pro_fw_1.9.1.json#L42-L67).
An empty successful reply encodes zero. Unknown modes and failed queries leave the
affected control unavailable with a retry. The timer retries after 1.5 seconds.
A button notification only speeds up the next read. A panel action first rechecks
the current mode, then sends at most one SET. A stabilizer write requires confirmed
Follow because some firmware switches to Follow on such a write. The driver waits
180 ms before reading back. A missing or mismatched reply is shown as unconfirmed.
Side View is displayed but never sent. Sessions and presets do not set placement.

The 1S uses separate [native screen commands](https://github.com/GarfDev/xreal-one-control-panel/blob/d11d9d0aea96c226393303c4c48a68fd7f7fc837/docs/REVERSE_ENGINEERING.md#L22-L39).
The same 1S showed two sets of inch labels. The wearer's first 50 readings fit
`round(32.2 × metres × factor)` (377 inches at 9 m maximum). On the phone the
wearer confirmed 450 inches at that stop. The five 9 m reports were 277, 312, 329,
346 and 450 inches for factors 0.80, 0.90, 0.95, 1.00 and 1.30. These and samples at
4 and 6 m fit `round(500 / 13 × metres × factor)`. Other rows of that table are
predictions. The condition that changes the menu has not been identified.

Match the unrounded scale and distance against the reported diagonal (`0x28B9`)
within one inch. If neither or both tables fit, keep the last table for this
connection. A new connection defaults to the first table until a match. The active
stop follows the measured inch value at rounding edges. A non-preset scale stays
unselected even if its rounded percentage lands on a stop. Without a diagonal the
panel shows the matching preset label, or a percentage for a custom scale.
Fractional distances from earlier builds round to the nearest metre for display.
Refreshing never writes a correction.

The [1S can preserve the diagonal when distance changes](https://github.com/pablo-collantes/xreal-spatial-desk/blob/2a5f88e1b1e9e030d93ab43194def25903df1bbb/docs/research/SUMMARY.md#L121-L152).
Readbacks can therefore fall outside the five presets. The foreground loop reads
scale, distance and diagonal, retrying failed getters independently. Only Anchor and
Follow allow writes with host tracking stopped. Before setting a size, the driver
reads the distance again and drops the request if the displayed row is stale.
After a write it waits 180 ms and reads the settings again.

Native recenter is a single action, separate from XR Space's software reference pose.
Only an explicit tap can send it. The acknowledgement does not include an angle.
A bottom-button press and release in 64-byte key reports can prompt a long-press hint.
Never send a recenter in response to a notification.

XR Buddy does not use scene mode (`0x2829`), the wear sensor (`0x2718`, `0x2719`) or the
display resolution (`0x275E`, `0x275F`, described as unreliable in the public notes).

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

A usable field of view from the connected pair has priority. Until the configuration is
available, the controller uses the last usable value for this product ID, then a nominal
diagonal field of view of 52° for 1S, 50° for One or 57° for One Pro. The 1S value is a
starting estimate for projection. Check it against the physical display in Follow.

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
- **Tracking.** Choose Follow before XR Space. On the 1S with USB control, use either
  the panel or the glasses. Native placement controls are read-only during host tracking.
  The 1S driver refuses to start the motion stream if it detects Anchor and asks the user
  to select Follow. Only a fresh Follow reading permits a temporary stabilizer change or restoration.
  A switch to Anchor or Side View cancels the pending restore to protect that selection.
  Anchor would move the picture a second time. When the driver reads an enabled picture
  stabilizer, it first saves a restore flag keyed by a hash of this pair's serial number.
  Only then does it request that stabilization be turned off for the stream. It requests
  restoration on stop and can retry on a later connection to that pair. An unknown serial
  number or a failed save leaves stabilization unchanged. In that case turn it off manually.
- **Ownership.** A second motion reader cannot take over a live stream. Selecting a different
  driver cancels pending commands, stops the stream and closes the connection on the worker
  thread. A brief display re-plug keeps the pending 3D check for the same model.
- **Privacy.** The configuration is never logged. Of the texts the glasses give, only the two
  firmware versions are in the log and the device report.

## What is known and what is not

The following checks cover the protocol and a recording.

- Upstream reports that 27,946 motion reports from a public One Pro recording went through
  its parser with none lost or odd. The accelerometer reads 0.987 g, gravity is 11° from up, and
  the gyroscope and the accelerometer agree on the axes. So the units and the axes fit that
  recording.
- Unit tests cover USB identification, peer selection, the messages, the configuration, the
  stream and the control connection.
  `tools/xreal-sim`, a program that stands in for the glasses, is there to try the whole app. Both
  follow this document, so they can't show that the document is right.

For the next hardware check, use the [1S procedure](XREAL-1S.md).

- Verify the direct route and phone internet access during a reconnect.
- Verify the firmware replies, motion stream and restoration of stabilization on that pair.
- Check that the phone's display follows 2D/3D switches and recovers after a re-plug.
- Check the direction and speed of the windows during a turn.
- Compare the field of view in Follow with the value for the entire panel.

The device report has a section for each of these
([TESTING-OTHER-DEVICES.md](TESTING-OTHER-DEVICES.md)).
