package dev.nargarnd.xrbuddy.space.render

/**
 * The GLSL of XR Space's renderer. `tools/space-sim` reads these strings out of this file to run
 * them on a PC, so they stay plain `const val` strings with `$`-free GLSL. The window fragment
 * shader is written once for both texture kinds: [windowFragment] puts in the sampler.
 */
object SpaceShaders {
    const val LINE_VERTEX = """#version 300 es
uniform mat4 uMvp;
in vec3 aPos;
void main() { gl_Position = uMvp * vec4(aPos, 1.0); }
"""

    const val LINE_FRAGMENT = """#version 300 es
precision mediump float;
uniform vec4 uColor;
out vec4 color;
void main() { color = uColor; }
"""

    /**
     * A window: the square -1..1 drawn through uMvp; vUv runs 0..1 from the top-left, vTex is the
     * texture's own. uUvRect is the part of the texture drawn (x, y from its bottom-left, width,
     * height; 0, 0, 1, 1 for all of it): the chrome's pieces share one texture.
     */
    const val WINDOW_VERTEX = """#version 300 es
uniform mat4 uMvp;
uniform mat4 uTexMatrix;
uniform vec4 uUvRect;
in vec2 aPos;
out vec2 vUv;
out vec2 vTex;
void main() {
    vUv = vec2(aPos.x * 0.5 + 0.5, 0.5 - aPos.y * 0.5);
    vec2 uv = uUvRect.xy + vec2(aPos.x * 0.5 + 0.5, aPos.y * 0.5 + 0.5) * uUvRect.zw;
    vTex = (uTexMatrix * vec4(uv, 0.0, 1.0)).xy;
    gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
}
"""

    /**
     * A window's pixels: the sharpen (scale 1 and above), the rounded corners, the focus border and
     * the opacity of a window without focus. No tone mapping: an app keeps its exact colours. The
     * output is premultiplied (blend ONE, ONE_MINUS_SRC_ALPHA). An app's display is opaque; the
     * chrome's texture has its own alpha, premultiplied (uTexAlpha 1). SAMPLER_DECL and SAMPLER_TYPE
     * are put in by [windowFragment].
     */
    const val WINDOW_FRAGMENT = """#version 300 es
SAMPLER_DECL
// highp: at mediump (FP16 on these GPUs) a coordinate in a 1600-pixel texture rounds to whole
// texels, and the sharpen's half-texel taps vanish in the right half of a window.
precision highp float;
uniform SAMPLER_TYPE uTex;
uniform vec2 uSize;        // the window, in its own pixels
uniform vec2 uTexel;       // one of its pixels, in texture units
uniform float uRadius;     // corner radius, in its pixels
uniform float uBorder;     // focus border width, in its pixels; 0 for none
uniform vec3 uBorderColor;
uniform float uOpacity;
uniform float uSharpen;    // 0 for none
uniform float uTexAlpha;   // 1: the texture's alpha counts (premultiplied); 0: opaque
in vec2 vUv;
in vec2 vTex;
out vec4 color;
void main() {
    vec2 p = vUv * uSize;
    vec2 q = abs(p - 0.5 * uSize) - (0.5 * uSize - vec2(uRadius));
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - uRadius;
    float aa = max(fwidth(d), 1e-4);
    float inside = clamp(0.5 - d / aa, 0.0, 1.0);
    vec4 t = texture(uTex, vTex);
    vec3 c = t.rgb;
    if (uSharpen > 0.0) {
        // Four bilinear taps half a pixel off on the diagonals: a 3x3 blur centred on the pixel.
        vec3 b = 0.25 * (texture(uTex, vTex + vec2(0.5, 0.5) * uTexel).rgb
                       + texture(uTex, vTex + vec2(-0.5, 0.5) * uTexel).rgb
                       + texture(uTex, vTex + vec2(0.5, -0.5) * uTexel).rgb
                       + texture(uTex, vTex + vec2(-0.5, -0.5) * uTexel).rgb);
        c = clamp(c + uSharpen * (c - b), 0.0, 1.0);
    }
    if (uBorder > 0.0) {
        float ring = clamp(0.5 + (d + uBorder) / aa, 0.0, 1.0);
        c = mix(c, uBorderColor, ring);
    }
    float k = inside * uOpacity;
    color = vec4(c * k, mix(1.0, t.a, uTexAlpha) * k);
}
"""

    /** A copy of a window's external texture into a 2D one, upright, for its mipmaps. */
    const val COPY_VERTEX = """#version 300 es
uniform mat4 uTexMatrix;
in vec2 aPos;
out vec2 vTex;
void main() {
    vTex = (uTexMatrix * vec4(aPos.x * 0.5 + 0.5, aPos.y * 0.5 + 0.5, 0.0, 1.0)).xy;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    const val COPY_FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
uniform samplerExternalOES uTex;
in vec2 vTex;
out vec4 color;
void main() { color = vec4(texture(uTex, vTex).rgb, 1.0); }
"""

    /** The cursor: a disc with a dark rim, centred on uCenter (pixels), uRadius pixels. */
    const val CURSOR_VERTEX = """#version 300 es
uniform vec2 uCenter;
uniform vec2 uView;
uniform float uRadius;
in vec2 aPos;
out vec2 vP;
void main() {
    vP = aPos * (uRadius + 2.0);
    vec2 px = uCenter + vP;
    gl_Position = vec4(px.x / uView.x * 2.0 - 1.0, 1.0 - px.y / uView.y * 2.0, 0.0, 1.0);
}
"""

    const val CURSOR_FRAGMENT = """#version 300 es
precision highp float;
uniform float uRadius;
uniform vec3 uFill;
uniform vec3 uRim;
in vec2 vP;
out vec4 color;
void main() {
    float r = length(vP);
    float a = clamp(uRadius + 1.5 - r, 0.0, 1.0);
    float rim = clamp(r - (uRadius - 2.0), 0.0, 1.0);
    color = vec4(mix(uFill, uRim, rim) * a, a);
}
"""

    /** [WINDOW_FRAGMENT] for an external texture (a window's own) or a 2D one (its mipmapped copy). */
    fun windowFragment(external: Boolean): String = WINDOW_FRAGMENT
        .replace("SAMPLER_DECL", if (external) "#extension GL_OES_EGL_image_external_essl3 : require" else "")
        .replace("SAMPLER_TYPE", if (external) "samplerExternalOES" else "sampler2D")
}
