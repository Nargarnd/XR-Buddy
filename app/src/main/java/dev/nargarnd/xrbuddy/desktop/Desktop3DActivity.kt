package dev.nargarnd.xrbuddy.desktop

import android.os.Bundle
import android.util.Size
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.nargarnd.xrbuddy.XrBuddyApp
import dev.nargarnd.xrbuddy.media.StereoView
import dev.nargarnd.xrbuddy.ui.theme.Xr

/**
 * The glasses side of the 3D desktop: a black fullscreen activity on the glasses display whose
 * [StereoView] receives the virtual display's frames and draws them in stereo. It takes no input
 * itself (the pointer and keys target the virtual display), and it is also what keeps a task on the
 * glasses display, without which HyperOS would mirror the phone there.
 */
class Desktop3DActivity : ComponentActivity() {

    private val app by lazy { XrBuddyApp.from(this) }
    private var view: StereoView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (display.displayId == Display.DEFAULT_DISPLAY) {
            // Tasks migrate to the phone when the glasses display drops; never render there.
            finishAndRemoveTask()
            return
        }
        current = this
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val desktop = app.session.desktop
        setContent {
            val frame by desktop.frame.collectAsStateWithLifecycle()
            val depth by desktop.depth.collectAsStateWithLifecycle()
            AndroidView(
                factory = { ctx ->
                    StereoView(ctx).apply {
                        bufferSize = Size(Desktop3D.WIDTH, Desktop3D.HEIGHT)
                        onSurface = desktop::onSurface
                    }.also { view = it }
                },
                // Depth only while visible: under the SBS player there is no point running the model.
                update = { v -> v.frame = frame; v.depth = if (visible) depth else null },
                onRelease = { v -> v.release() },
                modifier = Modifier.fillMaxSize().background(Xr.Black),
            )
        }
    }

    private var visible = false

    override fun onStart() {
        super.onStart()
        visible = true
        view?.depth = app.session.desktop.depth.value
    }

    override fun onStop() {
        super.onStop()
        visible = false
        view?.depth = null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (current === this) {
            current = null
            app.session.desktop.onRendererGone()
        }
    }

    companion object {
        @Volatile var current: Desktop3DActivity? = null
    }
}
