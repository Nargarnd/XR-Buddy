package dev.nargarnd.xrbuddy.space

import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import dev.nargarnd.xrbuddy.XrBuddyApp

/**
 * The host of XR Space where apps run on the glasses display itself (Android 15 and 16): a black
 * full-screen activity there, above Glasses Home, holding the [dev.nargarnd.xrbuddy.space.render.SpaceView].
 * It takes no input itself. Started and finished by [XrSpace] only.
 */
class XrSpaceActivity : ComponentActivity() {

    private val space by lazy { XrBuddyApp.from(this).session.space }
    private var attached = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Tasks move to the phone when the glasses display drops: never draw there. A start that
        // XR Space no longer waits for (closed meanwhile) ends at once too.
        if (display.displayId == Display.DEFAULT_DISPLAY || !space.attach(this)) {
            finishAndRemoveTask()
            return
        }
        attached = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContentView(space.newView(this, display))
    }

    override fun onDestroy() {
        super.onDestroy()
        if (attached) space.detached(this)
    }
}
