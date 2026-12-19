package dev.nargarnd.xrbuddy.tour

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToursTest {
    private val main = Tours.Main
    private val all = main.ids.toSet()

    @Test fun `step ids are unique and start with their tour's key`() {
        val ids = Tours.all.flatMap { it.ids }
        assertEquals(ids.size, ids.toSet().size)
        Tours.all.forEach { t -> t.ids.forEach { assertTrue(it, it.startsWith("${t.key}.")) } }
        assertEquals(Tours.all.size, Tours.all.map { it.key }.toSet().size)
    }

    @Test fun `every step says something`() =
        Tours.all.flatMap { it.steps }.forEach { assertTrue(it.id, it.text.isNotBlank()) }

    @Test fun `a new screen shows every step, in order`() =
        assertEquals(main.steps, pendingSteps(main, TourPrefs(), all))

    @Test fun `Next shows the next step`() =
        assertEquals(main.steps.drop(1), pendingSteps(main, TourPrefs(seen = setOf(main.ids[0])), all))

    @Test fun `a seen or skipped tour shows nothing`() =
        assertEquals(emptyList<TourStep>(), pendingSteps(main, TourPrefs(seen = all), all))

    @Test fun `a step added by an update shows alone`() {
        val added = Tour(main.key, main.steps + TourStep("main.new", "A new control."))
        assertEquals(listOf("main.new"), pendingSteps(added, TourPrefs(seen = all), all + "main.new").map { it.id })
    }

    @Test fun `Skip all remaining tours hides every step, an added one too`() {
        val added = Tour(main.key, main.steps + TourStep("main.new", "A new control."))
        assertEquals(emptyList<TourStep>(), pendingSteps(added, TourPrefs(seen = all, skipAll = true), all + "main.new"))
        assertEquals(emptyList<TourStep>(), pendingSteps(main, TourPrefs(skipAll = true), all))
    }

    @Test fun `a step waits for its control to be on the screen`() {
        val strength = Tours.Film.ids.first { it.endsWith(".strength") }
        val present = Tours.Film.ids.toSet() - strength
        assertEquals(Tours.Film.ids - strength, pendingSteps(Tours.Film, TourPrefs(), present).map { it.id })
        assertEquals(listOf(strength), pendingSteps(Tours.Film, TourPrefs(seen = present), Tours.Film.ids.toSet()).map { it.id })
    }

    @Test fun `the film remote's tour ends on Play`() = assertEquals("film.play", Tours.Film.ids.last())

    @Test fun `Tours of finds each tour by its key`() {
        Tours.all.forEach { assertEquals(it, Tours.of(it.key)) }
        assertEquals(null, Tours.of("nothing"))
    }
}
