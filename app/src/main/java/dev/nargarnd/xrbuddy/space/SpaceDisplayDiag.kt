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
        fun reaches(what: () -> Boolean): Boolean {
            val deadline = SystemClock.uptimeMillis() + 3_000
            while (!what()) { if (SystemClock.uptimeMillis() > deadline) return false; Thread.sleep(50) }
            return true
        }

        val created = SpaceDisplay.create(shell, "XR Space diag", W, H, DPI, reader.surface, 120f, log)
        step("create", created != null, created?.let { "display ${it.displayId}, created ${if (it.ownFocus) "with" else "without"} the own-focus flag" } ?: "")
        if (created == null) { reader.close(); log("space:vd: $passed of $steps passed"); return }
        val id = created.displayId
        try {
            reaches { dm.getDisplay(id) != null }
            val flags = dm.getDisplay(id)?.flags ?: 0
            val focus = flags and SpaceDisplay.DISPLAY_FLAG_OWN_FOCUS != 0
            step("own focus", focus == created.ownFocus, "the display's flags 0x${flags.toString(16)}: its own focus ${if (focus) "in effect" else "not in effect"}")
            step("no soft keyboard", shell.setDisplayImePolicy(id, SpaceDisplay.IME_HIDE))
            step("power off", shell.requestDisplayPower(id, false) && reaches { state(id) == "off" }, state(id))
            step("power on", shell.requestDisplayPower(id, true) && reaches { state(id) == "on" }, state(id))
            step("wake lock", shell.keepDisplayAwake(id, true) && wakeLocks(id) == 1, "${wakeLocks(id)} held")
            step("surface off", shell.setVirtualDisplaySurface(id, null) && reaches { state(id) == "off" }, state(id))
            step("surface back", shell.setVirtualDisplaySurface(id, reader.surface) && reaches { state(id) == "on" }, state(id))
            step("resize", shell.resizeVirtualDisplay(id, H, W, DPI) && reaches { size(id) == "${H}x$W" }, size(id))
            step(
                "not another display",
                !shell.resizeVirtualDisplay(Display.DEFAULT_DISPLAY, H, W, DPI) && !shell.setVirtualDisplaySurface(Display.DEFAULT_DISPLAY, null) &&
                    !shell.keepDisplayAwake(Display.DEFAULT_DISPLAY, true),
            )
        } finally {
            try {
                shell.releaseVirtualDisplay(id)
                step("release", reaches { state(id) == "gone" } && wakeLocks(id) == 0, "display ${state(id)}, ${wakeLocks(id)} wake lock(s) left")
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
