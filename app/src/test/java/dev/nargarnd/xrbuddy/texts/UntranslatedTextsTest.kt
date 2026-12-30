package dev.nargarnd.xrbuddy.texts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No new text for the user goes into the code as a literal: it is a string resource
 * (docs/TRANSLATING.md, #220). [KotlinTexts] finds the literals of `app` and `glasses-sdk`. Each one
 * must be in `src/test/resources/texts-in-english.txt`: strings that look like a text and stay in
 * English on purpose (a line of the log, a part of the device report, a name).
 * An entry whose literal is gone must go from the list. `XRBUDDY_UPDATE_TEXTS=1` does that; it never
 * adds one.
 */
class UntranslatedTextsTest {
    private val sources = listOf(File("src/main/java"), File("../glasses-sdk/src/main/java"))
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

    private fun read(list: File): List<Text> = list.readLines().filter { it.isNotBlank() && !it.startsWith("#") }
        .map { l -> Text(l.substringBefore(": "), l.substringAfter(": ")) }

    @Test fun everyTextInTheCodeIsKnown() {
        val code = inCode()
        val left = read(inEnglish).toMutableList()
        val new = code.filterNot { (t, _) -> left.remove(t) }
        if (System.getenv("XRBUDDY_UPDATE_TEXTS") == "1") { drop(left); return }
        assertTrue(
            "Texts for the user written in the code. Make each one a string resource (docs/TRANSLATING.md). If the user never reads it, " +
                "add its line to app/src/test/resources/texts-in-english.txt:\n" + new.joinToString("\n") { (t, line) -> "  $t   (line $line)" },
            new.isEmpty(),
        )
        assertTrue(
            "These entries of texts-in-english.txt are not in the code any more. Run the test once with " +
                "XRBUDDY_UPDATE_TEXTS=1 to take them out:\n" + left.joinToString("\n") { "  $it" },
            left.isEmpty(),
        )
    }

    /** Takes [gone] out of the list, with its comments and order as they are. */
    private fun drop(gone: List<Text>) {
        val rest = gone.toMutableList()
        val lines = inEnglish.readLines().filterNot { l -> !l.startsWith("#") && l.isNotBlank() && rest.remove(Text(l.substringBefore(": "), l.substringAfter(": "))) }
        inEnglish.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    @Test fun theListIsSorted() {
        val files = read(inEnglish).map { it.file }
        assertEquals("${inEnglish.name} is not in the order of the files", files.distinct().size, files.zipWithNext().count { (a, b) -> a != b } + if (files.isEmpty()) 0 else 1)
    }
}
