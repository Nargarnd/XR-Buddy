package dev.nargarnd.xrbuddy.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashRecordTest {
    private val trace = "java.lang.IllegalStateException: diag crash:test\n\tat dev.nargarnd.xrbuddy.X.y(X.kt:1)"

    private fun record(error: String = trace) = CrashRecord.format(
        atMs = 0L, where = "main thread", during = "use", error = error,
        version = "0.5.1 (18, debug)", phone = "Xiaomi 24117RK2CG · Android 16 (API 36) · QTI SM8635", fingerprint = "POCO/x/y:16/z",
    )

    @Test fun `the record names the app, the phone, the build and the error`() {
        val text = record()
        assertTrue(text.startsWith("XR Buddy closed last time\n"))
        assertTrue("App: XR Buddy 0.5.1 (18, debug)" in text)
        assertTrue("Phone: Xiaomi 24117RK2CG · Android 16 (API 36) · QTI SM8635" in text)
        assertTrue("Build: POCO/x/y:16/z" in text)
        assertTrue("During: use, main thread" in text)
        assertTrue(text.endsWith(trace))
    }

    @Test fun `the notice's line is the exception, not its stack`() {
        assertEquals("java.lang.IllegalStateException: diag crash:test", CrashRecord.headlineOf(record()))
        assertEquals("unknown error", CrashRecord.headlineOf("XR Buddy closed last time\nTime: 0"))
        assertEquals("unknown error", CrashRecord.headlineOf(record(error = "")))
    }

    @Test fun `a very long error is cut`() {
        assertTrue(record(error = "x".repeat(100_000)).length < 20_000)
    }

    @Test fun `Android's record of an end gets a record when the handler did not write one`() {
        val at = 10_000_000L
        // A Java crash the handler wrote a moment before the process ended: no second record.
        assertFalse(CrashRecord.recordsExit(CrashRecord.ExitKind.Crash, at, fileAt = at - 200))
        // A Java crash the handler missed (no file, or only an older one).
        assertTrue(CrashRecord.recordsExit(CrashRecord.ExitKind.Crash, at, fileAt = null))
        assertTrue(CrashRecord.recordsExit(CrashRecord.ExitKind.Crash, at, fileAt = at - 3_600_000))
        // What no handler in the app sees.
        assertTrue(CrashRecord.recordsExit(CrashRecord.ExitKind.NativeCrash, at, fileAt = at - 200))
        assertTrue(CrashRecord.recordsExit(CrashRecord.ExitKind.NotResponding, at, fileAt = null))
        assertTrue(CrashRecord.recordsExit(CrashRecord.ExitKind.StartFailed, at, fileAt = null))
        // Any other end (closed from Recents, an update, low memory).
        assertFalse(CrashRecord.recordsExit(null, at, fileAt = null))
    }

    @Test fun `file paths in shared storage and network addresses are removed`() {
        assertEquals(
            "java.io.FileNotFoundException: <file>.mkv: open failed: ENOENT",
            CrashRecord.scrub("java.io.FileNotFoundException: /storage/emulated/0/Download/My Holiday 2026.mkv: open failed: ENOENT"),
        )
        assertEquals("can't open <file> (a folder)", CrashRecord.scrub("can't open /sdcard/Movies/Private (a folder)"))
        assertEquals("connect to <address>:47989 failed", CrashRecord.scrub("connect to 192.168.1.23:47989 failed"))
        // The app's own files and the stack stay as they are.
        val own = "at dev.nargarnd.xrbuddy.X.y(X.kt:12) in /data/user/0/dev.nargarnd.xrbuddy/files/models/depth.tflite"
        assertEquals(own, CrashRecord.scrub(own))
        assertTrue("<file>.mp4" in record(error = "java.lang.IllegalStateException: /storage/emulated/0/a.mp4"))
    }
}
