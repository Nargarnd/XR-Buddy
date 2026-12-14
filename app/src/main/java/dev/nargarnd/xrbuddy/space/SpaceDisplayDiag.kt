package dev.nargarnd.xrbuddy.space

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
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

        val created = SpaceDisplay.create(shell, "XR Space diag", W, H, DPI, reader.surface, 120f, log)
        step("create", created != null, created?.let { "display ${it.displayId}, own focus ${if (it.ownFocus) "accepted" else "refused"}" } ?: "")
        if (created == null) { reader.close(); log("space:vd: $passed of $steps passed"); return }
        val id = created.displayId
        try {
            Thread.sleep(300) // DisplayManager in this process learns of the display a moment later
            step("no soft keyboard", shell.setDisplayImePolicy(id, SpaceDisplay.IME_HIDE))
            step("power off", shell.requestDisplayPower(id, false).also { Thread.sleep(400) } && state(id) == "off", state(id))
            step("power on", shell.requestDisplayPower(id, true).also { Thread.sleep(400) } && state(id) == "on", state(id))
            step("wake lock", shell.keepDisplayAwake(id, true) && wakeLocks(id) == 1, "${wakeLocks(id)} held")
            step("surface off", shell.setVirtualDisplaySurface(id, null).also { Thread.sleep(400) } && state(id) == "off", state(id))
            step("surface back", shell.setVirtualDisplaySurface(id, reader.surface).also { Thread.sleep(400) } && state(id) == "on", state(id))
            step("resize", shell.resizeVirtualDisplay(id, H, W, DPI).also { Thread.sleep(400) } && size(id) == "${H}x$W", size(id))
            step("not another display", !shell.resizeVirtualDisplay(Display.DEFAULT_DISPLAY, H, W, DPI) && !shell.setVirtualDisplaySurface(Display.DEFAULT_DISPLAY, null))
        } finally {
            shell.releaseVirtualDisplay(id)
            Thread.sleep(400)
            step("release", state(id) == "gone" && wakeLocks(id) == 0, "display ${state(id)}, ${wakeLocks(id)} wake lock(s) left")
            reader.close()
        }
        log("space:vd: $passed of $steps passed")
    }

    private const val W = 1600
    private const val H = 900
    private const val DPI = 200
}
