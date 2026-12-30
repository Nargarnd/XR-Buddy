package dev.nargarnd.xrbuddy.texts

import org.junit.Assert.assertEquals
import org.junit.Test

/** What [KotlinTexts] takes for a text of the user. */
class KotlinTextsTest {
    private fun texts(source: String) = KotlinTexts.find(source).map { it.text }

    @Test fun textsGivenToAControlAreFound() {
        assertEquals(listOf("Lock phone"), texts("""Text("Lock phone", color = Xr.Text)"""))
        assertEquals(listOf("3D", "Depth, NPU"), texts("""ChevronRow("3D", trailing = "Depth, NPU") { open() }"""))
        assertEquals(listOf("OK"), texts("""Pill("OK") { }"""))
    }

    @Test fun aReasonThatAFunctionReturnsIsFound() {
        assertEquals(listOf("Not available on {}"), texts("""fun why(name: String) = "Not available on ${'$'}name" """))
        assertEquals(listOf("Weak"), texts("""enum class S(val label: String) { Weak("Weak") }"""))
    }

    @Test fun aTemplateIsOnePlaceAndItsOwnStringsAreLookedAt() {
        assertEquals(listOf("Phone", "Sent to the {} now"), texts("""val a = "Sent to the ${'$'}{if (x) "Phone" else y("}")} now" """).sorted())
    }

    @Test fun theLogAndKeysAreNotTexts() {
        assertEquals(emptyList<String>(), texts("""log("Glasses display gone"); app.log.log("Session: restarting ${'$'}{a("Not this one")}")"""))
        assertEquals(emptyList<String>(), texts("""prefs.getString("desktopStrength", null); Log.i(TAG, "Cursor back after idle")"""))
        assertEquals(emptyList<String>(), texts("""val key = "xr_space_windows"; val cmd = "settings_put"; @Suppress("Unused thing here") fun a() {}"""))
    }

    @Test fun lowerCaseIsATextOnlyWhereItIsShown() {
        assertEquals(emptyList<String>(), texts("""val report = "no usable range"; shell("wm density 240 -d 2")"""))
        assertEquals(listOf("switching the glasses to 3D"), texts("""_state.value = State.Preparing(why ?: "switching the glasses to 3D")"""))
    }

    @Test fun shortTextsAndTextsWithSignsAreFound() {
        for (t in listOf("On", "OK", "Off", "Step 2", "Wi-Fi is off", "Re-plug the glasses", "Can’t open it", "Loading… please wait", "3D depth"))
            assertEquals(listOf(t), texts("val a = \"$t\""))
        assertEquals(listOf("Open {}"), texts("""val a = "Open ${'$'}label" """))
    }

    @Test fun aValueForTalkBackOrALabelIsFoundInLowerCase() {
        assertEquals(listOf("volume"), texts("""Modifier.semantics { contentDescription = "volume" }"""))
        assertEquals(listOf("on", "off"), texts("""Row(trailing = if (a) "on" else "off", key = "row_key")"""))
        assertEquals(emptyList<String>(), texts("""if (label == "row_key") go("other_key")"""))
    }

    @Test fun anEscapedQuoteCharacterAndALabelledThisDoNotHideATextAfterThem() {
        assertEquals(listOf("The text after"), texts("""val q = '\''; val a = "The text after" """))
        assertEquals(listOf("The text after"), texts("""this@Foo.show("The text after")"""))
    }

    @Test fun commentsCharactersAndRawStringsAreSkipped() {
        assertEquals(listOf("Real text here"), texts("// Text(\"Not this\")\n/* \"Nor this /* one */ here\" */ val c = '\"'; val r = \"\"\"raw text here\"\"\"; Text(\"Real text here\")"))
    }

    @Test fun aStringAfterALogCallIsStillFound() {
        assertEquals(listOf("The text after"), texts("""onClick = { log("Not a text"); show("The text after") }"""))
    }

    @Test fun theLineIsTheStringsOwn() {
        assertEquals(3, KotlinTexts.find("val a = 1\n\nText(\"Third line\")").single().line)
    }
}
