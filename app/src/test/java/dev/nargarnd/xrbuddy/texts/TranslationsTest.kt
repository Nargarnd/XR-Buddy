package dev.nargarnd.xrbuddy.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Each translation (`values-<language>`, in the debug build's resources or in every build's) has all the
 * texts of the English one and no other, with the same format arguments (docs/TRANSLATING.md, #227). A
 * missing argument loses a value on the screen; a wrong one stops the app.
 */
class TranslationsTest {
    private val modules = listOf(File("."), File("../glasses-sdk"))

    /** One text. A plural has one for each quantity: `space_windows#one`. */
    private fun texts(folder: File): Map<String, String> = folder.listFiles { f -> f.name.startsWith("strings") }.orEmpty().flatMap { f ->
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).documentElement.elements()
            .filter { it.getAttribute("translatable") != "false" }
            .flatMap { e ->
                val name = e.getAttribute("name")
                if (e.tagName == "plurals") e.elements().map { "$name#${it.getAttribute("quantity")}" to it.textContent } else listOf(name to e.textContent)
            }
    }.toMap()

    private fun Element.elements() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    /** The languages that a module has a folder for, with the folders of each: `es` to `src/debug/res/values-es`. */
    private fun languages(module: File): Map<String, List<File>> = listOf("main", "debug")
        .flatMap { File(module, "src/$it/res").listFiles { f -> f.isDirectory && f.name.matches(Regex("values-(b\\+.+|[a-z]{2,3}(-r[A-Z]{2})?)")) }.orEmpty().toList() }
        .groupBy { it.name.removePrefix("values-") }

    private fun check(what: (language: String, english: Map<String, String>, translated: Map<String, String>) -> List<String>) {
        val found = modules.flatMap { module ->
            val english = texts(File(module, "src/main/res/values"))
            assertTrue("no texts in ${module.canonicalPath}", english.isNotEmpty())
            languages(module).flatMap { (language, folders) ->
                what(language, english, folders.fold(emptyMap()) { all, f -> all + texts(f) }).map { "  $language: $it" }
            }
        }
        assertTrue("Translations to correct (docs/TRANSLATING.md):\n" + found.joinToString("\n"), found.isEmpty())
    }

    @Test fun everyModuleHasTheSameLanguages() {
        assertEquals(languages(modules[0]).keys, languages(modules[1]).keys)
        assertTrue("Spanish is there", "es" in languages(modules[0]))
    }

    @Test fun nothingIsMissingAndNothingIsLeftOver() = check { _, english, translated ->
        // A language can have more quantities than English, never fewer than "other".
        val names = english.keys.map { it.substringBefore('#') }.toSet()
        (english.keys - translated.keys).filterNot { it.endsWith("#one") }.map { "$it is missing" } +
            translated.keys.filter { it.substringBefore('#') !in names }.map { "$it is not an English text" }
    }

    @Test fun theArgumentsAreThoseOfTheEnglishText() = check { _, english, translated ->
        translated.mapNotNull { (name, text) ->
            val base = english[name] ?: english["${name.substringBefore('#')}#other"] ?: return@mapNotNull null
            if (arguments(text) == arguments(base)) null else "$name has ${arguments(text)}, the English text ${arguments(base)}"
        }
    }

    /** `texts_language` is not translatable, so [texts] leaves it out; names that Java gives follow it. */
    @Test fun eachLanguageSaysWhichItIs() = languages(modules[1]).forEach { (language, folders) ->
        val tags = folders.map { File(it, "strings_language.xml") }.filter { it.exists() }
            .map { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement.elements().single().textContent }
        assertEquals(listOf(language.replace("-r", "-").removePrefix("b+").replace('+', '-')), tags)
    }

    /** The arguments in the order of their numbers; the order in the sentence is the language's own. An argument with no position counts too. */
    private fun arguments(text: String): List<String> =
        Regex("%(\\d+\\$)?[-+0(#]*\\d*(\\.\\d+)?[a-zA-Z%]").findAll(text).map { it.value }.sorted().toList()

    @Test fun argumentsAreFound() {
        assertEquals(listOf("%%", "%1\$s", "%2$.1f"), arguments("a %2$.1f b %1\$s 5 %%"))
        assertEquals(listOf("%s"), arguments("a %s"))
        assertEquals(emptyList<String>(), arguments("con 0 %, solo"))
    }
}
