package dev.nargarnd.xrbuddy.texts

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.glasses.R as GlassesR
import dev.nargarnd.xrbuddy.text.Texts
import dev.nargarnd.xrbuddy.text.UiText
import org.w3c.dom.Element
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The English texts for unit tests, read from `src/main/res/values/` (there are no Android resources
 * in a unit test). [install] makes a [UiText]'s `toString()` the English text, as the app's start does.
 */
object EnglishTexts : Texts {
    fun install() { UiText.english = this }

    /** The text files of the modules that have texts. */
    private val files = listOf(File("src/main/res/values"), File("../glasses-sdk/src/main/res/values"))
        .flatMap { it.listFiles { f -> f.name.startsWith("strings") }.orEmpty().toList() }

    private val elements: List<Element> = files.flatMap { f ->
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).documentElement
        (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }
    }

    /** Resource name to text. */
    val strings: Map<String, String> = elements.filter { it.tagName == "string" }.associate { it.getAttribute("name") to plain(it.textContent) }

    /** Plural resource name to its text for one and for other numbers: English has these two. */
    private val plurals: Map<String, Pair<String, String>> = elements.filter { it.tagName == "plurals" }.associate { e ->
        val items = (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }.associate { it.getAttribute("quantity") to plain(it.textContent) }
        e.getAttribute("name") to (items.getValue("one") to items.getValue("other"))
    }
    private val pluralNames: Map<Int, String> = R.plurals::class.java.fields.associate { it.getInt(null) to it.name }

    /** The resource ids of both modules: `R.string` as it is compiled for the tests. */
    private val names: Map<Int, String> = (R.string::class.java.fields + GlassesR.string::class.java.fields).associate { it.getInt(null) to it.name }

    override val locale: Locale = Locale.ENGLISH

    override fun string(id: Int, args: Array<Any>): String {
        val text = strings.getValue(names[id] ?: error("no string resource has the id $id"))
        return if (args.isEmpty()) text else String.format(Locale.ENGLISH, text, *args)
    }

    override fun plural(id: Int, count: Int, args: Array<Any>): String {
        val (one, other) = plurals.getValue(pluralNames[id] ?: error("no plural resource has the id $id"))
        return String.format(Locale.ENGLISH, if (count == 1) one else other, *args)
    }

    /** An XML text as Android reads it: the escapes, and spaces and line breaks as one space. */
    private fun plain(xml: String) = xml.trim().replace(Regex("\\s+"), " ").replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"").replace("\\@", "@").replace("\\?", "?")
}
