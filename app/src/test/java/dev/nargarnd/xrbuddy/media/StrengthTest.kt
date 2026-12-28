package dev.nargarnd.xrbuddy.media

import dev.nargarnd.xrbuddy.media.SbsSession.Strength
import org.junit.Assert.assertEquals
import org.junit.Test

/** The 3D depth films and the 3D desktop start with (#217). */
class StrengthTest {
    @Test fun bothStartAtMedium() {
        assertEquals(Strength.Medium, Strength.of(null))
        assertEquals(Strength.Medium, Strength.ofDesktop(desktop = null, film = null))
    }

    @Test fun aStoredWeakNobodyPickedBecomesMedium() {
        assertEquals(Strength.Medium, Strength.ofDesktop(desktop = "Weak", film = null))
    }

    @Test fun aPickStays() {
        for (s in Strength.entries) {
            assertEquals(s, Strength.of(s.name))
            assertEquals(s, Strength.ofDesktop(desktop = s.name, film = s.name))
        }
    }

    @Test fun anUnknownNameIsTheStart() {
        assertEquals(Strength.Medium, Strength.of("Huge"))
    }
}
