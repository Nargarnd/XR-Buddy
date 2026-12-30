# Design notes

What XR Buddy is built on, the rules it follows, and the platform facts (HyperOS 3 / Android 16 on a
POCO F8 Ultra, VITURE Beast firmware 20.0.01.026) that shaped them. Verified on the device unless
marked otherwise. SDK details live in [SDK-NOTES.md](SDK-NOTES.md) and the firmware probe results
in [SDK-VERIFICATION.md](SDK-VERIFICATION.md).

## Mechanisms

Everything the app does reduces to six mechanisms. Five need the shell uid (Shizuku); two use the
glasses' USB link, through XR Buddy's own protocol or, in builds that have it, VITURE's SDK.

| Need | Mechanism | Privilege |
|---|---|---|
| Any app on the glasses | The glasses are a second logical display that hosts tasks: `am start --display N` (shell) or `ActivityOptions.setLaunchDisplayId` (our own activities) | shell for other apps |
| Correct layout on the glasses | `wm density -d N`, `wm set-ignore-orientation-request -d N` | shell |
| Phone as trackpad | Gestures become mouse `MotionEvent`s injected with `displayId = N` through `InputManagerGlobal.injectInputEvent` | shell (`INJECT_EVENTS`) |
| Phone dark, glasses on | `SurfaceControl.setDisplayPowerMode(internalPanel, OFF)`; the keyguard is never engaged | shell |
| Head tracking, size, tint, canvas | Beast native-mode features over USB (own protocol, or libglasses) | USB permission only |
| Floating app windows in a head-tracked space | One shell-owned VirtualDisplay per app, composed by our GL renderer, posed by host IMU | shell + USB |

Consequence: the glasses must be an **extended** display, never a mirror. With a mirror the trackpad
would appear on the glasses and injected events would land on our own window.

## Modules

```
app          Phone UI (Compose), SessionManager state machine, Glasses Home launcher on the glasses,
             trackpad, lock mode, calls, SBS player, foreground service, diagnostics
shell        Shizuku UserService (uid 2000): exec, input injection per display, panel power. AIDL kept small.
glasses-sdk  JNI over libglasses 2.4.0: lifecycle, native-mode controls, state callbacks, raw IMU, log hook
```

Session state machine: `Idle → Starting → Active → Restoring → Idle`, plus `Error`. Starting waits
for Shizuku, configures the display (journaled), puts the Beast in standard mode, launches Glasses
Home, raises the foreground service, builds the pointer and cursor overlay.

## Rules

- **Everything privileged goes through the one Shizuku service.** The app never calls hidden APIs.
- **Every change is journaled and reversible.** The glasses display's density and orientation are
  written to a persisted journal before they change, and restored on stop, on unplug, on the next
  start after a crash, or when a stale journal is found with Shizuku available. A restart on the same
  glasses (a mode switch) keeps them and the journal. The virtual work display needs no
  journal: it goes away with the session.
- **Lock mode is fail-safe.** The panel is powered off through SurfaceControl, never the keyguard
  (the keyguard flickers the glasses). Unlock on: hold Volume Down, three fingers for 4 s, glasses
  unplugged, battery ≤ 10 %, glasses taken off (wear sensor), trackpad leaving the foreground, and
  the Shizuku service dying.
- **Glasses Home stays resident on the glasses display.** Without a task there HyperOS mirrors the
  phone (or shows black with the desktop-mode setting). It relaunches itself if closed.
- **One libglasses handle, one connection.** The USB permission broadcast can fire twice for one
  grant; a second `create()` breaks the first session.
- **The USB control link is held while a session is active** (default; Settings › Advanced). State
  callbacks (buttons, wear sensor) only arrive while it is open. Audio was verified unaffected.
- **Pointer model.** Trackpad deltas → absolute position in glasses coordinates → injected mouse
  events; the system cursor never moves for injected events, so a small overlay draws our own.
  The overlay window covers the display; while the cursor idles away it goes transparent, so the
  display composes no layer for it.

## HyperOS and Android facts that matter

- `am start --display 2` hosts third-party tasks on the glasses with stock settings.
- HyperOS forces 480 dpi on the glasses; the app sets 240 for a 1280×800 dp layout.
- The keyguard presentation fights the HyperOS mirror on the glasses: lock mode never locks the phone.
- A display mode change on the glasses is a DisplayPort hot-plug: tasks on display 2 migrate to the
  phone, so apps are placed with a fresh task or after a force-stop.
- After a hot-plug HyperOS re-adds the external display **disabled**, pending a mirroring
  confirmation (`enable_waiting_confirmation_before_mirroring`). A disabled display is invisible to
  apps. The foreground service stays up while the glasses are on USB so the process is never cached
  (Android 16 defers display events to cached processes), and the shell runs
  `cmd display enable-display <id>` if the display does not come back by itself. Only Xiaomi phones
  run it (`PhoneProfile.reenablesDisplay`): other phones have their own rules for external
  displays, and the command must not fight them. Each such run is
  recorded with what `dumpsys display` said about the display just before (listed but disabled, not
  listed, listed and enabled): the diag check `recovery` and the device report show the tally.
- When the phone sleeps, Android turns the external display off too. Lock mode exists for that.
- The glasses' panels are OLED: a still picture can burn in (Settings › Display › Screen protection;
  `ScreenProtection`, rules in `RestRules`). An overlay window covers the glasses display: black 30 s after
  the wear sensor says that the glasses came off, also over the mirrored phone when no session runs; and in
  a session with no input and a still picture, dimmed after 2 min and a dark screen with a small moving clock
  after 5 min. The session goes on under it. A wear value counts only while the USB link is open: an old one
  never makes the picture black, and the link stays open without a session for it (with both builds
  installed, in the release only).
- Whether the picture is still: a 96x60 copy (`PixelCopy`) of the view that draws it, every 5 s while there is
  no input; a change of 1.5 % of it is movement. Where apps draw on the glasses' display themselves there is
  no such view, and sound counts instead. Head movement counts in XR Space only, as it moves the picture:
  reading the motion sensor elsewhere would turn the glasses' own head tracking off.
- Pixel shift: the work display's window moves by one pixel every 2 min, within ±4; only up and down in 3D,
  where a sideways move would put a strip of one eye's picture into the other's. Not in XR Space, whose
  windows move with the head, nor where apps draw on the glasses' display themselves.
- `KEYCODE_APP_SWITCH` always opens Recents on the phone; the running-apps overlay is our own.
- The IME does not appear on the glasses by default; text is typed on the phone and injected.
- Freeform windows on the glasses are rendered scaled down like HyperOS mini windows, and the
  desktop-mode setting breaks the trackpad, so the app does not use them. Multiple windows come
  from XR Space instead: each app gets a virtual display of its own, and the app composes them.
- Android removes an app's accessibility service from the enabled list on force-stop (HyperOS
  force-stops apps swiped from recents) and flags it crashed when the process dies. The volume-key
  filter is repaired through the shell when a session starts and before every lock.
- The Beast firmware applies a display-mode command 2–3 s after acknowledging it; reads must poll.

## Decisions

| Topic | Decision |
|---|---|
| Privilege | Shizuku only, no root |
| Architecture | Extended display with a resident Glasses Home |
| Glasses mode | Native mode, on-glasses 3DoF; 1920×1200 @120 Hz by default, UltraWide / 3D SBS as canvases |
| Unlock trigger | Hold Volume Down (accessibility key filter), three-finger hold as fallback |
| Cursor | Own overlay; UHID mouse remains possible |
| Multi-window | XR Space: a compositor with host IMU (one VD per app), not HyperOS freeform windows |
| Not planned | Browser shortcuts, Remote Stream, notification mirroring |

## Type, colour and controls

The palette, the type scale and the shared controls are in `app/.../ui/theme/XrTheme.kt`; a screen
uses them and defines none of its own.

- **Type scale** (`XrType`): Caption 12 sp (section labels, hints), Small 13 (a row's value, a status
  line), Body 15 (body text and buttons on the phone), BodyLarge 17 (body text on the glasses, a
  phone card's title), TitleSmall 20, Title 24 (a title on the glasses), Headline 28 (a phone
  screen's title, the film's subtitles), Display 34 (the hero card's state). Three sizes serve one
  thing each on the glasses: the PC's name in Moonlight (44), the pairing PIN (56) and Glasses Home's
  clock (88). The weight, letter spacing and colour stay with each use. XR Space's own controls are
  drawn in pixels of the glasses (`SpaceChrome.textPx`), not on this scale.
- **Readouts** (`XrType.Readout`): numbers that change in place are in the fixed-width font, so
  their digits do not shift: a slider's value, a clock, Glasses Home's and Moonlight's readouts, a
  stream's statistics, the pairing PIN. Words use the main font, also short ones ("Tracking",
  "1 of 6", a key's name). Two lines keep the style whole although they hold a word or two:
  Glasses Home's readout ("Anchor · Wide · 3840 × 1200 · 60 Hz") and a stream's statistics, where
  the numbers are the point. The log lines of Diagnostics stay in the fixed-width font: they are a log.
- **Colours** (`Xr`): the palette, plus the dim layer behind a dialog (`Scrim`, and `ScrimLight` over
  a stream), the background gradient's centre (`Glow`), pure black (`Black`: see-through on the
  glasses) and the subtitles' text, shadow and box.
- **Sliders** (`ValueSlider`): for TalkBack one item with the name, the value as the line above
  shows it, and the range; a change from TalkBack goes to the next step.
- **Controls for TalkBack**: a control made with `Modifier.clickable` gives `role = Role.Button`; a
  choice of one among several uses `Modifier.selectable` with `Role.RadioButton`; a dim layer that
  closes a dialog is a button labelled "Close"; a dialog's card keeps taps from reaching the dim
  layer with `Modifier.consumeTaps()`, which is no control and keeps the card's text out of that
  button. A control greyed out by `AvailableWhen` is one disabled item that says why. A row with
  a switch (`ToggleRow`) is one item: the whole row is the switch, and TalkBack reads its label,
  caption and state.
- **The Wide canvas** (`glassesViewWidth`, `ui/theme/GlassesView.kt`): the glasses pan its 3840 px
  with head tracking, so looking ahead shows its centre half. XR Buddy's screens on it (Glasses
  Home, the Moonlight library, the running-apps overlay, the small camera peek) keep the Standard
  width in that centre; the sides stay black, which is see-through. The 3D SBS canvas is as wide but
  is two eyes, so the rule is for the Wide canvas only.
- **The HUD look** (`LocalHudLook`): with the HUD on, Glasses Home and the Moonlight library on the
  HUD's display go through the HUD shader, which draws the picture again as one-colour line art
  from its edges (`SessionManager.hudLook` says when). A filled control there becomes an outline
  with light text (`PrimaryButton`, `LaunchRow`), and a field, a card or a row keeps a frame
  (`hudFrame`). `tools/hud-sim --demo controls` shows both forms through the real shaders.
- **Choices of different lengths** (`ChoiceRow`): each option is as wide as its label and the rest
  of the row is shared out. A label breaks only at a space; when the options still don't fit, they
  wrap onto a second row. An option that can't be picked is greyed, a tap shows why under the row,
  and TalkBack reads the reason as its state. The display modes use it (`DisplayModeSelector`, on
  the trackpad's Mode panel and on the main screen's session card); `Segmented` stays for options
  of equal weight.
- **Page changes**: the main screen's pages change with a 150 ms cross-fade. A one-frame swap after
  the phone's Back button made the POCO F8 Ultra's panel flash between the two pages for about a
  second. The flash is below the composed picture (a screen recording does not show it) and is not
  the refresh rate, the predictive-back path or the hardware overlays; the fade stops it.

## Debugging

- Settings › Diagnostics & logs › Glasses SDK checks on the phone, or the debug-only `DiagReceiver` over adb
  (commands listed in [SDK-VERIFICATION.md](SDK-VERIFICATION.md)); results in the debug build's log (`adb logcat -s XrBuddy`, see [BUILDING.md](BUILDING.md)).
- Beast native-mode protocol ids seen in logs: 0x0140 set native mode, 0x3140 get native mode, 0x0142
  set native display mode, 0x0143 set native DoF, 0x0130 recenter, 0x3122 get brightness, 0x3201 get
  volume, 0x3330 get film.
- Design mockups of the chosen "Calm cockpit" direction are in `docs/design/` (`Main.dc.html`,
  `Cockpit*.dc.html`); palette and shared controls in `app/.../ui/theme/XrTheme.kt`. The phone's
  three session remotes (trackpad, film remote, XR Space remote) are in `SessionRemotes.dc.html`
  (`ui/theme/RemoteScaffold.kt`). On a wide window lower than 600 dp (a phone held sideways, a
  handheld console) they have the layout of `SessionRemotesWide.dc.html`: the four tools in a
  column on the left, Back, the main action and the list in a column on the right, and the status,
  Exit and Lock in a row above the surface.
- XR Space mockups are next to them: `XrSpaceEntry.dc.html` (the entry in Glasses Home),
  `XrSpaceGlasses.dc.html` (the space on the glasses: window ring, handle bar, dock, status line),
  `XrSpaceCalibration.dc.html` and `XrSpaceSettings.dc.html` (phone screens).
