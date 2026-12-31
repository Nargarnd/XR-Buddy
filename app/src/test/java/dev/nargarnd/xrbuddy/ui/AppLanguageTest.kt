package dev.nargarnd.xrbuddy.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppLanguageTest {
    private fun set(chosen: List<String>, given: List<String>) = languagesToSet(chosen, given)

    @Test fun `the app follows the phone while nothing is chosen`() = assertNull(set(emptyList(), listOf("en-GB")))

    @Test fun `resources in the chosen language stay as they are`() = assertNull(set(listOf("es-ES"), listOf("es-ES", "en-GB")))

    @Test fun `the chosen language goes before the phone's`() {
        assertEquals(listOf("es-ES", "en-GB"), set(listOf("es-ES"), listOf("en-GB")))
        assertEquals(listOf("es-ES"), set(listOf("es-ES"), emptyList()))
    }

    @Test fun `a language the phone has too is there once`() =
        assertEquals(listOf("es-ES", "en-GB"), set(listOf("es-ES"), listOf("en-GB", "es-ES")))
}
