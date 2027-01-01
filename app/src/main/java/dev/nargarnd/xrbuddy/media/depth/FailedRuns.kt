package dev.nargarnd.xrbuddy.media.depth

/**
 * What to do when model runs fail with an error ([DepthEngine], #249). [inRow] failed runs in a row
 * are an alarm, and each alarm goes one step further: the test picture, then the model compiled anew
 * (a driver may have lost its state), then the next path. Only [healthy] good runs in a row start
 * again from the first step: a model that breaks again some runs after each compile must move on,
 * not be compiled for ever.
 */
internal class FailedRuns(private val inRow: Int, private val healthy: Int = 300) {
    enum class Act { None, TestPicture, CompileAnew, NextPath }

    private var failed = 0
    private var good = 0
    private var alarms = 0

    fun worked() {
        failed = 0
        if (alarms > 0 && ++good >= healthy) reset()
    }

    /** One more failed run, and what to do about it. */
    fun failed(): Act {
        good = 0
        if (++failed < inRow) return Act.None
        failed = 0
        return when (++alarms) {
            1 -> Act.TestPicture
            2 -> Act.CompileAnew
            else -> Act.NextPath
        }
    }

    /** The model was compiled anew, also when that came at once (the test picture failed): the next alarm is for the next path. */
    fun compiledAnew() { alarms = 2 }

    /** Another path took over. */
    fun reset() { failed = 0; good = 0; alarms = 0 }
}
