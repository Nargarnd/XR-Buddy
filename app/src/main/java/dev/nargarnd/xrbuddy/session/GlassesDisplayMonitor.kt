package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import dev.nargarnd.xrbuddy.text.us
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Tracks the external display the glasses appear as. On the F8 Ultra the Beast shows up as a
 * presentation display named "HDMI Screen" whose DeviceProductInfo name is "VITURE Beast".
 *
 * Which display is the glasses: one named VITURE; while VITURE glasses are on USB, any external
 * display (as before: a re-plugging Beast can briefly show up without its product name); else a
 * matching One series display on XREAL USB, a display recognised by [KnownGlasses] or one the user said is XR glasses ([store]). Any other
 * external display is left alone and offered as [unknown], so a monitor or TV is never taken over.
 *
 * A refresh-rate change on the glasses (0x34 -> 0x36) made DisplayManager report the display as
 * absent for a moment without a later event that showed it back, which stopped the session. A
 * "gone" verdict is therefore confirmed by re-scanning after [GONE_CONFIRM_MS]; an unplug still
 * commits within that window. A display that was removed and added again inside the window is
 * reported as the same display with a higher [Info.plug].
 */
class GlassesDisplayMonitor(
    context: Context,
    private val store: GlassesDisplayStore,
    /** Brand of the control interface on USB, if any. */
    private val brandOnUsb: () -> String?,
    private val log: (String) -> Unit,
) {

    data class Info(
        val displayId: Int,
        val name: String,
        val productName: String,
        val width: Int,
        val height: Int,
        /** Negotiated refresh rate; the ground truth for any 120 Hz claim. */
        val refreshRate: Float,
        val uniqueId: String?,
        /** What [GlassesDisplayStore] remembers it by. */
        val key: String,
        /** The recognised model, if any. */
        val model: KnownGlasses.Model?,
        /**
         * How many times this display id has been added since the monitor started. A re-plug shorter
         * than [GONE_CONFIRM_MS] brings the display back under the same id without it ever being
         * reported gone, but what was on it (windows, the session's renderer) went with the old one.
         */
        val plug: Int = 0,
    ) {
        /** VITURE glasses, controlled through their SDK. */
        val viture get() = model?.vitureSdk == true

        private fun generic(label: String) = KnownGlasses.match(label) == null || label.trim().equals("XREAL", true)

        // Some phones expose the model as a display alias. A conflicting known model takes
        // precedence over that alias, in either direction.
        val xreal1s get() = if (OneXrStream.matches(productName, "")) {
            generic(name) || OneXrStream.matches("", name)
        } else {
            generic(productName) && OneXrStream.matches("", name)
        }

        // Only a display the owner has already accepted, or a generic brand name. A named
        // XREAL Air, One or One Pro and other known brands must never inherit the 1S driver.
        val canTry1s get() = generic(productName) && generic(name)

        // "XREAL" alone does not identify the model. Never treat an Air or a conflicting
        // display alias as a One just because a different pair is on USB.
        val xrealOne get() = (oneName.matches(productName.trim()) && (generic(name) || oneName.matches(name.trim()))) ||
            (generic(productName) && oneName.matches(name.trim()))

        fun samePlugAs(other: Info?): Boolean = other != null && displayId == other.displayId &&
            plug == other.plug && key == other.key && uniqueId == other.uniqueId &&
            name == other.name && productName == other.productName
    }

    private val dm = context.getSystemService(DisplayManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val _display = MutableStateFlow<Info?>(null)
    val display: StateFlow<Info?> = _display

    /** An external display that is not known to be XR glasses and not yet ruled out; the phone asks. */
    private val _unknown = MutableStateFlow<Info?>(null)
    val unknown: StateFlow<Info?> = _unknown

    private val plugs = HashMap<Int, Int>()

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            plugs[displayId] = (plugs[displayId] ?: 0) + 1
            refresh()
        }
        override fun onDisplayRemoved(displayId: Int) = refresh()
        override fun onDisplayChanged(displayId: Int) = refresh()
    }

    private val confirmGone = Runnable { refresh(confirming = true) }

    fun start() {
        dm.registerDisplayListener(listener, handler)
        refresh()
    }

    fun refresh() = refresh(confirming = false)

    private fun refresh(confirming: Boolean) {
        val (info, unknown) = scan()
        if (unknown != _unknown.value) {
            if (unknown != null) log("External display not known to be XR glasses: ${unknown.productName.ifEmpty { unknown.name }} ${unknown.width}x${unknown.height}")
            _unknown.value = unknown
        }
        val previous = _display.value
        if (info == null && previous != null && !confirming) {
            // Transient absence during a mode change looks exactly like an unplug: look again shortly.
            handler.removeCallbacks(confirmGone)
            handler.postDelayed(confirmGone, GONE_CONFIRM_MS)
            return
        }
        handler.removeCallbacks(confirmGone)
        if (info != previous) {
            log(if (info == null) "Glasses display gone" else "Glasses display: id=${info.displayId} ${info.productName.ifEmpty { info.name }} ${info.width}x${info.height} @${"%.1f".us(info.refreshRate)} Hz")
            _display.value = info
        }
    }

    /** The glasses display, if any, and an external display still to ask about. */
    private fun scan(): Pair<Info?, Info?> {
        val candidates = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .filter { it.displayId != Display.DEFAULT_DISPLAY && it.isValid }
            // Our own virtual displays (3D desktop, probe) are presentation displays too; while the
            // glasses re-plug they would otherwise be taken for the glasses.
            .filterNot { it.name.startsWith(OWN_DISPLAY_PREFIX_A) || it.name.startsWith(OWN_DISPLAY_PREFIX_B) }
            .map(::info)
        val chosen = choose(candidates, brandOnUsb(), store.accepted.value, store.rejected.value)
        val unknown = if (chosen != null) null else candidates.firstOrNull { it.key !in store.rejected.value }
        return chosen to unknown
    }

    private fun info(d: Display): Info {
        val mode = d.mode
        val product = d.deviceProductInfo?.name ?: ""
        val uniqueId = displayUniqueId(d)
        return Info(
            displayId = d.displayId,
            name = d.name,
            productName = product,
            width = mode.physicalWidth,
            height = mode.physicalHeight,
            refreshRate = mode.refreshRate,
            uniqueId = uniqueId,
            key = product.ifEmpty { uniqueId ?: d.name },
            model = KnownGlasses.match(product) ?: if (OneXrStream.matches("", d.name)) KnownGlasses.match(d.name) else null,
            plug = plugs[d.displayId] ?: 0,
        )
    }

    /** Diagnostics: every display DisplayManager shows this app, plus what the monitor currently holds. */
    fun describe(): String {
        val all = dm.displays.joinToString("\n") { d ->
            "  id=${d.displayId} '${d.name}' product='${d.deviceProductInfo?.name}' valid=${d.isValid} state=${d.state} " +
                "flags=0x${Integer.toHexString(d.flags)} ${d.mode.physicalWidth}x${d.mode.physicalHeight} @${"%.1f".us(d.mode.refreshRate)}"
        }
        val presentation = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).joinToString { it.displayId.toString() }
        return "Displays (presentation category: [$presentation]); monitor holds ${_display.value?.let { "id=${it.displayId} ${it.width}x${it.height} @${it.refreshRate} plug=${it.plug}" } ?: "none"}:\n$all"
    }

    /** Display.getUniqueId() is hidden; toString() includes it as uniqueId "local:...". */
    private fun displayUniqueId(display: Display): String? =
        UNIQUE_ID.find(display.toString())?.groupValues?.get(1)

    companion object {
        private val oneName = Regex("""(?:XREAL[ _-]*(?:One|1)(?:[ _-]*Pro[+]?)?|(?:ROG[ _-]*)?XREAL[ _-]*R1)""", RegexOption.IGNORE_CASE)

        internal fun choose(
            candidates: List<Info>, brandOnUsb: String?, accepted: Set<String>, rejected: Set<String>,
        ): Info? {
            candidates.firstOrNull { it.viture }?.let { return it }
            if (brandOnUsb == KnownGlasses.VITURE) return candidates.firstOrNull()
            if (brandOnUsb == KnownGlasses.XREAL) {
                val possible = candidates.filter { it.key !in rejected }
                possible.firstOrNull { it.xreal1s || it.xrealOne }?.let { return it }
                possible.firstOrNull { it.canTry1s && (it.model != null || it.key in accepted) }?.let { return it }
                // The phone may supply only "HDMI Screen". A named monitor or multiple unknown
                // outputs still require the owner's choice, even with a One attached to USB.
                possible.singleOrNull { it.canTry1s && it.productName.isBlank() &&
                    (it.name.isBlank() || it.name.startsWith("HDMI", ignoreCase = true)) }?.let { return it }
            }
            return candidates.firstOrNull { it.model != null && it.key !in rejected }
                ?: candidates.firstOrNull { it.key in accepted && it.key !in rejected }
        }

        private const val GONE_CONFIRM_MS = 1_200L
        private val UNIQUE_ID = Regex("""uniqueId "([^"]+)"""")
        /** Names of virtual displays this app creates: Desktop3D's "XR Buddy 3D desktop", the probe's "XrBuddyProbe". */
        private const val OWN_DISPLAY_PREFIX_A = "XR Buddy"
        private const val OWN_DISPLAY_PREFIX_B = "XrBuddy"
    }
}
