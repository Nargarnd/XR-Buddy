"""XR Space window shader on a PC.

The GLSL is read straight out of SpaceShaders.kt (the const strings of the object), turned from
GLSL ES 3.00 into desktop GLSL 3.30, and run the way SpaceView draws a window: a flat rectangle
1 unit from the camera, at the Beast's field of view, through the window fragment shader. A
synthetic page of text stands in for the app.

For each scale it renders the plain path (bilinear only) and the app's path (the sharpen at scale 1
and above, the mipmapped copy below 0.8), and measures the shimmer: how much the picture changes,
beyond moving, when the head moves by a quarter of a pixel at a time. Lower is steadier.
"""
import argparse
import math
import re
import sys
from pathlib import Path

import moderngl
import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

REPO = Path(__file__).resolve().parents[2]
SHADERS = REPO / "app/src/main/java/dev/nargarnd/xrbuddy/space/render/SpaceShaders.kt"
VIEW_W, VIEW_H = 1920, 1200
FOV_DIAGONAL = 50.0
SHARPEN = 0.25          # SpaceScene.DEFAULT_SHARPEN
MIPMAP_BELOW = 0.8      # SpaceScene.MIPMAP_BELOW
CORNER_PX = 16.0        # SpaceView.CORNER_PX


def kotlin_shaders(path: Path) -> dict:
    src = path.read_text(encoding="utf-8")
    return dict(re.findall(r'const val (\w+) = """(.*?)"""', src, re.S))


def to_desktop(glsl: str) -> str:
    glsl = glsl.replace("#version 300 es", "#version 330 core")
    glsl = re.sub(r"#extension[^\n]*\n", "", glsl)
    glsl = re.sub(r"\bprecision\s+\w+\s+float\s*;", "", glsl)
    return glsl.replace("SAMPLER_DECL", "").replace("SAMPLER_TYPE", "sampler2D")


def page(w=1600, h=900, density=1.5) -> Image.Image:
    """Like SpaceTextPage: text from 10 to 24 sp, regular and bold, and one-pixel stripes."""
    img = Image.new("RGB", (w, h), "white")
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w, int(56 * density / 1.5)], fill=(0x11, 0x18, 0x20))
    def font(px, bold=False):
        for name in (("arialbd.ttf" if bold else "arial.ttf"), ("DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf")):
            try:
                return ImageFont.truetype(name, px)
            except OSError:
                pass
        return ImageFont.load_default()
    d.text((24, 8), "XR Space text check", fill=(0xE6, 0xED, 0xF3), font=font(int(20 * density), True))
    y = 56 * density / 1.5 + 8 * density
    sentence = "The quick brown fox jumps over the lazy dog 0123456789 ilI1| rn m"
    for sp in (10, 12, 14, 16, 20, 24):
        for bold in (False, True):
            d.text((24, y), f"{sp} sp  {sentence}", fill=(32, 33, 36), font=font(int(sp * density), bold))
            y += sp * density * (1.6 if not bold else 1.9)
    x0, y0 = w - 220, h - 220
    for i in range(20):
        d.rectangle([x0 + i * 2, y0, x0 + i * 2, y0 + 199], fill="black")
        d.rectangle([x0 + 60, y0 + i * 2, x0 + 199, y0 + i * 2], fill="black")
    return img


def matrices(scale: float, page_w: int, page_h: int, shift_px: float):
    """SpaceCamera: projection, and a window straight ahead at [scale], shifted right by [shift_px]."""
    t = math.tan(math.radians(FOV_DIAGONAL / 2))
    diag = math.hypot(VIEW_W, VIEW_H)
    th, tv = t * VIEW_W / diag, t * VIEW_H / diag
    f = VIEW_W / 2 / th
    n, fa = 0.1, 10.0
    proj = np.array([[1 / th, 0, 0, 0], [0, 1 / tv, 0, 0],
                     [0, 0, -(fa + n) / (fa - n), -2 * fa * n / (fa - n)], [0, 0, -1, 0]], dtype=np.float64)
    hw, hh = page_w * scale / 2 / f, page_h * scale / 2 / f
    model = np.array([[hw, 0, 0, 0], [0, hh, 0, 0], [0, 0, 1, -1], [0, 0, 0, 1]], dtype=np.float64)
    shift = np.eye(4)
    shift[0, 3] = 2 * shift_px / VIEW_W
    return (shift @ proj @ model).T.astype("f4").tobytes()  # column-major, as GL takes it


class Sim:
    def __init__(self, shader_source: Path = SHADERS):
        s = kotlin_shaders(shader_source)
        self.ctx = moderngl.create_standalone_context(require=330)
        self.prog = self.ctx.program(vertex_shader=to_desktop(s["WINDOW_VERTEX"]), fragment_shader=to_desktop(s["WINDOW_FRAGMENT"]))
        quad = np.array([-1, -1, 1, -1, -1, 1, 1, 1], dtype="f4")
        self.vao = self.ctx.vertex_array(self.prog, [(self.ctx.buffer(quad.tobytes()), "2f", "aPos")])
        self.fbo = self.ctx.simple_framebuffer((VIEW_W, VIEW_H), components=4)

    def render(self, img: Image.Image, scale: float, shipped: bool, shift_px: float = 0.0) -> np.ndarray:
        w, h = img.size
        # GL textures start at the bottom row: the app's transform matrix flips a display's buffer the same way.
        tex = self.ctx.texture((w, h), 3, img.transpose(Image.FLIP_TOP_BOTTOM).tobytes())
        mip = shipped and scale < MIPMAP_BELOW
        if mip:
            tex.build_mipmaps()
            tex.filter = (moderngl.LINEAR_MIPMAP_LINEAR, moderngl.LINEAR)
        else:
            tex.filter = (moderngl.LINEAR, moderngl.LINEAR)
        tex.repeat_x = tex.repeat_y = False
        tex.use(0)
        p = self.prog
        p["uMvp"].write(matrices(scale, w, h, shift_px))
        p["uTexMatrix"].write(np.eye(4, dtype="f4").tobytes())
        p["uUvRect"] = (0.0, 0.0, 1.0, 1.0)
        p["uTexAlpha"] = 0.0
        p["uTex"] = 0
        p["uSize"] = (float(w), float(h))
        p["uTexel"] = (1.0 / w, 1.0 / h)
        p["uRadius"] = CORNER_PX
        p["uBorder"] = 2.0 / scale
        p["uBorderColor"] = (0x7C / 255, 0xC7 / 255, 0xFF / 255)
        p["uOpacity"] = 1.0
        p["uSharpen"] = SHARPEN if (shipped and scale >= 1.0) else 0.0
        self.fbo.use()
        self.fbo.clear(0, 0, 0, 1)
        self.ctx.enable(moderngl.BLEND)
        self.ctx.blend_func = moderngl.ONE, moderngl.ONE_MINUS_SRC_ALPHA
        self.vao.render(moderngl.TRIANGLE_STRIP)
        tex.release()
        out = np.frombuffer(self.fbo.read(components=3), dtype=np.uint8).reshape(VIEW_H, VIEW_W, 3)
        return np.flipud(out)

    def shimmer(self, img: Image.Image, scale: float, shipped: bool) -> float:
        """Mean change of the blurred picture over four quarter-pixel head moves, in grey levels."""
        frames = []
        for q in range(4):
            f = Image.fromarray(self.render(img, scale, shipped, q * 0.25)).convert("L").filter(ImageFilter.GaussianBlur(1.5))
            frames.append(np.asarray(f, dtype=np.float32))
        stack = np.stack(frames)
        # Only where the window is: the text area.
        ys, xs = np.nonzero(stack[0] > 8)
        region = stack[:, ys.min():ys.max(), xs.min():xs.max()]
        return float(region.std(axis=0).mean())


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("-o", "--out", type=Path, default=REPO / "build/space-sim", help="folder for the pictures")
    p.add_argument("--shaders", type=Path, default=SHADERS, help="the SpaceShaders.kt to take the shaders from")
    p.add_argument("--input", type=Path, help="a 1600x900 picture instead of the synthetic page (keep real screenshots out of the repository)")
    a = p.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    img = Image.open(a.input).convert("RGB") if a.input else page()
    sim = Sim(a.shaders)
    print(f"{'scale':>6}  {'plain':>8}  {'app':>8}   shimmer, grey levels (lower is steadier)")
    for scale in (1.5, 1.0, 0.8, 0.5):
        plain = sim.shimmer(img, scale, shipped=False)
        app = sim.shimmer(img, scale, shipped=True)
        print(f"{scale:>6}  {plain:8.3f}  {app:8.3f}")
        for shipped, name in ((False, "plain"), (True, "app")):
            Image.fromarray(sim.render(img, scale, shipped)).save(a.out / f"window-{scale}-{name}.png")
    print(f"pictures in {a.out}")


if __name__ == "__main__":
    sys.exit(main())
