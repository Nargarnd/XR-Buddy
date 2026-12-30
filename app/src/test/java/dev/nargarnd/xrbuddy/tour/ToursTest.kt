package dev.nargarnd.xrbuddy.tour

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.texts.EnglishTexts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToursTest {
    private val main = Tours.Main
    private val all = main.ids.toSet()
    private fun english(step: TourStep) = EnglishTexts.string(step.text, emptyArray())

    @Test fun `step ids are unique and start with their tour's key`() {
        val ids = Tours.all.flatMap { it.ids }
        assertEquals(ids.size, ids.toSet().size)
        Tours.all.forEach { t -> t.ids.forEach { assertTrue(it, it.startsWith("${t.key}.")) } }
        assertEquals(Tours.all.size, Tours.all.map { it.key }.toSet().size)
    }

    @Test fun `every step says something`() =
        Tours.all.flatMap { it.steps }.forEach { assertTrue(it.id, english(it).isNotBlank()) }

    @Test fun `each step has its own text, named after it`() =
        Tours.all.flatMap { it.steps }.forEach { assertEquals(R.string::class.java.getField("tour_" + it.id.replace('.', '_')).getInt(null), it.text) }

    @Test fun `a new screen shows every step, in order`() =
        assertEquals(main.steps, pendingSteps(main, TourPrefs(), all))

    @Test fun `Next shows the next step`() =
        assertEquals(main.steps.drop(1), pendingSteps(main, TourPrefs(seen = setOf(main.ids[0])), all))

    @Test fun `a seen or skipped tour shows nothing`() =
        assertEquals(emptyList<TourStep>(), pendingSteps(main, TourPrefs(seen = all), all))

    @Test fun `a step added by an update shows alone`() {
        val added = Tour(main.key, main.steps + TourStep("main.new", R.string.common_done))
        assertEquals(listOf("main.new"), pendingSteps(added, TourPrefs(seen = all), all + "main.new").map { it.id })
    }

    @Test fun `Skip all remaining tours hides every step, an added one too`() {
        val added = Tour(main.key, main.steps + TourStep("main.new", R.string.common_done))
        assertEquals(emptyList<TourStep>(), pendingSteps(added, TourPrefs(seen = all, skipAll = true), all + "main.new"))
        assertEquals(emptyList<TourStep>(), pendingSteps(main, TourPrefs(skipAll = true), all))
    }

    @Test fun `a step waits for its control to be on the screen`() {
        val late = main.ids[1]
        val present = all - late
        assertEquals(main.ids - late, pendingSteps(main, TourPrefs(), present).map { it.id })
        assertEquals(listOf(late), pendingSteps(main, TourPrefs(seen = present), all).map { it.id })
    }

    @Test fun `every step has its control in the code, and every marked control has a step`() {
        // A step with no tourAnchor never shows; an anchor with no step is dead code.
        val src = java.io.File("src/main/java")
        assertTrue("run from the app module", src.isDirectory)
        val anchors = src.walkTopDown().filter { it.extension == "kt" }
            .flatMap { Regex("""tourAnchor\("([a-z0-9_.]+)"\)""").findAll(it.readText()).map { m -> m.groupValues[1] } }.toSet()
        assertEquals(Tours.all.flatMap { it.ids }.toSet(), anchors)
    }

    @Test fun `a step is short`() =
        Tours.all.flatMap { it.steps }.forEach { assertTrue("${it.id}: ${english(it).length} characters", english(it).length <= 120) }

    @Test fun `the film remote's tour ends on Play`() = assertEquals("film.play", Tours.Film.ids.last())

    @Test fun `Glasses Home's coach card shows until seen, and Skip all stops it`() {
        assertTrue(Tours.homeCoachPending(TourPrefs()))
        assertEquals(false, Tours.homeCoachPending(TourPrefs(seen = setOf(Tours.HOME_COACH))))
        assertEquals(false, Tours.homeCoachPending(TourPrefs(skipAll = true)))
        // Not a step of a phone screen's tour: Settings' count of popups does not include it.
        assertTrue(Tours.all.none { Tours.HOME_COACH in it.ids })
    }

    @Test fun `the coach card stays clear of Glasses Home's left column`() {
        // Standard at the default text size: centred (1280 dp wide).
        assertEquals(460f, dev.nargarnd.xrbuddy.home.coachStart(1280f, 1280f), 0.01f)
        // The largest text size (960 dp wide): after the left column, not centred over it.
        assertEquals(435f, dev.nargarnd.xrbuddy.home.coachStart(960f, 960f), 0.01f)
        // Wide: the view in the middle of a box twice as wide.
        assertEquals(1100f, dev.nargarnd.xrbuddy.home.coachStart(2560f, 1280f), 0.01f)
    }

    @Test fun `Tours of finds each tour by its key`() {
        Tours.all.forEach { assertEquals(it, Tours.of(it.key)) }
        assertEquals(null, Tours.of("nothing"))
    }
}
