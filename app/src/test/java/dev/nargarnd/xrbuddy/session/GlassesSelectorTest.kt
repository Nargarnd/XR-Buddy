package dev.nargarnd.xrbuddy.session

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassesSelectorTest {
    /**
     * The app reads the glasses only through [GlassesSelector]. A member of
     * [dev.nargarnd.xrbuddy.glasses.XrGlasses] with a default that the selector doesn't override gives
     * that default for every pair of glasses (#195: the IMU axes read "not known" on the Beast).
     * Read from the sources: the compiled selector has a bridge for each default member, so
     * reflection can't tell.
     */
    @Test
    fun selectorOverridesEveryMember() {
        val api = File("../glasses-sdk/src/main/java/dev/nargarnd/xrbuddy/glasses/XrGlasses.kt").readText()
            .substringAfter("interface XrGlasses {").substringBefore("companion object")
        val members = Regex("""^ {4}(?:val|var|fun) (\w+)""", RegexOption.MULTILINE).findAll(api).map { it.groupValues[1] }.toSet()
        assertTrue("no members read from XrGlasses.kt", members.size > 20)
        val selector = File("src/main/java/dev/nargarnd/xrbuddy/session/GlassesSelector.kt").readText()
        val overridden = Regex("""override (?:val|var|fun) (\w+)""").findAll(selector).map { it.groupValues[1] }.toSet()
        val missing = members - overridden
        assertTrue("GlassesSelector does not override: $missing", missing.isEmpty())
    }
}
