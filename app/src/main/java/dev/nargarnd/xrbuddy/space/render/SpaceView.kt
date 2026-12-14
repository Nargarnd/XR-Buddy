package dev.nargarnd.xrbuddy.space.render

import android.annotation.SuppressLint
import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.SystemClock
import dev.nargarnd.xrbuddy.space.tracking.HeadTracker
import dev.nargarnd.xrbuddy.space.tracking.Quat
import dev.nargarnd.xrbuddy.ui.theme.Xr
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * What the glasses show while XR Space is open: the scene, drawn at the display's rate, turned by
 * the head pose predicted for the moment the frame is shown. For now the scene is the empty grid
 * ([SpaceGrid]); the windows come with the renderer phase.
 *
 * [tracker] is read on every frame (null while head tracking is not running: the view holds still).
 * [refreshHz] is the display's rate, for the prediction.
 */
@SuppressLint("ViewConstructor")
class SpaceView(
    context: Context,
    private val tracker: () -> HeadTracker?,
    private val fovDiagonalDeg: Float,
    refreshHz: Float,
) : GLSurfaceView(context) {

    /** Frames drawn since the view was made (any thread may read it). */
    @Volatile var frames = 0L
        private set

    /**
     * How far ahead of the draw the pose is predicted: a frame drawn now is shown at the next
     * vsync or the one after. A first value; the renderer phase measures motion to photon.
     */
    private val leadNs = (PREDICT_FRAMES * 1e9f / refreshHz.coerceAtLeast(30f)).toLong()

    init {
        setEGLContextClientVersion(3)
        // Opaque: black is see-through on the glasses, and nothing behind needs to show.
        setEGLConfigChooser(8, 8, 8, 0, 0, 0)
        setRenderer(Renderer())
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    private inner class Renderer : GLSurfaceView.Renderer {
        private val camera = SpaceCamera()
        private val q = FloatArray(4).also { Quat.identity(it) }
        private val step = FloatArray(4)
        private var program = 0
        private var mvpLoc = 0
        private var colorLoc = 0
        private var vbo = 0
        private lateinit var lines: SpaceGrid.Lines

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            program = link(VERTEX, FRAGMENT)
            mvpLoc = GLES30.glGetUniformLocation(program, "uMvp")
            colorLoc = GLES30.glGetUniformLocation(program, "uColor")
            lines = SpaceGrid.build()
            val buf = ByteBuffer.allocateDirect(lines.vertices.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            buf.put(lines.vertices).position(0)
            val ids = IntArray(1)
            GLES30.glGenBuffers(1, ids, 0)
            vbo = ids[0]
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, lines.vertices.size * 4, buf, GLES30.GL_STATIC_DRAW)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES30.glViewport(0, 0, width, height)
            camera.setLens(fovDiagonalDeg, width, height)
        }

        override fun onDrawFrame(gl: GL10?) {
            val t = tracker()
            if (t == null || !t.predictedPose(SystemClock.elapsedRealtimeNanos() + leadNs, q, step)) Quat.identity(q)
            camera.setPose(q)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glUseProgram(program)
            GLES30.glUniformMatrix4fv(mvpLoc, 1, false, camera.mvp, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            color(GRID); GLES30.glDrawArrays(GLES30.GL_LINES, 0, lines.gridCount)
            color(ACCENT); GLES30.glDrawArrays(GLES30.GL_LINES, lines.accentFirst, lines.accentCount)
            frames++
        }

        private fun color(c: androidx.compose.ui.graphics.Color) = GLES30.glUniform4f(colorLoc, c.red, c.green, c.blue, 1f)

        private fun link(vs: String, fs: String): Int {
            fun compile(type: Int, src: String) = GLES30.glCreateShader(type).also { s ->
                GLES30.glShaderSource(s, src)
                GLES30.glCompileShader(s)
                val ok = IntArray(1)
                GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "XR Space shader: ${GLES30.glGetShaderInfoLog(s)}" }
            }
            return GLES30.glCreateProgram().also { p ->
                GLES30.glAttachShader(p, compile(GLES30.GL_VERTEX_SHADER, vs))
                GLES30.glAttachShader(p, compile(GLES30.GL_FRAGMENT_SHADER, fs))
                GLES30.glBindAttribLocation(p, 0, "aPos")
                GLES30.glLinkProgram(p)
                val ok = IntArray(1)
                GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
                check(ok[0] != 0) { "XR Space program: ${GLES30.glGetProgramInfoLog(p)}" }
            }
        }
    }

    private companion object {
        const val PREDICT_FRAMES = 1.5f
        val GRID = Xr.TextFaint
        val ACCENT = Xr.Accent

        const val VERTEX = """#version 300 es
uniform mat4 uMvp;
in vec3 aPos;
void main() { gl_Position = uMvp * vec4(aPos, 1.0); }
"""
        const val FRAGMENT = """#version 300 es
precision mediump float;
uniform vec4 uColor;
out vec4 color;
void main() { color = uColor; }
"""
    }
}
