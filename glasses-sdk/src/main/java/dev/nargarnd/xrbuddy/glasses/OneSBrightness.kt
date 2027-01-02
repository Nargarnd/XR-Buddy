package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import kotlin.math.roundToInt

/** One position per button press on the 1S. The available count can change with the display mode. */
data class OneSBrightness(
    val count: Int? = null,
    val level: Int = -1,
    val confirmed: Boolean = false,
) {
    // Anchor and stabilized Follow both stop at 9. A read above 9 can precede a new count.
    val maxIndex: Int get() = count?.minus(1)
        ?: if (level > XrealProtocol.BRIGHTNESS_MAX) MAX_INDEX else XrealProtocol.BRIGHTNESS_MAX

    /** A compatible approximation for other models. Preserve the original level separately. */
    val commonStep: Int get() = if (level < 0) -1 else
        (level.coerceAtMost(XrealProtocol.BRIGHTNESS_MAX) * Viture.BEAST_BRIGHTNESS_MAX /
            XrealProtocol.BRIGHTNESS_MAX.toFloat()).roundToInt()

    /**
     * Only the count and current-level IDs take a GET. Recheck the range before each user write.
     * An acknowledgement can hide a firmware limit, so prefer the actual value on the way back.
     * [requested] is null for a read without any display change.
     */
    fun exchange(requested: Int?, get: (Int) -> Reply, preset: Boolean = false, set: (Int) -> Boolean): OneSBrightness {
        val reported = (get(XrealProtocol.GET_BRIGHTNESS_COUNT) as? Reply.Number)?.value
            ?.takeIf { it in 2..(MAX_INDEX + 1) }
        val range = reported ?: count
        val limit = range?.minus(1) ?: MAX_INDEX
        // A cached range may predate a stabilizer toggle. Only a fresh count authorizes 10..13.
        val writable = if (reported != null) limit else limit.coerceAtMost(XrealProtocol.BRIGHTNESS_MAX)
        // Fit a saved setting to what can be written now, but discard a stale slider gesture.
        val levelToSet = if (preset && requested != null) target(-1, requested, writable + 1) else requested
        val sent = levelToSet?.takeIf { it in 0..writable && set(it) }
        val measured = when (val r = get(XrealProtocol.GET_BRIGHTNESS)) {
            Reply.Ok -> 0 // An omitted protobuf value is zero for this getter.
            is Reply.Number -> r.value.takeIf { it in 0..MAX_INDEX }
            else -> null
        }
        // The mode can change between queries. Never clip a valid reading to a stale count.
        val next = measured ?: sent ?: level.takeIf { it in 0..limit } ?: -1
        return OneSBrightness(range?.takeIf { next < it }, next, measured != null)
    }

    companion object {
        const val MAX_INDEX = 13

        /** Built-in presets and old saved presets keep exactly their original wire values. */
        fun target(common: Int, exact: Int, count: Int? = null): Int? = when {
            exact in 0..MAX_INDEX -> if (count == null) exact else minOf(exact, count - 1)
            common >= 0 -> XrealProtocol.brightness(common)
            else -> null
        }
    }
}
