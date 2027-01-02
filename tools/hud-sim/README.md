# HUD shader simulator

Runs the HUD shaders of `app/src/main/java/dev/nargarnd/xrbuddy/media/StereoShaders.kt` on a PC, to
see what a shader change does without the glasses. Nothing here is part of the Android build.

```powershell
pip install moderngl numpy pillow        # in a virtual environment outside the repository
python tools\hud-sim\hud_sim.py --demo all -o build\hud-sim --save-input
python tools\hud-sim\hud_sim.py page.png -o build\hud-sim\out.png --fill 0.06 --glow 0.4 --stroke 0.25
```

It needs a GPU with OpenGL 3.3; the output folder above is git-ignored.

The GLSL is read from the Kotlin file itself, so there is no second copy to keep in step. To compare
a change with what `main` does, render both: `--shaders` takes any copy of `StereoShaders.kt`
(for instance `git show main:app/src/main/java/dev/nargarnd/xrbuddy/media/StereoShaders.kt > old.kt`),
or of `StereoView.kt` from a commit where the shaders were still in it.

Built-in pages (`--demo`), all synthetic:

- `page`: a white web page with a headline, body text, a picture, a card and a dark toolbar.
- `digits`: very large digits, light on dark and dark on light.
- `junctions`: 300 px digits, bold and regular. The regular ones have strokes about 23 px wide,
  which the thick-stroke fill covers: look at them with `--stroke 1` for holes and streaks in it.
- `home`: Glasses Home, roughly: the clock, the Moonlight button, running rows, the icon grid.
- `cards`: light cards from 180 x 60 to 560 x 480 px on a dark and on a light grey page.
- `buttons`: filled buttons and chips from 48 to 96 px tall with a label, in the combinations
  that matter: dark text on a light button and light text on a dark or coloured one, each on a
  dark and on a white page.
- `controls`: XR Buddy's own controls on the glasses (#149), each in its normal form and in the
  form it takes in HUD mode: the Moonlight stream row and a primary button (filled, then an
  outline), the search field and a running app's row (filled, then with a frame).
- `letters`: the letters and signs that Spanish adds (á é í ó ú ñ ü ¿ ¡) beside the plain ones, from
  21 to 36 px, light on dark and dark on light (#225).

For your own input use a picture of a screen at the panel's size (1920 x 1200). Keep real
screenshots out of the repository.

What it is not: the glasses. A desktop GPU computes everything in high precision and builds its
mipmaps its own way, a monitor shows black as black where the glasses show the room, and a faint
tint that matters on the glasses is hard to see on a monitor (brighten the output to look at it).
It tells one shader from another on the same input, and catches a change that breaks something
elsewhere; how the result looks is still judged on the glasses. A shader that compiles here can
also still fail on the phone's GLSL ES compiler: check `adb logcat` for `compile failed` or
`link failed` the first time HUD mode starts.

It matched the real thing closely where that could be checked: the simulated Glasses Home shows the
same outlined clock, labels and button as `docs/images/glasses_hud.jpg`.
