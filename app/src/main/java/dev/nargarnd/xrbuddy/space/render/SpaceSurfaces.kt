package dev.nargarnd.xrbuddy.space.render

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.Looper
import android.view.Surface
import java.util.concurrent.ConcurrentHashMap

/**
 * The windows' textures, owned by the space and not by a view (the plan, 3b.2). Each window gets a
 * [SurfaceTexture] made detached, and the [Surface] that its display draws into. A [SpaceView]
 * attaches them to its GL context while it exists and detaches them before the context goes, so
 * the [Surface] stays valid across a host that closes and comes back.
 *
 * [create] and [release] run on the main thread; the `gl*` functions on the GL thread, with the
 * view's context current.
 */
class SpaceSurfaces {
    class Entry internal constructor(val id: Int, val width: Int, val height: Int) {
        val texture = SurfaceTexture(false).apply { setDefaultBufferSize(width, height) }
        val surface = Surface(texture)

        /** Frames that arrived and are not latched yet ([SurfaceTexture.updateTexImage] takes one each). */
        internal val pending = java.util.concurrent.atomic.AtomicInteger()

        /** A frame arrived at least once: before that the texture holds nothing to draw. */
        @Volatile var framed = false
            internal set

        /** GL thread: the OES texture it is attached to (0 = detached), and its transform. */
        internal var glTexture = 0
        internal val transform = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

        /** GL thread: the mipmapped copy for a window drawn small (0 = none), and whether it is behind the frame. */
        internal var mipTexture = 0
        internal var mipFramebuffer = 0
        internal var mipStale = true

        internal var released = false
    }

    private val entries = ConcurrentHashMap<Int, Entry>()
    /** Released while attached: the GL thread frees them at its next frame. */
    private val toFree = ConcurrentHashMap.newKeySet<Entry>()
    private val main = Handler(Looper.getMainLooper())

    /** A new window texture of [width] x [height]. */
    fun create(id: Int, width: Int, height: Int): Entry {
        val e = Entry(id, width, height)
        e.texture.setOnFrameAvailableListener({ e.framed = true; e.pending.incrementAndGet() }, main)
        entries[id] = e
        return e
    }

    operator fun get(id: Int): Entry? = entries[id]

    /** The window [id] is gone: released now if detached, else by the GL thread at its next frame. */
    fun release(id: Int) {
        val e = entries.remove(id) ?: return
        synchronized(e) {
            e.released = true
            if (e.glTexture == 0) { e.surface.release(); e.texture.release() } else toFree.add(e)
        }
    }

    /** GL thread: attaches the windows not attached yet, latches new frames, frees released ones. Returns the frames latched. */
    internal fun glUpdate(): Int {
        toFree.toList().forEach { toFree.remove(it); glFree(it) }
        var latched = 0
        for (e in entries.values) synchronized(e) {
            if (e.released) return@synchronized
            if (e.glTexture == 0) {
                val tex = newOesTexture()
                if (runCatching { e.texture.attachToGLContext(tex) }.isFailure) {
                    GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
                    return@synchronized
                }
                e.glTexture = tex
                // The newest frame is latched again into this context.
                e.pending.compareAndSet(0, 1)
            }
            // Every frame queued since the last draw, so that the newest is the one shown.
            val n = e.pending.getAndSet(0).coerceAtMost(MAX_LATCH)
            if (n > 0) {
                runCatching { repeat(n) { e.texture.updateTexImage() }; e.texture.getTransformMatrix(e.transform) }
                e.mipStale = true
                latched++
            }
        }
        return latched
    }

    /** GL thread: detaches every texture, before the view's context goes. */
    internal fun glDetachAll() {
        toFree.toList().forEach { toFree.remove(it); glFree(it) }
        entries.values.forEach { glFree(it) }
    }

    /** GL thread: lets go of [e]'s GL objects; releases it if it was released meanwhile. */
    private fun glFree(e: Entry) = synchronized(e) {
        if (e.glTexture != 0) {
            runCatching { e.texture.detachFromGLContext() }
            GLES30.glDeleteTextures(1, intArrayOf(e.glTexture), 0)
            e.glTexture = 0
        }
        if (e.mipTexture != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(e.mipTexture), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(e.mipFramebuffer), 0)
            e.mipTexture = 0; e.mipFramebuffer = 0
        }
        if (e.released) { e.surface.release(); e.texture.release() }
    }

    private companion object {
        /** A queue holds fewer; a cap only against a counting error. */
        const val MAX_LATCH = 8
    }

    private fun newOesTexture(): Int {
        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return ids[0]
    }
}
