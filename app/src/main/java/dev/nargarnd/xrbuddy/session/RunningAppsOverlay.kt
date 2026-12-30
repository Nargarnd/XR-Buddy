package dev.nargarnd.xrbuddy.session

import androidx.annotation.StringRes
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.ui.theme.glassesViewWidth
import dev.nargarnd.xrbuddy.ui.theme.Xr
import androidx.compose.ui.graphics.toArgb

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * "Running on the glasses" as an overlay window on the glasses display. Unlike the panel inside
 * Glasses Home, an overlay is always above freeform app windows, so it stays reachable.
 * Classic views: overlays have no activity to host Compose.
 */
class RunningAppsOverlay(
    private val context: Context,
    display: Display,
    private val onOpen: (TaskLister.RunningTask) -> Unit,
    private val onClose: (TaskLister.RunningTask) -> Unit,
    private val onHome: () -> Unit,
    private val onDismiss: () -> Unit,
) {
    private val windowContext = context.createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    private val wm = windowContext.getSystemService(WindowManager::class.java)
    private var root: View? = null
    private val density = windowContext.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    /**
     * A text in the app's language, from the app's own context. Not `context.getString` in a view's
     * `apply` block: there it is the view's context, this window's, which stays in the language it was made in.
     */
    private fun words(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    val isShown: Boolean get() = root != null

    /** One running app with its label and icon, looked up by [cards]. */
    class Card(val task: TaskLister.RunningTask, val label: String, val icon: Drawable?)

    companion object {
        private const val CARD_WIDTH_DP = 260

        /**
         * Labels and icons of [tasks]. Package-manager lookups, a few to tens of ms per app when its
         * icon is not cached: call off the main thread, before [show].
         */
        fun cards(pm: PackageManager, tasks: List<TaskLister.RunningTask>): List<Card> = tasks.map { t ->
            Card(
                t,
                runCatching { pm.getApplicationLabel(pm.getApplicationInfo(t.packageName, 0)).toString() }.getOrDefault(t.packageName),
                runCatching { pm.getApplicationIcon(t.packageName) }.getOrNull(),
            )
        }
    }

    /**
     * [wide]: the glasses show the Wide canvas; the cards stay in its centre, where the user looks (#148).
     * [hud]: the overlay goes through the HUD shader, which breaks a filled button with dark text:
     * the primary button is an outline with light text there, as `PrimaryButton` is (#149).
     */
    fun show(cards: List<Card>, wide: Boolean = false, hud: Boolean = false) {
        hide()
        val backdrop = LinearLayout(windowContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            if (wide) windowContext.resources.displayMetrics.let { m ->
                val side = (m.widthPixels - glassesViewWidth(m.widthPixels, m.heightPixels)) / 2
                setPadding(side, 0, side, 0)
            }
            setBackgroundColor(Xr.Scrim.toArgb())
            setOnClickListener { onDismiss() }
        }
        val title = TextView(windowContext).apply {
            text = if (cards.isEmpty()) words(R.string.overlay_running_none) else words(R.string.overlay_running)
            textSize = 24f; setTextColor(Xr.Text.toArgb()); gravity = Gravity.CENTER
        }
        backdrop.addView(title)
        backdrop.addView(View(windowContext), LinearLayout.LayoutParams(1, dp(20)))

        val row = LinearLayout(windowContext).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        for (c in cards) row.addView(card(c), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(20) })
        val scroll = HorizontalScrollView(windowContext).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        backdrop.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        backdrop.addView(View(windowContext), LinearLayout.LayoutParams(1, dp(24)))

        val actions = LinearLayout(windowContext).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        // The theme's colours, as XR Buddy's Compose screens have them (#154): Glasses Home is the
        // primary action; "Done" closes this overlay, which "Close app" on a card does not mean.
        actions.addView(
            if (hud) button(words(R.string.on_glasses_home), fill = AndroidColor.TRANSPARENT, textColor = Xr.Text.toArgb(), stroke = Xr.Text.toArgb(), strokeDp = 2) { onHome() }
            else button(words(R.string.on_glasses_home), fill = Xr.Accent.toArgb(), textColor = Xr.OnAccent.toArgb()) { onHome() },
        )
        actions.addView(View(windowContext), LinearLayout.LayoutParams(dp(16), 1))
        actions.addView(button(words(R.string.common_done), fill = Xr.SurfaceHi.toArgb(), textColor = Xr.Text.toArgb(), stroke = Xr.Border.toArgb()) { onDismiss() })
        backdrop.addView(actions)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.title = "XR Buddy running apps"
            fitInsetsTypes = 0
        }
        wm.addView(backdrop, params)
        root = backdrop
    }

    fun hide() {
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null
    }

    private fun card(c: Card): View {
        val t = c.task
        val label = c.label
        val icon = c.icon
        return LinearLayout(windowContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            minimumWidth = dp(CARD_WIDTH_DP)
            setPadding(dp(16), dp(18), dp(16), dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(Xr.SurfaceHi.toArgb()) }
            isClickable = true // swallow backdrop clicks
            addView(ImageView(windowContext).apply { setImageDrawable(icon); contentDescription = words(R.string.overlay_running_open, label); setOnClickListener { onOpen(t) } },
                LinearLayout.LayoutParams(dp(88), dp(88)))
            addView(TextView(windowContext).apply {
                text = label; textSize = 16f; setTextColor(Xr.Text.toArgb()); gravity = Gravity.CENTER
                setPadding(0, dp(10), 0, dp(10)); maxLines = 1
            })
            // An outline in red, not a red fill: not the control that draws the eye most.
            addView(small(words(R.string.overlay_running_close), textColor = Xr.Bad.toArgb(), stroke = Xr.Bad.toArgb()) { onClose(t) }.apply { contentDescription = words(R.string.home_close_app, label) },
                LinearLayout.LayoutParams(dp(CARD_WIDTH_DP - 32), ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun small(text: String, textColor: Int, stroke: Int, onClick: () -> Unit): Button =
        Button(windowContext).apply {
            this.text = text; textSize = 13f; isAllCaps = false; maxLines = 1
            setTextColor(textColor)
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(AndroidColor.TRANSPARENT); setStroke(dp(1), stroke) }
            setPadding(dp(6), dp(8), dp(6), dp(8))
            minHeight = 0; minimumHeight = 0; minWidth = 0; minimumWidth = 0
            setOnClickListener { onClick() }
        }

    private fun button(text: String, fill: Int, textColor: Int, stroke: Int? = null, strokeDp: Int = 1, onClick: () -> Unit): View =
        Button(windowContext).apply {
            this.text = text; textSize = 15f; isAllCaps = false
            setTextColor(textColor)
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(fill); stroke?.let { setStroke(dp(strokeDp), it) } }
            setPadding(dp(24), dp(10), dp(24), dp(10))
            setOnClickListener { onClick() }
        }
}
