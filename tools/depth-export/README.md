# Depth model export

Rebuilds `app/src/main/assets/models/depth_anything_3_small_308x546.tflite` and
`depth_anything_3_small_224x392.tflite`, the AI 3D depth models (Depth Anything 3 Small, Apache-2.0,
#57). Nothing here is part of the Android build.

LiteRT's converter has no Windows wheels, so this runs on Linux. On Windows a container works
(Docker Desktop, or WSL):

```bash
docker run -it --rm -v "${PWD}:/work" -w /work python:3.11-slim bash   # from tools/depth-export (bash or PowerShell)
apt-get update && apt-get install -y git libgl1 libglib2.0-0
pip install torch==2.16.0 torchvision --index-url https://download.pytorch.org/whl/cpu
pip install litert-torch==0.12.0 huggingface_hub safetensors==0.8.0 einops==0.8.2 omegaconf==2.4.0 addict==2.4.0 "numpy>=2"
git clone https://github.com/ByteDance-Seed/Depth-Anything-3 da3 && git -C da3 checkout 3d835ec
python export_depth_model.py da3 308 546 depth_anything_3_small_308x546.tflite
python export_depth_model.py da3 224 392 depth_anything_3_small_224x392.tflite
```

The script downloads the weights (`depth-anything/da3-small` on Hugging Face, at a pinned revision). It checks each step
against the stock network and prints the differences (about 1e-7 in torch and 1e-6 after the
conversion). Install only the packages above: DA3's own requirements pin `numpy<2`, which breaks the
converter. Its comments say what is rewritten for the LiteRT GPU and why.

The game model shares 99 % of its weights with the video model, so the APK doesn't carry it as is: the
build packs it as a ~1.6 MB delta against the video model (`PackDepthModels` in `app/build.gradle.kts`,
format in `media/depth/ModelDelta.kt`), and the phone rebuilds it in app storage the first time the
game profile runs, checking it against the original's SHA-256. Replacing either file needs nothing
more than a rebuild of the app.

Sizes must be multiples of 14. Measured on the POCO F8 Ultra (LiteRT 2.3.2), ms per inference:

| Model | 546x308, GPU | 546x308, NPU | 392x224, NPU |
|---|---|---|---|
| Depth Anything 3 Small (bundled) | 33–35 | 25–27 | 15–17 |
| Depth Anything V2 Small (before #57) | 29–30 | 17–18 | 7–8 |
| Depth Anything 3 Base | 83–84 | 99 | – |

To try a model without rebuilding, copy it to the app's `files/models/depth.tflite`, which overrides
the bundled one, and check it on the NPU with diag `npu:test`. `tools/stereo-sim` renders a clip with
any `.tflite` file to compare models on the same frames.
