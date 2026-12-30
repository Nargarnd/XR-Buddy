package dev.nargarnd.xrbuddy.texts

import dev.nargarnd.xrbuddy.R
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

    /** The app's resource ids: `R.string` as it is compiled for the tests. */
    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    override fun string(id: Int, args: Array<Any>): String {
        val text = strings.getValue(names[id] ?: error("no string resource has the id $id"))
        return if (args.isEmpty()) text else String.format(Locale.ENGLISH, text, *args)
    }

    override fun plural(id: Int, count: Int, args: Array<Any>): String = error("no plural is used in a test yet")

    /** An XML text as Android reads it: the escapes, and spaces and line breaks as one space. */
    private fun plain(xml: String) = xml.trim().replace(Regex("\\s+"), " ").replace("\\n", "\n").replace("\\'", "'").replace("\\\"", "\"").replace("\\@", "@").replace("\\?", "?")
}
