package dev.nargarnd.xrbuddy.moonlight

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.res.Configuration
import android.os.Bundle
import android.view.Display
import kotlinx.coroutines.delay

/**
 * Moonlight's screens that are open now: the library ([MoonlightActivity]) and Artemis' own (the
 * stream, its settings, "add a computer"), which share one task. XR Space holds that task in a
 * window (#132), so it must be able to close it before the window's display goes, and to learn
 * when the library closed by itself.
 *
 * A display that goes away moves its tasks to the phone, and a stream would go on there with
 * nobody looking: a task that was started for a window never stays on the phone ([stray]).
 *
 * Main thread.
 */
object MoonlightScreens : Application.ActivityLifecycleCallbacks {
    private val open = ArrayList<Activity>()
    private val watchers = HashMap<Activity, ComponentCallbacks>()

    /** The task of the library that was started for a window of XR Space; -1 when there is none. */
    private var windowTask = -1

    /** Screens [finishOn] or [closeAll] closed: their end is not reported to [onGone]. */
    private val closing = HashSet<Activity>()

    /** Called when the library of a window closed by itself, with the display it was on. */
    var onGone: ((displayId: Int) -> Unit)? = null

    private var log: (String) -> Unit = {}

    fun register(app: Application, log: (String) -> Unit) {
        this.log = log
        app.registerActivityLifecycleCallbacks(this)
    }

    /** A screen of Moonlight's task: the library or one of Artemis' activities. */
    private fun ours(a: Activity): Boolean = a is MoonlightActivity || a.javaClass.name.startsWith("com.limelight.")

    /** The display [a] is on now, or -1 when it has none (not attached yet, or its display is gone). */
    private fun displayOf(a: Activity): Int = runCatching { a.display?.displayId }.getOrNull() ?: -1

    /** Moonlight's task runs in a window of XR Space, on [displayId]. */
    fun inWindow(displayId: Int): Boolean = open.any { it.taskId == windowTask && displayOf(it) == displayId }

    /** [a] belongs to the task that was started for a window of XR Space. */
    fun inWindow(a: Activity): Boolean = windowTask != -1 && a.taskId == windowTask

    /** Closes Moonlight's screens on [displayId] (a stream there disconnects; the game goes on, on the PC). */
    fun finishOn(displayId: Int) = finish(open.filter { displayOf(it) == displayId })

    /**
     * Closes every Moonlight screen, wherever it runs, and waits up to [WAIT_MS] for them to be
     * gone: the library is single-task, so a new one can't start while the old task lives. True
     * when there was one.
     */
    suspend fun closeAll(): Boolean {
        if (open.isEmpty()) return false
        finish(open.toList())
        var waited = 0L
        while (open.isNotEmpty() && waited < WAIT_MS) { delay(STEP_MS); waited += STEP_MS }
        if (open.isNotEmpty()) log("Moonlight: ${open.size} screen(s) still closing after $WAIT_MS ms")
        return true
    }

    private fun finish(screens: List<Activity>) {
        if (screens.isEmpty()) return
        closing += screens
        // From the top: the stream first, so that it disconnects; then the library takes its task with it.
        screens.asReversed().forEach { a -> if (a is MoonlightActivity) a.finishAndRemoveTask() else a.finish() }
    }

    /** A screen of the window's task that is on the phone now: its display went away. The task closes. */
    private fun stray(a: Activity) {
        if (!inWindow(a) || displayOf(a) != Display.DEFAULT_DISPLAY || a.isFinishing) return
        log("Moonlight: its window's display is gone and its task came to the phone; closed")
        finish(open.filter { it.taskId == windowTask })
    }

    override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) {
        if (!ours(a)) return
        open += a
        if (a is MoonlightActivity && a.forWindow) windowTask = a.taskId
        // A move to another display comes as a configuration change (these activities handle it themselves).
        val w = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = stray(a)
            @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
        }
        watchers[a] = w
        a.registerComponentCallbacks(w)
    }

    override fun onActivityResumed(a: Activity) { if (ours(a)) stray(a) }

    override fun onActivityDestroyed(a: Activity) {
        if (!open.remove(a)) return
        watchers.remove(a)?.let { runCatching { a.unregisterComponentCallbacks(it) } }
        val asked = closing.remove(a)
        // Recreated (a configuration change it does not handle): the same library goes on.
        if (a !is MoonlightActivity || !a.forWindow || a.isChangingConfigurations) return
        windowTask = -1
        if (!asked) a.windowDisplayId.takeIf { it >= 0 }?.let { onGone?.invoke(it) }
    }

    override fun onActivityStarted(a: Activity) = Unit
    override fun onActivityPaused(a: Activity) = Unit
    override fun onActivityStopped(a: Activity) = Unit
    override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) = Unit

    private const val WAIT_MS = 1_500L
    private const val STEP_MS = 50L
}
