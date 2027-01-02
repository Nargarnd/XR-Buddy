package dev.nargarnd.xrbuddy.media

import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Size
import java.nio.FloatBuffer

/**
 * The passes of HUD mode ([HudStyle]), with their programs, textures and framebuffers. [StereoView]'s
 * renderer owns it and calls it on the GL thread only. Nothing is made until it is needed: the programs
 * in [build], at the first HUD picture, and the buffers in [draw].
 *
 * [quad] holds the corners of the full-screen quad, [stMatrix] the SurfaceTexture's matrix, which the
 * renderer writes anew for every frame.
 */
internal class HudPasses(private val quad: FloatBuffer, private val stMatrix: FloatArray) {
    private lateinit var ink: GlProgram
    private lateinit var composite: GlProgram
    private lateinit var polarity: GlProgram
    private lateinit var small: GlProgram
    private lateinit var local: GlProgram
    private lateinit var copy: GlProgram

    // The ink pass renders into this offscreen buffer at output size, after a small copy of the
    // picture (1/8 size, mipmapped) gives the background brightness and, in two more buffers of that
    // size, which side is foreground where.
    private var inkFbo = 0
    private var inkTex = 0
    private var inkW = 0
    private var inkH = 0
    private var bgFbo = 0
    private var bgTex = 0
    private var bgW = 0
    private var bgH = 0
    private var polFbo = 0
    private var polTex = 0
    private var localFbo = 0
    private var localTex = 0
    // Issue #3: the picture copied once per frame into a 2D texture at its own size, with its
    // luma in A, so the ink pass's 49 reads per pixel are plain 2D reads.
    private var srcFbo = 0
    private var srcTex = 0
    private var srcW = 0
    private var srcH = 0

    /** Builds the programs with [program] (vertex shader, fragment shader), which throws where the driver refuses one. */
    fun build(program: (String, String) -> GlProgram) {
        ink = program(StereoShaders.VERTEX_PICTURE, StereoShaders.FRAGMENT_HUD_INK)
        composite = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_HUD_COMPOSITE)
        polarity = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_HUD_POLARITY)
        small = program(StereoShaders.VERTEX, StereoShaders.FRAGMENT_HUD_SMALL)
        local = program(StereoShaders.VERTEX_SCREEN, StereoShaders.FRAGMENT_HUD_LOCAL)
        copy = program(StereoShaders.VERTEX_PICTURE, StereoShaders.FRAGMENT_HUD_COPY)
    }

    /** A new GL context: the buffers of the old one are gone, and [draw] makes them again. */
    fun reset() {
        inkFbo = 0; inkTex = 0; inkW = 0; inkH = 0
        bgFbo = 0; bgTex = 0; bgW = 0; bgH = 0
        polFbo = 0; polTex = 0
        localFbo = 0; localTex = 0
        srcFbo = 0; srcTex = 0; srcW = 0; srcH = 0
    }

    /**
     * HUD: one view over the whole surface, letterboxed to the panel. Pass 1 writes "ink" (how
     * much each pixel stands out from its surroundings) plus its brightness into an offscreen
     * buffer; pass 2 turns that into neon: ink as solid colour, a blurred copy of it as glow,
     * and the brightness as a faint tint.
     *
     * [width] x [height] is the surface, [panelAspect] the panel's own (0 = not known), [src] the
     * size of the picture's buffer where it is known. Every program of [build] must be there.
     */
    fun draw(f: StereoFrame, style: HudStyle, width: Int, height: Int, panelAspect: Float, src: Size?) {
        val viewAspect = panelAspect.takeIf { it > 0f } ?: (width.toFloat() / height)
        val sx = if (f.eyeAspect > viewAspect) 1f else f.eyeAspect / viewAspect
        val sy = if (f.eyeAspect > viewAspect) viewAspect / f.eyeAspect else 1f

        // Pass 0: the picture at 1/8 size, same placement, mipmapped, with the mean brightness
        // of each 8 px square in its alpha. Passes 0a and 0b read it to tell what the
        // background around each point is.
        ensureBgFbo(maxOf(1, width / 8), maxOf(1, height / 8))
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bgFbo)
        GLES20.glViewport(0, 0, bgW, bgH)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        small.use(f, stMatrix, quad)
        GLES20.glUniform2f(small.uScale, sx * f.zoom, sy * f.zoom)
        GLES20.glUniform4f(small.uCrop, 0f, 0f, 1f, 1f)
        GLES20.glUniform2f(small.uTexel, 1f / (src?.width ?: width), 1f / (src?.height ?: height))
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(small.aPos)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bgTex)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)

        // Pass 0a, at the same small size: lines of text on a filled shape (a button's label),
        // where the shape and not the page around it is the background.
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, localFbo)
        GLES20.glViewport(0, 0, bgW, bgH)
        GLES20.glUseProgram(local.id)
        GLES20.glUniform1i(local.uBg, 0)
        GLES20.glUniform2f(local.uTexel, 1f / bgW, 1f / bgH)
        GLES20.glEnableVertexAttribArray(local.aPos)
        GLES20.glVertexAttribPointer(local.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(local.aPos)

        // Pass 0b, at the same small size: foreground polarity by majority vote, where a large
        // light area (a white page) is the background, which gets no tint, and the labels of
        // pass 0a spread to their full extent.
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, polFbo)
        GLES20.glViewport(0, 0, bgW, bgH)
        GLES20.glUseProgram(polarity.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, localTex)
        GLES20.glUniform1i(polarity.uLocal, 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bgTex)
        GLES20.glUniform1i(polarity.uBg, 0)
        GLES20.glUniform2f(polarity.uTexel, 1f / bgW, 1f / bgH)
        GLES20.glEnableVertexAttribArray(polarity.aPos)
        GLES20.glVertexAttribPointer(polarity.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(polarity.aPos)

        // Pass 0c: the picture, once, into a 2D texture at its own size with its luma in A.
        val sw = src?.width ?: width
        val sh = src?.height ?: height
        ensureSrcFbo(sw, sh)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, srcFbo)
        GLES20.glViewport(0, 0, sw, sh)
        // Every texel is drawn: the last frame's copy needn't be loaded into tile memory.
        GLES30.glInvalidateFramebuffer(GLES20.GL_FRAMEBUFFER, 1, intArrayOf(GLES20.GL_COLOR_ATTACHMENT0), 0)
        copy.use(f, stMatrix, quad)
        GLES20.glUniform2f(copy.uScale, 1f, 1f)
        GLES20.glUniform4f(copy.uCrop, 0f, 0f, 1f, 1f)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(copy.aPos)

        // Pass 1: ink, from that copy.
        ensureInkFbo(width, height)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, inkFbo)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        ink.use(f, stMatrix, quad)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, polTex)
        GLES20.glUniform1i(ink.uPol, 1)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
        GLES20.glUniform1i(ink.uSrc, 2)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glUniform2f(ink.uOutSize, width.toFloat(), height.toFloat())
        GLES20.glUniform2f(ink.uScale, sx * f.zoom, sy * f.zoom)
        GLES20.glUniform4f(ink.uCrop, 0f, 0f, 1f, 1f)
        GLES20.glUniform2f(ink.uTexel, 1f / (src?.width ?: width), 1f / (src?.height ?: height))
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(ink.aPos)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(composite.id)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inkTex)
        // The glow reads blurred ink from the mip levels.
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        GLES20.glUniform1i(composite.uInk, 0)
        val c = style.color
        GLES20.glUniform3f(composite.uColor, ((c shr 16) and 0xff) / 255f, ((c shr 8) and 0xff) / 255f, (c and 0xff) / 255f)
        GLES20.glUniform1f(composite.uFill, style.fill)
        GLES20.glUniform1f(composite.uGlow, style.glow)
        GLES20.glUniform1f(composite.uStroke, style.stroke)
        GLES20.glUniform2f(composite.uTexel, 1f / width, 1f / height)
        GLES20.glUniform1i(composite.uDebug, if (style.debugPolarity) 1 else 0)
        GLES20.glEnableVertexAttribArray(composite.aPos)
        GLES20.glVertexAttribPointer(composite.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(composite.aPos)
    }

    private fun ensureBgFbo(w: Int, h: Int) {
        if (bgFbo != 0 && w == bgW && h == bgH) return
        if (bgTex == 0) {
            bgTex = StereoGl.genTexture2D()
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, bgTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        if (bgFbo == 0) bgFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, bgFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, bgTex, 0)
        // The polarity map has the same size; plain linear filtering, read smoothly by the ink pass.
        if (polTex == 0) polTex = StereoGl.genTexture2D()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, polTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        if (polFbo == 0) polFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, polFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, polTex, 0)
        // So has the map of labels that the polarity pass reads.
        if (localTex == 0) localTex = StereoGl.genTexture2D()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, localTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        if (localFbo == 0) localFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, localFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, localTex, 0)
        bgW = w; bgH = h
    }

    private fun ensureSrcFbo(w: Int, h: Int) {
        if (srcFbo != 0 && w == srcW && h == srcH) return
        if (srcTex == 0) srcTex = StereoGl.genTexture2D()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        if (srcFbo == 0) srcFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, srcFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, srcTex, 0)
        srcW = w; srcH = h
    }

    private fun ensureInkFbo(w: Int, h: Int) {
        if (inkFbo != 0 && w == inkW && h == inkH) return
        if (inkTex == 0) {
            inkTex = StereoGl.genTexture2D()
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, inkTex)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        if (inkFbo == 0) inkFbo = IntArray(1).also { GLES20.glGenFramebuffers(1, it, 0) }[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, inkFbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, inkTex, 0)
        inkW = w; inkH = h
    }
}
