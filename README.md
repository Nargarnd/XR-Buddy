<p align="center">
  <img src="https://img.shields.io/badge/Android-15%2B-2f6fb3" alt="Android 15+">
  <img src="https://img.shields.io/badge/glasses-VITURE%20%C2%B7%20USB--C%20display-6f52b5" alt="Glasses: VITURE and USB-C display glasses">
  <img src="https://img.shields.io/badge/needs-Shizuku-b0712b" alt="Needs Shizuku">
  <img src="https://img.shields.io/github/license/Nargarnd/XR-Buddy" alt="License">
</p>

## Highlights

<p align="center">
  <img src="docs/images/banner.jpg" alt="XR Buddy: Glasses Home on the glasses and the trackpad on the phone"><br>
  <b>Run any Android app on your glasses, use your phone as a trackpad and lock the phone screen when you no longer need it.</b>
</p>
<p align="center">
  <img src="docs/images/sbs_player.jpg" alt="XR Buddy: a film on the glasses and its remote on the phone"><br>
  <b>Media player with multi-language and subtitle support. Turn your 2D film into SBS 3D!</b>
</p>
<p align="center">
  <img src="docs/images/xr-space.jpg" alt="XR Buddy: XR Space on the glasses and the trackpad on the phone"><br>
  <b>Don't limit yourself to using one app at a time. Unleash maximum productivity by creating a virtual space with multiple apps running at the same time.</b><br>
  XR Space supports VITURE models other than Luma Ultra and has experimental XREAL One series support, including the <a href="docs/XREAL-1S.md">1S</a>. Only the Beast has passed the full hardware checks.
</p>

## Even More Features

<table>
  <tr>
    <td width="50%" align="center">
      <img src="docs/images/glasses_game3d.jpg" alt="Monster Hunter Outlanders in 3D Game mode, side by side"><br>
      <b>AI 3D for anything</b><br>
      A depth model on the phone turns games, apps, videos, etc. into stereo 3D.
    </td>
    <td width="50%" align="center">
      <img src="docs/images/glasses_moonlight.jpg" alt="Moonlight library on the glasses"><br>
      <b>PC streaming built in</b><br>
      A Moonlight client made for the glasses, with the phone as trackpad and an in-stream menu.
    </td>
  </tr>
  <tr>
    <td width="50%" align="center">
      <img src="docs/images/phone_control.png" width="240" alt="Glasses controls: adjust the glasses' settings"><br>
      <b>Glasses Controls</b><br>
      Adjust the glasses' settings and save them as presets.
    </td>
    <td width="50%" align="center">
      <img src="docs/images/phone_setup.png" width="240" alt="Setup & permissions with the app tour"><br>
      <b>Simplified setup</b><br>
      Included app tours for first-time users.
    </td>
  </tr>
</table>

## Two depth models, one for watching and one for playing

The 3D comes from Depth Anything 3 Small, run on the phone. Two sizes ship with the app, and the mode you
pick decides which one runs:

| | 3D (watch) | 3D Game (play) |
|---|---|---|
| Model input | 308 × 546 | 224 × 392 |
| Best for | Videos, photos, browsing, the desktop | Games and fast camera moves |
| Trade-off | More depth detail: edges, hair, small objects | Lighter model; less detail, quicker to follow the action |
| Extras | Depth edges refined on the picture | HUD pinning keeps the game's menus and health bars flat; motion compensation keeps depth on moving objects |

On phones that can only run the model slowly on the CPU, both modes are greyed out with the reason.

The two models share most of their weights, so the game model is built on the phone the first time
3D Game starts and kept in the app's storage (~99 MB); the download is ~98 MB
smaller for it.

## And much more…

- **Starts by itself**: plug the glasses in and the session starts, with the trackpad open on the
  phone. Optionally an app of your choice opens on the glasses too.
- **Leaves no trace**: unplug, and display settings, density and glasses mode go back to how they were.
- **Trackpad**: tap, drag, two-finger scroll, two-finger tap for Back, three-finger tap for Home, and a keyboard.
- **Sideways too**: on a phone held sideways or a handheld console, the trackpad and the remotes put
  their buttons at the sides, so the trackpad keeps most of the screen.
- **Mouse and keyboard**: a Bluetooth or USB mouse and keyboard work on the glasses during a session,
  also in XR Space and in a Moonlight stream. Ctrl+Alt+Esc gives them back to the phone.
- **Lock mode**: the phone panel turns off while the glasses keep working. Hold Volume Down to
  unlock, and hold Volume Up to answer a call without looking at the phone.
- **Five ways to show**: Standard 1920×1200 at 120 Hz, Wide 3840×1200, 3D, 3D Game and HUD, switched
  from the trackpad or the main screen, even in the middle of a stream.
- **Play a video**: side-by-side and top-and-bottom 3D films, or any 2D film made 3D. While a film
  plays the phone is its remote: timeline, ±10 s, the AI 3D strength, the glasses' volume, audio
  tracks, and subtitles (the film's own, or an .srt, .vtt or .ass file), drawn in both eyes.
  Formats that phones don't decode, such as H.264 10-bit ("Hi10P"), MPEG-2, DTS and TrueHD, play
  with FFmpeg.
- **Camera peek**: see the room through the glasses' camera without taking them off, in a corner
  window over the desktop or across the whole view.
- **Head tracking**: Anchor, Follow or Off, and recenter from the phone or the notification.
- **Portrait apps** letterboxed instead of stretched.
- **A tour of each screen**: the first time a screen opens, short popups point at its controls.
  Settings › App tour skips them or shows them again.
- **TalkBack**: the controls have labels and say their state, and the trackpad takes plain touches
  while TalkBack is on (with "Volume keys while locked" turned on in Setup & permissions).
- **English and Spanish**: the app follows the phone's language. Settings › Language gives XR Buddy its own.
- **Other glasses and phones**: anything the hardware can't do is greyed out with the reason, and a
  device report helps add support.

## Get started

1. Install the APK from [Releases](https://github.com/Nargarnd/XR-Buddy/releases), or
   [build it yourself](docs/BUILDING.md).
   If Google Play Protect blocks the install, see
   [Troubleshooting](docs/TROUBLESHOOTING.md#other-common-problems).
2. Open XR Buddy. A guided setup walks you through installing and starting
   [Shizuku](https://github.com/RikkaApps/Shizuku/releases), then grants every permission in one tap.
3. Plug the glasses in. The session starts by itself.

What works on which phone and glasses: [Supported devices](docs/SUPPORTED-DEVICES.md). VITURE glasses
other than the Beast, or something not working: [Troubleshooting](docs/TROUBLESHOOTING.md).

<details>
<summary><b>Permissions the app asks for, and why</b></summary>

| Permission | Used for |
|---|---|
| Shizuku | Everything privileged: launching apps on the glasses, input injection, display config, panel power |
| Draw over other apps | Cursor on the glasses, touch blocker while locked, incoming-call card, running-apps overlay |
| Accessibility (keys and mouse; it reads no screen content) | Volume keys while the panel is off: hold Volume Down to unlock, hold Volume Up to answer. During a session it also sends an external mouse and keyboard to the glasses, and with TalkBack on it lets the trackpad take plain touches. Android drops this service after an app update or a force-stop (swiping the app away on HyperOS); XR Buddy re-enables it through Shizuku when a session starts. If "Vol −" only changes the volume while locked, the filter is down: three fingers on the screen for 4 s unlocks |
| Phone / Answer calls | Detect ringing, answer or reject from the glasses |
| Notifications | The session notification with Lock / Recenter / Stop actions |
| Wake lock | Keeps the phone, and so the glasses display, awake while SBS video plays |

</details>

For developers: [Building and how it works](docs/BUILDING.md) · [Design notes](docs/DESIGN.md) ·
[Testing on other devices](docs/TESTING-OTHER-DEVICES.md) · [Roadmap](https://github.com/Nargarnd/XR-Buddy/issues?q=is%3Aissue%20state%3Aopen%20sort%3Acreated-asc)

## FAQ

<details open>
<summary><b>Why should I use this instead of X?</b></summary>

Use it if it fits you. I originally built the app only for myself and didn't intend to open-source
it. I decided to after watching several similar solutions start popping up everywhere, all asking
for a subscription or a payment.
</details>

<details>
<summary><b>Was AI used in the project?</b></summary>

Yes. I'm a professional software engineer and I work with AI pretty much every day. The app isn't
vibe coded: AI helped, but I directed the implementation.
</details>

<details>
<summary><b>Does it work with phone X and glasses Y?</b></summary>

You tell me! I've tried to make it device-agnostic: it talks to VITURE glasses with its own
implementation of their USB protocol, has an experimental [XREAL One series controller](docs/XREAL-PROTOCOL.md), and uses other USB-C glasses as plain displays. But my
testing only goes as far as the devices I own. If something is off, the device report in
Diagnostics helps me add support.
</details>

<details open>
<summary><b>Why is Shizuku required?</b></summary>

Android lets only the system or the shell user send touches to other apps, change display settings
and run apps on a display that it creates. Shizuku gives XR Buddy the shell user. Without it,
XR Buddy can't drive apps on the glasses.
</details>

<details>
<summary><b>Will you keep supporting the project?</b></summary>

I'll try, but as a hobby. I already write software for a living and I don't want this to be my
whole life. If you're not happy with the pace of updates, you're welcome to make your own fork
(with blackjack… and hookers!).
</details>

<details>
<summary><b>I really like the app, can I give you a tip or something?</b></summary>

Oh, thanks! That's really kind of you. Check the [last section](#support) to see how you can support me.
</details>

## Licence

XR Buddy is released under the [GPL-3.0](LICENSE). Its Moonlight module is built from
[Artemis](https://github.com/ClassicOldSong/moonlight-android), also GPL-3.0. VITURE glasses are driven by XR Buddy's own implementation of their USB protocol;
XR Buddy implements the XREAL One series protocol using public descriptions from
[one-xr](https://github.com/Skarian/one-xr) and [xr-tools](https://github.com/0xcaff/xr-tools) (both MIT).
The read-only 1S decoder adapts code from [one-xr](app/src/main/assets/licenses/one-xr.txt).
VITURE's SDK (`libglasses.so`) is optional, belongs to VITURE and is not redistributed; camera peek
uses XR Buddy's own UVC capture. The head tracker's attitude filter is the algorithm of
[Fusion](https://github.com/xioTechnologies/Fusion) by x-io Technologies (MIT), written again in
Kotlin; its licence is in `FusionAhrs.kt`. The SBS player decodes with
[NextLib](https://github.com/anilbeesetti/nextlib) (GPL-3.0), which contains
[FFmpeg](https://ffmpeg.org) built as LGPL-3.0+, and libass, FreeType, HarfBuzz, FriBidi,
fontconfig, expat and libunibreak; their source is at those links, and their licences are in the
APK under `assets/native-dependencies/`.

The film in the SBS player picture is [Tears of Steel](https://mango.blender.org) © Blender
Foundation, licensed [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/).

## Support

XR Buddy is free and always will be. If it made your glasses more useful and you'd like to say
thanks, you can buy me a coffee:

<a href="https://www.buymeacoffee.com/Nargarnd"><img src="https://cdn.buymeacoffee.com/buttons/v2/default-yellow.png" alt="Buy me a coffee" height="50"></a>
