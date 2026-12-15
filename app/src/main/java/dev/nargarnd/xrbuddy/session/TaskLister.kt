package dev.nargarnd.xrbuddy.session

import android.content.ComponentName
import android.os.SystemClock
import dev.nargarnd.xrbuddy.shell.IShellService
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
