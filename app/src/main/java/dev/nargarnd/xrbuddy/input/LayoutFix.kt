package dev.nargarnd.xrbuddy.input

import android.view.KeyCharacterMap
import android.view.KeyEvent

/**
 * Keeps the external keyboard's layout on the glasses. Android gives an injected key the virtual
 * keyboard's device, and so its key map (a US layout): a Spanish keyboard's Shift+2 would type `@`
 * instead of `"`. For a key that types a character, [translate] compares what the keyboard's own
 * map types with what the virtual map would, and when they differ it sends the virtual map's keys
 * for that character instead. A dead key (an accent) is held and joined to the next character.
 * Shortcuts (Ctrl, Meta or left Alt held) and keys that type nothing go as they are.
 *
 * The key maps give a dead key's accent as a spacing accent (ˆ, ˋ, ˜); those that have an ASCII
 * form (^, `, ~) are sent as it. A character the virtual map cannot type (ñ, á, €: not on a US
 * layout) cannot go as keys at all: it is dropped ([Out.Keys.dropped], [Out.Untypeable]), and the
 * characters around it still go.
 */
internal class LayoutFix(private val maps: Maps) {

    interface Maps {
        /** What the external keyboard types for this key: a code point, or 0; [KeyCharacterMap.COMBINING_ACCENT] marks a dead key. */
        fun real(keyCode: Int, metaState: Int): Int
        /** What the virtual keyboard types for the same key. */
        fun virtual(keyCode: Int, metaState: Int): Int
        /** The virtual keyboard's keys that type [c] (down and up, with their meta states), or null. */
        fun virtualKeys(c: Char): List<Key>?
        /** [accent] joined to [c] (KeyCharacterMap.getDeadChar), or 0. */
        fun deadChar(accent: Int, c: Int): Int
    }

    data class Key(val action: Int, val keyCode: Int, val metaState: Int)

    sealed interface Out {
        /** Send the key as it is. */
        data object AsIs : Out
        /** Send these keys in place of it; [dropped] characters had no virtual key. */
        data class Keys(val keys: List<Key>, val dropped: Int = 0) : Out
        /** A dead key, held for the next one: send nothing. */
        data object Held : Out
        /** Characters with no virtual key, none of them: send nothing. */
        data class Untypeable(val text: String) : Out
    }

    private var accent = 0

    /** A key going down (not a repeat of a dead key). */
    fun translate(keyCode: Int, metaState: Int): Out {
        if (metaState and SHORTCUT_META != 0) { accent = 0; return Out.AsIs }
        val real = maps.real(keyCode, metaState)
        if (real == 0) return Out.AsIs // Shift, arrows, F keys: accents stay held through them, as on a PC
        if (real and KeyCharacterMap.COMBINING_ACCENT != 0) {
            val dead = real and KeyCharacterMap.COMBINING_ACCENT_MASK
            if (accent != 0) {
                // Two dead keys: the first one's accent, then wait for the next character.
                val first = accent
                accent = dead
                return type(String(Character.toChars(first)))
            }
            accent = dead
            return Out.Held
        }
        if (accent != 0) {
            val first = accent
            accent = 0
            val joined = maps.deadChar(first, real)
            // No joined character (an accent before a consonant): the accent, then the character.
            return type(if (joined != 0) String(Character.toChars(joined)) else String(Character.toChars(first)) + String(Character.toChars(real)))
        }
        if (maps.virtual(keyCode, metaState) == real) return Out.AsIs
        return type(String(Character.toChars(real)))
    }

    private fun type(text: String): Out {
        val keys = ArrayList<Key>()
        var dropped = 0
        for (c in text) {
            val k = maps.virtualKeys(ASCII_ACCENTS[c] ?: c)
            if (k == null) dropped++ else keys += k
        }
        return if (keys.isEmpty()) Out.Untypeable(text) else Out.Keys(keys, dropped)
    }

    companion object {
        /** Held modifiers that make a key a shortcut. Right Alt (AltGr) types characters on many layouts. */
        const val SHORTCUT_META = KeyEvent.META_CTRL_ON or KeyEvent.META_META_ON or KeyEvent.META_ALT_LEFT_ON

        /** Spacing accents (what a dead key gives) with an ASCII form: circumflex, grave, tilde. */
        val ASCII_ACCENTS = mapOf('\u02C6' to '^', '\u02CB' to '`', '\u02DC' to '~')

        /** No key map: every key goes as it is. */
        val NONE: Maps = object : Maps {
            override fun real(keyCode: Int, metaState: Int) = 0
            override fun virtual(keyCode: Int, metaState: Int) = 0
            override fun virtualKeys(c: Char): List<Key>? = null
            override fun deadChar(accent: Int, c: Int) = 0
        }

        /** The real key maps: [deviceId]'s and the virtual keyboard's. Throws when [deviceId] has none. */
        fun androidMaps(deviceId: Int): Maps = object : Maps {
            private val device = KeyCharacterMap.load(deviceId)
            private val virtual = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            override fun real(keyCode: Int, metaState: Int) = device.get(keyCode, metaState)
            override fun virtual(keyCode: Int, metaState: Int) = virtual.get(keyCode, metaState)
            override fun virtualKeys(c: Char) = virtual.getEvents(charArrayOf(c))?.map { Key(it.action, it.keyCode, it.metaState) }
            override fun deadChar(accent: Int, c: Int) = KeyCharacterMap.getDeadChar(accent, c)
        }
    }
}
