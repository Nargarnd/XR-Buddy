#!/usr/bin/env python3
"""Runs XR Buddy's HUD shaders on a PC, to see what a shader change does without the glasses.

The GLSL is read straight out of StereoShaders.kt (its const strings), turned from GLSL ES 1.00
into desktop GLSL 3.30, and run through the same passes as StereoView.drawHud:
picture at 1/8 size, labels on filled shapes, polarity vote, the picture copied with its luma
for the ink pass, ink, composite. The input is any
picture of a screen (PNG), or one of the built-in synthetic pages.

    pip install moderngl numpy pillow
    python tools/hud-sim/hud_sim.py --demo all -o build/hud-sim
    python tools/hud-sim/hud_sim.py page.png -o out.png --fill 0.06 --glow 0.4 --stroke 0.25

It is a model, not the glasses: a desktop GPU runs everything in high precision and builds its
mipmaps its own way, and a monitor shows black as black where the glasses show the room. Use it to
compare one shader against another on the same input; the final look is judged on the glasses.
"""
import argparse
import re
import sys
from pathlib import Path

import moderngl
import numpy as np
from PIL import Image, ImageDraw, ImageFont

REPO = Path(__file__).resolve().parents[2]
STEREO_SHADERS = REPO / "app/src/main/java/dev/nargarnd/xrbuddy/media/StereoShaders.kt"

# Glasses Home's colours (ui/theme/XrTheme.kt), for the synthetic pages.
BG, SURFACE_HI, TEXT, TEXT_DIM, TEXT_FAINT, ACCENT, ON_ACCENT = (
    "#0B0F14", "#16202B", "#E6EDF3", "#8A97A6", "#55636F", "#7CC7FF", "#06131F")
LINE = "#1F2B38"


def kotlin_shaders(path: Path) -> dict:
    """Every `const val NAME = \"\"\"...\"\"\"` of the file, with its `$NAME` templates filled in."""
    src = path.read_text(encoding="utf-8")
    consts = dict(re.findall(r'const val (\w+) = """(.*?)"""', src, re.S))
    numbers = dict(re.findall(r"const val (\w+) = (\d+)\b", src))
    out = {}
    for name, body in consts.items():
        for _ in range(3):  # templates may nest (TONE_MAP inside a fragment shader)
            body = re.sub(r"\$(\w+)", lambda m: consts.get(m.group(1), numbers.get(m.group(1), m.group(0))), body)
        out[name] = body
    return out


def to_desktop(glsl: str, fragment: bool) -> str:
    """GLSL ES 1.00 (Android, external textures) to GLSL 3.30 core."""
    glsl = re.sub(r"#extension[^\n]*\n", "", glsl)
    glsl = re.sub(r"\bprecision\s+\w+\s+float\s*;", "", glsl)
    glsl = glsl.replace("samplerExternalOES", "sampler2D").replace("texture2D", "texture")
    if fragment:
        glsl = re.sub(r"\bvarying\b", "in", glsl).replace("gl_FragColor", "fragColor")
        return "#version 330\nout vec4 fragColor;\n" + glsl
    glsl = re.sub(r"\battribute\b", "in", glsl)
    glsl = re.sub(r"\bvarying\b", "out", glsl)
    return "#version 330\n" + glsl


class HudSim:
    def __init__(self, shader_source: Path = STEREO_SHADERS):
        self.ctx = moderngl.create_standalone_context()
        s = kotlin_shaders(shader_source)

        def program(vs, fs):
            return self.ctx.program(vertex_shader=to_desktop(s[vs], False), fragment_shader=to_desktop(s[fs], True))

        # Older copies of the shaders (--shaders) draw the small picture with the plain shader and
        # have no pass that looks for labels.
        self.small = program("VERTEX", "FRAGMENT_HUD_SMALL" if "FRAGMENT_HUD_SMALL" in s else "FRAGMENT_PLAIN")
        self.local = program("VERTEX_SCREEN", "FRAGMENT_HUD_LOCAL") if "FRAGMENT_HUD_LOCAL" in s else None
        self.polarity = program("VERTEX_SCREEN", "FRAGMENT_HUD_POLARITY")
        self.ink = program("VERTEX_PICTURE", "FRAGMENT_HUD_INK")
        # Since 0.4.0 the ink pass reads a 2D copy of the picture with its luma in A; older copies of
        # the shaders (--shaders) read the picture itself.
        self.copy = program("VERTEX_PICTURE", "FRAGMENT_HUD_COPY") if "FRAGMENT_HUD_COPY" in s else None
        self.composite = program("VERTEX_SCREEN", "FRAGMENT_HUD_COMPOSITE")
        self.quad = self.ctx.buffer(np.array([-1, -1, 1, -1, -1, 1, 1, 1], dtype="f4").tobytes())

    def _draw(self, prog, target, uniforms, textures):
        target.use()
        target.clear(0.0, 0.0, 0.0, 1.0)
        for unit, (name, tex) in enumerate(textures.items()):
            tex.use(unit)
            if name in prog:
                prog[name].value = unit
        for name, value in uniforms.items():
            if name in prog:  # the GLSL compiler drops uniforms a shader does not use
                prog[name].value = value
        vao = self.ctx.vertex_array(prog, [(self.quad, "2f", "aPos")])
        vao.render(moderngl.TRIANGLE_STRIP)
        vao.release()

    def _target(self, w, h, mipmap):
        tex = self.ctx.texture((w, h), 4)
        tex.repeat_x = tex.repeat_y = False
        tex.filter = (moderngl.LINEAR_MIPMAP_LINEAR if mipmap else moderngl.LINEAR, moderngl.LINEAR)
        return tex, self.ctx.framebuffer(color_attachments=[tex])

    def render(self, image: Image.Image, color="#5CF2B0", fill=0.06, glow=0.40, stroke=0.25, debug=False) -> Image.Image:
        """The HUD picture for [image], shown 1:1 (the virtual display has the panel's size)."""
        img = image.convert("RGBA")
        w, h = img.size
        # Row 0 of a GL texture is the bottom of the picture, as with SurfaceTexture's matrix applied.
        src = self.ctx.texture((w, h), 4, img.transpose(Image.FLIP_TOP_BOTTOM).tobytes())
        src.repeat_x = src.repeat_y = False
        src.filter = (moderngl.LINEAR, moderngl.LINEAR)
        identity = (1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1)
        picture = {"uScale": (1.0, 1.0), "uCrop": (0.0, 0.0, 1.0, 1.0), "uSt": identity, "uHdr": 0, "uPeakNits": 1000.0}

        bw, bh = max(1, w // 8), max(1, h // 8)
        bg_tex, bg = self._target(bw, bh, mipmap=True)
        self._draw(self.small, bg, {**picture, "uTexel": (1.0 / w, 1.0 / h)}, {"sTex": src})
        bg_tex.build_mipmaps()

        local_tex, local = self._target(bw, bh, mipmap=False)
        if self.local:
            self._draw(self.local, local, {"uTexel": (1.0 / bw, 1.0 / bh)}, {"uBg": bg_tex})

        pol_tex, pol = self._target(bw, bh, mipmap=False)
        self._draw(self.polarity, pol, {"uTexel": (1.0 / bw, 1.0 / bh)}, {"uBg": bg_tex, "uLocal": local_tex})

        copy_tex = copy = None
        if self.copy:
            copy_tex, copy = self._target(w, h, mipmap=False)
            self._draw(self.copy, copy, picture, {"sTex": src})

        ink_tex, ink = self._target(w, h, mipmap=True)
        self._draw(self.ink, ink, {**picture, "uTexel": (1.0 / w, 1.0 / h), "uOutSize": (float(w), float(h))},
                   {"uSrc": copy_tex, "uPol": pol_tex} if self.copy else {"sTex": src, "uPol": pol_tex})
        ink_tex.build_mipmaps()

        _, out = self._target(w, h, mipmap=False)
        rgb = tuple(int(color.lstrip("#")[i:i + 2], 16) / 255 for i in (0, 2, 4))
        self._draw(self.composite, out, {"uColor": rgb, "uFill": fill, "uGlow": glow, "uStroke": stroke, "uDebug": int(debug),
                                         "uTexel": (1.0 / w, 1.0 / h)},
                   {"uInk": ink_tex})
        result = Image.frombytes("RGBA", (w, h), out.read(components=4)).transpose(Image.FLIP_TOP_BOTTOM).convert("RGB")
        self.last_ink = Image.frombytes("RGBA", (w, h), ink.read(components=4)).transpose(Image.FLIP_TOP_BOTTOM)
        for o in (src, bg_tex, bg, local_tex, local, pol_tex, pol, ink_tex, ink, out, copy_tex, copy):
            if o is not None:
                o.release()
        return result


# ---- synthetic pages (no real screens: the repository takes no screenshots of anyone's phone) ----

def font(size: int, bold: bool = False):
    names = (["Roboto-Bold.ttf", "segoeuib.ttf", "arialbd.ttf", "DejaVuSans-Bold.ttf"] if bold
             else ["Roboto-Regular.ttf", "segoeui.ttf", "arial.ttf", "DejaVuSans.ttf"])
    for name in names:
        try:
            return ImageFont.truetype(name, size)
        except OSError:
            continue
    return ImageFont.load_default(size)


LOREM = ("The glasses show black as transparent, so a white page has to become dark for the room to "
         "stay visible while its text stays readable. Thin strokes are kept solid, large shapes are "
         "reduced to outlines, and what is left of a fill is only a faint tint. ").split()


def paragraph(draw, x, y, width, size, colour, lines, bold=False):
    f = font(size, bold)
    words = (LOREM * 20)[:]
    for _ in range(lines):
        line = ""
        while words and draw.textlength(line + words[0] + " ", font=f) < width:
            line += words.pop(0) + " "
        draw.text((x, y), line, font=f, fill=colour)
        y += int(size * 1.5)
    return y


def demo_page(w=1920, h=1200):
    """A white web page: headline, body text, a picture block, a button, a dark toolbar."""
    img = Image.new("RGB", (w, h), "white")
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w, 96], fill="#202124")
    d.text((40, 30), "example.org/article", font=font(30), fill="#E8EAED")
    d.text((120, 150), "White pages in HUD mode", font=font(72, bold=True), fill="#111111")
    y = paragraph(d, 120, 270, 1100, 30, "#222222", 8)
    d.rectangle([120, y + 20, 720, y + 320], fill="#C9D6E8")
    d.ellipse([200, y + 80, 380, y + 260], fill="#F4B400")
    paragraph(d, 780, y + 20, 440, 26, "#444444", 7)
    d.rounded_rectangle([1340, 150, 1800, 520], radius=24, fill="#F1F3F4")
    d.text((1380, 180), "Related", font=font(34, bold=True), fill="#111111")
    paragraph(d, 1380, 250, 380, 24, "#555555", 6)
    d.rounded_rectangle([1380, 440, 1620, 500], radius=30, fill="#1A73E8")
    d.text((1430, 452), "Read more", font=font(28, bold=True), fill="white")
    paragraph(d, 120, y + 380, 1680, 30, "#222222", 6)
    return img


def demo_digits(w=1920, h=1200):
    """Very large digits, light on dark and dark on light: where stroke junctions show nicks."""
    img = Image.new("RGB", (w, h), BG)
    d = ImageDraw.Draw(img)
    d.text((80, 20), "12:47", font=font(430, bold=True), fill=TEXT)
    d.text((1180, 60), "38", font=font(380, bold=True), fill=TEXT)
    d.rectangle([0, 600, w, h], fill="white")
    d.text((80, 620), "09:56", font=font(430, bold=True), fill="#111111")
    d.text((1180, 660), "84", font=font(380, bold=True), fill="#111111")
    return img


def demo_junctions(w=1920, h=1200):
    """300 px digits, bold and regular, light on dark and dark on light. The regular ones have
    strokes the fill covers (about 23 px): slanted strokes and the places where strokes meet."""
    img = Image.new("RGB", (w, h), "white")
    d = ImageDraw.Draw(img)
    d.rectangle([0, 0, w, 600], fill=BG)
    for top, ink in ((120, TEXT), (720, "#111111")):
        d.text((80, top), "4127", font=font(300, bold=True), fill=ink)
        d.text((1040, top), "4127", font=font(300), fill=ink)
    return img


def demo_home(w=1920, h=1200):
    """Glasses Home, roughly: clock, a button, running rows, and the icon grid with its labels."""
    img = Image.new("RGB", (w, h), BG)
    d = ImageDraw.Draw(img)
    px = lambda dp: int(dp * 1.5)  # 240 dpi
    d.text((px(64), px(48)), "12:47", font=font(px(88), bold=True), fill=TEXT)
    d.text((px(64), px(160)), "Thursday 3 December", font=font(px(20)), fill=TEXT_DIM)
    d.text((px(64), px(196)), "Anchor · 1920 × 1200 · 120 Hz", font=font(px(15)), fill=TEXT_FAINT)
    d.rounded_rectangle([px(64), px(240), px(411), px(296)], radius=px(16), fill=ACCENT)
    d.text((px(150), px(256)), "Moonlight stream", font=font(px(16), bold=True), fill=ON_ACCENT)
    for i, name in enumerate(["Browser", "Notes", "Terminal"]):
        top = px(360 + i * 70)
        d.rounded_rectangle([px(64), top, px(411), top + px(62)], radius=px(15), fill=SURFACE_HI)
        d.rounded_rectangle([px(78), top + px(12), px(116), top + px(50)], radius=px(11), fill=["#4285F4", "#F4B400", "#202124"][i])
        d.text((px(130), top + px(18)), name, font=font(px(19), bold=True), fill=TEXT)
    colours = ["#EA4335", "#34A853", "#4285F4", "#F4B400", "#FFFFFF", "#9C27B0", "#00ACC1", "#FF7043",
               "#3F51B5", "#8BC34A", "#E91E63", "#607D8B"]
    labels = ["Mail", "Maps", "Browser", "Notes", "Calendar", "Podcasts", "Files", "Music",
              "Settings", "Photos", "Camera", "Calculator", "Clock", "Weather", "Translate", "Terminal", "Books", "Contacts"]
    x0, cell_w = px(475), px(123)
    for n, label in enumerate(labels):
        cx = x0 + (n % 6) * (cell_w + px(12)) + cell_w // 2
        top = px(160) + (n // 6) * px(140)
        d.rounded_rectangle([cx - px(34), top, cx + px(35), top + px(69)], radius=px(19), fill=colours[n % len(colours)])
        d.ellipse([cx - px(14), top + px(20), cx + px(14), top + px(48)], fill="#FFFFFF" if colours[n % len(colours)] != "#FFFFFF" else "#4285F4")
        f = font(px(16))  # regular: what Glasses Home draws under its icons in HUD mode
        d.text((cx - d.textlength(label, font=f) / 2, top + px(78)), label, font=f, fill=TEXT)
    return img


def demo_cards(w=1920, h=1200):
    """Light shapes of growing size on a dark page, then on a light grey one: which still count as shapes?"""
    img = Image.new("RGB", (w, h), BG)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 600, w, h], fill="#ECEFF1")
    for top, card, ink in ((60, "#FFFFFF", "#111111"), (660, "#FFFFFF", "#111111")):
        x = 60
        for cw, ch in ((180, 60), (260, 120), (360, 200), (460, 320), (560, 480)):
            d.rounded_rectangle([x, top, x + cw, top + ch], radius=20, fill=card)
            d.text((x + 20, top + 14), f"{cw} × {ch}", font=font(26, bold=True), fill=ink)
            x += cw + 40
    return img


def demo_buttons(w=1920, h=1200):
    """Filled buttons and chips from 48 to 96 px tall with a label, on a dark and on a white page."""
    img = Image.new("RGB", (w, h), BG)
    d = ImageDraw.Draw(img)
    d.rectangle([0, 600, w, h], fill="white")

    def row(top, fill, ink, labels, size=24, radius=None):
        x = 60
        for (label, bh) in labels:
            f = font(size, bold=True)
            bw = int(d.textlength(label, font=f)) + 2 * max(24, bh // 2)
            d.rounded_rectangle([x, top, x + bw, top + bh], radius=radius or bh // 2, fill=fill)
            box = d.textbbox((0, 0), label, font=f)
            d.text((x + (bw - box[2]) // 2, top + (bh - box[1] - box[3]) // 2), label, font=f, fill=ink)
            x += bw + 48

    sizes = [("Chip 48", 48), ("Button 60", 60), ("Button 72", 72), ("Moonlight stream 84", 84), ("Button 96", 96)]
    short = [("OK", 60), ("A longer label, lighter text", 60), ("Thin 14", 60)]
    row(40, ACCENT, ON_ACCENT, sizes)                 # the app's own filled button: dark text on a light colour
    row(180, "#FFFFFF", "#111111", sizes)             # white on a dark page
    row(320, "#1A73E8", "#FFFFFF", sizes)             # white text on a colour, on a dark page
    row(460, "#FFFFFF", "#111111", short, size=21)
    row(640, "#1A73E8", "#FFFFFF", sizes)             # a web page's coloured button
    row(780, "#202124", "#E8EAED", sizes)             # dark on a white page
    row(920, ACCENT, ON_ACCENT, sizes)
    row(1060, "#202124", "#E8EAED", short, size=21)
    # What must not change: light text straight on the dark page, dark text straight on the white one.
    d.text((1320, 480), "Plain text on the page", font=font(30, bold=True), fill=TEXT)
    d.text((1320, 1080), "Plain text on the page", font=font(30, bold=True), fill="#111111")
    return img


def demo_controls(w=1920, h=1200):
    """XR Buddy's own controls on the glasses (#149): each in its normal form on the left and in its
    HUD form on the right, as Glasses Home and the Moonlight library draw them in HUD mode: a filled
    row or button becomes an outline with light text, and a field or a row keeps a 1.5 dp frame."""
    img = Image.new("RGB", (w, h), BG)
    d = ImageDraw.Draw(img)
    px = lambda dp: int(dp * 1.5)  # 240 dpi
    muted = "#B3BEC9"  # Xr.TextMuted: the frame's colour

    def rowbox(x, top, wd, ht, radius, fill=None, outline=None, width=0):
        d.rounded_rectangle([x, top, x + wd, top + ht], radius=radius, fill=fill, outline=outline, width=width)

    for col, hud in ((px(64), False), (px(704), True)):
        d.text((col, px(24)), "HUD form" if hud else "Normal form", font=font(px(15), bold=True), fill=TEXT_DIM)
        # The Moonlight stream row (LaunchRow, primary) over the XR Space row, in their stack
        # (LaunchStack), drawn in Compose's order: the rows, clipped to the stack's rounded shape,
        # then the stack's frame over them.
        sw, sh = px(347), px(152)
        layer = Image.new("RGB", (sw, sh), SURFACE_HI)
        ld = ImageDraw.Draw(layer)
        if hud: ld.rectangle([0, 0, sw - 1, px(69) - 1], outline=TEXT, width=px(2))
        else: ld.rectangle([0, 0, sw, px(69)], fill=ACCENT)
        mask = Image.new("L", (sw, sh), 0)
        ImageDraw.Draw(mask).rounded_rectangle([0, 0, sw - 1, sh - 1], radius=px(17), fill=255)
        img.paste(layer, (col, px(70)), mask)
        rowbox(col, px(70), sw - 1, sh - 1, px(17), outline=muted if hud else LINE, width=px(1.5) if hud else px(1))
        d.text((col + px(56), px(92)), "Moonlight stream", font=font(px(20), bold=True), fill=TEXT if hud else ON_ACCENT)
        d.text((col + px(56), px(160)), "XR Space", font=font(px(20), bold=True), fill=TEXT)
        d.text((col + px(56), px(190)), "Ready", font=font(px(13)), fill=TEXT_DIM)
        # The search field.
        rowbox(col, px(260), px(373), px(46), px(14), fill=SURFACE_HI, outline=muted if hud else None, width=px(1.5) if hud else 0)
        d.text((col + px(46), px(272)), "Search apps", font=font(px(17)), fill=TEXT_DIM)
        # A running app's row.
        rowbox(col, px(340), px(347), px(62), px(15), fill=SURFACE_HI, outline=muted if hud else None, width=px(1.5) if hud else 0)
        rowbox(col + px(14), px(352), px(38), px(38), px(11), fill="#4285F4")
        d.text((col + px(66), px(358)), "Settings", font=font(px(20), bold=True), fill=TEXT)
        # A primary button (PrimaryButton: Resume, Pair).
        if hud: rowbox(col, px(440), px(347), px(56), px(16), outline=TEXT, width=px(2))
        else: rowbox(col, px(440), px(347), px(56), px(16), fill=ACCENT)
        f = font(px(17), bold=True)
        d.text((col + (px(347) - d.textlength("Resume", font=f)) / 2, px(456)), "Resume", font=f, fill=TEXT if hud else ON_ACCENT)
    return img


def demo_letters(w=1920, h=1200):
    """Text with the letters and signs that other languages add, at the sizes of Glasses Home (240 dpi)."""
    img = Image.new("RGB", (w, h), BG)
    d = ImageDraw.Draw(img)
    d.rectangle([w // 2, 0, w, h], fill="white")
    lines = ["¿Qué año? ¡Sí, mañana!", "áéíóú ñ ü ¿? ¡! ÁÉÍÓÚ Ñ Ü", "aeiou n u ?? !! AEIOU N U", "miércoles, 30 de diciembre", "Añadir a favoritos · Atrás"]
    for x, ink in ((60, TEXT), (w // 2 + 60, "#111111")):
        y = 40
        for dp, bold in ((14, False), (16, False), (20, True), (24, True)):
            for line in lines:
                d.text((x, y), line, font=font(int(dp * 1.5), bold), fill=ink)
                y += int(dp * 1.5 * 1.55)
            y += 28
    return img


DEMOS = {"page": demo_page, "digits": demo_digits, "junctions": demo_junctions, "home": demo_home, "cards": demo_cards,
         "buttons": demo_buttons, "controls": demo_controls,
         "letters": demo_letters}


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("input", nargs="?", help="a picture of a screen (PNG), shown 1:1")
    p.add_argument("--demo", choices=[*DEMOS, "all"], help="a built-in synthetic page instead of a file")
    p.add_argument("-o", "--output", required=True, help="output PNG, or a directory with --demo all")
    p.add_argument("--shaders", type=Path, default=STEREO_SHADERS, help="the StereoShaders.kt (or a StereoView.kt from before it) to take the shaders from")
    p.add_argument("--color", default="#5CF2B0")
    p.add_argument("--fill", type=float, default=0.06)
    p.add_argument("--glow", type=float, default=0.40)
    p.add_argument("--stroke", type=float, default=0.25)
    p.add_argument("--debug", action="store_true", help="the polarity map (hud:debug:1)")
    p.add_argument("--save-input", action="store_true", help="also write the input next to the output")
    a = p.parse_args()

    sim = HudSim(a.shaders)
    look = dict(color=a.color, fill=a.fill, glow=a.glow, stroke=a.stroke, debug=a.debug)
    if a.demo:
        names = list(DEMOS) if a.demo == "all" else [a.demo]
        out = Path(a.output)
        if a.demo == "all" or out.suffix == "":
            out.mkdir(parents=True, exist_ok=True)
        for name in names:
            img = DEMOS[name]()
            target = out / f"{name}.png" if out.is_dir() else out
            sim.render(img, **look).save(target)
            if a.save_input:
                img.save(target.with_name(target.stem + "_input.png"))
            print(target)
    elif a.input:
        sim.render(Image.open(a.input), **look).save(a.output)
        print(a.output)
    else:
        p.error("give an input picture or --demo")


if __name__ == "__main__":
    sys.exit(main())
