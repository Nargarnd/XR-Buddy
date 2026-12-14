package dev.nargarnd.xrbuddy.space

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.SystemClock
import android.view.Display
import dev.nargarnd.xrbuddy.shell.IShellService

/**
 * Diag `space:vd`: every shell call an XR Space window needs, on a display made for the check and
 * released at its end. One log line for each step, then `space:vd: <n> of <m> passed`.
 */
object SpaceDisplayDiag {
    fun run(context: Context, shell: IShellService?, log: (String) -> Unit) {
        if (shell == null) { log("space:vd: the shell service is not ready"); return }
        val dm = context.getSystemService(DisplayManager::class.java)
        val reader = ImageReader.newInstance(W, H, PixelFormat.RGBA_8888, 2)
        var passed = 0
        var steps = 0
        fun step(name: String, ok: Boolean, detail: String = "") {
            steps++
            if (ok) passed++
            log("space:vd $name: ${if (ok) "ok" else "FAILED"}${if (detail.isEmpty()) "" else " ($detail)"}")
        }
        fun state(id: Int) = when (dm.getDisplay(id)?.state) {
            null -> "gone"; Display.STATE_ON -> "on"; Display.STATE_OFF -> "off"; else -> "state ${dm.getDisplay(id)?.state}"
        }
        fun size(id: Int) = dm.getDisplay(id)?.mode?.let { "${it.physicalWidth}x${it.physicalHeight}" } ?: "gone"
        // Held locks are listed with their tag in quotes; the log of past ones below them is not.
        fun wakeLocks(id: Int) = shell.exec("dumpsys power | grep -c -F \"'xrbuddy:vd:$id'\"").trim().toIntOrNull() ?: -1

        // The system takes a moment to act, and this process a moment more to see it: wait for
        // what is expected, up to 3 s, in place of a fixed pause that a slower device would outlast.
        fun reaches(withinMs: Long = 3_000, what: () -> Boolean): Boolean {
            val deadline = SystemClock.uptimeMillis() + withinMs
            while (!what()) { if (SystemClock.uptimeMillis() > deadline) return false; Thread.sleep(50) }
            return true
        }

        var id = -1
        try {
            id = SpaceDisplay.create(shell, "XR Space diag", W, H, DPI, reader.surface, 120f)
            // Seen by this process too, or nothing below can be read back.
            step("create", id >= 0 && reaches { dm.getDisplay(id) != null }, if (id >= 0) "display $id" else "refused")
            val display = dm.getDisplay(id)
            if (display != null) {
                // Not a pass or a failure: a phone may leave the flag out, and a window works without it.
                log("space:vd own focus: ${if (SpaceDisplay.hasOwnFocus(display)) "in effect" else "NOT in effect"} (the display's flags 0x${display.flags.toString(16)})")
                // The system gives no way to read the policy back: this only says the request was made.
                step("no soft keyboard (request made)", shell.setDisplayImePolicy(id, SpaceDisplay.IME_HIDE))
                // Android 15 does not act on a power request for a virtual display (the system answers
                // false and the display stays on); Android 17 does. Not a failure: a window is turned
                // off by its surface, below. What a window needs is that the display is on after the request.
                val offByRequest = shell.requestDisplayPower(id, false) && reaches(1_000) { state(id) == "off" }
                log("space:vd power off by request: ${if (offByRequest) "the display goes off" else "no effect on this Android (the display stays on)"}")
                step("power on", shell.requestDisplayPower(id, true) && reaches { state(id) == "on" }, state(id))
                step("wake lock", shell.keepDisplayAwake(id, true) && wakeLocks(id) == 1, "${wakeLocks(id)} held")
                step("surface off", shell.setVirtualDisplaySurface(id, null) && reaches { state(id) == "off" }, state(id))
                step("surface back", shell.setVirtualDisplaySurface(id, reader.surface) && reaches { state(id) == "on" }, state(id))
                step("resize", shell.resizeVirtualDisplay(id, H, W, DPI) && reaches { size(id) == "${H}x$W" }, size(id))
                val other = Display.DEFAULT_DISPLAY
                val refused = !shell.resizeVirtualDisplay(other, H, W, DPI) && !shell.setVirtualDisplaySurface(other, null) &&
                    !shell.setDisplayImePolicy(other, SpaceDisplay.IME_HIDE) && !shell.requestDisplayPower(other, true) &&
                    !shell.keepDisplayAwake(other, true)
                if (!refused) shell.keepDisplayAwake(other, false) // nothing of the check may stay on the phone's own display
                step("not another display", refused)
            }
        } finally {
            try {
                if (id >= 0) {
                    shell.releaseVirtualDisplay(id)
                    step("release", reaches { state(id) == "gone" } && wakeLocks(id) == 0, "display ${state(id)}, ${wakeLocks(id)} wake lock(s) left")
                }
            } finally {
                reader.close()
            }
        }
        log("space:vd: $passed of $steps passed")
    }

    private const val W = 1600
    private const val H = 900
    private const val DPI = 200
}
