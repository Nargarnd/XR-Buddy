package dev.nargarnd.xrbuddy.texts

/**
 * Finds the texts for the user that are written in Kotlin code as a literal (#221), for
 * [UntranslatedTextsTest]. It reads the source as characters: strings with their templates,
 * comments and brackets, and for each string the calls it is inside of.
 *
 * What counts as a text ([isText]): words that start with a capital, as a person reads them ("Lock
 * phone", "Weak"); and anything with a letter in it that is given to a control or a state that shows
 * it ([SHOWN]). Not counted: a string inside a call that only writes to the log or takes a key
 * ([NOT_SHOWN]), an annotation's argument, and a raw string (shaders, commands).
 *
 * So a text in lower case that is made far from its control is missed ("look up", put into a
 * sentence later). The pseudo-locale en-XA shows those on the screen.
 */
object KotlinTexts {
    /** [text]: the literal, with `{}` in place of each template. */
    data class Found(val line: Int, val text: String)

    /** Calls whose string is shown to the user, or read by TalkBack: one word is enough. */
    private val SHOWN = setOf(
        "Text", "Pill", "PrimaryButton", "SecondaryButton", "QuietButton", "ChevronRow", "ToggleRow", "ValueRow", "ValueSlider",
        "SectionLabel", "SubScreenHeader", "SettingsPage", "Caption", "AvailableWhen", "IconSquare", "makeText", "setContentTitle", "setContentText",
        "UiText.plain", "Preparing", "Starting",
    )

    /** Calls whose string the user never reads: the log, errors for the developer, keys and names. */
    private val NOT_SHOWN = setOf(
        "log", "logOnce", "error", "require", "requireNotNull", "check", "checkNotNull", "println", "Regex", "SimpleDateFormat", "File",
        "getSharedPreferences", "getString", "putString", "getBoolean", "putBoolean", "getInt", "putInt", "getFloat", "putFloat", "getLong", "putLong",
        "tourAnchor", "thread", "trace", "setName", "newWakeLock", "getMethod", "getDeclaredMethod", "getField", "getDeclaredField", "forName",
        "IllegalStateException", "IllegalArgumentException", "IOException", "Exception", "RuntimeException", "UnsupportedOperationException",
        "startsWith", "endsWith", "contains", "removePrefix", "removeSuffix", "substringAfter", "substringBefore", "split", "setTitle", "newPlainText",
    )
    private val LOG_OBJECTS = setOf("Log.i", "Log.w", "Log.d", "Log.e", "Log.v")

    /** A capital (also of a name: "XR Buddy", "3D depth") after signs and templates, then more words. */
    private val WORDS = Regex("""^(\{\}|[^A-Za-z{}])*[A-Z][A-Za-z']*[,:.]? +.*[A-Za-z{]""", RegexOption.DOT_MATCHES_ALL)
    private val ONE_WORD = Regex("""^[A-Z][a-z]{2,}[.…!?]?$""")

    fun isText(literal: String, calls: List<String>): Boolean {
        val inner = calls.lastOrNull { it != "" }
        if (calls.any { it in LOG_OBJECTS || it.substringAfterLast('.') in NOT_SHOWN || it.startsWith("@") }) return false
        val words = literal.replace("{}", " ")
        if (inner != null && (inner in SHOWN || inner.substringAfterLast('.') in SHOWN)) return words.any { it.isLetter() }
        return ONE_WORD.matches(literal) || (WORDS.containsMatchIn(literal) && words.count { it.isLetter() } >= 5)
    }

    fun find(source: String): List<Found> = Scanner(source).run()

    private class Scanner(private val s: String) {
        private var i = 0
        private var line = 1
        private val found = ArrayList<Found>()
        /** The open brackets: the name of the call for "(", "" for the others. */
        private val open = ArrayList<String>()
        /** The last name read, and where it ended: the call's name when "(" follows. */
        private var name = ""

        fun run(): List<Found> { code(untilBrace = false); return found.sortedBy { it.line } }

        /** Code up to the end, or up to the "}" that closes a template. */
        private fun code(untilBrace: Boolean) {
            var depth = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '\n' -> { line++; i++ }
                    s.startsWith("//", i) -> while (i < s.length && s[i] != '\n') i++
                    s.startsWith("/*", i) -> comment()
                    s.startsWith("\"\"\"", i) -> { raw(); name = "" }
                    c == '"' -> { string(); name = "" }
                    c == '\'' -> char()
                    c.isLetter() || c == '_' || c == '@' -> {
                        val from = i
                        i++
                        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '.' || (s[i] == ':' && s[from] == '@'))) i++
                        name = s.substring(from, i)
                    }
                    c == '(' -> { open += name; name = ""; i++ }
                    c == '{' || c == '[' -> { open += ""; name = ""; if (c == '{') depth++; i++ }
                    c == '}' && untilBrace && depth == 0 -> { i++; return }
                    c == ')' || c == '}' || c == ']' -> { open.removeLastOrNull(); name = ""; if (c == '}') depth--; i++ }
                    // remember<Foo>( ... ): the name stays across type arguments; any other sign ends it.
                    c == '<' || c == '>' || c == '?' || c == ' ' -> i++
                    else -> { name = ""; i++ }
                }
            }
        }

        private fun comment() {
            var depth = 0
            while (i < s.length) {
                if (s.startsWith("/*", i)) { depth++; i += 2 }
                else if (s.startsWith("*/", i)) { depth--; i += 2; if (depth == 0) return }
                else { if (s[i] == '\n') line++; i++ }
            }
        }

        private fun char() {
            i++
            if (i < s.length && s[i] == '\\') i++
            while (i < s.length && s[i] != '\'' && s[i] != '\n') i++
            if (i < s.length && s[i] == '\'') i++
        }

        private fun raw() {
            i += 3
            while (i < s.length && !s.startsWith("\"\"\"", i)) { if (s[i] == '\n') line++; i++ }
            i += 3
            while (i < s.length && s[i] == '"') i++
        }

        private fun string() {
            val at = line
            val out = StringBuilder()
            i++
            while (i < s.length && s[i] != '"') {
                when {
                    s[i] == '\\' -> { out.append(s, i, minOf(i + 2, s.length)); i += 2 }
                    s.startsWith("\${", i) -> { i += 2; code(untilBrace = true); out.append("{}") }
                    s[i] == '$' && i + 1 < s.length && (s[i + 1].isLetter() || s[i + 1] == '_') -> {
                        i++
                        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                        out.append("{}")
                    }
                    else -> { out.append(s[i]); i++ }
                }
            }
            i++
            val text = out.toString()
            if (isText(text, open)) found += Found(at, text)
        }
    }
}
