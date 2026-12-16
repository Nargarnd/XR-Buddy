package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.space.render.MotionToPhoton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MotionToPhotonTest {
    @Test fun `the view's layer is found for either host`() {
        val list = """
            Display 2 overlay
            SurfaceView[XR Buddy XR Space]@0#16734
            SurfaceView[XR Buddy XR Space]@0(BLAST)#16735
            SurfaceView[dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.space.XrSpaceActivity]@0(BLAST)#16800
        """.trimIndent()
        assertEquals("SurfaceView[XR Buddy XR Space]@0(BLAST)#16735", MotionToPhoton.layerName(list))
        assertEquals(
            "SurfaceView[dev.nargarnd.xrbuddy.debug/dev.nargarnd.xrbuddy.space.XrSpaceActivity]@0(BLAST)#16800",
            MotionToPhoton.layerName(list.lines().filterNot { it.contains("XR Buddy XR Space") }.joinToString("\n")),
        )
        assertNull(MotionToPhoton.layerName("SurfaceView[Something else]@0(BLAST)#1"))
        // Android 17's list (POCO F8 Ultra, 2026-12-14).
        val a17 = """
            RequestedLayerState{3d0442b SurfaceView[XR Buddy XR Space]#95238 parentId=95237 relativeParentId=95236 z=-2}
            RequestedLayerState{3d0442b SurfaceView[XR Buddy XR Space](BLAST)#95239 parentId=95238}
            RequestedLayerState{4a47df3 SurfaceView[XR Buddy work display](BLAST)#95182 parentId=95181}
        """.trimIndent()
        assertEquals("3d0442b SurfaceView[XR Buddy XR Space](BLAST)#95239", MotionToPhoton.layerName(a17))
    }

    @Test fun `pending and empty frames are skipped`() {
        val out = "8333333\n100\t200\t150\n0\t0\t0\n300\t9223372036854775807\t350\n400\t500\t450\n"
        val f = MotionToPhoton.parse(out)
        assertEquals(2, f.size)
        assertEquals(500L, f[1][1])
    }

    @Test fun `each frame takes the sample of the last drawing before it was ready`() {
        // Frames (desired, present, ready); poses (sample, drawn).
        val frames = listOf(longArrayOf(0, 30_000_000, 12_000_000), longArrayOf(0, 38_000_000, 20_000_000))
        val poses = listOf(5_000_000L to 10_000_000L, 13_000_000L to 18_000_000L, 21_000_000L to 26_000_000L)
        assertEquals(listOf(25_000_000L, 25_000_000L), MotionToPhoton.match(frames, poses))
    }

    @Test fun `a frame ready long after any drawing is not ours`() {
        val frames = listOf(longArrayOf(0, 300_000_000, 200_000_000))
        assertEquals(emptyList<Long>(), MotionToPhoton.match(frames, listOf(1L to 10_000_000L)))
    }

    @Test fun `the lead follows the display's rate`() {
        // Galaxy Tab S8 with the Beast (#100): space:mtp p50 about 25 ms at 120 Hz, 40 ms at 60 Hz.
        assertEquals(25.0, SpaceRules.leadNs(120f) / 1e6, 0.1)
        assertEquals(40.0, SpaceRules.leadNs(60f) / 1e6, 0.1)
        assertEquals(30.0, SpaceRules.leadNs(90f) / 1e6, 0.1)
        // A rate the display does not give: held to 30..240 Hz, not a lead of seconds or of none.
        assertEquals(SpaceRules.leadNs(30f), SpaceRules.leadNs(0f))
        assertEquals(SpaceRules.leadNs(240f), SpaceRules.leadNs(1000f))
    }
}
