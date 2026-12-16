# XR Space window shader simulator

Runs XR Space's window shader (`app/src/main/java/dev/nargarnd/xrbuddy/space/render/SpaceShaders.kt`)
on a PC, the way `SpaceView` draws a window, to see what a shader change does to text before the
glasses see it. Nothing here is part of the Android build.

```powershell
pip install moderngl numpy pillow        # in a virtual environment outside the repository
python tools\space-sim\space_sim.py -o build\space-sim
```

It needs a GPU with OpenGL 3.3; the output folder above is git-ignored. The GLSL is read from the
Kotlin file, so there is no second copy to keep in step; `--shaders` takes another copy of
`SpaceShaders.kt` to compare with.

For each window scale (1.5, 1, 0.8, 0.5) it draws a synthetic page of text, a window straight ahead
at the Beast's field of view (50° across the diagonal, as measured), two ways:

- **plain**: bilinear sampling only;
- **app**: what the app does, the sharpen at scale 1 and above, the mipmapped copy below 0.8.

It prints the **shimmer** of each: the mean change of the blurred picture, in grey levels, as the
head moves a quarter of a pixel at a time. Part of it is the move itself (about 0.75 at these
settings); what comes on top is aliasing, which shows on the glasses as text that crawls while the
head moves. It writes `window-<scale>-<plain|app>.png`.

Result when it was written: at scale 0.5 the mipmapped copy halves the shimmer (1.27 against 0.65);
at scale 1 the sharpen adds a little (0.76 against 0.80) for sharper strokes.

`--input` takes a 1600 x 900 picture instead of the synthetic page. Keep real screenshots out of the
repository.

What it is not: the glasses. A desktop GPU samples in high precision and builds mipmaps its own way,
and the phone's compositor has already resampled an app's buffer once. It tells one shader from
another on the same input; how text reads is still judged on the glasses (diag `space:text`).
