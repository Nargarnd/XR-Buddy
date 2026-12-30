package dev.nargarnd.xrbuddy.text

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import dev.nargarnd.xrbuddy.glasses.R
import java.util.Locale

/**
 * A text for the user, made by code that has no [Context] (#221): a reason, an error. It holds the
 * string resource and its arguments, not the words, so the same message can be
 *  - shown in the user's language ([text] with the screen's resources; in Compose,
 *    `UiText.text()` in `util/UiTextCompose.kt`);
 *  - written to the log and the device report in English: [toString] is the English text, so a
 *    message put into a log line ("$why") is in English in every language.
 *
 * Two messages are equal when their resource and arguments are, whatever the language: unit tests
 * compare them so, or by their English text. An argument can be a [UiText] itself.
 */
sealed class UiText {
    /** The words, from [texts]. */
    abstract fun text(texts: Texts): String

    /** The words in the language of [context]. Not for a log line: that is [toString]. */
    fun text(context: Context): String = text(ResourceTexts(context.resources))

    /** The English words, for the log and the device report. */
    final override fun toString(): String = english?.let { text(it) } ?: describe()

    /** What [toString] gives while no English texts are set (a unit test that needs none). */
    protected abstract fun describe(): String

    private data class Res(@param:StringRes val id: Int, val args: List<Any>) : UiText() {
        override fun text(texts: Texts) = texts.string(id, args.words(texts))
        override fun describe() = "text $id $args"
    }

    private data class Plural(@param:PluralsRes val id: Int, val count: Int, val args: List<Any>) : UiText() {
        override fun text(texts: Texts) = texts.plural(id, count, args.words(texts))
        override fun describe() = "plural $id $count $args"
    }

    private data class Plain(val words: String) : UiText() {
        override fun text(texts: Texts) = words
        override fun describe() = words
    }

    private data class Language(val tag: String) : UiText() {
        override fun text(texts: Texts): String {
            val name = Locale.forLanguageTag(tag).getDisplayLanguage(texts.locale)
            // Some languages write the names of languages in lower case; here the name stands alone. An unknown one is its tag.
            return if (name.isBlank() || name == tag) tag else name.replaceFirstChar { it.titlecase(texts.locale) }
        }
        override fun describe() = tag
    }

    companion object {
        /** The English texts [toString] uses. The app sets them first thing at its start. */
        @Volatile var english: Texts? = null

        operator fun invoke(@StringRes id: Int, vararg args: Any): UiText = Res(id, args.toList())

        /** A text with a count: [args] are its format arguments, the count itself among them where the text shows it. */
        fun plural(@PluralsRes id: Int, count: Int, vararg args: Any): UiText = Plural(id, count, args.toList())

        /** Words that are not ours to translate (an exception's message, a device's name), or are not a resource yet. */
        fun plain(words: String): UiText = Plain(words)

        /** The name of the language [tag] ("ja"): Japanese, Japonés. */
        fun language(tag: String): UiText = Language(tag)

        private fun List<Any>.words(texts: Texts): Array<Any> = map { if (it is UiText) it.text(texts) else it }.toTypedArray()
    }
}

/** Where the words of a [UiText] come from. */
interface Texts {
    /** The language of the words, for a name that Java knows ([UiText.language]). */
    val locale: Locale
    fun string(@StringRes id: Int, args: Array<Any>): String
    fun plural(@PluralsRes id: Int, count: Int, args: Array<Any>): String
}

/** The string resources, in the language of [resources]. */
class ResourceTexts(private val resources: Resources) : Texts {
    // Not the configuration's: on a phone in a language that the app does not have, the texts are English.
    override val locale: Locale get() = Locale.forLanguageTag(resources.getString(R.string.texts_language))
    // Without arguments the text is not a format: a "%" in it is a percent sign.
    override fun string(id: Int, args: Array<Any>): String = if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)
    override fun plural(id: Int, count: Int, args: Array<Any>): String =
        if (args.isEmpty()) resources.getQuantityText(id, count).toString() else resources.getQuantityString(id, count, *args)

    companion object {
        /** The English texts, whatever the language of the phone and of the app. */
        fun english(context: Context): ResourceTexts = ResourceTexts(
            context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }).resources,
        )
    }
}
