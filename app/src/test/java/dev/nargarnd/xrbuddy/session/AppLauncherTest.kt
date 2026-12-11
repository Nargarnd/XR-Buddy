package dev.nargarnd.xrbuddy.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `am start` command Glasses Home runs through `sh -c`, and how its output is read. */
class AppLauncherTest {

    /** What `sh -c` gives `am` as the component: the word after `-n`, unquoted as a shell would. */
    private fun componentAsShellSees(cmd: String): String {
        val word = cmd.substringAfter(" -n ")
        val out = StringBuilder()
        var i = 0
        while (i < word.length) {
            if (word[i] == '\'') {
                val end = word.indexOf('\'', i + 1)
                out.append(word, i + 1, end); i = end + 1
            } else if (word[i] == '\\') {
                out.append(word[i + 1]); i += 2
            } else {
                out.append(word[i]); i++
            }
        }
        return out.toString()
    }

    @Test fun aDollarInTheClassNameReachesAmAsIs() {
        val cmd = AppLauncher.startCommand("com.google.android.youtube/.app.honeycomb.Shell\$HomeActivity", 13)
        assertEquals("com.google.android.youtube/.app.honeycomb.Shell\$HomeActivity", componentAsShellSees(cmd))
        assertTrue(cmd, cmd.startsWith("am start -W --display 13 "))
    }

    @Test fun aQuoteInANameStaysOneWord() {
        assertEquals("'a'\\''b'", AppLauncher.shellQuote("a'b"))
        assertEquals("a'b", componentAsShellSees("x -n " + AppLauncher.shellQuote("a'b")))
    }

    @Test fun aRefusedStartSaysWhy() {
        val out = """
            Starting: Intent { act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10000000 cmp=com.google.android.youtube/.app.honeycomb.Shell }
            Error type 3
            Error: Activity class {com.google.android.youtube/com.google.android.youtube.app.honeycomb.Shell} does not exist.
        """.trimIndent()
        assertEquals("Error: Activity class {com.google.android.youtube/com.google.android.youtube.app.honeycomb.Shell} does not exist.", AppLauncher.refusal(out))
        assertEquals(AppLauncher.refusal(out), AppLauncher.summary(out))
    }

    @Test fun anExceptionIsARefusal() {
        val out = "Starting: Intent { cmp=a/.B }\nException occurred while executing 'start':\njava.lang.SecurityException: Permission Denial: starting Intent"
        assertEquals("Exception occurred while executing 'start': java.lang.SecurityException: Permission Denial: starting Intent", AppLauncher.refusal(out))
    }

    @Test fun aStartOnAnotherTaskIsNotARefusal() {
        val out = """
            Starting: Intent { act=android.intent.action.MAIN cmp=com.android.chrome/com.google.android.apps.chrome.Main }
            Warning: Activity not started, intent has been delivered to currently running top-most instance.
            Status: ok
            LaunchState: UNKNOWN (0)
            Complete
        """.trimIndent()
        assertNull(AppLauncher.refusal(out))
        assertEquals("Status: ok", AppLauncher.summary(out))
    }

    /** A shell service whose process died under the call: a refusal with its reason, as Android's own. */
    @Test fun aDeadShellServiceIsARefusal() {
        val out = AppLauncher.shellGone("DeadObjectException")
        assertEquals("Error: the shell service is not available (DeadObjectException)", AppLauncher.refusal(out))
        assertEquals(AppLauncher.refusal(out), AppLauncher.summary(out))
    }
}
