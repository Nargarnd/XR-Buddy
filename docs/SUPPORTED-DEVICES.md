# Supported devices

XR Buddy is built and verified on a **VITURE Beast** and a **POCO F8 Ultra** (Android 16 with HyperOS 3, and Android 17 with HyperOS 4).
It is meant to work with other Android phones and other USB-C display glasses; what can't work on a
given pair is greyed out in the app with the reason. Everything outside the reference devices is
**untested** until someone reports back (Settings › Diagnostics & logs › Copy device report). How changes for other
hardware are checked: [TESTING-OTHER-DEVICES.md](TESTING-OTHER-DEVICES.md).

## Phones

On **Android 17** an external display can host apps only on phones that support desktop mode;
elsewhere (HyperOS 4 on the POCO F8 Ultra) it mirrors the phone. XR Buddy then runs every session
on a virtual display of the glasses' size and shows it on the glasses through an overlay window.
This is automatic; the diag `workdisplay:on|off|auto` forces it either way.

Needs Android 15 or later (arm64), USB-C video output (DisplayPort alt mode), and Shizuku.

| | Reference (Xiaomi / HyperOS) | Other phones |
|---|---|---|
| Session, Glasses Home, trackpad, Moonlight, HUD | Verified | Expected |
| Running apps on the glasses | Verified | Expected; every home-screen app is left out of the list |
| Xiaomi Recents on the glasses (experiment) | Verified | Greyed (Xiaomi only) |
| Lock mode (phone panel off) | Verified | Not guaranteed: falls back to a black overlay if the panel can't be powered off |
| AI 3D (depth model) | GPU, 34–35 ms per map in 3D | Measured on first use; greyed when only the CPU can run it (over 100 ms) |
| AI 3D on the NPU (Qualcomm runtime supplied by the user) | Verified: 25–27 ms per map in 3D and 15–17 ms in 3D Game (SM8850, Hexagon v81) | Verified on the Galaxy Tab S8 (SM8450, Hexagon v69): 45–48 ms per map, against 86–88 ms on its GPU, with the model before 0.5.0 (Depth Anything V2 Small). Expected on the other chips in LiteRT's list (Hexagon v69 to v85: Snapdragon 8 Gen 1 to 8 Elite Gen 6, and some 7 and 8s chips); greyed with the reason on other chips |
| 3840-wide output for 3D | Verified | Some phones only mirror their own screen; then 3D can't work |
| XR Space (apps in head-tracked windows) | Verified on Android 17 (overlay host, 120 frames/s) | Verified on the Galaxy Tab S8 (Android 15, activity host). While the space is open the tablet's own screen is held at 120 Hz, so the space draws 120 frames/s and the picture is 23–31 ms behind the head (p50), as on the POCO (#93). Needs glasses whose motion sensor XR Buddy reads. Before the space opens, XR Buddy checks the first second of the sensor (its scale, the direction of gravity, its clock); when one is wrong, the space does not open and Glasses Home says why (#101). Phones that host apps on the glasses display use the activity host; the others use the overlay |

Also tested with the VITURE Beast: **Samsung Galaxy Tab S8** (SM-X700, Snapdragon 8 Gen 1, One UI,
Android 15). Guided setup, session, Glasses Home, trackpad, every display mode, SBS player, camera
peek and lock mode work; the regression smoke test passes. With the model before 0.5.0 (Depth
Anything V2 Small), the depth model took ~94 ms (3D) and ~34 ms (3D Game) on its GPU, and 45–48 ms
(3D) on its NPU; the model of 0.5.0 has not been measured on it. DeX did not take over the glasses
display. Pixel's desktop mode is untried.

Also tested with the VITURE Beast: **Honor Magic V3** (foldable, MagicOS, Android 17). Its external
display can't host apps, so sessions run on the work display. Guided setup (MagicOS paths, the App
launch screen as the autostart step), session, Glasses Home, trackpad, Standard at 120 Hz and SBS work;
the regression smoke test passes. MagicOS shows an "Easy Projection" connection-error tip when the
DisplayPort link needs a second try on plug-in; XR Buddy closes it, as it takes the focus from the
trackpad and has no setting. Lock mode powers off the panel in use (inner or outer); not yet tried
on the device.

**Phones whose USB-C output only mirrors the phone** (untested with XR Buddy; reported on a Galaxy Z
Flip6, Android 16, which has no DeX, #197): Android can open Glasses Home on the phone's own display
instead of the glasses', with no error. XR Buddy sees this at the first session, records it for that
Android build, and runs the sessions on the work display, as on the Honor Magic V3. Settings ›
Advanced › Glasses picture then says so and has "Try the glasses display again". If Glasses Home does
not stay on the work display either, the session stops and says why. Whether the work display shows
on such a phone's glasses is not yet known.

**AYANEO handheld consoles** (untested with XR Buddy): AYANEO's Android turns the console's own
screens off while a display is connected, and goes on reporting them on. The global setting
`off_brightness_when_dp_connected` set to 0 stops this ("Display on both handheld and external
monitor" in AYANEO's Casting Settings); Settings › Display › Keep the console's screen on sets it
through Shizuku and puts the console's value back on Revert (experimental). Seen on a Pocket DS
with the VITURE Beast, from a computer; that console has Android 13, so XR Buddy itself does not
install on it, and the control was not yet tried on a console.

## Glasses

| | VITURE Beast | Other VITURE | XREAL One series (1S tested, see below) | Other USB-C glasses (XREAL Air, RayNeo, Rokid, INMO…) |
|---|---|---|---|---|
| Recognised on plug-in | Yes | Yes | Implemented | By product name (unverified names) or after "Use as XR glasses" |
| Session, Home, trackpad, Moonlight, HUD | Yes | Expected | Expected | Expected |
| Switch Standard / Wide / 3D from the app | Yes | Standard and 3D (untested); Wide greyed | Standard and 3D implemented; Wide: use the glasses' buttons | No: use the glasses' buttons; the app follows |
| SBS video, 3D desktop, 3D Game | Yes | Expected | Expected | When the glasses output 3840-wide side-by-side |
| 120 Hz | Yes | Greyed: set on the glasses | Greyed: set on the glasses | Set on the glasses |
| Head tracking, recenter, size, distance, side mode | Yes | Greyed | 1S USB control offers Anchor, Follow, Follow stabilization, native recenter, five screen sizes and 1–10 m distance. Side View is read-only. | Greyed |
| XR Space (head tracking by the app, over the glasses' motion sensor) | Yes | Implemented, not verified (below); the Luma Ultra: greyed | Implemented | Greyed with the reason |
| Brightness, volume, lens tint | Yes | Brightness and volume; tint on or off, none on the Pro 2 (untested) | Brightness and tint (3 levels) implemented; volume greyed | Greyed (glasses' buttons) |
| Unlock when the glasses come off | Yes | If they have a wear sensor | Greyed | Greyed |
| Black picture while the glasses are not worn (burn-in protection) | Yes | If they have a wear sensor (untested) | Greyed | Greyed |
| Dimming and dark screen in a session (burn-in protection) | Yes | Yes (untested) | Yes (untested) | Yes (untested) |
| Pixel shift in a session | Yes, on phones where XR Buddy draws the picture (Android 17) | The same (untested) | The same (untested) | The same (untested) |
| Camera peek | Yes | No | No | No |

VITURE glasses are driven by XR Buddy's own protocol ([VITURE-PROTOCOL.md](VITURE-PROTOCOL.md)): the
Beast is verified, and the Pro 2, One, Lite, Pro, Luma, Luma Pro and Luma Cyber are implemented but
untested. The Luma Ultra needs a build that includes VITURE's SDK; release builds treat it as
display-only glasses (how to build with the SDK, and the per-model table:
[TROUBLESHOOTING.md](TROUBLESHOOTING.md)).

### Head tracking by the app, per VITURE model

XR Space tracks the head with the glasses' motion sensor. Each model's sensor stream follows
VITURE's library ([VITURE-PROTOCOL.md](VITURE-PROTOCOL.md)); only the Beast's is checked on real
glasses.

| Model | Head tracking by the app | Field of view used |
|---|---|---|
| Beast | Verified | 50° (measured; VITURE says 58°) |
| Pro 2 | Implemented, not verified | 50° (VITURE's figure) |
| One, Lite | Implemented, not verified | 43° (VITURE's figure) |
| Pro | Implemented, not verified | 46° (VITURE's figure) |
| Luma | Implemented, not verified | 50° (VITURE's figure) |
| Luma Pro, Luma Cyber | Implemented, not verified | 52° (VITURE's figure) |
| Luma Ultra | No: it needs VITURE's Carina library, which XR Buddy can not include | — |

On a model that is not verified, XR Space opens, and Glasses Home and Settings › XR Space say that
its head tracking is not verified. What can be wrong there: no samples arrive, the windows turn
the wrong way or about the wrong axis (the sensor's axes), or they move too fast or too slowly (the
sensor's units). To report how your model does, with any build of the app:
1. On the phone, open Settings › Diagnostics & logs and tap "Check head tracking". It takes about
   a minute: the glasses lie still on a table for 10 s, then you put them on and make three head
   moves, one at a time, as the screen asks (turn left, look up, tilt to the left shoulder).
   When the moves show other axes than the model's, the result offers "Use these axes for these
   glasses". Tap it, then run the check again: the three moves now pass.
2. Go back and tap "Copy device report". The report has the check's result and what the glasses'
   motion sensor sent.
3. Open a [device report](https://github.com/Nargarnd/XR-Buddy/issues/new?template=device-report.yml)
   and paste it. If you tried XR Space, say what the windows did when you moved your head.

A model is marked verified when a report confirms it
([#1](https://github.com/Nargarnd/XR-Buddy/issues/1) collects the reports).

### XREAL One series

XR Buddy controls the One and the One Pro, and other XREAL glasses with a USB network such as the 1S, without XREAL's
SDK ([XREAL-PROTOCOL.md](XREAL-PROTOCOL.md)). See the [1S test notes](XREAL-1S.md)
for results from the OnePlus 13. Other models still need hardware checks.
XR Buddy treats the Air series as a display only.

| Model | Recognised by | Field of view used |
|---|---|---|
| One | USB product `0x0438` | the pair's own figure; 50° (XREAL's) when it is not read |
| One Pro | USB product `0x0436` | the pair's own figure; 57° (XREAL's) when it is not read |
| [1S](XREAL-1S.md) | XREAL CDC network and product 0x043E (observed), 0x043D (provisional) or a matching 1S USB name on an unlisted product | factory value, otherwise 52° (provisional) |
| One Pro+, R1 | listed USB IDs plus a CDC network interface | the pair's own figure |

When the phone only reports a 1S display name, the app can read motion without sending control
commands. To try this with a detected 1S, close XR Space and any sensor check, then use Settings ›
Diagnostics & logs. A display name alone never enables the full controller.

- The glasses talk to the phone over a network on the USB cable, so the phone must bring that network up.
  When it does not, the controls are greyed with that reason and the glasses stay a display. The phone keeps its own
  internet. A VPN can block the connection.
- **Before XR Space, choose Follow** with the largest screen and stabilization off.
  Anchor would move the picture twice. With a 1S on the USB control link, the glasses
  panel can switch Anchor and Follow, and toggle stabilization in Follow. On other
  models or the read-only path, use the glasses' own menu.
- The 1S panel shows the current diagonal in inches when available. Five size choices
  adapt to the reported diagonal at each whole metre from 1 to 10. A size between
  presets leaves all five choices unselected. In Anchor or Follow, stop host tracking
  to adjust size or distance or recenter the glasses. Use the glasses for 120 Hz and ultrawide.

To report how your pair does:
1. Plug the glasses in, start a session, and try the brightness, the lens tint and 3D in the app's glasses panel.
2. Run "Check head tracking" as described above, then open XR Space.
3. Settings › Diagnostics & logs › "Copy device report", with the glasses still plugged in, and paste it in a
   [device report](https://github.com/Nargarnd/XR-Buddy/issues/new?template=device-report.yml). Say what
   worked, what the windows did when you moved your head, and whether the phone kept its internet.

A display that is not recognised is never taken over: the phone asks whether it is XR glasses.
A 3840-wide output is taken as side-by-side 3D unless the glasses are known to mean ultrawide.
