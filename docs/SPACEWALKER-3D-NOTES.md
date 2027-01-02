# SpaceWalker 3D player and Immersive 3D: how they work

Static reverse engineering of `SpaceWalker.apk` (`com.viture.spacewalker` 1.7.4.0, versionCode
2609080, SHA-256 `aaf5e66c…5c1edfcb`), done 2026-10-29 with REA (JADX 0.7.1 provider) plus a bulk
JADX decompile of the relevant packages. Nothing was executed. Everything below is read from shipped
code and assets. Runtime behaviour, and anything inside the native `.so` libraries, is inferred and
marked as such.

The player is a vendored library, `com.eden.videoplayervr` (Eden), wrapped by Viture's UI
`com.viture.arplayer.Controller`.

## Architecture

```
ExoPlayer (media3) ──► SurfaceTexture (OES) ──► SceneRender (GLSurfaceView renderer)
                                                   │  FilterGroup, rebuilt on every mode change
                                                   ├─ mode 0/1/2 ─► OrthoFilter (vs6): 2D / SBS / TB
                                                   ├─ mode 3-6   ─► SpherePlugin (sk9): 180/360
                                                   └─ mode 7     ─► Ortho → I3DDepthFilter → I3DSBSRenderFilter
```

AR modes (`Controller.onClick` → `ArPlayerView.setArMode`):

| Mode | UI button | Pipeline |
|---|---|---|
| 0 | 2D | Ortho, single full-screen quad |
| 1 | 3D (SBS) | Ortho, left half → left eye, right half → right eye |
| 2 | (TB) | Ortho, bottom/top halves → eyes |
| 3 / 6 | 180 SBS / 360 SBS | Sphere |
| 4 / 5 | 180 / 360 | Sphere |
| 7 | Immersive 3D | depth inference + depth-based view synthesis |

Modes 1, 2, 3, 6, 7 count as "3D" (`SceneRender.L`): the glasses are put in 3840-wide SBS display mode
and the renderer draws two eye viewports into one surface.

## 1. The plain SBS 3D player (modes 1 and 2)

`vs6` (OrthoFilter) draws the decoder's OES texture through `filter/fsh/oes.glsl`, which also does
HDR→SDR (PQ / HLG) tone mapping, controlled by `setHdrTransfer` and `setHdrPeakNits`.

Per frame (`vs6.f`):

- SBS (mode 1): `glViewport(0, 0, W/2, H)` with tex-coords `{0..0.5}` (`Plane.k`), then
  `glViewport(W/2, 0, W/2, H)` with tex-coords `{0.5..1}` (`Plane.l`).
- TB (mode 2): same two viewports, sampling the bottom and top halves.
- 2D (mode 0): one full viewport.

Aspect handling (`vs6.h`): the source size is corrected before the letterbox fit (`pi5.a`).
`setSbsLayout(1|2)` picks HALF or FULL SBS. For half SBS the eye image is unsqueezed (height × 2 in
the aspect math). Full SBS is used as is. A user zoom of 1.0–2.0× is applied with
`Matrix.scaleM`.

**Compared with XR Buddy:** `SbsSession` plus `SbsPlayerActivity` already cover SBS through a plain
`SurfaceView` in an `AspectRatioFrameLayout`, and let the 3D canvas split the halves. SpaceWalker
adds the following, all cheap once a GL renderer exists:

- top-bottom input,
- 2D video duplicated into both eyes while in 3D mode,
- HDR tone mapping,
- zoom,
- 180/360.

## 2. Immersive 3D (mode 7): 2D → stereo with a depth model

### 2.1 Gating

`Controller` allows mode 7 only when:

- the glasses support it (`GlassManager.u0()`),
- Ambient mode is off,
- `QnnSkelLoader` finds Hexagon skel libraries for the SoC.

The APK ships `libQnnHtpV{68,69,73,75,79,81}Skel.so`. V81 is very likely the POCO F8 Ultra's NPU.

### 2.2 Depth inference

| Item | Value |
|---|---|
| Model | `assets/tflite/depth_anything_fp16_640_360.tflite` (15 MB, Depth Anything, fp16) |
| Primary engine | `com.eden.depth.engine.QnnContextEngine`, native `libqnn_depth_bridge.so`, runs on the Hexagon HTP |
| Engine selection | `m22.j` falls back to LiteRT/TFLite + `QnnDelegate` (`n22`, `x3a`) when the QNN engine fails |
| HTP performance modes | BURST, BALANCED, POWER_SAVER |
| Capture | The frame is rendered into a 640×352 FBO, then read back with `glReadPixels` through a double PBO when GLES 3 is present |
| Pre-processing | `RustLib.preprocessArgbToFloat32(..., 1/255, mean, std)` in native `libdepth_preprocess.so` |
| Threading | Runs on a worker (`AsyncDepthProcessor`), decoupled from video fps. `setDepthInferenceFps` caps the rate. Video keeps rendering at full rate with the latest depth map. |

### 2.3 Depth post-processing (native, Rust)

`RustLib.createDepthNormalizer` / `processDepthNormalization` live in `libdepth_preprocess.so`.
The Java side only passes the config (`f94`):

| Parameter | Value | Inferred meaning |
|---|---|---|
| Percentile range | 0.01 / 0.99 | Robust min/max, so outliers don't flatten the range |
| Weights | 0.9, 0.78 | Temporal EMA, slow and fast |
| — | 0.3 | Unknown |
| Reference rate | 24 | fps that the EMA is calibrated for ("Scaled norm EMA for N fps") |
| — | 2.0, 0.05 | Unknown |
| Histogram bins | 4096 | Bins for the percentile histogram |

Inferred behaviour:

- Scene cuts reset the normalizer (`scene_cut_metrics.glsl`, `resetDepthNormalizer`).
- A horizontal edge-softening pass also runs here. The shader comment cites
  `depth_normalization.rs::soften_edges_horizontal`.
- The Java fallback `DynamicDepthNormalization` uses the same idea with defaults
  `(0.02, 0.98, 0.92, 0.7, 0.35, 3.0, 16, 0.6, 4096)`.

A per-film "depth coefficient" (`uDepthCoe`) is estimated every 60 inferences (`I3DDepthFilter.w`).
It is the mean of the normalized depth weighted by a radial centre mask
(`1 - dist/maxDist`, clamped). The default is 1.6.

### 2.4 Stereo synthesis shader (the core)

The shaders are `filter/vsh/i3d_vertex.glsl` and `filter/fsh/i3d_fragment.glsl`. An encrypted copy
also ships in `fsh_encrypted/`, with `libshader_decryptor.so`, but the plaintext copy is present.
The comments say it is a port of a Windows implementation.

For each output pixel of each eye, the shader marches horizontally across the depth map to find the
nearest surface that projects onto that pixel:

```
shift(x) = (depth(x) * depthCoe * 2 - 1) * mS     // convergence plane at depth 0.5
march d from -mS to +mS in steps of `inc`, at most 96 steps:
    f = -shift(x + d) - d
    first d where f crosses ±iM*inc  →  hit
    refine the hit by linear interpolation between the previous and current step
    re-evaluate the shift with 3-tap edge-aware depth softening
color = texture(video, uv.x - shift)
```

This is backward warping with occlusion handling, so it does not leave holes the way naive
per-pixel shifting does.

Uniforms set per frame (`I3DSBSRenderFilter.f`, `.h`, `.L`):

| Uniform | Value |
|---|---|
| `inc` | 5e-4 |
| `iM` | 1.0 |
| `uDepthTexel` | (1/640, 1/352) |
| `uDepthCoe` | the film coefficient |
| `uMVPMatrix` | Scales X to keep the video aspect inside each eye |
| `mS` | Left eye: `+B(leftShift)`. Right eye: `B(rightShift)`, which is negative |

The two eyes are drawn as two viewports side by side, scissored when the panel is wider than the
logical size.

`B(s) = s * 0.75 / videoAspect * min(1, videoAspect / 1.7778)`. The reference is 1.6 on 1200p
panels. Portrait video multiplies the shift by 0.6.

Strength presets (`d94`, "I3DConstants"), stored in prefs `i3d_max_shift` and
`i3d_strength_option`:

| Option | Strength | Max shift (UV) |
|---|---|---|
| 2 | Weak | 0.003 |
| 0 | Medium (default) | 0.007 |
| 1 | Strong | 0.01 |

Values are clamped to [0.003, 0.01], and the stored default is 0.009.

### 2.5 Also used for screen mirroring

`com.viture.secondapp.screenpreview.Screen3DPreviewMagicLayout` (through `w08`) feeds a
MediaProjection surface into the same `ArPlayerView` (`setUseExternalSurfaceProducer`). That is how
SpaceWalker makes any app 3D. Photos use the same idea through `PhotoI3DRenderer`.

## Reimplementing in XR Buddy

Do not copy Viture's shader files, model or native libraries into this repo; they are proprietary
assets. What carries over is the technique, which is short:

1. **GL renderer for the player.** Replace the `SurfaceView` in `SbsPlayerActivity` with a
   `GLSurfaceView` that renders ExoPlayer into a `SurfaceTexture` (OES). Draw two eye viewports.
   This alone gives SBS full/half, TB, 2D-duplicated, zoom and tone mapping.
2. **Depth model.** Use Depth Anything V2 Small (Apache-2.0). Qualcomm AI Hub publishes it compiled
   for Snapdragon. Run it on LiteRT with the QNN (HTP) delegate, falling back to the GPU delegate,
   on a worker thread at about 15–30 fps. Input is a downscaled frame of about 518–640 px from a PBO
   readback. Output is relative inverse depth.
3. **Normalization.** Use 1st/99th percentile min/max with a time-based EMA and a reset on scene cut,
   in Kotlin first (640×352 floats is cheap). Upload the result as an `R8`/`R16F` texture.
4. **Stereo shader.** Write our own fragment shader for the march in section 2.4: a step of about
   1/2000, at most about 96 steps, sub-step refinement, and convergence at 0.5. The shift presets
   are 0.003 / 0.007 / 0.01 × 0.75 / aspect.
5. **Later.** Feed MediaProjection into the same renderer for "3D anything" on screen mirroring.

### Status in XR Buddy (2026-10-29)

Steps 1–4 are done: `media/StereoView` (GL renderer) with `media/StereoShaders`
(the stereo shader, written from scratch), `media/depth/DepthEngine` (LiteRT, GPU delegate) and
`media/depth/DepthNormalizer`.

On device, the SpaceWalker model takes `[1, 352, 640, 3]` float32 with plain `[0,1]` RGB and
returns `[1, 352, 640, 1]` inverse depth (larger = nearer). The LiteRT GPU delegate takes the
whole graph, and inference runs in about 31 ms.

That model was used only for early local testing and was never committed.

### Own model (2026-10-30)

XR Buddy ships Depth Anything 3 Small (Apache-2.0; Depth Anything V2 Small until #57) in
`app/src/main/assets/models/` through Git LFS, with its license next to it. It takes `[1, 3, 308, 546]` float32 (RGB / 255, ImageNet mean/std)
and returns `[1, 308, 546]` inverse depth. Depth quality is clearly better than SpaceWalker's model:
clean floor gradients and sharp object edges.

History: the first version used litert-community's 518x686 int8 export. The LiteRT 1.x GPU delegate
rejects it (its ViT concatenates 3D tensors); LiteRT 2.x (`CompiledModel`) runs it on the GPU in
~75 ms. The current 546x308 (16:9) export comes from `tools/depth-export`, which rewrites a few parts
of the graph the GPU backend rejects or miscomputes (see the script), and runs in ~30 ms.
A model copied to the app's `files/models/depth.tflite` overrides the bundled one, for testing.

## Unknowns

- What the 0.3 / 2.0 / 0.05 normalizer parameters do exactly. That code is native Rust and was not
  disassembled.
- What `QnnContextEngine` does natively: whether it is a context binary built from the TFLite model
  on device.
- The model's exact tensor shapes. The name says 640×360, while the capture buffer is 640×352.
