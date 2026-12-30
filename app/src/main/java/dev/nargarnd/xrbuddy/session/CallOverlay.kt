package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import dev.nargarnd.xrbuddy.R

/**
 * Incoming-call card shown on the glasses display (classic views inside an overlay window, so it
 * works without an activity). Buttons are clickable with the injected mouse; volume keys work too.
 */
class CallOverlay(private val context: Context, display: Display) {

    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = windowContext.getSystemService(WindowManager::class.java)
    private var root: View? = null

    /**
     * A text in the app's language, from the app's own context. Not `context.getString` in a view's
     * `apply` block: there it is the view's context, this window's, which stays in the language it was made in.
     */
    private fun words(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    fun show(title: String, onAnswer: () -> Unit, onReject: () -> Unit) {
        if (root != null) return
        val density = windowContext.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val card = LinearLayout(windowContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(24), dp(32), dp(24))
            background = GradientDrawable().apply { cornerRadius = dp(24).toFloat(); setColor(Color.argb(235, 22, 32, 43)) }
            addView(TextView(windowContext).apply {
                text = title; textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            })
            addView(LinearLayout(windowContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(16), 0, 0)
                addView(Button(windowContext).apply {
                    text = words(R.string.overlay_call_answer); setOnClickListener { onAnswer() }
                    setBackgroundColor(Color.rgb(46, 160, 67)); setTextColor(Color.WHITE)
                })
                addView(View(windowContext), LinearLayout.LayoutParams(dp(16), 1))
                addView(Button(windowContext).apply {
                    text = words(R.string.overlay_call_decline); setOnClickListener { onReject() }
                    setBackgroundColor(Color.rgb(200, 60, 60)); setTextColor(Color.WHITE)
                })
            })
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(60)
            this.title = "XR Buddy call"
        }
        wm.addView(card, params)
        root = card
    }

    fun hide() {
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
    }
}
