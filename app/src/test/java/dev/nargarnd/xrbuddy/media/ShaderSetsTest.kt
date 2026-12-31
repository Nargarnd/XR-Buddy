package dev.nargarnd.xrbuddy.media

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ShaderSetsTest {
    @Before fun clean() = ShaderSets.clear()

    @Test fun `the report names each set with its last build`() {
        assertEquals("plain: not used yet; AI 3D: not used yet; HUD: not used yet", ShaderSets.report())
        ShaderSets.built(ShaderSet.Plain, 1, 2_600_000)
        ShaderSets.failed(ShaderSet.Hud, "compile failed: \n")
        ShaderSets.built(ShaderSet.Hud, 6, 41_000_000)
        assertEquals("plain: 1 program(s) in 3 ms; AI 3D: not used yet; HUD: 6 program(s) in 41 ms", ShaderSets.report())
    }

    @Test fun `a failure keeps the driver's first line`() {
        assertEquals("HUD: failed (ERROR: 0:2: undeclared)", ShaderSets.failed(ShaderSet.Hud, "\n  ERROR: 0:2: undeclared\nERROR: 1 compilation errors"))
        assertEquals("HUD: failed (no reason given)", ShaderSets.failed(ShaderSet.Hud, null))
        assertEquals("HUD: failed (${"x".repeat(200)})", ShaderSets.failed(ShaderSet.Hud, "x".repeat(900)))
    }
}
