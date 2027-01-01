# XREAL 1S on XR Buddy

Both drivers are experimental. XR Space uses the existing renderer, app windows, input,
recentering and calibration. No firmware update is required or attempted.

- **USB control** uses the [One series protocol](XREAL-PROTOCOL.md) from upstream #210 / #246.
  A matching 1S USB identity and CDC network interface are required. PID 0x043E was observed
  on a OnePlus 13. PID 0x043D is provisional. A selected direct USB route and a successful
  version reply are required for commands. Use the glasses panel for brightness, lens tint and
  screen settings. Return to standard 2D before testing head tracking.
- **Read-only tracking** is automatic for an exact 1S display name without a recognised control
  interface. To try it when USB control fails, close XR Space and stop calibration and sensor
  checks. In Settings > Diagnostics & logs select the read-only 1S option. It lasts for this
  display attachment only. The driver never changes glasses settings.
- **Display only** remains available without sensor access. Air, Aura and other incompatible
  displays do not get One controls. Force generic mode to disable both 1S paths.

## Checks on a OnePlus 13

The wearer tested development builds with Android 17 and one XREAL 1S. The phone and
glasses agreed on brightness, three tint levels, Anchor, Follow and its stabilizer.
Changing distance on the glasses updated the phone distance and all five inch choices.
At 9 m, size changes worked in both directions, including the 450-inch stop. In Anchor,
the native Recenter control returned the screen to the front after a head turn.
These checks did not cover all sizes, every firmware version, or the long-press hint.

A later check used a local build with the same 1S controls and additional translations.
The driver read 167 inches at 4 m and again after a change to 7 m. Selecting 100% at
7 m gave 225 inches. The glasses kept that diagonal at 5 m and 4 m. At those distances
the reported scale (140% and 175%) matched none of the five presets. These values came
from device replies. The wearer did not check the highlighted preset in this run.

### Intermittent external display prompt

During normal use at 1920 × 1200 and 90 Hz, Android removed and re-added the physical
1S display three times in about 86 seconds. The gaps were 478 ms, 1,424 ms and 344 ms.
The wearer reported no cable movement or mode change. The USB host recorded no device
removal during those gaps. After the last reconnect, ColorOS showed its connection
dialog before XR Buddy recreated the virtual desktop. The cause is still unknown.
If this recurs, compare the same setup in system mirroring with XR Buddy stopped.

## First run

1. Use an Android 15+ arm64 phone with DisplayPort output. Complete XR Buddy setup with Shizuku.
   Close other XR launchers first. Start with standard 2D output (1920 × 1200 on the target phone).
2. Select Follow and disable stabilization in the glasses menu or the 1S USB controls in
   XR Buddy. Avoid Anchor, SBS and ultrawide.
   With the read-only driver, check these settings on the glasses. Two active trackers will move the windows twice.
3. If Android only shows a generic HDMI display, first accept it as glasses on the home screen.
   With no recognised USB controller, select **Use XREAL 1S tracking for this connection**
   in Settings > Diagnostics & logs. A recognised controller is selected automatically. Run **Check head tracking**. Keep the glasses still as prompted,
   then do the three movements. If different axes are offered, apply them and repeat the check.
   The saved axes apply to this model. Keep the device upright during the XR Space startup check.
4. Open XR Space from Glasses Home. Start two different apps from the dock, place one to the left
   and one to the right. Turn left slowly. Both should move right in the view and keep their order.
   Recenter and check tilt, drift after a minute, phone connectivity, and unplug/reconnect.
   The full driver prefers factory calibration. 52° is a fallback estimate. Check the actual projection before tuning it.
5. On failure, return to Glasses Home and inspect **Copy device report**. The debug build also
   supports the checks below. A missing USB network cannot be solved by selecting a different IMU axis.

## USB connection failures

If the app shows a U code, it has not opened a TCP connection yet. Keep the phone connected
directly to the glasses and use **Connect** in the glasses panel. Check the network lines in
**Copy device report**. Share only those lines with device identifiers removed.

| Code | Observed by the app | Next check |
|---|---|---|
| U1 | No usable wired network exposed by Android | Compare the interface list with the Android networks. Check for a USB hub or a charge-only data path. |
| U2 | A wired link has no link-local IPv4 | Check whether an address arrives after a few seconds, then retry. |
| U3 | A link-local address is present but no direct path qualifies | Check prefix, peer, interface and the most specific route in the report. |
| U4 | Multiple endpoints remain ambiguous | Remove extra Ethernet adapters and retry with only the glasses attached. |

No USB tethering, router change, phone IP assignment or root command is part of this check.

## Diagnostics

Use wireless ADB while the glasses occupy the USB port. The following PowerShell commands assume
one connected phone and XR Buddy Debug running. Exit XR Space before the standalone sensor check
because it takes the same sensor stream.

~~~powershell
$receiver = 'dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.session.DiagReceiver'
function Invoke-XrBuddyCheck([string]$check) {
    adb shell am broadcast -n $receiver -a dev.nargarnd.xrbuddy.DIAG --es check $check
}
Invoke-XrBuddyCheck xreal
Invoke-XrBuddyCheck hostimu:5
Start-Sleep -Seconds 6
Invoke-XrBuddyCheck xreal
Invoke-XrBuddyCheck space:open
Start-Sleep -Seconds 5  # Allow up to 39 s more for a cold control connection.
Invoke-XrBuddyCheck space:state
adb logcat -d -s XrBuddy | Select-String 'XREAL|Host IMU|XR Space:'
Invoke-XrBuddyCheck space:exit
Invoke-XrBuddyCheck stop
~~~

For an accepted generic display without a USB controller, or for an identified 1S on USB, `xreal:try` selects read-only tracking until the
display is unplugged. `xreal:reset` removes this selection. `xreal` and `hostimu:report` read status
without taking the stream. A second stream request is refused while the 1S sensor is in use.
Use `glasses:generic` to force display-only operation or `glasses:auto` to restore selection.
Close the session before switching. A loss of tracking should close the space and keep the session usable.

## Implementation and limits

The full driver reads the factory calibration where available. Its bias records are separate
from the raw sensor path. Calibrate again when switching paths. On a cold plug the app can wait
up to 27 seconds for the control connection, then up to 12 seconds for the first motion
sample before opening XR Space. Both paths refuse entry
if the tracker has no verdict in the next three seconds. If USB disappears while DisplayPort
remains, the pending sensor request expires after three seconds. Display mode recovery gets
its own, longer window.

The read-only decoder adapts [one-xr](https://github.com/Skarian/one-xr/tree/c7b000444cacc23090a71867e46cebc549205dd5)
report framing and field layout. See [the MIT notice](../app/src/main/assets/licenses/one-xr.txt).
It accepts both header variants and uses the device timestamps. It passes at most about 500 samples/s
to XR Buddy's FusionAhrs. The initial mapping is (x, -y, -z) for both vectors. The raw stream has no
verified display vsync. Factory calibration and temperature tables are not read.
A per-socket Android Network binding targets 169.254.2.1 or 169.254.1.1 on TCP 52998 only if
an Ethernet/USB network exposes the corresponding local subnet and a direct Android route.
The OnePlus 13 exposed 169.254.2.10/24 and 169.254.1.10/24 at the same time for PID 0x043E.
For this dual interface layout both drivers use only 169.254.2.1. Additional candidate
networks, duplicate candidates or a missing primary route preclude that selection.
A single link-local /16 can reach either endpoint. A matching /24 is tried first. The first sample has
a shared 1.75 s budget across attempts. A running stream stops after 500 ms without valid samples.
An internal session restart can retain windows only on the same attached standard 2D display.
No default network is changed.
Devices that expose no such Android Network stay usable for display-only apps.

Unit tests cover frame splits, corruption, clock restarts, routing, axes, the startup check and
projection and hit testing of two windows during yaw and recentering. Recorded reports from one-xr test the decoder and fusion,
with simulated phone arrival times. These checks cannot confirm the target phone USB network,
the 1S sensor mount, optical calibration, latency or actual Android app windows.
On a OnePlus 13 running Android 17, Logcat confirmed the 1S display at 1920 × 1200,
90 Hz, USB identity and both direct Ethernet links. The dual-link build read firmware
2.1.0.20261111160643, DSP 15.A.01.103_20260710 and configuration version 7 over
eth0 to 169.254.2.1. The reported diagonal field of view was 48.9°. Brightness
and lens tint writes received positive acknowledgements. The wearer confirmed that both
sliders visibly changed the 1S on the previous build. Its tint slider had nine positions
for three hardware levels. The revised slider exposes clear, medium and dark directly.
Volume remains disabled. The screen controls described below require the 1S control link.
On 2027-01-01 the wearer used the glasses buttons while the revised panel was open.
The OnePlus 13 logged 17 tint readings from 10:42:59.904 to 10:43:27.281, including
the initial clear reading. Four consecutive cycles followed 0, 1, 2, 1, 0. The wearer
confirmed that the three labels matched the lenses. The test ended at clear. No tint
write was logged during the sequence. Optical transmission and latency were not measured.

On the same 1S, the mode build read Follow without stabilization and brightness 6/13
during host tracking. Leaving XR Space restored stabilization and the slider showed 6/9.
Two round trips from Follow to Anchor and back in the phone panel produced matching
firmware replies and mode readbacks. Switching stabilization off and on from the
phone also matched the readbacks and changed the brightness limit to 13 and back to 9.

Using the glasses alone then produced consecutive reads of Anchor, stabilized Follow,
unstabilized Follow and stabilized Follow, with no intervening app writes. The panel
distinguished Anchor from stabilized Follow despite their shared brightness limit.
The wearer confirmed that changes in both directions matched the actual settings.
This check did not measure end-to-end latency.

For the native mode check, stop host tracking and keep the glasses panel open.
Use the glasses to switch between Anchor and Follow and toggle stabilization in Follow.
Check the selected mode, switch and brightness range without touching Refresh. Repeat
from the app and check the glasses' menu, then restore the original settings.
In Logcat, `spatial sync` reports mode, stabilization (only in Follow), host tracking
and confirmation status. A `spatial mode` or `follow stabilizer` write alone is not
proof of the result. Live reads continue during host tracking, with writes disabled.

For the native screen check, stay in Anchor or Follow with XR Space stopped. Change
distance on the glasses from 1 to 10 metres in whole steps. Check the five size
choices on the phone at each distance. At 9 m compare the glasses menu with
`screen sync` (diagonal, menu, factor and selected percentage). The initial
menu showed 232, 261, 275, 290 and 377 inches. With the OnePlus connected the
glasses reported 277, 312, 329, 346 and 450, and the wearer confirmed the last
value. Both tables use the same five factors. The simulator defaults to the first
table, with `--panel-diagonal` for the second. With `--keep-inches` a distance
change can retain the diagonal, leaving no preset selected.

Try the distance slider and size buttons on the phone and check the glasses menu.
If the glasses change distance before a size request reaches them, check that the
app refreshes the choices without sending the old size. Restore the original settings. In Anchor,
turn away from the screen and tap Recenter. Repeat with the glasses button. Check
the picture visually, since a `native recenter` acknowledgement only confirms receipt.
A `screen key` long press should never produce another recenter command.

The wearer reported 10 positions (0..9) in both Anchor and stabilized Follow.
Only Follow with stabilization off provided 14 positions (0..13).
In that setting, 13 presses moved the visible brightness bar from full to empty. The brightness
boost setting was unknown. Keep Home or the glasses sheet open and switch modes,
then press a brightness button on the glasses. Check that the range and current position
follow the device without tapping Read brightness. Both sliders share a foreground
monitor that reads both values after a key notification and at roughly 300 ms intervals
on a healthy link. Pausing the screen stops monitoring. Read brightness remains available
for a manual check. The debug check `xreal:bright1s` reads the count and position.
It also refreshes native placement, screen scale, distance and diagonal on the 1S control link.
Use the passive `xreal` report to inspect the last readbacks and any panel action.
`xreal:bright1s:<0..13>` requests an exact position within the current range.
The prior `xreal:bright:<0..8>` still maps old steps.

On 2027-01-01, Android Studio Logcat on the OnePlus 13 showed the 1S (PID 0x043E,
firmware 2.1.0.20261111160643) returning 14 levels with current level 9. Requests for 13
and 0 read back as 13 and 0. The same device then returned 10 levels with current level 5.
Writes of 9, 5, 2, 0, 6 and 9 matched their readbacks. After the count returned to 14,
writes of 11 and 13 also matched. The wearer identified the modes. Optical luminance was
not measured.
The complete 13 down to 0 sequence was tested against the simulated controller.

With the live sync build on the same phone, Logcat recorded all 19 Anchor readings
from 9 down to 0 and back to 9, including the initial value. Each entry showed
`requested sync` and `confirmed true`. With brightness at 0, the same process
automatically read maximums of 9, 13 and 9. The wearer verified the stabilization
settings. The count alone cannot distinguish Anchor from stabilized Follow.
Button-to-screen latency was not measured.

A separate XR Space run passed the startup check with 502 samples (1.01 g, 12° from up,
clock ratio 1.00). The first two seconds yielded 1,002 samples at 499.9 Hz. The full run
ended with 6,247 samples, zero lost, zero out of order and zero clock restarts. XR Space
resumed one window, then closed normally. The stabilizer changes from 1 to 0 and back to
1 were acknowledged. A second run passed startup with 501 samples, measured 500.0 Hz over
the first two seconds, restored a window and logged successful click delivery.
These runs do not establish absolute tracking direction, long-term
drift or two-window input. The VITURE smoke test is still pending.

### Checking the angle scale

The 1S check at 00:12 on January 1, 2027 received 3,784 stationary samples at 500.0 Hz
and measured 1.007 g. Its three final dominant components were +12° about Y (left),
+10° about X (up) and +7° about Z (left tilt). All three fell below 15°. The old report
contains no peaks, so it cannot establish how far the wearer turned.

At 00:30:41 the same 1S passed all seven checks with unchanged gain and default axes
(1, -2, -3). The check recorded 3,785 stationary samples at 500.1 Hz and 1.009 g.
The stream ended with 27,608 samples, no loss, no reordering and no clock restarts.
The three movement intervals had no clipped or non-increasing timestamps.

| Movement | Preparation peak | Movement peak | Final component | Gravity change |
|---|---:|---:|---:|---:|
| Turn left | 33.6° | 85.1° | Y +80.2° | Unobservable for pure yaw |
| Look up | 1.0° | 32.1° | X +32.1° | 31.3° |
| Tilt left | 1.6° | 39.6° | Z +38.4° | 39.1° |

The preparation phase for the left turn reached +33.6° about Y and ended at −0.6°.
The two phases have separate origins. The observations support keeping the existing
scale on this pair. They cannot establish the first run's motion history, absolute yaw
accuracy or how well two app windows stay in place.

In Settings → Diagnostics and logs → Check head tracking, look ahead during the two-second
countdown, move once when the ring appears and hold until the four seconds end. The report
separates preparation and measurement. Compare peakDeg with netDeg for a return towards centre,
and device/phone/used with clipped and reversedOrEqual for timing. Only net angles enter
the existing check and axis fit. For a nearly single-axis pitch or roll with quiet endpoints,
compare gravityDeltaDeg with the dominant absolute net angle. Gravity cannot measure yaw.
A synthetic 90° input on each axis survives decoding, factory correction and sampling at
1,000, 500 and 250 Hz within 0.02°. It does not calibrate this pair of glasses.

### Two-window check

On January 1, 2027 the OnePlus 13 ran two Android apps in XR Space on separate virtual
displays. Logcat recorded two recenter requests while both windows were active, followed
by further interaction with both. The first app received injected clicks. The second
window was dragged, rotated and resized. Its initial confirmation dialog received a tap.
These observations alone do not establish touch delivery inside the second app.

The app saves window angles independently of the heading reference. In one saved layout
the windows were at +60° and +53.51° elevation. At zero height offset both fall outside a
level view, even after a horizontal recenter. Dragging the picker also moves the app
opened from it. A double tap on the app chip brings that window to the current heading
at zero elevation. This can put it below a reclined wearer's line of sight.

For the measured 48.92° diagonal field of view and 1920 × 1200 mode, the camera has
about 42.18° horizontally and 27.11° vertically. Two default landscape windows need
about 74.77° including the gap. A numerical test with scale 0.5 and centres at ±10.88°
fits both content rectangles into a level view. With synthetic motion, recentering
removes yaw and preserves pitch, roll and window placement. The saved angles alone
cannot measure drift or show what the wearer saw.
