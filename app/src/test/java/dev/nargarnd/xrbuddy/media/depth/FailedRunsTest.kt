package dev.nargarnd.xrbuddy.media.depth

import dev.nargarnd.xrbuddy.media.depth.FailedRuns.Act
import org.junit.Assert.assertEquals
import org.junit.Test

/** Model runs that fail lead to the next path in the end, also when some work in between (#249). */
class FailedRunsTest {
    private val runs = FailedRuns(inRow = 5, healthy = 20)

    /** What the next five failed runs ask for, one by one. */
    private fun five() = List(5) { runs.failed() }.also { assertEquals(List(4) { Act.None }, it.dropLast(1)) }.last()
    private fun work(n: Int) = repeat(n) { runs.worked() }

    @Test fun `each five failed runs go one step further`() =
        assertEquals(listOf(Act.TestPicture, Act.CompileAnew, Act.NextPath), List(3) { five() })

    @Test fun `failed runs that are not in a row are no alarm`() = repeat(20) {
        repeat(4) { assertEquals(Act.None, runs.failed()) }
        work(1)
    }

    @Test fun `a model that breaks again after each compile moves on to the next path`() {
        assertEquals(Act.TestPicture, five())
        runs.compiledAnew() // at once: the test picture failed
        work(10)
        assertEquals(Act.NextPath, five())
    }

    @Test fun `after enough good runs the steps start again`() {
        five(); five()
        work(20)
        assertEquals(Act.TestPicture, five())
    }

    @Test fun `good runs before and after a failed one do not add up`() {
        five()
        work(15); runs.failed(); work(15)
        assertEquals(Act.CompileAnew, five())
    }

    @Test fun `a new path starts from the first step`() {
        five(); five()
        runs.reset()
        assertEquals(Act.TestPicture, five())
    }
}
