package dev.nargarnd.xrbuddy.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No new text for the user goes into the code as a literal: it is a string resource
 * (docs/TRANSLATING.md, #220). [KotlinTexts] finds the literals of `app` and `glasses-sdk`. Each one
 * must be in one of two lists of `src/test/resources/`:
 *  - `texts-to-move.txt`: the texts that were there when this check came (#221). The list only gets
 *    shorter: the phases of #220 move them.
 *  - `texts-in-english.txt`: strings that look like a text and stay in English on purpose (a line of
 *    the log, a part of the device report, a name).
 * An entry whose literal is gone must go from its list. `XRBUDDY_UPDATE_TEXTS=1` does that; it never
 * adds one. The number of texts left, by area, is written to `build/reports/texts/`; CI prints it.
 */
class UntranslatedTextsTest {
    private val sources = listOf(File("src/main/java"), File("../glasses-sdk/src/main/java"))
    private val toMove = File("src/test/resources/texts-to-move.txt")
    private val inEnglish = File("src/test/resources/texts-in-english.txt")

    /** Files with nothing the user reads on a screen: their strings are for the log or the report. */
    private val skipped = setOf(
        "DiagReceiver.kt", "DeviceReport.kt", "HeadTrackingDiag.kt", "SpaceDisplayDiag.kt", "HostImuDiag.kt",
        "CrashRecord.kt", "UsbInventory.kt", "KnownGlasses.kt", "SpacePerf.kt", "ImuWatch.kt", "UvcInfo.kt",
    )

    private data class Text(val file: String, val text: String) { override fun toString() = "$file: $text" }

    private fun inCode(): List<Pair<Text, Int>> = sources.flatMap { root ->
        assertTrue("no sources in ${root.absolutePath}", root.isDirectory)
        root.walkTopDown().filter { it.extension == "kt" && it.name !in skipped }.sortedBy { it.invariantSeparatorsPath }.flatMap { f ->
            val name = f.invariantSeparatorsPath.substringAfter("dev/nargarnd/xrbuddy/").let { if (root === sources[1]) "glasses-sdk/$it" else it }
            KotlinTexts.find(f.readText().replace("\r\n", "\n")).map { Text(name, it.text) to it.line }
        }
    }

    private fun read(list: File): List<Text> = if (!list.isFile) emptyList() else list.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        .map { l -> Text(l.substringBefore(": "), l.substringAfter(": ")) }

    @Test fun everyTextInTheCodeIsKnown() {
        val code = inCode()
        val left = (read(toMove) + read(inEnglish)).toMutableList()
        val new = code.filterNot { (t, _) -> left.remove(t) }
        report(code.map { it.first })
        if (System.getenv("XRBUDDY_UPDATE_TEXTS") == "1") { drop(left); return }
        assertTrue(
            "Texts for the user written in the code. Make each one a string resource (docs/TRANSLATING.md). If the user never reads it, " +
                "add its line to app/src/test/resources/texts-in-english.txt:\n" + new.joinToString("\n") { (t, line) -> "  $t   (line $line)" },
            new.isEmpty(),
        )
        assertTrue(
            "These entries of texts-to-move.txt or texts-in-english.txt are not in the code any more. Run the test once with " +
                "XRBUDDY_UPDATE_TEXTS=1 to take them out:\n" + left.joinToString("\n") { "  $it" },
            left.isEmpty(),
        )
    }

    /** Takes [gone] out of the lists, with their comments and order as they are. */
    private fun drop(gone: List<Text>) {
        val rest = gone.toMutableList()
        for (list in listOf(toMove, inEnglish)) {
            if (!list.isFile) continue
            val lines = list.readLines().filterNot { l -> !l.startsWith("#") && l.isNotBlank() && rest.remove(Text(l.substringBefore(": "), l.substringAfter(": "))) }
            list.writeText(lines.joinToString("\n", postfix = "\n"))
        }
    }

    /** How many texts each area still has to move. */
    private fun report(code: List<Text>) {
        val english = read(inEnglish).toMutableList()
        val moving = code.filterNot { english.remove(it) }
        val byArea = moving.groupingBy { it.file.substringBefore('/', "(app)") }.eachCount().entries.sortedByDescending { it.value }
        val lines = listOf("Texts still in the code, by area (#220): ${moving.size}") + byArea.map { (area, n) -> "  %-14s %4d".format(area, n) }
        File("build/reports/texts").apply { mkdirs() }.resolve("texts-to-move.txt").writeText(lines.joinToString("\n", postfix = "\n"))
        File("build/reports/texts/all.txt").writeText(moving.joinToString("\n", postfix = "\n"))
    }

    @Test fun theListsAreSorted() {
        for (list in listOf(toMove, inEnglish)) {
            val files = read(list).map { it.file }
            assertEquals("${list.name} is not in the order of the files", files.distinct().size, files.zipWithNext().count { (a, b) -> a != b } + if (files.isEmpty()) 0 else 1)
        }
    }
}
