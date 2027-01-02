package dev.nargarnd.xrbuddy.media

import android.opengl.GLES20
import java.nio.FloatBuffer

/** Attribute and uniform handles of one linked program. */
internal class GlProgram(vs: String, fs: String) {
    val id = StereoGl.linkProgram(vs, fs)
    val aPos = GLES20.glGetAttribLocation(id, "aPos")
    val uScale = GLES20.glGetUniformLocation(id, "uScale")
    val uCrop = GLES20.glGetUniformLocation(id, "uCrop")
    val uSt = GLES20.glGetUniformLocation(id, "uSt")
    val uHdr = GLES20.glGetUniformLocation(id, "uHdr")
    val uPeak = GLES20.glGetUniformLocation(id, "uPeakNits")
    val uDepth = GLES20.glGetUniformLocation(id, "uDepth")
    val uShift = GLES20.glGetUniformLocation(id, "uShift")
    val uShowDepth = GLES20.glGetUniformLocation(id, "uShowDepth")
    val uTaps = GLES20.glGetUniformLocation(id, "uTaps")
    val uTexel = GLES20.glGetUniformLocation(id, "uTexel")
    val uInk = GLES20.glGetUniformLocation(id, "uInk")
    val uColor = GLES20.glGetUniformLocation(id, "uColor")
    val uFill = GLES20.glGetUniformLocation(id, "uFill")
    val uGlow = GLES20.glGetUniformLocation(id, "uGlow")
    val uStroke = GLES20.glGetUniformLocation(id, "uStroke")
    val uBg = GLES20.glGetUniformLocation(id, "uBg")
    val uOutSize = GLES20.glGetUniformLocation(id, "uOutSize")
    val uDebug = GLES20.glGetUniformLocation(id, "uDebug")
    val uPol = GLES20.glGetUniformLocation(id, "uPol")
    val uLocal = GLES20.glGetUniformLocation(id, "uLocal")
    val uSrc = GLES20.glGetUniformLocation(id, "uSrc")
    val uCur = GLES20.glGetUniformLocation(id, "uCur")
    val uPrev = GLES20.glGetUniformLocation(id, "uPrev")
    val uMotion = GLES20.glGetUniformLocation(id, "uMotion")
    val uPin = GLES20.glGetUniformLocation(id, "uPin")
    val uPinView = GLES20.glGetUniformLocation(id, "uPinView")
    val uKey = GLES20.glGetUniformLocation(id, "uKey")
    val uFlow = GLES20.glGetUniformLocation(id, "uFlow")
    val uWarp = GLES20.glGetUniformLocation(id, "uWarp")
    val uFlowRange = GLES20.glGetUniformLocation(id, "uFlowRange")

    /**
     * Makes this the current program, with what every pass that draws the picture itself needs: [st],
     * the SurfaceTexture's matrix, the HDR values of [f] and the corners in [quad]. The picture is on unit 0.
     */
    fun use(f: StereoFrame, st: FloatArray, quad: FloatBuffer) {
        GLES20.glUseProgram(id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glUniformMatrix4fv(uSt, 1, false, st, 0)
        GLES20.glUniform1i(uHdr, f.hdr.ordinal)
        GLES20.glUniform1f(uPeak, f.peakNits)
        GLES20.glEnableVertexAttribArray(aPos)
        GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
    }
}

/** The GL calls that [StereoView] and [HudPasses] share. GL thread only. */
internal object StereoGl {
    fun genTexture2D(): Int {
        val id = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        linearClamp(GLES20.GL_TEXTURE_2D)
        return id
    }

    fun linearClamp(target: Int) {
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    }

    fun linkProgram(vs: String, fs: String): Int {
        val v = compile(GLES20.GL_VERTEX_SHADER, vs)
        val f = try { compile(GLES20.GL_FRAGMENT_SHADER, fs) } catch (e: IllegalStateException) { GLES20.glDeleteShader(v); throw e }
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glLinkProgram(p)
        // The linked program needs them no more: they go now, not with the context.
        for (s in intArrayOf(v, f)) { GLES20.glDetachShader(p, s); GLES20.glDeleteShader(s) }
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) { val why = GLES20.glGetProgramInfoLog(p); GLES20.glDeleteProgram(p); error("link failed: $why") }
        return p
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { val why = GLES20.glGetShaderInfoLog(s); GLES20.glDeleteShader(s); error("compile failed: $why") }
        return s
    }
}
