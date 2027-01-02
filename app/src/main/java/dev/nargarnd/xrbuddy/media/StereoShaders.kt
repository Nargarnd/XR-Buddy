package dev.nargarnd.xrbuddy.media

/**
 * The GLSL of [StereoView] and the numbers written into it. `tools/hud-sim` and `tools/stereo-sim`
 * read these strings out of this file to run them on a PC, so they stay plain `const val` strings,
 * and every `$NAME` in them is a `const val` of this file.
 */
internal object StereoShaders {
    /** The most columns that FRAGMENT_IMMERSIVE tries for one pixel. */
    const val MAX_TAPS = 32

    // Depth warp: how far FRAGMENT_FLOW searches, in thumbnail texels each way (~6 % of the picture
    // width, ~2 % of its height). The GPU is shared with the model: a full search at this range made
    // depth ~30 % staler, hence the coarse-then-fine search.
    const val FLOW_RX = 16
    const val FLOW_RY = 3

    /** Does not compile (diag `shaders:fail`). */
    const val FRAGMENT_BROKEN = "precision mediump float;\nvoid main() { gl_FragColor = asked_for_by_diag; }\n"

    // The crop is applied before the SurfaceTexture matrix, which carries the decoder's own flip and padding crop.
    const val VERTEX = """
attribute vec2 aPos;
uniform vec2 uScale;
uniform vec4 uCrop;
uniform mat4 uSt;
varying vec2 vUv;
void main() {
    gl_Position = vec4(aPos * uScale, 0.0, 1.0);
    vec2 t = aPos * 0.5 + 0.5;
    vUv = (uSt * vec4(uCrop.xy + t * uCrop.zw, 0.0, 1.0)).xy;
}
"""

    // Same geometry, but hands the fragment shader picture coordinates (0..1, origin bottom-left)
    // so it can move horizontally in the picture before applying the SurfaceTexture matrix.
    const val VERTEX_PICTURE = """
attribute vec2 aPos;
uniform vec2 uScale;
uniform vec4 uCrop;
varying vec2 vPic;
void main() {
    gl_Position = vec4(aPos * uScale, 0.0, 1.0);
    vPic = uCrop.xy + (aPos * 0.5 + 0.5) * uCrop.zw;
}
"""

    // HDR: sampling the external texture yields non-linear BT.2020 R'G'B' still in PQ or HLG
    // code values (nothing upstream tone maps a SurfaceTexture). Decode to absolute nits,
    // compress luminance relative to HDR reference white (BT.2408, 203 nits), convert the
    // gamut to BT.709 and re-encode for a gamma 2.4 display. Scaling RGB by the luminance
    // ratio keeps hue.
    const val TONE_MAP = """
uniform int uHdr;          // 0 SDR, 1 PQ, 2 HLG
uniform float uPeakNits;   // source peak luminance

const vec3 LUMA2020 = vec3(0.2627, 0.6780, 0.0593);
const float REF_WHITE = 203.0;
const float KNEE = 0.6;

vec3 pqToNits(vec3 e) {
    vec3 p = pow(clamp(e, 0.0, 1.0), vec3(1.0 / 78.84375));
    vec3 l = max(p - 0.8359375, 0.0) / (18.8515625 - 18.6875 * p);
    return pow(l, vec3(1.0 / 0.1593017578125)) * 10000.0;
}

vec3 hlgToNits(vec3 e) {
    e = clamp(e, 0.0, 1.0);
    vec3 lo = e * e / 3.0;
    vec3 hi = (exp((e - 0.55991073) / 0.17883277) + 0.28466892) / 12.0;
    vec3 scene = mix(lo, hi, step(0.5, e));
    float ys = dot(scene, LUMA2020);
    return scene * pow(max(ys, 1e-6), 0.2) * 1000.0; // BT.2100 OOTF for a 1000-nit display
}

vec4 toSdr(vec4 c) {
    if (uHdr == 0) return c;
    vec3 nits = uHdr == 1 ? pqToNits(c.rgb) : hlgToNits(c.rgb);
    // Reference white lands at 0.8 of SDR peak; linear up to the knee, then an extended
    // Reinhard shoulder (slope 1 at the knee) that reaches exactly 1.0 at the source peak.
    float s = 0.8 * dot(nits, LUMA2020) / REF_WHITE;
    float sMax = 0.8 * max(uPeakNits, REF_WHITE * 1.5) / REF_WHITE;
    float yOut = s;
    if (s > KNEE) {
        float t = (s - KNEE) / (1.0 - KNEE);
        float tMax = (sMax - KNEE) / (1.0 - KNEE);
        yOut = KNEE + (1.0 - KNEE) * t * (1.0 + t / (tMax * tMax)) / (1.0 + t);
    }
    vec3 rgb = nits * (0.8 / REF_WHITE) * (s > 1e-6 ? yOut / s : 0.0);

    rgb = mat3(1.6605, -0.1246, -0.0182,
              -0.5876,  1.1329, -0.1006,
              -0.0728, -0.0083,  1.1187) * rgb;
    rgb = pow(clamp(rgb, 0.0, 1.0), vec3(1.0 / 2.4));
    // Interleaved gradient noise, +-0.5 LSB: the curve squeezes shadows into few 8-bit codes.
    float n = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    return vec4(clamp(rgb + (n - 0.5) / 255.0, 0.0, 1.0), c.a);
}
"""

    const val FRAGMENT_PLAIN = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vUv;
uniform samplerExternalOES sTex;
$TONE_MAP
void main() {
    gl_FragColor = toSdr(texture2D(sTex, vUv));
}
"""

    // HUD pass 0: the picture at 1/8 size. RGB is what FRAGMENT_PLAIN draws at that size: one
    // sample for every 8 px, so a line of small text is hit or missed by chance. That is good
    // enough for the vote of pass 0b, which counts over 170 px, but not for finding a button's
    // label (pass 0a), so A carries the mean brightness of the whole 8 px square: 16 reads, each
    // blending 2x2 source pixels.
    const val FRAGMENT_HUD_SMALL = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vUv;
uniform samplerExternalOES sTex;
uniform mat4 uSt;
uniform vec2 uTexel;        // one source pixel, in picture units
$TONE_MAP
const vec3 LUMA = vec3(0.299, 0.587, 0.114);

void main() {
    float mean = 0.0;
    for (int y = 0; y < 4; y++) {
        for (int x = 0; x < 4; x++) {
            vec2 o = (vec2(float(x), float(y)) - 1.5) * 2.0 * uTexel;
            mean += dot(toSdr(texture2D(sTex, vUv + (uSt * vec4(o, 0.0, 0.0)).xy)).rgb, LUMA);
        }
    }
    gl_FragColor = vec4(toSdr(texture2D(sTex, vUv)).rgb, mean / 16.0);
}
"""

    // View synthesis. A picture column x shown to this eye moves to x + uShift * (depth - 0.5):
    // the mid depth stays on the screen plane, nearer points move one way and farther ones the
    // other. To draw output column p we need the inverse: the column(s) x whose moved position
    // is p. Scan every x that could reach p (within |uShift| of it), look for sign changes of
    // moved(x) - p, refine each crossing linearly, and keep the nearest one, since a nearer
    // surface hides whatever farther one maps to the same spot. No crossing at all means p is a
    // disocclusion gap; the background next to it (the first-order guess) fills it.
    const val FRAGMENT_IMMERSIVE = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vPic;
uniform samplerExternalOES sTex;
uniform sampler2D uDepth;   // guided depth (FRAGMENT_DEPTH_GUIDE): 0..1, 1 = nearest, picture coordinates
uniform mat4 uSt;
uniform float uShift;       // signed, in picture widths
uniform int uShowDepth;     // debug: draw the depth map itself
uniform int uTaps;          // taps actually used, at most MAX_TAPS
$TONE_MAP
const int MAX_TAPS = $MAX_TAPS;
// Around a crossing (over +-GRAD_SPAN picture widths, at least one tap), a moved position that jumps
// ahead by more than JUMP_HI taps beyond the span itself crosses a gap, not a surface; under JUMP_LO
// it is a surface. A crossing whose depth is the near side's own (ON_NEAR of the step) is the near
// object's edge, never a gap. FILL_MARGIN (picture widths) keeps the fill off the edge's own column;
// FILL_ROWS (picture heights) spreads it over neighbouring rows.
const float JUMP_LO = 1.5;
const float JUMP_HI = 3.0;
const float GRAD_SPAN = 0.0016;
const float ON_NEAR_LO = 0.9;
const float ON_NEAR_HI = 0.99;
const float FILL_MARGIN = 0.0012;
const float FILL_ROWS = 0.0015;

float depthAt(float x) { return texture2D(uDepth, vec2(x, vPic.y)).r; }

void main() {
    float p = vPic.x;
    if (uShowDepth == 1) { gl_FragColor = vec4(vec3(depthAt(p)), 1.0); return; }
    float reach = abs(uShift);
    // Fallback for a disocclusion gap: stretch the background, i.e. the farther of the two
    // surfaces around the gap, rather than whatever half-way depth sits at p.
    float far = min(depthAt(p - reach), depthAt(p + reach));
    float src = p - uShift * (far - 0.5);
    float nearest = -1.0;

    float stepX = 2.0 * reach / float(uTaps - 1);
    float x0 = p - reach;
    float d0 = depthAt(x0);
    float e0 = x0 + uShift * (d0 - 0.5) - p;
    // What fills p: the surface crossing at [surf], or the background at [fill] for a gap, blended
    // by [gap] (1 = all background). No crossing at all is a gap filled from the first-order guess.
    float surf = src;
    float fill = src;
    float gap = 1.0;
    for (int i = 1; i < MAX_TAPS; i++) {
        if (i >= uTaps) break;
        float x1 = p - reach + stepX * float(i);
        float d1 = depthAt(x1);
        float e1 = x1 + uShift * (d1 - 0.5) - p;
        if (e0 * e1 <= 0.0) {
            float den = e0 - e1;
            float t = abs(den) > 1e-7 ? e0 / den : 0.5;
            // A moved position that advances far faster than the taps jumps across a depth step,
            // over a gap the near side uncovered: interpolating there would stretch the step's own
            // column (the object's border) across the gap, a different colour per row. Such a
            // crossing counts as the background beside the step, a little away from the edge;
            // between JUMP_LO and JUMP_HI as a blend, so soft depth edges don't flicker
            // between the two from one pixel to the next.
            // The jump is read across a fixed span around the crossing, not between the two taps:
            // the taps sit at a different phase for every output pixel, and would call the same
            // ramp a surface here and a gap next door. In taps, so every strength draws the line
            // at the same width of uncovered background.
            float xc = mix(x0, x1, t);
            float span = max(GRAD_SPAN, stepX);
            float dl = depthAt(xc - span);
            float dr = depthAt(xc + span);
            float dc = mix(d0, d1, t);
            float onNear = (dc - min(dl, dr)) / max(abs(dr - dl), 1e-3);
            float g = smoothstep(JUMP_LO, JUMP_HI, uShift * (dr - dl) / stepX)
                * (1.0 - smoothstep(ON_NEAR_LO, ON_NEAR_HI, onNear));
            float d = mix(dc, min(dl, dr), g);
            if (d > nearest) {
                nearest = d;
                surf = xc;
                fill = dl < dr ? xc - span - FILL_MARGIN : xc + span + FILL_MARGIN;
                gap = g;
            }
        }
        x0 = x1; d0 = d1; e0 = e1;
    }
    vec4 c = vec4(0.0);
    if (gap < 1.0) c = texture2D(sTex, (uSt * vec4(clamp(surf, 0.0, 1.0), vPic.y, 0.0, 1.0)).xy);
    if (gap > 0.0) {
        // A gap is filled from one column: soften it over a few rows so it doesn't streak.
        vec2 uv = (uSt * vec4(clamp(fill, 0.0, 1.0), vPic.y, 0.0, 1.0)).xy;
        vec2 dy = (uSt * vec4(0.0, FILL_ROWS, 0.0, 0.0)).xy;
        c = mix(c, 0.25 * texture2D(sTex, uv - dy) + 0.5 * texture2D(sTex, uv) + 0.25 * texture2D(sTex, uv + dy), gap);
    }
    gl_FragColor = toSdr(c);
}
"""

    // Joint bilateral upsampling of the model's low-resolution depth against the current frame:
    // average a 5x5 neighbourhood of depth texels, weighting each by how close in colour the
    // picture is there to the picture at this pixel. Depth edges then follow the edges of the
    // picture instead of the blurry, blocky ones of a bilinearly scaled map, which is what made
    // silhouettes jagged and smeared at the stronger settings. Output in picture coordinates
    // (origin bottom-left), so the stereo pass reads it like the picture.
    const val FRAGMENT_DEPTH_GUIDE = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vPic;
uniform samplerExternalOES sTex;
uniform sampler2D uDepth;   // model output, first row = top of the picture
uniform mat4 uSt;
uniform vec2 uTexel;        // one depth texel, in picture units
uniform int uDebug;         // 1: plain bilinear depth, to compare
uniform int uPin;           // 1: pin static overlays to the screen plane (game profile)
uniform int uPinView;       // debug: 1 still, 2 overlay edges, 3 pin weight
uniform sampler2D uMotion;  // pin mask (FRAGMENT_PIN_MASK), picture coordinates
uniform int uWarp;          // 1: read the depth where the picture was when the model saw it
uniform sampler2D uFlow;    // FRAGMENT_FLOW: 0..1 encodes -uFlowRange..+uFlowRange, picture coordinates
uniform vec2 uFlowRange;
// A window whose depths span less than EDGE_RANGE is flat: the plain weighted average. From twice
// that, if its depths fall into two groups well apart (a step, not a slope: SPLIT_GAP of the span
// between the groups' means), the side the colour matches is taken (within EDGE_SOFT of a tie, a
// blend of both); in between, a blend of the two answers.
const float EDGE_RANGE = 0.08;
const float SPLIT_GAP_LO = 0.55;
const float SPLIT_GAP_HI = 0.75;
const float EDGE_SOFT = 0.15;
// Ties go to the near side: an object's antialiased border then moves with the object, instead of
// staying behind as streaks of its colour in the uncovered background.
const float EDGE_NEAR_BIAS = 0.2;

vec3 colorAt(vec2 pic) { return texture2D(sTex, (uSt * vec4(pic, 0.0, 1.0)).xy).rgb; }

float refined(vec2 off) {
    if (uDebug == 1) return texture2D(uDepth, vec2(vPic.x + off.x, 1.0 - vPic.y - off.y)).r;
    vec3 c0 = colorAt(vPic);
    float dv[25];
    float wv[25];
    float sum = 0.0;
    float wsum = 0.0;
    float lo = 1.0;
    float hi = 0.0;
    for (int y = -2; y <= 2; y++) {
        for (int x = -2; x <= 2; x++) {
            vec2 pic = vPic + vec2(float(x), float(y)) * uTexel;
            vec3 dc = colorAt(pic) - c0;
            float w = exp(-120.0 * dot(dc, dc) - 0.7 * float(x * x + y * y));
            float d = texture2D(uDepth, vec2(pic.x + off.x, 1.0 - pic.y - off.y)).r;
            // Indexed by the loop indices themselves: GLSL ES 1.00 allows nothing else.
            dv[(y + 2) * 5 + x + 2] = d;
            wv[(y + 2) * 5 + x + 2] = w;
            sum += w * d;
            wsum += w;
            lo = min(lo, d);
            hi = max(hi, d);
        }
    }
    float mean = sum / wsum;
    // Across a depth edge that average is a ramp of in-between depths, which the view synthesis
    // stretches into streaks. There, split the window at the middle of its range and take the side
    // whose colours match this pixel better: the edge then follows the picture's edge as a step.
    // A smooth slope is not split: its middle row would fall to either side by rounding, and the
    // depth would jump by half the window's span from one pixel to the next.
    if (hi - lo < EDGE_RANGE) return mean;
    float mid = 0.5 * (lo + hi);
    float wn = 0.0;
    float dn = 0.0;
    float wf = 0.0;
    float df = 0.0;
    for (int i = 0; i < 25; i++) {
        if (dv[i] > mid) { wn += wv[i]; dn += wv[i] * dv[i]; } else { wf += wv[i]; df += wv[i] * dv[i]; }
    }
    float near = dn / max(wn, 1e-6);
    float far = df / max(wf, 1e-6);
    float a = smoothstep(0.5 - EDGE_NEAR_BIAS - EDGE_SOFT, 0.5 - EDGE_NEAR_BIAS + EDGE_SOFT, wn / (wn + wf));
    float split = smoothstep(EDGE_RANGE, 2.0 * EDGE_RANGE, hi - lo) * smoothstep(SPLIT_GAP_LO, SPLIT_GAP_HI, (near - far) / (hi - lo));
    return mix(mean, mix(far, near, a), split);
}

void main() {
    // The depth map lags the picture by a few frames: what is at vPic now was at vPic + off then.
    vec2 off = uWarp == 1 ? (texture2D(uFlow, vPic).rg * 2.0 - 1.0) * uFlowRange : vec2(0.0);
    float d = refined(off);
    if (uPinView == 4) d = 0.5 + off.x / (2.0 * uFlowRange.x);
    if (uPinView == 5) d = 0.6 * d + 0.4 * dot(colorAt(vPic), vec3(0.299, 0.587, 0.114));
    if (uPin == 1) {
        // Pinned: a static overlay's edges and the still area they frame (FRAGMENT_PIN_MASK).
        vec3 m = texture2D(uMotion, vPic).rgb;
        float weight = m.r;
        if (uPinView == 1) d = m.b; else if (uPinView == 2) d = m.g; else if (uPinView == 3) d = weight;
        else if (uPinView == 0) d = mix(d, 0.5, weight);
    }
    gl_FragColor = vec4(vec3(d), 1.0);
}
"""

    // Motion map update: running average of how much each thumbnail pixel changed since the last
    // frame (luma-weighted RGB distance), at ~0.08 per frame (a second or two of memory at 60 fps).
    const val FRAGMENT_MOTION = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uCur;
uniform sampler2D uPrev;
uniform sampler2D uMotion;
uniform vec2 uTexel;

void main() {
    vec3 c = texture2D(uCur, vUv).rgb;
    float diff = length(c - texture2D(uPrev, vUv).rgb);
    // Detail: the largest step to a neighbour; flat areas (sky, walls) have none.
    float detail = max(
        max(length(c - texture2D(uCur, vUv + vec2(uTexel.x, 0.0)).rgb), length(c - texture2D(uCur, vUv - vec2(uTexel.x, 0.0)).rgb)),
        max(length(c - texture2D(uCur, vUv + vec2(0.0, uTexel.y)).rgb), length(c - texture2D(uCur, vUv - vec2(0.0, uTexel.y)).rgb)));
    vec2 m = texture2D(uMotion, vUv).rg;
    gl_FragColor = vec4(mix(m, vec2(diff, detail), 0.08), 0.0, 1.0);
}
"""

    // Pin mask while the picture as a whole moves: g = an overlay's edges and text (still and
    // detailed), b = still at all, r = pinned: an edge, or still and framed by edges on all four
    // sides (a HUD panel's flat interior; a still sky has the picture's border on some side).
    const val FRAGMENT_PIN_MASK = """
precision highp float;
varying vec2 vUv;
uniform sampler2D uMotion;
uniform vec2 uTexel;

float still(vec2 m, float global) { return 1.0 - smoothstep(global * 0.1, global * 0.3, m.r); }

// Walks from this texel along dir (in texels) through still area: 1 when it meets an overlay edge first.
float framed(vec2 dir, float global) {
    // No break or early return: this GPU's compiler skipped every other step with them.
    float hit = 0.0;
    float open = 1.0;
    for (int i = 1; i <= 48; i++) {
        vec2 m = texture2D(uMotion, (floor(gl_FragCoord.xy) + 0.5 + dir * float(i)) * uTexel).rg;
        float s = still(m, global);
        float edge = step(0.5, s * smoothstep(0.08, 0.2, m.g));
        hit = max(hit, open * edge);
        open *= step(0.5, s) * (1.0 - edge);
    }
    return hit;
}

void main() {
    float global = texture2D(uMotion, vUv, 10.0).r;
    float moving = smoothstep(0.01, 0.03, global);
    vec2 m = texture2D(uMotion, vUv).rg;
    float s = still(m, global);
    float e = s * smoothstep(0.08, 0.2, m.g);
    float inside = 0.0;
    // Up to 48 texels each way: panels up to ~40% of the picture across.
    if (moving > 0.0 && e < 0.5 && s > 0.5)
        inside = s * step(3.5, framed(vec2(1.0, 0.0), global) + framed(vec2(-1.0, 0.0), global)
                             + framed(vec2(0.0, 1.0), global) + framed(vec2(0.0, -1.0), global));
    // Only firm edges: a floor's lines along the pan look half still and stay as the model sees them.
    gl_FragColor = vec4(moving * max(smoothstep(0.5, 0.8, e), inside), moving * e, moving * s, 1.0);
}
"""

    // Depth warp, block motion: for each 8x8 block of the current thumbnail, the offset into the
    // thumbnail of the depth map's frame where an 8x8 window around it matches best in luma (sum
    // of absolute differences over 4x4 samples, each on a texel corner so it averages 2x2, plus
    // a small cost per texel of motion so flat areas, which match anywhere, stay put). Coarse
    // pass in 2-texel steps over the whole range, then 1-texel steps around the winner.
    // Encoded 0..1 for -range..+range.
    const val FRAGMENT_FLOW = """
precision highp float;
uniform sampler2D uCur;
uniform sampler2D uKey;
uniform vec2 uTexel;        // one thumbnail texel

const int RX = $FLOW_RX;
const int RY = $FLOW_RY;
const vec3 LUMA = vec3(0.299, 0.587, 0.114);

vec2 centre;
float c[16];

vec2 tap(int k) { return vec2(float(k - (k / 4) * 4) * 2.0 - 3.0, float(k / 4) * 2.0 - 3.0); }

float cost(vec2 d) {
    float sad = 0.02 * (abs(d.x) + abs(d.y));
    for (int k = 0; k < 16; k++)
        sad += abs(dot(texture2D(uKey, centre + (tap(k) + d) * uTexel).rgb, LUMA) - c[k]);
    return sad;
}

void main() {
    centre = (floor(gl_FragCoord.xy) * 8.0 + 4.0) * uTexel;
    for (int k = 0; k < 16; k++) c[k] = dot(texture2D(uCur, centre + tap(k) * uTexel).rgb, LUMA);
    // No break anywhere: this GPU's compiler mishandles loops that leave early.
    float best = 1e9;
    vec2 bestD = vec2(0.0);
    for (int dy = -RY / 2; dy <= RY / 2; dy++) {
        for (int dx = -RX / 2; dx <= RX / 2; dx++) {
            vec2 d = vec2(float(dx), float(dy)) * 2.0;
            float sad = cost(d);
            float better = step(sad, best - 1e-6);
            best = mix(best, sad, better);
            bestD = mix(bestD, d, better);
        }
    }
    vec2 coarse = bestD;
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            vec2 d = clamp(coarse + vec2(float(dx), float(dy)), -vec2(float(RX), float(RY)), vec2(float(RX), float(RY)));
            float sad = cost(d);
            float better = step(sad, best - 1e-6);
            best = mix(best, sad, better);
            bestD = mix(bestD, d, better);
        }
    }
    gl_FragColor = vec4(bestD.x / float(2 * RX) + 0.5, bestD.y / float(2 * RY) + 0.5, 0.0, 1.0);
}
"""

    // The depth model's input tensor, prepared on the GPU. GLSL ES 3.00 for integer
    // texel addressing (texelFetch) and a float output. The target is RGBA32F, uRowTexels wide;
    // texel (x, y) holds tensor elements k .. k+3, k = 4 * (y * uRowTexels + x), so reading the
    // target back row by row gives the tensor in order. Element k is channel c of picture pixel
    // p: planar [3, H, W] (k = c*W*H + p) or interleaved [H, W, 3] (k = 3p + c); its value is
    // (picture / 255 - mean) / std, as DepthEngine.infer computes it on the CPU path.
    const val VERTEX_PREP = """#version 300 es
in vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""

    const val FRAGMENT_PREP = """#version 300 es
precision highp float;
precision highp int;
uniform highp sampler2D uSrc;   // the picture at the model's size, row 0 = top of the picture
uniform ivec2 uSize;            // model input width, height
uniform int uRowTexels;         // width of this target
uniform int uPlanar;            // 1: [3, H, W], 0: [H, W, 3]
uniform vec3 uMean;
uniform vec3 uInvStd;
out vec4 outColor;

void main() {
    ivec2 t = ivec2(gl_FragCoord.xy);
    int k = 4 * (t.y * uRowTexels + t.x);
    // Split the texel's first element into channel and pixel once (integer division is slow on
    // the GPU), then step to the next three.
    int c;
    int p;
    if (uPlanar == 1) { int px = uSize.x * uSize.y; c = k / px; p = k - c * px; } else { p = k / 3; c = k - p * 3; }
    int y = p / uSize.x;
    int x = p - y * uSize.x;
    vec4 o = vec4(0.0);
    for (int i = 0; i < 4; i++) {
        if (c <= 2 && y < uSize.y) {  // the target's last texels run past the tensor
            vec3 v = (texelFetch(uSrc, ivec2(x, y), 0).rgb - uMean) * uInvStd;
            o[i] = c == 0 ? v.r : (c == 1 ? v.g : v.b);
        }
        if (uPlanar == 1) {
            x++;
            if (x == uSize.x) { x = 0; y++; if (y == uSize.y) { y = 0; c++; } }
        } else {
            c++;
            if (c == 3) { c = 0; x++; if (x == uSize.x) { x = 0; y++; } }
        }
    }
    outColor = o;
}
"""

    // Full-screen quad in output coordinates, for passes that read an offscreen buffer.
    const val VERTEX_SCREEN = """
attribute vec2 aPos;
varying vec2 vUv;
void main() {
    gl_Position = vec4(aPos, 0.0, 1.0);
    vUv = aPos * 0.5 + 0.5;
}
"""

    // HUD pass 0c (issue #3): the picture copied once into a 2D texture at its own size, with its
    // luma in A. The ink pass reads it 49 times per pixel; from the external texture each read
    // went through the SurfaceTexture matrix, and the 32 stroke taps need only the luma.
    const val FRAGMENT_HUD_COPY = """
#extension GL_OES_EGL_image_external : require
precision highp float;
varying vec2 vPic;
uniform samplerExternalOES sTex;
uniform mat4 uSt;
void main() {
    vec3 c = texture2D(sTex, (uSt * vec4(vPic, 0.0, 1.0)).xy).rgb;
    gl_FragColor = vec4(c, dot(c, vec3(0.299, 0.587, 0.114)));
}
"""

    // HUD pass 1, "ink": how much each pixel stands out from its surroundings (two rings, 2.5
    // and 6 source pixels out), on the foreground side only. On a dark surrounding the
    // foreground is what is brighter, on a light one (web pages) what is darker; without that
    // sign the background pixels hugging every letter would count too and text would bloat into
    // blobs. A stroke thinner than the rings, i.e. text and icon lines, stands out along its
    // whole width, so it comes out solid; inside a large shape the surroundings match, so only a
    // band just inside its border survives, which is the outline. Wider strokes (headlines) are
    // caught by a second, two-sided test below. A smaller unsigned colour term keeps edges
    // between colours of equal brightness. G carries brightness for the tint.
    const val FRAGMENT_HUD_INK = """
precision highp float;
varying vec2 vPic;
uniform sampler2D uSrc;     // the picture with its luma in A (FRAGMENT_HUD_COPY), picture coordinates
uniform vec2 uTexel;        // one source pixel, in picture units
uniform sampler2D uPol;     // foreground polarity at 1/8 size (see FRAGMENT_HUD_POLARITY)
uniform vec2 uOutSize;      // output size in pixels, to address uPol from gl_FragCoord

const vec3 LUMA = vec3(0.299, 0.587, 0.114);
vec3 at(vec2 p) { return texture2D(uSrc, p).rgb; }
float lumAt(vec2 p) { return texture2D(uSrc, p).a; }

void main() {
    vec3 c = at(vPic);
    vec3 around = vec3(0.0);
    for (int i = 0; i < 8; i++) {
        float a = float(i) * 0.785398;
        vec2 d = vec2(cos(a), sin(a)) * uTexel;
        around += at(vPic + d * 2.5) + at(vPic + d * 6.0);
    }
    around /= 16.0;
    float lc = dot(c, LUMA);
    float la = dot(around, LUMA);
    // Which side is foreground: +1 on a dark background (brighter is ink), -1 on a light one,
    // weaker only where it is a close call. Precomputed at 1/8 size by FRAGMENT_HUD_POLARITY and
    // read smoothly; a per-pixel estimate flipped inside big bold digits and lit up gaps in patches.
    vec4 pol = texture2D(uPol, gl_FragCoord.xy / uOutSize);
    float polarity = pol.r * 2.0 - 1.0;
    // Text on a filled shape (pol.a, signed around 0.5) overrides the vote for the label itself:
    // the shape is the background of its own label, whatever the page around the shape is.
    float local = pol.a * 2.0 - 1.0;
    float localAmount = clamp((abs(local) - 0.02) / 0.98, 0.0, 1.0);
    float label = max(0.0, 2.0 * localAmount - 1.0);
    float nearLabel = min(1.0, 2.0 * localAmount);
    float edgePolarity = mix(polarity, sign(local), label);
    float lumaInk = max(0.0, edgePolarity * (lc - la));
    // Chroma only (colour with its brightness removed): grey differences, such as the anti-aliased
    // edges of black text, must not count here or they light up the gaps between letters. Around a
    // label the same goes for the shape's own colour: next to white letters a blue button differs
    // from its surroundings in colour as much as the letters do, and every letter came out with a
    // second outline. So not for a pixel on the shape's side of the label that is the more
    // coloured one of the two (an icon next to the label is the other way round and keeps its edge).
    float ownColour = smoothstep(0.0, 0.1, length(c - lc) - length(around - la));
    float chroma = length((c - lc) - (around - la))
        * (1.0 - label * ownColour * smoothstep(0.02, 0.10, edgePolarity * (la - lc)));
    float ink = smoothstep(0.05, 0.18, lumaInk + 0.5 * chroma);

    // Solid strokes: along some axis, the pixels r away on both sides are background. True across
    // the whole width of a stroke up to about 20 px, so headlines and big digits come out filled
    // like small text; next to the border of a large shape only one side is background, so that
    // stays an outline. Only for neutral colours: headlines are black, white or grey, while the
    // drawings inside colourful icons would otherwise fill up and the icons stop being outlines.
    float stroke = 0.0;
    for (int i = 0; i < 4; i++) {
        float a = float(i) * 0.785398;
        vec2 d = vec2(cos(a), sin(a)) * uTexel;
        for (int k = 0; k < 4; k++) {
            float r = k == 0 ? 4.0 : (k == 1 ? 8.0 : (k == 2 ? 13.0 : 19.0));
            float s1 = polarity * (lc - lumAt(vPic + d * r));
            float s2 = polarity * (lc - lumAt(vPic - d * r));
            stroke = max(stroke, min(s1, s2));
        }
    }
    float saturation = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
    float neutral = 1.0 - smoothstep(0.15, 0.35, saturation);
    // Kept in its own channel: the composite pass draws it at its own opacity, so wide strokes can
    // be a translucent fill while edges and small text stay at full strength.
    // None around a label whose shape the vote takes for foreground (or cannot decide about):
    // between the dark letters and the dark page beyond its border, a light button passes for a
    // thick light stroke, which filled the gaps between the letters and left ghost copies of the
    // text above and below it. Where the vote agrees with the label nothing changes.
    float notStroke = nearLabel * clamp(1.0 - 2.0 * sign(local) * polarity, 0.0, 1.0);
    float strokeInk = smoothstep(0.10, 0.25, stroke) * neutral * (1.0 - notStroke);
    // The tint is the pixel's brightness, except for the page itself: in a large light area
    // (pol.b), whatever is as bright as the page there (pol.g) gets none. A white page would
    // otherwise lay a veil of tint over the whole view, and on the glasses that hides the room.
    // Anything darker than the page (pictures, darker cards) keeps its tint, and so does a bright
    // shape that is not large (buttons, icons, small cards).
    float isPage = pol.b * smoothstep(pol.g - 0.12, pol.g - 0.02, lc);
    // B carries the stroke fill in its upper three quarters and, in the lowest quarter, whether
    // the pixel is foreground at all (the brighter side on a dark background, the darker on a light
    // one). The composite pass needs that to close holes in the fill: where strokes meet, the shape
    // is wider than the test above reaches in every direction, which left dark nicks at the
    // junctions of large digits.
    float fg = max(smoothstep(0.0, 0.2, polarity * (lc - 0.5)) * neutral, smoothstep(0.0, 0.05, strokeInk));
    gl_FragColor = vec4(ink, lc * (1.0 - isPage), 0.25 * fg + 0.75 * strokeInk, edgePolarity * 0.5 + 0.5); // A: polarity, for the debug view
}
"""

    // HUD pass 0a, at 1/8 size: where a line of text sits on a filled shape. The vote of pass 0b
    // looks at ~170 px, and a button is smaller than that: on a dark page the vote takes a light
    // button for foreground (or ties, and flips from row to row), so the button's dark label
    // counted as background and came out as the glowing gaps between its letters. Here a line
    // of text is recognised by what it is at this scale: a band up to 24 px thick, darker (or
    // lighter) than what lies above and below it, that goes on to both sides, in a 40 px window
    // that is mostly one brightness. R: light text on a dark shape, G: dark text on a light one.
    // Pass 0b spreads both a little and hands them to the ink pass, which takes the foreground
    // side from them where they are set.
    const val FRAGMENT_HUD_LOCAL = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uBg;      // the picture at 1/8 size; A is the mean brightness of each 8 px square
uniform vec2 uTexel;        // one texel of uBg

const vec3 LUMA = vec3(0.299, 0.587, 0.114);

vec3 lightShape;    // is the 40 px window around a row a light shape with dark text on it? For the row
vec3 darkShape;     // above (x), this row (y) and the row below (z), each with its own window
float top;          // the brightest and the darkest 8 px square of this row's window
float bottom;

// One column of the line through here, two texels wide (16 px, read halfway between them, so that
// the space between two words is not a gap in the line), dx texels to the side. x: a thin dark
// band on a light shape, y: a thin light band on a dark one, z and w: nothing but the light or
// the dark shape itself.
vec4 column(float dx) {
    float v[9];
    for (int j = 0; j < 9; j++) {
        v[j] = texture2D(uBg, vUv + vec2(dx * uTexel.x, float(j - 4) * uTexel.y)).a;
    }
    vec4 c = vec4(0.0);
    for (int k = 3; k <= 5; k++) {
        // A band up to three texels thick: what lies two texels above and two or three below (or
        // the other way round) is on the other side of it.
        float brighter = max(min(v[k + 2], v[k - 2]), max(min(v[k + 2], v[k - 3]), min(v[k + 3], v[k - 2])));
        float darker = min(max(v[k + 2], v[k - 2]), min(max(v[k + 2], v[k - 3]), max(v[k + 3], v[k - 2])));
        c.x = max(c.x, lightShape[k - 3] * smoothstep(0.05, 0.12, brighter - v[k]));
        c.y = max(c.y, darkShape[k - 3] * smoothstep(0.05, 0.12, v[k] - darker));
    }
    c.z = lightShape.y * (1.0 - smoothstep(0.05, 0.12, top - min(v[2], min(v[4], v[6]))));
    c.w = darkShape.y * (1.0 - smoothstep(0.05, 0.12, max(v[2], max(v[4], v[6])) - bottom));
    return c;
}

// The line to one side of here: x for dark text, y for light. It has to go on through five
// columns, 8 px apart (48 px), without a break, as text or as the bare shape where a word ends,
// and two of them have to be text. That is what tells a label from the counters of large bold
// digits standing in a row (the gaps between the digits break the line) and from the notch where
// two thick strokes meet (a thin dark band on a light shape too, but a short one). Two letters
// are too short a line for this: "OK" on a button stays as it was.
vec2 line(float direction) {
    vec2 unbroken = vec2(1.0);
    vec2 run = vec2(0.0);
    vec2 text = vec2(0.0);
    for (int i = 0; i < 5; i++) {
        vec4 c = column(direction * (float(i) + 0.5));
        unbroken *= max(c.xy, c.zw);
        run += unbroken;
        text += unbroken * c.xy;
    }
    return smoothstep(4.0, 5.0, run) * smoothstep(1.0, 2.0, text);
}

void main() {
    float w[35];
    vec3 hi = vec3(0.0);
    vec3 lo = vec3(1.0);
    vec3 rough = vec3(0.0);
    for (int y = 0; y < 7; y++) {
        vec3 inside = vec3(y <= 4 ? 1.0 : 0.0, (y >= 1 && y <= 5) ? 1.0 : 0.0, y >= 2 ? 1.0 : 0.0);
        for (int x = 0; x < 5; x++) {
            vec4 t = texture2D(uBg, vUv + vec2(float(x - 2), float(y - 3)) * uTexel);
            w[y * 5 + x] = t.a;
            hi = max(hi, inside * t.a);
            lo = min(lo, mix(vec3(1.0), vec3(t.a), inside));
            // How far the one sample in the middle of an 8 px square is from the square's mean.
            rough += inside * abs(dot(t.rgb, LUMA) - t.a);
        }
    }
    lightShape = vec3(0.0);
    darkShape = vec3(0.0);
    vec3 below = vec3(0.0);
    vec3 above = vec3(0.0);
    for (int y = 0; y < 7; y++) {
        vec3 inside = vec3(y <= 4 ? 1.0 : 0.0, (y >= 1 && y <= 5) ? 1.0 : 0.0, y >= 2 ? 1.0 : 0.0);
        for (int x = 0; x < 5; x++) {
            vec3 l = (vec3(w[y * 5 + x]) - lo) / max(hi - lo, vec3(0.02));
            lightShape += inside * smoothstep(0.55, 0.75, l);
            darkShape += inside * (1.0 - smoothstep(0.25, 0.45, l));
            below += inside * (hi - w[y * 5 + x]);
            above += inside * (w[y * 5 + x] - lo);
        }
    }
    // The shape itself: at least half of the window is one brightness, and the rest is all on one
    // side of it. (A window of one brightness throughout holds no text; without the first factor
    // it would pass as a shape of either kind.)
    vec3 contrast = smoothstep(0.05, 0.12, hi - lo);
    lightShape = contrast * smoothstep(0.50, 0.60, lightShape / 25.0);
    darkShape = contrast * smoothstep(0.50, 0.60, darkShape / 25.0);
    // Text: what is not the shape is finer than 8 px, so a square's mean says little about the
    // sample in its middle. Thick strokes close together also leave a mostly light window with
    // dark in it, but that is solid at this scale.
    lightShape *= smoothstep(0.28, 0.40, rough / max(below, vec3(0.05)));
    darkShape *= smoothstep(0.28, 0.40, rough / max(above, vec3(0.05)));
    top = hi.y;
    bottom = lo.y;

    vec2 here = min(line(-1.0), line(1.0));
    gl_FragColor = vec4(here.y, here.x, 0.0, 1.0);
}
"""

    // HUD pass 0b, at 1/8 size: which side is foreground around each point, by majority vote.
    // The background is what covers most of the ~150 px around a point (a median, not an
    // average): big white digits or icon discs cover maybe a third of their surroundings, so
    // the dark panel still wins and they stay foreground; a dark toolbar covers most of its own
    // surroundings, so it counts as background and its text is foreground; a white page wins
    // everywhere on it. Averages failed exactly there: a large bright object dominated its own
    // average and became its own background, and its fill and outline broke up.
    const val FRAGMENT_HUD_POLARITY = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uBg;      // the picture at 1/8 size
uniform sampler2D uLocal;   // lines of text on filled shapes (see FRAGMENT_HUD_LOCAL)
uniform vec2 uTexel;        // one texel of uBg

const vec3 LUMA = vec3(0.299, 0.587, 0.114);

void main() {
    float dark = 0.0;
    float lightSum = 0.0;
    float around = 0.0;
    for (int y = -3; y <= 3; y++) {
        for (int x = -3; x <= 3; x++) {
            vec2 p = vUv + vec2(float(x), float(y)) * 3.0 * uTexel;  // 7x7 grid, 24 px steps at full size
            float l = dot(texture2D(uBg, p).rgb, LUMA);
            float isDark = step(l, 0.5);
            dark += isDark;
            lightSum += l * (1.0 - isDark);
            // The same spot blurred to the grid's spacing: together the taps average the whole window.
            around += dot(texture2D(uBg, p, 1.6).rgb, LUMA);
        }
    }
    // G: how bright the light side is here, i.e. the brightness of the page where a light page is
    // the background (white, or the light grey some pages use).
    float page = lightSum / max(49.0 - dark, 1.0);
    // B: how much this is a large light area, from the average brightness of the window (the
    // blurred taps: smooth, where the vote steps as its grid crosses an edge, which striped the
    // tint of a button). A page reaches 1 even under body text; a button, a list row or a card
    // under ~130 px stays at 0 and keeps its tint. The ink pass takes the tint off whatever is as
    // bright as G where B says page.
    float large = smoothstep(0.6, 0.8, around / 49.0);
    dark /= 49.0;
    // A: text on a filled shape, signed around 0.5 (above: light text on a dark shape, below: dark
    // text on a light one). Pass 0a marks a line except for its ends; the label itself is that
    // carried 36 px to both sides (no further, or it reaches the outline at the end of a short
    // button) and is the upper half of the magnitude. The lower half reaches 24 px further up and
    // down and 60 px to the sides: there the stroke test of the ink pass would take the shape
    // between the label and its own border for a thick stroke.
    vec2 label = vec2(0.0);
    vec2 reach = vec2(0.0);
    for (int y = -2; y <= 2; y++) {
        for (int x = -5; x <= 5; x++) {
            vec2 t = texture2D(uLocal, vUv + vec2(float(x), float(y)) * 1.5 * uTexel).rg;
            reach = max(reach, t);
            if (y == 0 && x >= -3 && x <= 3) label = max(label, t);
        }
    }
    // R: 1 = mostly dark (polarity +1), 0 = mostly light (polarity -1), 0.5 = a tie.
    float vote = smoothstep(0.35, 0.65, dark);
    // Both kinds can be found at one place: under a white label on a blue button, the strip of
    // button between the label and a white page is itself a thin dark band between two light
    // things. The one that says what the vote says anyway gives way to the other.
    vec2 agrees = vec2(vote, 1.0 - vote);
    label *= 1.0 - label.gr * agrees;
    reach *= 1.0 - reach.gr * agrees;
    gl_FragColor = vec4(vote, page, large, 0.5 + 0.25 * (label.r - label.g + reach.r - reach.g));
}
"""

    // HUD pass 2: one colour only. Ink at full strength, a halo from the ink's mipmaps (a smooth
    // blur for free; a ring of point samples left dotted copies of every stroke), and the
    // original brightness as a faint tint so fills don't vanish completely. The halo fades where
    // ink is dense, i.e. text: there it would only fill the gaps between letters; isolated
    // outlines keep it. Black is transparent on the glasses, so everything else lets the world through.
    const val FRAGMENT_HUD_COMPOSITE = """
precision mediump float;
varying vec2 vUv;
uniform sampler2D uInk;     // mipmapped
uniform vec3 uColor;
uniform float uFill;
uniform float uGlow;
uniform float uStroke;      // opacity of the wide-stroke fill (headlines, big digits, thick glyphs)
uniform int uDebug;         // 1: show the foreground polarity (white = dark background, black = light)
uniform vec2 uTexel;        // one output pixel

// The stroke fill out of the ink pass's B channel (its lowest quarter only says "foreground").
float strokeOf(float b) { return clamp((b - 0.25) / 0.75, 0.0, 1.0); }

void main() {
    if (uDebug == 1) { gl_FragColor = vec4(vec3(texture2D(uInk, vUv, -8.0).a), 1.0); return; }
    vec3 s = texture2D(uInk, vUv, -8.0).rgb;           // base level, unblurred
    float near = texture2D(uInk, vUv, 1.5).r;           // ~3 px blur
    float wide = texture2D(uInk, vUv, 3.0).r;           // ~8 px blur, also the local ink density
    float halo = 0.6 * near + 0.4 * wide;
    halo *= 1.0 - smoothstep(0.12, 0.35, wide);
    // Close holes in the stroke fill: a foreground pixel the stroke test missed, with stroke fill
    // around it (four blurred taps, 8 px out on the diagonals: about 30 px across and the same
    // whichever way the mip grid falls). That is a junction of strokes, or the strip along the
    // edge of a slanted stroke: the test reaches 19 px along four axes, less across a stroke that
    // lies between two of them, so on a stroke over 20 px wide its fill stops 2 to 3 px short of
    // the outline and left a thin dark streak. The strip has the fill on one side only and the
    // page on the other, so about a sixth of what surrounds it has to be fill for it to count,
    // not a quarter. The inside of a large shape has no fill around it and stays an outline, and
    // a gap between letters is not foreground.
    vec2 o = uTexel * 8.0;
    float around = strokeOf(0.25 * (texture2D(uInk, vUv + o, 3.0).b + texture2D(uInk, vUv - o, 3.0).b
        + texture2D(uInk, vUv + vec2(o.x, -o.y), 3.0).b + texture2D(uInk, vUv + vec2(-o.x, o.y), 3.0).b));
    float stroke = max(strokeOf(s.b), step(0.2, s.b) * smoothstep(0.14, 0.30, around));
    float level = max(max(s.r, halo * uGlow * 1.6), stroke * uStroke) + s.g * uFill;
    gl_FragColor = vec4(uColor * clamp(level, 0.0, 1.0), 1.0);
}
"""
}
