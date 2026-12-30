package dev.nargarnd.xrbuddy.session

/**
 * What the glasses show to spare their OLED panels (#235): the picture, the picture dimmed, a dark
 * screen, or black. Times are `SystemClock.elapsedRealtime`. Free of Android, so the rules run in unit
 * tests; [ScreenProtection] feeds them and shows the result.
 *
 * **Black: nobody wears the glasses** for [Config.offAfterMs]. Only a value that the wear sensor gives now
 * counts. While the glasses' USB link is closed the last value can be old ([Wear.Unknown]): the picture
 * then stays, as black in front of a user's eyes is worse than a picture nobody sees.
 *
 * **Dim, then dark: the glasses are idle**, with no input and a picture that does not move, for
 * [Config.dimAfterMs] and [Config.darkAfterMs]. Only in a session: without one, XR Buddy sees neither.
 *
 * Input counts as a user in both, so a sensor that misses a face does not keep the picture away.
 */
class RestRules {
    enum class Wear { On, Off, Unknown }

    enum class Level { Picture, Dim, Dark, Black }

    /** Each time: null for never. */
    data class Config(
        val enabled: Boolean = true,
        val offAfterMs: Long? = 30_000,
        val dimAfterMs: Long? = 120_000,
        val darkAfterMs: Long? = 300_000,
    )

    private var config = Config()
    private var offSince: Long? = null
    private var lastInput = 0L
    private var lastMove = 0L
    private var pausedUntil = 0L
    private var swallowUntil = 0L
    private var touchWoke = false
    /** A session runs: the idle rules apply. */
    private var session = false

    @get:Synchronized var wear = Wear.Unknown
        private set

    @Synchronized fun configure(c: Config) { config = c }

    @Synchronized fun session(running: Boolean) { session = running }

    @Synchronized fun wear(value: Wear, now: Long) {
        if (value == wear) return
        wear = value
        offSince = if (value == Wear.Off) now else null
        // Put on: the user is there, whatever the time without input.
        if (value == Wear.On) lastInput = maxOf(lastInput, now)
    }

    /** The picture moves (a film, a game, a stream), or the user's head does where that can be read. */
    @Synchronized fun moved(now: Long) { lastMove = now }

    /**
     * Input for the glasses. True when it only wakes the picture, and must not reach an app: the
     * input that found it dark or black, and what follows within [SWALLOW_MS] (the rest of that
     * gesture). A dimmed picture can still be read, so input goes on to the app and undims it.
     * [shown]: the cover is up; without it nothing is swallowed, as the user sees the picture.
     */
    @Synchronized fun input(now: Long, shown: Boolean = true): Boolean {
        val woke = shown && level(now) >= Level.Dark
        lastInput = now
        if (woke) swallowUntil = now + SWALLOW_MS
        return now < swallowUntil
    }

    /** A finger comes down on the phone's remote ([down]) or leaves it: a touch that woke the picture is one gesture, however long. */
    @Synchronized fun touch(down: Boolean, now: Long, shown: Boolean = true) {
        if (down) {
            touchWoke = input(now, shown)
            if (touchWoke) swallowUntil = now + LONGEST_TOUCH_MS
        } else {
            lastInput = now
            if (touchWoke) swallowUntil = now + SWALLOW_MS // the tap is told a moment after the finger left
            touchWoke = false
        }
    }

    /** The user starts something on the glasses (a session): the times count from now, and nothing is swallowed. */
    @Synchronized fun startOver(now: Long) { lastInput = now }

    /** The picture stays for [ms] (a test, captures); it ends by itself. 0 ends it now. */
    @Synchronized fun pause(ms: Long, now: Long) { pausedUntil = now + ms }

    @Synchronized fun level(now: Long): Level = when {
        reached(blackAt(), now) -> Level.Black
        reached(darkAt(), now) -> Level.Dark
        reached(dimAt(), now) -> Level.Dim
        else -> Level.Picture
    }

    /** How long until the level changes if nothing else does; null when it does not. */
    @Synchronized fun nextIn(now: Long): Long? = listOfNotNull(blackAt(), darkAt(), dimAt()).map { it - now }.filter { it > 0 }.minOrNull()

    /** Whether the picture must be looked at now ([moved]): idle for a while already, and a dim or dark time set. */
    @Synchronized fun watchesPicture(now: Long): Boolean =
        config.enabled && session && (config.dimAfterMs != null || config.darkAfterMs != null) &&
            now - lastInput >= minOf(WATCH_AFTER_MS, listOfNotNull(config.dimAfterMs, config.darkAfterMs).min() / 2)

    private fun reached(at: Long?, now: Long) = at != null && now >= at

    private fun blackAt(): Long? {
        val off = offSince ?: return null
        return config.offAfterMs?.takeIf { config.enabled }?.let { maxOf(maxOf(off, lastInput) + it, pausedUntil) }
    }

    private fun idleAt(after: Long?): Long? =
        after?.takeIf { config.enabled && session }?.let { maxOf(maxOf(lastInput, lastMove) + it, pausedUntil) }

    private fun darkAt() = idleAt(config.darkAfterMs)
    private fun dimAt() = idleAt(config.dimAfterMs)

    /** One line for diag `oled` and the device report. */
    @Synchronized fun summary(now: Long): String {
        fun s(ms: Long?) = if (ms == null) "never" else "${ms / 1000} s"
        val what = when {
            !config.enabled -> "off in Settings"
            now < pausedUntil -> "paused for ${(pausedUntil - now + 999) / 1000} s"
            else -> "on, black ${s(config.offAfterMs)} after the glasses come off, idle: dim ${s(config.dimAfterMs)}, dark ${s(config.darkAfterMs)}"
        }
        return "$what; worn: ${wear.name.lowercase()}; session: ${if (session) "yes" else "no"}; last input ${(now - lastInput) / 1000} s ago, " +
            "last movement ${if (lastMove == 0L) "none" else "${(now - lastMove) / 1000} s ago"}; now: ${level(now).name.lowercase()}" +
            (nextIn(now)?.let { ", next in ${(it + 999) / 1000} s" } ?: "")
    }

    companion object {
        const val SWALLOW_MS = 500L
        /** A touch whose end never comes (its window went away) stops holding input back after this. */
        const val LONGEST_TOUCH_MS = 10_000L
        /** The picture is looked at only after this long without input. */
        const val WATCH_AFTER_MS = 20_000L

        /** What Settings offers, in seconds; 0 is never. */
        val OFF_AFTER_S = listOf(10, 30, 60, 300, 0)
        val DIM_AFTER_S = listOf(60, 120, 300, 600, 0)
        val DARK_AFTER_S = listOf(120, 300, 600, 1800, 0)

        /** The dark time that goes with a newly picked dim time: later than it, as [dark] is or the next one that is. */
        fun darkFor(dim: Int, dark: Int): Int = if (dim == 0 || dark == 0 || dark > dim) dark else DARK_AFTER_S.first { it > dim }

        /** The dim time that goes with a newly picked dark time: before it, as [dim] is or the last one that is. */
        fun dimFor(dark: Int, dim: Int): Int = if (dim == 0 || dark == 0 || dim < dark) dim else DIM_AFTER_S.last { it in 1 until dark }
    }
}

/**
 * The slow move of the whole picture (#235): [at] gives the offset for each [STEP_MS]. One pixel a step,
 * along the rows of a square of ±[REACH] pixels and back the same way, so it never jumps.
 */
object PixelShift {
    const val REACH = 4
    const val STEP_MS = 120_000L
    private const val SIDE = 2 * REACH + 1

    /** The offset at step [n]. [verticalOnly]: 3D side by side, where a sideways move would put a strip of one eye's picture into the other's. */
    fun at(n: Long, verticalOnly: Boolean = false): Pair<Int, Int> {
        val count = if (verticalOnly) SIDE else SIDE * SIDE
        // From the middle, up to the end, back to the start, and to the middle again.
        val period = 2 * (count - 1)
        val k = Math.floorMod(n + count / 2, period.toLong()).toInt().let { if (it < count) it else period - it }
        if (verticalOnly) return 0 to k - REACH
        val row = k / SIDE
        val col = k % SIDE
        return (if (row % 2 == 0) col - REACH else REACH - col) to row - REACH
    }
}

/** Whether a picture moved between two small copies of it: many places changed, not a cursor or a clock. */
object PictureChange {
    const val W = 96
    const val H = 60
    /** The least change of a pixel's brightness (0..255) that counts, and the share of the picture that must change. */
    private const val LUMA = 12
    const val SHARE = 0.015f

    /** The share of [now]'s pixels that differ from [before]'s (ARGB, the same size); 1 when there is nothing to compare. */
    fun share(before: IntArray?, now: IntArray): Float {
        if (before == null || before.size != now.size || now.isEmpty()) return 1f
        var n = 0
        for (i in now.indices) if (kotlin.math.abs(luma(now[i]) - luma(before[i])) >= LUMA) n++
        return n.toFloat() / now.size
    }

    fun moved(before: IntArray?, now: IntArray): Boolean = share(before, now) >= SHARE

    private fun luma(c: Int) = ((c shr 16 and 255) * 77 + (c shr 8 and 255) * 150 + (c and 255) * 29) shr 8
}
