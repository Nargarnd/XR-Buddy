package dev.nargarnd.xrbuddy.session

/**
 * When the picture on the glasses goes black to spare their OLED panels (#235): the glasses are off
 * the user's head for [Config.offAfterMs]. Times are `SystemClock.elapsedRealtime`. Free of Android, so the
 * rules run in unit tests; [ScreenProtection] feeds them and shows the result.
 *
 * Only a value that the wear sensor gives now counts. While the glasses' USB link is closed the last
 * value can be old ([Wear.Unknown]): the picture then stays, as black in front of a user's eyes is
 * worse than a picture nobody sees. Input counts as a user too, so a sensor that misses a face
 * does not keep the picture away.
 */
class RestRules {
    enum class Wear { On, Off, Unknown }

    /** [offAfterMs]: null for never. */
    data class Config(val enabled: Boolean = true, val offAfterMs: Long? = 30_000)

    private var config = Config()
    private var offSince: Long? = null
    private var lastInput = 0L
    private var pausedUntil = 0L
    private var swallowUntil = 0L
    private var touchWoke = false

    @get:Synchronized var wear = Wear.Unknown
        private set

    @Synchronized fun configure(c: Config) { config = c }

    @Synchronized fun wear(value: Wear, now: Long) {
        if (value == wear) return
        wear = value
        offSince = if (value == Wear.Off) now else null
    }

    /**
     * Input for the glasses. True when it only wakes the picture, and must not reach an app: the
     * input that found it black, and what follows within [SWALLOW_MS] (the rest of that gesture).
     * [shown]: the black window is up; without it nothing is swallowed, as the user sees the picture.
     */
    @Synchronized fun input(now: Long, shown: Boolean = true): Boolean {
        val woke = shown && black(now)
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

    /** The user starts something on the glasses (a session): the time counts from now, and nothing is swallowed. */
    @Synchronized fun startOver(now: Long) { lastInput = now }

    /** No black for [ms] (a test, captures); it ends by itself. 0 ends it now. */
    @Synchronized fun pause(ms: Long, now: Long) { pausedUntil = now + ms }

    @Synchronized fun black(now: Long): Boolean = blackAt()?.let { now >= it } == true

    /** How long until the picture goes black if nothing changes; null when it does not, or is black. */
    @Synchronized fun blackIn(now: Long): Long? = blackAt()?.let { it - now }?.takeIf { it > 0 }

    private fun blackAt(): Long? {
        val off = offSince ?: return null
        val after = config.offAfterMs ?: return null
        if (!config.enabled) return null
        return maxOf(maxOf(off, lastInput) + after, pausedUntil)
    }

    /** One line for diag `oled` and the device report. */
    @Synchronized fun summary(now: Long): String {
        val what = when {
            !config.enabled -> "off in Settings"
            now < pausedUntil -> "paused for ${(pausedUntil - now + 999) / 1000} s"
            config.offAfterMs == null -> "on, never black"
            else -> "on, black ${config.offAfterMs!! / 1000} s after the glasses come off"
        }
        return "$what; worn: ${wear.name.lowercase()}; " +
            if (black(now)) "black now" else blackIn(now)?.let { "black in ${(it + 999) / 1000} s" } ?: "not going black"
    }

    companion object {
        const val SWALLOW_MS = 500L
        /** A touch whose end never comes (its window went away) stops holding input back after this. */
        const val LONGEST_TOUCH_MS = 10_000L
    }
}
