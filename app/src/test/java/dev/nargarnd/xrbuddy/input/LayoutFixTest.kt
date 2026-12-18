package dev.nargarnd.xrbuddy.input

import android.view.KeyCharacterMap
import android.view.KeyEvent
import dev.nargarnd.xrbuddy.input.LayoutFix.Key
import dev.nargarnd.xrbuddy.input.LayoutFix.Out
import org.junit.Assert.assertEquals
import org.junit.Test

/** A Spanish keyboard against the virtual keyboard's US map, for the keys the tests press. */
class LayoutFixTest {
    private val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
    private val altGr = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_RIGHT_ON
    private val acute = 0xB4 // ´
    private val circumflex = 0x2C6 // ˆ, as the key maps give the dead ^ key

    private val maps = object : LayoutFix.Maps {
        override fun real(keyCode: Int, metaState: Int): Int {
            val s = metaState and KeyEvent.META_SHIFT_ON != 0
            val g = metaState and KeyEvent.META_ALT_RIGHT_ON != 0
            return when (keyCode) {
                KeyEvent.KEYCODE_A -> if (s) 'A'.code else 'a'.code
                KeyEvent.KEYCODE_E -> if (s) 'E'.code else 'e'.code
                KeyEvent.KEYCODE_T -> 't'.code
                KeyEvent.KEYCODE_2 -> when { g -> '@'.code; s -> '"'.code; else -> '2'.code }
                KeyEvent.KEYCODE_SEMICOLON -> 'ñ'.code
                KeyEvent.KEYCODE_APOSTROPHE -> acute or KeyCharacterMap.COMBINING_ACCENT // the dead acute key
                KeyEvent.KEYCODE_GRAVE -> circumflex or KeyCharacterMap.COMBINING_ACCENT // Shift+` on Spanish: the dead ^ key
                KeyEvent.KEYCODE_SPACE -> ' '.code
                else -> 0
            }
        }
        override fun virtual(keyCode: Int, metaState: Int): Int {
            val s = metaState and KeyEvent.META_SHIFT_ON != 0
            return when (keyCode) {
                KeyEvent.KEYCODE_A -> if (s) 'A'.code else 'a'.code
                KeyEvent.KEYCODE_E -> if (s) 'E'.code else 'e'.code
                KeyEvent.KEYCODE_T -> 't'.code
                KeyEvent.KEYCODE_2 -> if (s) '@'.code else '2'.code
                KeyEvent.KEYCODE_SEMICOLON -> if (s) ':'.code else ';'.code
                KeyEvent.KEYCODE_APOSTROPHE -> if (s) '"'.code else '\''.code
                KeyEvent.KEYCODE_SPACE -> ' '.code
                else -> 0
            }
        }
        override fun virtualKeys(c: Char): List<Key>? = when (c) {
            '"' -> press(KeyEvent.KEYCODE_APOSTROPHE, shift = true)
            '@' -> press(KeyEvent.KEYCODE_2, shift = true)
            '´' -> null
            '^' -> press(KeyEvent.KEYCODE_6, shift = true)
            ' ' -> press(KeyEvent.KEYCODE_SPACE, shift = false)
            else -> if (c in 'a'..'z') press(KeyEvent.KEYCODE_A + (c - 'a'), shift = false) else null
        }
        override fun deadChar(accent: Int, c: Int): Int = when {
            c == ' '.code -> accent // as Android: an accent and a space give the accent
            accent == this@LayoutFixTest.acute && c == 'e'.code -> 'é'.code
            else -> 0
        }
    }

    private fun press(code: Int, shift: Boolean): List<Key> {
        val m = if (shift) this.shift else 0
        return if (shift) listOf(
            Key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SHIFT_LEFT, m), Key(KeyEvent.ACTION_DOWN, code, m),
            Key(KeyEvent.ACTION_UP, code, m), Key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SHIFT_LEFT, 0),
        ) else listOf(Key(KeyEvent.ACTION_DOWN, code, 0), Key(KeyEvent.ACTION_UP, code, 0))
    }

    private val fix = LayoutFix(maps)

    @Test fun `a key that types the same character on both maps goes as it is`() {
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_A, 0))
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_A, shift))
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_2, 0))
    }

    @Test fun `a key that types nothing goes as it is`() {
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_DPAD_LEFT, 0))
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_SHIFT_LEFT, shift))
    }

    @Test fun `Shift+2 on a Spanish keyboard types a double quote, through the US map's keys`() =
        assertEquals(Out.Keys(press(KeyEvent.KEYCODE_APOSTROPHE, shift = true)), fix.translate(KeyEvent.KEYCODE_2, shift))

    @Test fun `AltGr types the layout's character too`() =
        assertEquals(Out.Keys(press(KeyEvent.KEYCODE_2, shift = true)), fix.translate(KeyEvent.KEYCODE_2, altGr))

    @Test fun `shortcuts go as they are, whatever the layout`() {
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_2, KeyEvent.META_CTRL_ON or shift))
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_SEMICOLON, KeyEvent.META_META_ON))
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_2, KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON))
    }

    @Test fun `a character the US map does not have can't be typed`() =
        assertEquals(Out.Untypeable("ñ"), fix.translate(KeyEvent.KEYCODE_SEMICOLON, 0))

    @Test fun `a dead key is held, and the next key types the joined character`() {
        assertEquals(Out.Held, fix.translate(KeyEvent.KEYCODE_APOSTROPHE, 0))
        assertEquals(Out.Untypeable("é"), fix.translate(KeyEvent.KEYCODE_E, 0))
        // The accent is used up: the next e is a plain e.
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_E, 0))
    }

    @Test fun `an accent before a character it does not join keeps the character, and drops only the accent the US map lacks`() {
        assertEquals(Out.Held, fix.translate(KeyEvent.KEYCODE_APOSTROPHE, 0))
        assertEquals(Out.Keys(press(KeyEvent.KEYCODE_T, shift = false), dropped = 1), fix.translate(KeyEvent.KEYCODE_T, 0))
    }

    @Test fun `the dead circumflex and a space type an ASCII caret`() {
        assertEquals(Out.Held, fix.translate(KeyEvent.KEYCODE_GRAVE, shift))
        assertEquals(Out.Keys(press(KeyEvent.KEYCODE_6, shift = true)), fix.translate(KeyEvent.KEYCODE_SPACE, 0))
    }

    @Test fun `the dead circumflex before a consonant types a caret and the consonant`() {
        assertEquals(Out.Held, fix.translate(KeyEvent.KEYCODE_GRAVE, shift))
        assertEquals(Out.Keys(press(KeyEvent.KEYCODE_6, shift = true) + press(KeyEvent.KEYCODE_T, shift = false)), fix.translate(KeyEvent.KEYCODE_T, 0))
    }

    @Test fun `Shift held after a dead key keeps the accent for the next character`() {
        assertEquals(Out.Held, fix.translate(KeyEvent.KEYCODE_APOSTROPHE, 0))
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_SHIFT_LEFT, shift))
        assertEquals(Out.Keys(press(KeyEvent.KEYCODE_T, shift = false), dropped = 1), fix.translate(KeyEvent.KEYCODE_T, shift))
    }

    @Test fun `a shortcut after a dead key drops the accent`() {
        assertEquals(Out.Held, fix.translate(KeyEvent.KEYCODE_APOSTROPHE, 0))
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON))
        assertEquals(Out.AsIs, fix.translate(KeyEvent.KEYCODE_A, 0))
    }
}
