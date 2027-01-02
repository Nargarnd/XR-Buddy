package dev.nargarnd.xrbuddy.space.render

import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.util.concurrent.ConcurrentHashMap

/**
 * The windows' textures, owned by the space and not by a view (the plan, 3b.2). Each window gets a
 * [SurfaceTexture] made detached, and the [Surface] that its display draws into. A [SpaceView]
 * attaches them to its GL context while it exists and detaches them before the context goes, so
 * the [Surface] stays valid across a host that closes and comes back.
 *
 * Two views can overlap for a moment (an activity host that is being replaced finishes after the
 * new one starts): each entry records which view's context holds it ([Entry.owner]), and a view
 * uses and frees only its own. The other one gets them once the first lets go.
 *
 * [create] and [release] run on the main thread; the `gl*` functions on the GL thread, with the
 * view's context current, given the view's owner token.
 */
class SpaceSurfaces(private val log: (String) -> Unit = {}) {
    class Entry internal constructor(val id: Int, width: Int, height: Int) {
        val texture = SurfaceTexture(false).apply { setDefaultBufferSize(width, height) }
        val surface = Surface(texture)

        /** Its display's size; [resize] changes it (Rotate). */
        @Volatile var width = width
            private set
        @Volatile var height = height
            private set

        /** The display behind it is now [w] x [h]: its buffers follow. */
        fun resize(w: Int, h: Int) = synchronized(this) {
            width = w; height = h
            texture.setDefaultBufferSize(w, h)
            mipStale = true
        }

        /** GL thread: the size the mipmapped copy was made at. */
        internal var mipWidth = 0
        internal var mipHeight = 0

        /** Frames that arrived and are not latched yet ([SurfaceTexture.updateTexImage] takes one each). */
        internal val pending = java.util.concurrent.atomic.AtomicInteger()

        /** A frame arrived at least once: before that the texture holds nothing to draw. */
        @Volatile var framed = false
            internal set

        /** When the newest frame arrived ([System.nanoTime]); 0 before the first. */
        @Volatile var lastFrameNs = 0L
            internal set

        /** The view whose context holds the texture (null = detached), the OES texture there, and its transform. */
        @Volatile internal var owner: Any? = null
        internal var glTexture = 0
        internal val transform = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

        /** GL thread: the mipmapped copy for a window drawn small (0 = none), and whether it is behind the frame. */
        internal var mipTexture = 0
        internal var mipFramebuffer = 0
        internal var mipStale = true

        internal var released = false
        internal var attachLogged = false
        internal var updateLogged = false
    }

    private val entries = ConcurrentHashMap<Int, Entry>()
    /** Released while attached: their owner frees them at its next frame. */
    private val toFree = ConcurrentHashMap.newKeySet<Entry>()

    /** New frames are counted here, not on the main thread, which may be busy. */
    private val frames: Handler by lazy { Handler(HandlerThread("space-frames").apply { start() }.looper) }

    /** A new window texture of [width] x [height]. */
    fun create(id: Int, width: Int, height: Int): Entry {
        val e = Entry(id, width, height)
        e.texture.setOnFrameAvailableListener({ e.framed = true; e.lastFrameNs = System.nanoTime(); e.pending.incrementAndGet() }, frames)
        entries[id] = e
        return e
    }

    operator fun get(id: Int): Entry? = entries[id]

    /** GL thread: the entry [id] when the context of [owner] holds its texture; null otherwise. */
    internal fun mine(id: Int, owner: Any): Entry? = entries[id]?.takeIf { it.owner === owner && it.glTexture != 0 }

    /** The window [id] is gone: released now if detached, else by its owner at its next frame. */
    fun release(id: Int) {
        val e = entries.remove(id) ?: return
        synchronized(e) {
            e.released = true
            if (e.owner == null) { e.surface.release(); e.texture.release() } else toFree.add(e)
        }
    }

    /**
     * GL thread: attaches to [owner]'s context the textures no context holds, latches new frames of
     * its own, frees its released ones. Returns the windows latched.
     */
    internal fun glUpdate(owner: Any): Int {
        freeReleased(owner)
        var latched = 0
        for (e in entries.values) synchronized(e) {
            if (e.released) return@synchronized
            if (e.owner == null) {
                val tex = newOesTexture()
                val error = runCatching { e.texture.attachToGLContext(tex) }.exceptionOrNull()
                if (error != null) {
                    GLES30.glDeleteTextures(1, intArrayOf(tex), 0)
                    if (!e.attachLogged) { e.attachLogged = true; log("XR Space: texture ${e.id} could not be attached ($error)") }
                    return@synchronized
                }
                e.owner = owner
                e.glTexture = tex
                // The newest frame is latched again into this context.
                e.pending.compareAndSet(0, 1)
            }
            if (e.owner !== owner) return@synchronized
            // Every frame queued since the last draw, so that the newest is the one shown.
            val n = e.pending.getAndSet(0).coerceAtMost(MAX_LATCH)
            if (n > 0) {
                runCatching { repeat(n) { e.texture.updateTexImage() }; e.texture.getTransformMatrix(e.transform) }.onFailure { error ->
                    // Once for each window: it can fail on every frame.
                    if (!e.updateLogged) { e.updateLogged = true; log("XR Space: texture ${e.id} could not be updated ($error)") }
                }
                e.mipStale = true
                latched++
            }
        }
        return latched
    }

    /** GL thread: detaches every texture [owner]'s context holds, before that context goes. */
    internal fun glDetachAll(owner: Any) {
        freeReleased(owner)
        entries.values.forEach { glFree(it, owner) }
    }

    private fun freeReleased(owner: Any) {
        toFree.filter { it.owner === owner }.forEach { toFree.remove(it); glFree(it, owner) }
    }

    /** GL thread: lets go of [e]'s GL objects if [owner] holds them; releases it if it was released meanwhile. */
    private fun glFree(e: Entry, owner: Any) = synchronized(e) {
        if (e.owner !== owner) return@synchronized
        runCatching { e.texture.detachFromGLContext() }
        GLES30.glDeleteTextures(1, intArrayOf(e.glTexture), 0)
        e.glTexture = 0
        if (e.mipTexture != 0) {
            GLES30.glDeleteTextures(1, intArrayOf(e.mipTexture), 0)
            GLES30.glDeleteFramebuffers(1, intArrayOf(e.mipFramebuffer), 0)
            e.mipTexture = 0; e.mipFramebuffer = 0
        }
        e.owner = null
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
