package dev.nargarnd.xrbuddy.space.windows

import android.content.ComponentName
import dev.nargarnd.xrbuddy.session.AppLauncher
import dev.nargarnd.xrbuddy.session.TaskLister
import dev.nargarnd.xrbuddy.shell.IShellService

/**
 * Starts an app on a window's display through the shell (the plan, 5.2 steps 5 to 7). Blocks: call
 * from a background thread.
 */
object SpaceLaunch {
    /** (ref) How long the app gets to show up on its display before the start is tried again. */
    const val CHECK_MS = 500L
    /** How often the app is looked for in that time ([appears]). */
    const val STEP_MS = 100L
    /** (ref) How long a moved app gets to show up on its new display. */
    const val MOVE_WAIT_MS = 2_000L

    /**
     * The app's launcher activity, from `cmd package resolve-activity --brief`: the last line is
     * `<pkg>/<activity>`. Null if the package has none.
     */
    fun resolve(shell: IShellService, pkg: String): ComponentName? =
        parseResolved(shell.exec("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER ${AppLauncher.shellQuote(pkg)}"), pkg)
            ?.let { ComponentName.unflattenFromString(it) }

    /** [resolve]'s answer as `<pkg>/<full class name>`, or null. */
    fun parseResolved(out: String, pkg: String): String? {
        val last = out.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: return null
        val parts = last.split('/', limit = 2)
        if (parts.size != 2 || parts[0] != pkg || parts[1].isEmpty() || ' ' in last) return null
        val cls = if (parts[1].startsWith(".")) pkg + parts[1] else parts[1]
        return "$pkg/$cls"
    }

    /**
     * The explicit start of [component] (`ComponentName.flattenToShortString`): a new task, with
     * whatever task the app had cleared (`--activity-clear-task`).
     */
    fun startCommand(component: String, displayId: Int): String =
        "am start -W --display $displayId --activity-clear-task -f 0x10000000 " +
            "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${AppLauncher.shellQuote(component)}"

    /** The implicit start, when Android refuses the explicit one. */
    fun implicitCommand(pkg: String, displayId: Int): String =
        "am start -W --display $displayId --activity-clear-task -f 0x10000000 " +
            "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p ${AppLauncher.shellQuote(pkg)}"

    /**
     * Starts [component] on [displayId], fresh. A task of the app on another display ([elsewhere],
     * from the function of that name) is force-stopped first, or Android would reuse it where it is;
     * never for XR Buddy's own package (that would end the session). To keep the app as it is, [move]
     * its task instead. Waits up to [CHECK_MS] for the app to be on the display and tries once more if it is not.
     * Returns null when it is there, else why not.
     */
    fun start(shell: IShellService, component: ComponentName, displayId: Int, elsewhere: Set<Int>, log: (String) -> Unit): String? {
        val pkg = component.packageName
        if (elsewhere.isNotEmpty()) {
            log("XR Space: $pkg runs on display(s) ${elsewhere.joinToString()}; stopped to start it in its window")
            shell.exec("am force-stop ${AppLauncher.shellQuote(pkg)}")
        }
        var why: String? = null
        for (attempt in 1..2) {
            var out = shell.exec(startCommand(component.flattenToShortString(), displayId))
            if (AppLauncher.refusal(out) != null) out = shell.exec(implicitCommand(pkg, displayId))
            why = AppLauncher.refusal(out)
            if (why != null) break // Android said no: asking again gets the same answer.
            if (appears(CHECK_MS) { on(shell, pkg, displayId) }) { TaskLister.changed(); return null }
            why = "it did not show up on its display"
            if (attempt == 1) log("XR Space: $pkg did not show up on display $displayId; starting it again")
        }
        return why
    }

    /** The tasks of [pkg] on displays other than [displayId]; none for [ownPackage] (XR Buddy itself). */
    fun elsewhere(shell: IShellService, pkg: String, displayId: Int, ownPackage: String): List<TaskLister.AppTask> =
        if (pkg == ownPackage) emptyList() else TaskLister.tasksOf(shell, pkg).filter { it.displayId != displayId }

    /** Moves a root task, with its tasks, their activities and their state, to another display. */
    fun moveCommand(rootTaskId: Int, displayId: Int): String = "am display move-stack $rootTaskId $displayId"

    /**
     * Moves [task] of [pkg] to [displayId], as it is: the same process, the same screens. Waits up
     * to about [MOVE_WAIT_MS] (plus the checks' own time) for the app to be on the display. Returns null when it is there, else why
     * not; it never starts the app another way.
     */
    fun move(shell: IShellService, pkg: String, task: TaskLister.AppTask, displayId: Int): String? {
        val out = shell.exec(moveCommand(task.rootTaskId, displayId))
        // Android said no (it prints nothing when the move is done): waiting changes nothing.
        moveRefusal(out)?.let { return it }
        if (appears(MOVE_WAIT_MS) { on(shell, pkg, displayId) }) { TaskLister.changed(); return null }
        return "it did not show up on its display"
    }

    /**
     * Looks for the app ([there]) every [STEP_MS], up to [limitMs]. It counts once it is there twice in
     * a row: an app can show up and be gone at once. Seen for the first time at the limit, it gets one more look.
     */
    fun appears(limitMs: Long, now: () -> Long = { System.nanoTime() / 1_000_000 }, sleep: (Long) -> Unit = { Thread.sleep(it) }, there: () -> Boolean): Boolean {
        val end = now() + limitMs
        var seen = false
        while (true) {
            // Judged before the look, which takes a moment itself: the last one starts at the limit.
            val last = now() >= end
            val here = there()
            if (here && seen) return true
            if (!here && last) return false
            seen = here
            sleep(STEP_MS)
        }
    }

    /** The first line of `am display move-stack`'s output when it names an error, else null. */
    fun moveRefusal(out: String): String? {
        val first = out.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        return first.takeIf { "Exception" in out || "Error" in out || AppLauncher.refusal(out) != null }
    }

    /** [pkg] has a task on [displayId]. */
    fun on(shell: IShellService, pkg: String, displayId: Int): Boolean = displayId in TaskLister.displaysOf(shell, pkg)
}
