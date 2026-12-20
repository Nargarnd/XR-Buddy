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
 * A task that was started for a window never stays on the phone ([stray]): a display that goes
 * away moves its tasks there, and a stream would go on with nobody looking.
 *
 * Main thread.
 */
object MoonlightScreens : Application.ActivityLifecycleCallbacks {
    private val open = ArrayList<Activity>()
    private val watchers = HashMap<Activity, ComponentCallbacks>()

    /** The task of the library that was started for a window of XR Space; -1 when there is none. */
    private var windowTask = -1

    /** The library that [windowTask] was read from: only its end clears it. */
    private var windowLibrary: MoonlightActivity? = null

    /** Screens [finishOn] or [closeAll] closed: their end is not reported to [onGone]. */
    private val closing = HashSet<Activity>()

    /** Called when the library of the space's Moonlight window closed, and the space did not ask for it. */
    var onGone: (() -> Unit)? = null

    private var log: (String) -> Unit = {}

    fun register(app: Application, log: (String) -> Unit) {
        this.log = log
        app.registerActivityLifecycleCallbacks(this)
    }

    /** A screen of Moonlight's task: the library or one of Artemis' activities. */
    private fun ours(a: Activity): Boolean = a is MoonlightActivity || a.javaClass.name.startsWith("com.limelight.")

    /** The display [a] is on now; -1 when it has none. */
    private fun displayOf(a: Activity): Int = a.display?.displayId ?: -1

    /** [a] belongs to the task that was started for a window of XR Space. */
    private fun inWindow(a: Activity): Boolean = windowTask != -1 && a.taskId == windowTask

    /** Closes Moonlight's screens on [displayId] (a stream there disconnects; the game goes on, on the PC). */
    fun finishOn(displayId: Int) = finish(open.filter { displayOf(it) == displayId })

    /**
     * Closes every Moonlight screen, wherever it runs, and waits up to [WAIT_MS] for them to be
     * gone: the library is single-task, so a new one can't start while the old task lives. True
     * when one ran that nobody had closed yet (not when only a window that just closed still ends).
     */
    suspend fun closeAll(): Boolean {
        val running = open.filter { it !in closing }
        finish(running)
        var waited = 0L
        while (open.isNotEmpty() && waited < WAIT_MS) { delay(STEP_MS); waited += STEP_MS }
        if (open.isNotEmpty()) log("Moonlight: ${open.size} screen(s) still closing after $WAIT_MS ms")
        return running.isNotEmpty()
    }

    private fun finish(screens: List<Activity>) {
        if (screens.isEmpty()) return
        closing += screens
        // From the top: the stream first, so that it disconnects; then the library takes its task with it.
        screens.asReversed().forEach { a -> if (a is MoonlightActivity) a.finishAndRemoveTask() else a.finish() }
    }

    /**
     * A screen of the window's task that is on the phone now (its display went away, or the task
     * was brought there): the task closes, and the space closes the window that has lost it.
     */
    private fun stray(a: Activity) {
        if (!inWindow(a) || displayOf(a) != Display.DEFAULT_DISPLAY || a.isFinishing) return
        log("Moonlight: its window's task came to the phone; closed")
        finish(open.filter { it.taskId == windowTask })
        onGone?.invoke()
    }

    override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) {
        if (!ours(a)) return
        open += a
        if (a is MoonlightActivity && a.forWindow) { windowTask = a.taskId; windowLibrary = a }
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
        watchers.remove(a)?.let { a.unregisterComponentCallbacks(it) }
        val asked = closing.remove(a)
        if (a !is MoonlightActivity) return
        when (ended(a.forWindow, a.isFinishing, asked)) {
            End.Stays -> Unit
            End.Closed -> if (windowLibrary === a) { windowLibrary = null; windowTask = -1 }
            End.Gone -> {
                if (windowLibrary === a) { windowLibrary = null; windowTask = -1 }
                onGone?.invoke()
            }
        }
    }

    /** What the end of a library instance means for the space's Moonlight window. */
    internal enum class End {
        /** Nothing: the library is not the window's, or Android will make it again (it keeps the task). */
        Stays,
        /** The window's library closed because the space asked. */
        Closed,
        /** The window's library closed by itself: its window has nothing to show. */
        Gone,
    }

    /**
     * [forWindow]: the library was started for a window. [finishing]: it closes for good; Android
     * also destroys a library that a stream covers (a configuration change, low memory, "Don't
     * keep activities") and makes it again later, which is not an end. [asked]: the space closed it.
     */
    internal fun ended(forWindow: Boolean, finishing: Boolean, asked: Boolean): End = when {
        !forWindow || !finishing -> End.Stays
        asked -> End.Closed
        else -> End.Gone
    }

    override fun onActivityStarted(a: Activity) = Unit
    override fun onActivityPaused(a: Activity) = Unit
    override fun onActivityStopped(a: Activity) = Unit
    override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) = Unit

    private const val WAIT_MS = 1_500L
    private const val STEP_MS = 50L
}
