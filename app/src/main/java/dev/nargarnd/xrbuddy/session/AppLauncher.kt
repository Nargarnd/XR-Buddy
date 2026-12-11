package dev.nargarnd.xrbuddy.session

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.RemoteException
import dev.nargarnd.xrbuddy.home.GlassesHomeActivity
import dev.nargarnd.xrbuddy.shell.IShellService
import kotlin.concurrent.thread

/** Starts activities on the glasses display. Third-party apps go through the shell service. */
class AppLauncher(private val context: Context, private val log: (String) -> Unit) {

    /**
     * Launches [component] on [displayId] via `am start` as shell. If Android reused an existing
     * task that lives on another display (it happens after the glasses re-plug), the task is
     * force-stopped and started again so it lands on the glasses. A start Android refuses (an
     * `Error` line, an exception) is logged with its reason and left alone: restarting the app
     * would not change the answer, and would close the app on the phone too. A shell service whose
     * process died under the call is a refusal too ([shellGone]), not an exception for the caller.
     */
    fun launch(shell: IShellService, component: ComponentName, displayId: Int): String = try {
        launchThrough(shell, component, displayId)
    } catch (e: RemoteException) {
        log("Launch of ${component.flattenToShortString()} on display $displayId failed: the shell service is gone ($e)")
        shellGone(e.javaClass.simpleName)
    }

    private fun launchThrough(shell: IShellService, component: ComponentName, displayId: Int): String {
        val cmd = startCommand(component.flattenToShortString(), displayId)
        var out = shell.exec(cmd)
        refusal(out)?.let { why ->
            log("Launch of ${component.flattenToShortString()} on display $displayId refused: $why")
            return out
        }
        if (out.contains("delivered to currently running top-most instance") || !out.contains("Status: ok")) {
            if (!isOnDisplay(shell, component.packageName, displayId)) {
                log("Task of ${component.packageName} is elsewhere; restarting it on display $displayId")
                shell.exec("am force-stop ${component.packageName}")
                out = shell.exec(cmd)
            }
        }
        TaskLister.changed()
        return out
    }

    private fun isOnDisplay(shell: IShellService, pkg: String, displayId: Int): Boolean {
        val dump = shell.exec("dumpsys window windows | grep -E 'Window #|mDisplayId=' | grep -A1 '$pkg' | grep -c 'mDisplayId=$displayId'")
        return dump.trim().toIntOrNull()?.let { it > 0 } ?: false
    }

    companion object {
        /**
         * The `am start` command for [component] (as `ComponentName.flattenToShortString`) on
         * [displayId]. The shell service runs commands through `sh -c`, so the component is quoted:
         * class names can hold a `$` (YouTube's `.app.honeycomb.Shell$HomeActivity`), which the
         * shell would otherwise expand to nothing.
         */
        fun startCommand(component: String, displayId: Int): String =
            "am start -W --display $displayId -a android.intent.action.MAIN " +
                "-c android.intent.category.LAUNCHER -f 0x10000000 -n ${shellQuote(component)}"

        /** [s] as one shell word, whatever it holds. */
        fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

        /** What [launch] answers when the shell service's process died under the call ([why]); a [refusal]. */
        fun shellGone(why: String): String = "Error: the shell service is not available ($why)"

        /** Why Android refused an `am start` (its `Error` lines or exception), or null when it didn't. */
        fun refusal(out: String): String? = out.lines().map { it.trim() }
            .filter { it.startsWith("Error") && it != "Error type 3" || it.contains("Exception") }
            .takeIf { it.isNotEmpty() }?.joinToString(" ")

        /** One line for the log: the status, else the refusal, else the start of the output. */
        fun summary(out: String): String =
            out.lines().firstOrNull { it.startsWith("Status") } ?: refusal(out) ?: out.trim().take(160)
    }

    /** Our own home activity: no shell privilege needed for our own activity on a public display. */
    fun launchHome(displayId: Int, shell: IShellService?, showRunning: Boolean = false) {
        val intent = Intent(context, GlassesHomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(GlassesHomeActivity.EXTRA_SHOW_RUNNING, showRunning)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        try {
            context.startActivity(intent, options.toBundle())
        } catch (t: Throwable) {
            log("startActivity on display $displayId failed (${t.message}); falling back to shell")
            // Callers are often on the main thread; the shell round trip must not block it.
            thread(name = "launch-home") {
                try {
                    shell?.exec(
                        "am start -W --display $displayId -f 0x10000000 -n ${ComponentName(context, GlassesHomeActivity::class.java).flattenToShortString()}"
                    )
                } catch (e: RemoteException) {
                    // The service's process died: nothing to start Glasses Home with until it is bound again.
                    log("Glasses Home not started through the shell: the shell service is gone ($e)")
                }
            }
        }
    }

    /** Experimental: moves Xiaomi's Recents to the glasses. It lists phone tasks too and may open them on the phone. */
    fun launchXiaomiRecents(shell: IShellService, displayId: Int): String =
        shell.exec("am start -W --display $displayId -n ${PhoneProfile.XIAOMI_LAUNCHER}/com.miui.home.recents.RecentsActivity")
}
