package dev.nargarnd.xrbuddy.moonlight

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks
import android.content.res.Configuration
import android.os.Bundle
import android.view.Display
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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

    /** The display of the window that [windowTask] was started for; it names the window to the space. */
    private var windowDisplay = -1

    /** Screens [finishOn] or [closeAll] closed: their end is not reported to [onGone]. */
    private val closing = HashSet<Activity>()

    /**
     * Called when the library of a Moonlight window closed and the space did not ask for it, with
     * the display of the window it was started for.
     */
    var onGone: ((windowDisplayId: Int) -> Unit)? = null

    private var log: (String) -> Unit = {}
    private var app: Application? = null

    /** A stream that runs now (#145): the names of its PC and of its app, as Moonlight passed them. */
    data class Stream(val pc: String, val app: String)

    private val _stream = MutableStateFlow<Stream?>(null)
    /** The stream that runs now, for the main screen's "On the glasses" line (#145); null when none. */
    val stream: StateFlow<Stream?> = _stream

    private fun updateStream() {
        val game = open.lastOrNull { it is com.limelight.Game && it !in closing }
        _stream.value = game?.intent?.let { Stream(it.getStringExtra(com.limelight.Game.EXTRA_PC_NAME).orEmpty(), it.getStringExtra(com.limelight.Game.EXTRA_APP_NAME).orEmpty()) }
    }

    fun register(app: Application, log: (String) -> Unit) {
        this.log = log
        this.app = app
        app.registerActivityLifecycleCallbacks(this)
    }

    /** A screen of Moonlight's task: the library or one of Artemis' activities. */
    private fun ours(a: Activity): Boolean = a is MoonlightActivity || a.javaClass.name.startsWith("com.limelight.")

    /** The display [a] is on now; -1 when it has none. */
    private fun displayOf(a: Activity): Int = a.display?.displayId ?: -1

    /** [a] belongs to the task that was started for a window of XR Space (the stream activity asks, for its menu). */
    fun inWindow(a: Activity): Boolean = windowTask != -1 && a.taskId == windowTask

    /** Closes Moonlight's screens on [displayId] (a stream there disconnects; the game goes on, on the PC). */
    fun finishOn(displayId: Int) {
        val screens = open.filter { displayOf(it) == displayId }
        val window = displayId == windowDisplay || screens.any { inWindow(it) }
        finish(screens)
        if (window) removeWindowTask()
    }

    /**
     * Closes every Moonlight screen, wherever it runs, and waits up to [WAIT_MS] for them to be
     * gone: the library is single-task, so a new one can't start while the old task lives. True
     * when one ran that nobody had closed yet (not when only a window that just closed still ends).
     */
    suspend fun closeAll(): Boolean {
        val running = open.filter { it !in closing }
        finish(running)
        removeWindowTask()
        var waited = 0L
        while (open.isNotEmpty() && waited < WAIT_MS) { delay(STEP_MS); waited += STEP_MS }
        if (open.isNotEmpty()) log("Moonlight: ${open.size} screen(s) still closing after $WAIT_MS ms")
        return running.isNotEmpty()
    }

    /**
     * Removes the window's task itself. Android can destroy the library under a stream and keep
     * its record: no instance is left to finish then, and the record would be made again later (on
     * the phone, or by Glasses Home's start, with the window's intent).
     */
    private fun removeWindowTask() {
        val id = windowTask
        if (id == -1) return
        windowTask = -1
        windowLibrary = null
        windowDisplay = -1
        val tasks = app?.getSystemService(android.app.ActivityManager::class.java)?.appTasks.orEmpty()
        // A task can go between the list and the call (swiped away, trimmed): Android throws then.
        val task = tasks.firstOrNull { t -> runCatching { t.taskInfo.taskId == id }.getOrDefault(false) } ?: return
        try {
            task.finishAndRemoveTask()
            log("Moonlight: the window's task removed")
        } catch (e: IllegalArgumentException) {
            log("Moonlight: the window's task went before it was removed ($e)")
        }
    }

    private fun finish(screens: List<Activity>) {
        if (screens.isEmpty()) return
        closing += screens
        // The stream counts as ended from here: the main screen's line goes at once (#145).
        updateStream()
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
        val display = windowDisplay
        finish(open.filter { it.taskId == windowTask })
        removeWindowTask()
        onGone?.invoke(display)
    }

    override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) {
        if (!ours(a)) return
        open += a
        if (a is MoonlightActivity && a.forWindow) { windowTask = a.taskId; windowLibrary = a; windowDisplay = a.windowDisplayId }
        // A move to another display comes as a configuration change (these activities handle it themselves).
        val w = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) = stray(a)
            @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
        }
        watchers[a] = w
        a.registerComponentCallbacks(w)
        updateStream()
    }

    override fun onActivityResumed(a: Activity) { if (ours(a)) stray(a) }

    override fun onActivityDestroyed(a: Activity) {
        if (!open.remove(a)) return
        watchers.remove(a)?.let { a.unregisterComponentCallbacks(it) }
        val asked = closing.remove(a)
        updateStream()
        if (a !is MoonlightActivity) return
        when (ended(a.forWindow, a.isFinishing, asked)) {
            End.Stays -> Unit
            End.Closed -> forget(a)
            End.Gone -> {
                forget(a)
                onGone?.invoke(a.windowDisplayId)
            }
        }
    }

    /** [a], the window's library, closed for good: its task is the window's no more. An older instance changes nothing. */
    private fun forget(a: MoonlightActivity) {
        if (windowLibrary !== a) return
        windowLibrary = null
        windowTask = -1
        windowDisplay = -1
    }

    /**
     * A library started for the window on [windowDisplayId] that runs on [displayId]: it is not
     * where its window is (its display went and Android moved it, or a task of it that outlived the
     * app's process was brought back elsewhere, by Glasses Home's start for example). It must not
     * go on there as a window's library. False for a library from Glasses Home ([windowDisplayId] -1).
     */
    internal fun misplaced(windowDisplayId: Int, displayId: Int): Boolean = windowDisplayId >= 0 && displayId != windowDisplayId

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
