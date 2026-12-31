package dev.nargarnd.xrbuddy.media

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

class ShaderSetsTest {
    @Before fun clean() = ShaderSets.clear()

    @Test fun `the report names each set with its last build`() {
        assertEquals("plain: not used yet; AI 3D: not used yet; HUD: not used yet", ShaderSets.report())
        ShaderSets.built(ShaderSet.Plain, 1, 2_600_000)
        ShaderSets.failed(ShaderSet.Hud, 2, "compile failed: \n")
        ShaderSets.built(ShaderSet.Hud, 6, 41_000_000)
        assertEquals("plain: 1 program(s) in 3 ms; AI 3D: not used yet; HUD: 6 program(s) in 41 ms", ShaderSets.report())
    }

    @Test fun `a failure keeps the driver's lines, also after an empty one`() {
        assertEquals(
            "HUD: failed at program 2 (compile failed: | ERROR: 0:2: undeclared | ERROR: 1 compilation errors)",
            ShaderSets.failed(ShaderSet.Hud, 2, "compile failed: \n  ERROR: 0:2: undeclared\n\nERROR: 1 compilation errors\n"),
        )
        assertEquals("HUD: failed at program 1 (no reason given)", ShaderSets.failed(ShaderSet.Hud, 1, null))
        assertEquals("HUD: failed at program 1 (${"x".repeat(300)})", ShaderSets.failed(ShaderSet.Hud, 1, "x".repeat(900)))
    }
}
