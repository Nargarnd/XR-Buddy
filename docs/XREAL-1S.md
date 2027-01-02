# XREAL 1S on XR Buddy

The 1S uses the [One series USB driver](XREAL-PROTOCOL.md). On the OnePlus 13, a
single 1S (PID `0x043E`) exposes two network interfaces. The driver uses the primary
link for both control and motion. Without a supported USB interface, the glasses
remain a display. No vendor SDK or firmware update is required.

## Check a pair

1. Connect the glasses directly. Use standard 2D, Follow and no stabilization.
   In the glasses panel, confirm that the firmware and brightness appear.
   If the driver detects Anchor, select Follow before starting XR Space.
2. Use **Check head tracking** in Diagnostics. Then open two apps in XR Space,
   turn your head and recenter. Check that both apps keep their positions.
3. If the display reconnects while USB stays present, accept the system prompt.
   Check that the space returns with both apps. A real USB removal or an explicit
   stop must still close the space. End the session after the check.
4. Outside XR Space, try the display controls in both directions. Check the three
   tint levels and the brightness limits (9 in Anchor or stabilized Follow and 13
   in unstabilized Follow on the tested pair). Save a preset at 13, switch to
   Anchor and apply it. Expect 9. Switch back and check that the preset still gives 13.

For connection errors U1–U4, see [network selection](XREAL-PROTOCOL.md#network-selection).
For tests without glasses, use the [1S simulator](TESTING-OTHER-DEVICES.md#6-xreal-one-glasses-without-a-pair).
The simulator cannot verify the phone's USB routes or physical display reconnects.

## Checks on a OnePlus 13

The wearer tested development builds with Android 17 and one XREAL 1S. The phone and
glasses agreed on brightness, three tint levels, Anchor, Follow and its stabilizer.
Changing distance on the glasses updated the phone distance and all five inch choices.
At 9 m, size changes worked in both directions, including the 450-inch stop. In Anchor,
the native Recenter control returned the screen to the front after a head turn.
These checks did not cover all sizes, every firmware version, or the long-press hint.

A local development build also recorded the effect of changing the distance.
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
