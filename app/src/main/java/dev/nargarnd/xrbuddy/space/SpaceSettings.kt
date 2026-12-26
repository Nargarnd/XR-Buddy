package dev.nargarnd.xrbuddy.space

import android.content.Context

/**
 * Settings › XR Space (mockup 5A, the plan's phase 7). Not here, on purpose: the filter, the
 * prediction time, the field of view, the window size and the window limit, which are constants
 * tuned on the glasses (diag switches compare them).
 */
data class SpaceSettings(
    /** Text size: the density of the windows' displays. */
    val densityDpi: Int = DEFAULT_DENSITY_DPI,
    /** The space opens with the windows it had last time on these glasses. */
    val restoreLastSpace: Boolean = true,
    /** Advanced: the picture as if the head were this much higher, ±30°; Settings shows it as the ring's height, the other way (reading reclined: the ring up). */
    val pitchOffsetDeg: Float = 0f,
    /** Advanced: glasses that sit tilted, ±10°. */
    val rollOffsetDeg: Float = 0f,
    /** Advanced: the pointer's speed in the space, on top of the trackpad's own. */
    val pointerSpeed: Float = 1f,
    /** The windows stay where they are on the picture, as on a plain display. Not kept: each space starts tracking. */
    val paused: Boolean = false,
) {
    companion object {
        const val DEFAULT_DENSITY_DPI = 200
        val DENSITY_RANGE = 160..280
        const val DENSITY_STEP = 20
        const val MAX_PITCH_OFFSET_DEG = 30f
        const val MAX_ROLL_OFFSET_DEG = 10f
        val POINTER_SPEED_RANGE = 0.5f..2f
    }
}

/** Keeps [SpaceSettings] with the session's settings (`SessionManager.Settings`), under `space_*` keys. */
class SpaceSettingsStore(context: Context, private val log: (String) -> Unit = {}) {
    private val prefs = context.getSharedPreferences("session", Context.MODE_PRIVATE)

    /** The defaults when the stored settings can't be read (#194): XR Space still opens. */
    fun load(): SpaceSettings = runCatching { read() }.getOrElse { e ->
        log("XR Space: the stored settings can't be read ($e); the defaults apply")
        SpaceSettings()
    }

    private fun read() = SpaceSettings(
        densityDpi = prefs.getInt("space_density", SpaceSettings.DEFAULT_DENSITY_DPI)
            .coerceIn(SpaceSettings.DENSITY_RANGE.first, SpaceSettings.DENSITY_RANGE.last),
        restoreLastSpace = prefs.getBoolean("space_restore", true),
        pitchOffsetDeg = prefs.getFloat("space_pitchOffset", 0f).coerceIn(-SpaceSettings.MAX_PITCH_OFFSET_DEG, SpaceSettings.MAX_PITCH_OFFSET_DEG),
        rollOffsetDeg = prefs.getFloat("space_rollOffset", 0f).coerceIn(-SpaceSettings.MAX_ROLL_OFFSET_DEG, SpaceSettings.MAX_ROLL_OFFSET_DEG),
        pointerSpeed = prefs.getFloat("space_pointerSpeed", 1f).coerceIn(SpaceSettings.POINTER_SPEED_RANGE),
    )

    fun save(s: SpaceSettings) {
        prefs.edit()
            .putInt("space_density", s.densityDpi)
            .putBoolean("space_restore", s.restoreLastSpace)
            .putFloat("space_pitchOffset", s.pitchOffsetDeg)
            .putFloat("space_rollOffset", s.rollOffsetDeg)
            .putFloat("space_pointerSpeed", s.pointerSpeed)
            .apply()
    }
}
