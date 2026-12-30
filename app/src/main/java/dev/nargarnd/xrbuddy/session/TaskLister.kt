package dev.nargarnd.xrbuddy.session

import android.content.ComponentName
import android.os.SystemClock
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.shell.IShellService
import dev.nargarnd.xrbuddy.text.UiText
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** Tasks currently hosted on a display, parsed from `am stack list` (format verified on HyperOS 3). */
object TaskLister {

    data class RunningTask(
        val taskId: Int,
        val component: ComponentName,
        val displayId: Int,
        val visible: Boolean,
    ) {
        val packageName: String get() = component.packageName
    }

    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** XR Buddy itself started or closed a task: a list of running apps on screen reads them again. */
    val changes: SharedFlow<Unit> = _changes

    fun changed() { _changes.tryEmit(Unit) }

    /** `am stack list` calls in this process and their total time (diag `tasks`). */
    val calls = AtomicInteger()
    val totalMs = AtomicLong()

    private val rootTask = Regex("""RootTask id=(\d+) .*?displayId=(\d+)""")
    private val task = Regex("""^\s+taskId=(\d+): (\S+)/(\S+) bounds=\S+ userId=\d+ visible=(true|false)""")

    /**
     * Returns the top task of every root task on [displayId], most recent first, excluding
     * [excludePackages] (our own launcher, system recents, "unknown" placeholders).
     */
    fun runningOnDisplay(shell: IShellService, displayId: Int, excludePackages: Set<String>): List<RunningTask> {
        val t = SystemClock.elapsedRealtime()
        val out = shell.exec("am stack list")
        calls.incrementAndGet(); totalMs.addAndGet(SystemClock.elapsedRealtime() - t)
        val result = mutableListOf<RunningTask>()
        var currentDisplay = -1
        var sawTaskInRoot = false
        for (line in out.lineSequence()) {
            val root = rootTask.find(line)
            if (root != null) {
                currentDisplay = root.groupValues[2].toInt()
                sawTaskInRoot = false
                continue
            }
            if (currentDisplay != displayId || sawTaskInRoot) continue
            val m = task.find(line) ?: continue
            sawTaskInRoot = true // only the first (top) task of each root task
            val pkg = m.groupValues[2]
            if (pkg == "unknown" || pkg in excludePackages) continue
            var cls = m.groupValues[3]
            if (cls.startsWith(".")) cls = pkg + cls
            result += RunningTask(
                taskId = m.groupValues[1].toInt(),
                component = ComponentName(pkg, cls),
                displayId = currentDisplay,
                visible = m.groupValues[4].toBoolean(),
            )
        }
        return result.distinctBy { it.packageName }
    }

    /** The displays that have a task of [pkg], at any place in their root tasks. */
    fun displaysOf(shell: IShellService, pkg: String): Set<Int> {
        val t = SystemClock.elapsedRealtime()
        val out = shell.exec("am stack list")
        calls.incrementAndGet(); totalMs.addAndGet(SystemClock.elapsedRealtime() - t)
        return displaysOf(out, pkg)
    }

    /**
     * A task of an app, and the root task it is in: what a move to another display needs
     * (`am display move-stack` moves the whole root task).
     */
    data class AppTask(val taskId: Int, val rootTaskId: Int, val displayId: Int, val tasksInRoot: Int, val windowingMode: String) {
        /** The root task holds only this task, full screen: a move takes this app and nothing else. */
        val movable: Boolean get() = tasksInRoot == 1 && windowingMode == "fullscreen"

        /** Why it can't move, for the user and the log; null when it can. */
        val notMovable: NotMovable? get() = when {
            tasksInRoot > 1 -> NotMovable.Split
            windowingMode == "fullscreen" -> null
            windowingMode == "pinned" -> NotMovable.Pip
            windowingMode == "freeform" -> NotMovable.Floating
            else -> NotMovable.Other
        }
    }

    /** Why a task can't move to another display. In a log line it is its reason, in English. */
    enum class NotMovable(val reason: UiText) {
        Split(UiText(R.string.space_ask_split)),
        Pip(UiText(R.string.space_ask_pip)),
        Floating(UiText(R.string.space_ask_floating)),
        Other(UiText(R.string.space_ask_not_full));

        override fun toString() = reason.toString()
    }

    /** Every task of [pkg], top first on each display. */
    fun tasksOf(shell: IShellService, pkg: String): List<AppTask> {
        val t = SystemClock.elapsedRealtime()
        val out = shell.exec("am stack list")
        calls.incrementAndGet(); totalMs.addAndGet(SystemClock.elapsedRealtime() - t)
        return tasksOf(out, pkg)
    }

    private val windowingMode = Regex("""mWindowingMode=([\w-]+)""")

    /** [tasksOf] from the output of `am stack list`. */
    fun tasksOf(stackList: String, pkg: String): List<AppTask> {
        class Root(val id: Int, val displayId: Int) {
            var mode = "undefined"
            val tasks = mutableListOf<Pair<Int, String>>()
        }
        val roots = mutableListOf<Root>()
        for (line in stackList.lineSequence()) {
            rootTask.find(line)?.let { roots += Root(it.groupValues[1].toInt(), it.groupValues[2].toInt()); continue }
            val root = roots.lastOrNull() ?: continue
            val m = task.find(line)
            if (m != null) { root.tasks += m.groupValues[1].toInt() to m.groupValues[2]; continue }
            // The root task's own configuration line comes before its tasks.
            if (root.tasks.isEmpty()) windowingMode.find(line)?.let { if (root.mode == "undefined") root.mode = it.groupValues[1] }
        }
        return roots.flatMap { r ->
            r.tasks.filter { it.second == pkg }.map { (id, _) -> AppTask(id, r.id, r.displayId, r.tasks.size, r.mode) }
        }
    }

    /** The displays that have a task whose activity is [cls] of [pkg] (Glasses Home, diag `home`). */
    fun displaysOfActivity(shell: IShellService, pkg: String, cls: String): Set<Int> {
        val t = SystemClock.elapsedRealtime()
        val out = shell.exec("am stack list")
        calls.incrementAndGet(); totalMs.addAndGet(SystemClock.elapsedRealtime() - t)
        return displaysOfActivity(out, pkg, cls)
    }

    /** [displaysOfActivity] from the output of `am stack list`; a class may be written short (`.home.X`). */
    fun displaysOfActivity(stackList: String, pkg: String, cls: String): Set<Int> {
        val displays = mutableSetOf<Int>()
        var currentDisplay = -1
        for (line in stackList.lineSequence()) {
            rootTask.find(line)?.let { currentDisplay = it.groupValues[2].toInt(); continue }
            val m = task.find(line) ?: continue
            val name = m.groupValues[3].let { if (it.startsWith(".")) m.groupValues[2] + it else it }
            if (m.groupValues[2] == pkg && name == cls && currentDisplay >= 0) displays += currentDisplay
        }
        return displays
    }

    /** [displaysOf] from the output of `am stack list`. */
    fun displaysOf(stackList: String, pkg: String): Set<Int> {
        val displays = mutableSetOf<Int>()
        var currentDisplay = -1
        for (line in stackList.lineSequence()) {
            rootTask.find(line)?.let { currentDisplay = it.groupValues[2].toInt(); continue }
            val m = task.find(line) ?: continue
            if (m.groupValues[2] == pkg && currentDisplay >= 0) displays += currentDisplay
        }
        return displays
    }
}
