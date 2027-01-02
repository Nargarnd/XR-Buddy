package dev.nargarnd.xrbuddy.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether the glasses are black because nobody wears them (#259). The views that draw for them then
 * save the work: [ScreenProtection] says so with [begin] once its black window is up, and [end]s it before
 * that window goes, so that the first picture is a new one. Apps, films and streams go on.
 */
object Unseen {
    /** A view that draws for the glasses. Both on the main thread, also when it joins while they are black. */
    interface Drawer {
        /** Draw seldom, and run no depth model. */
        fun rest()
        /** Draw as usual again; [Unseen.fresh] once a new picture is drawn. */
        fun wake()
        /** Whether it can draw now: a view of a stopped activity has no surface, and no picture comes from it. */
        val canDraw: Boolean
    }

    /** At rest, a picture this often is enough: whoever draws into the view is never held up for long. */
    const val DRAW_MS = 500L

    @Volatile var now = false
        private set

    private val drawers = LinkedHashSet<Drawer>()
    private val waiting = ConcurrentHashMap.newKeySet<Drawer>()
    @Volatile private var allFresh: CompletableDeferred<Unit>? = null

    /** Main thread: [d] is on screen. */
    fun join(d: Drawer) { if (drawers.add(d) && now) d.rest() }

    /** Main thread: [d] goes away. */
    fun leave(d: Drawer) { drawers.remove(d); fresh(d) }

    /** Main thread. */
    fun begin() {
        if (now) return
        now = true
        drawers.toList().forEach { it.rest() }
    }

    /** Main thread: the views draw again. */
    fun end() {
        if (!now) return
        now = false
        waiting.clear()
        waiting.addAll(drawers.filter { it.canDraw })
        allFresh = CompletableDeferred<Unit>().also { if (waiting.isEmpty()) it.complete(Unit) }
        drawers.toList().forEach { it.wake() }
    }

    /** Any thread: [d] has drawn a new picture since [end]. */
    fun fresh(d: Drawer) { if (waiting.remove(d) && waiting.isEmpty()) allFresh?.complete(Unit) }

    /** After [end]: waits until each view that can draw has a new picture, [ms] at most. False when one had none by then. */
    suspend fun awaitFresh(ms: Long): Boolean = allFresh.let { it == null || withTimeoutOrNull(ms) { it.await() } != null }
}
