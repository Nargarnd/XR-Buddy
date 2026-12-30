package dev.nargarnd.xrbuddy.ui

import android.content.Context
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.glasses.GlassesController
import dev.nargarnd.xrbuddy.glasses.Viture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import dev.nargarnd.xrbuddy.glasses.GlassesBatch
import dev.nargarnd.xrbuddy.glasses.GlassesState
import dev.nargarnd.xrbuddy.glasses.XrGlasses

/** A bundle of glasses settings applied in one tap. */
@Serializable
data class GlassesPreset(
    val name: String,
    val dof: Int,
    val brightness: Int,
    val film: Int,
    val size: Int,
    val volume: Int = -1,
    /** Virtual screen distance 1..[Viture.BEAST_DISTANCE_MAX]; -1 leaves it alone. */
    val distance: Int = -1,
    /** Side mode 0/1; -1 leaves it alone. */
    val sideMode: Int = -1,
)

/** User-editable presets, persisted as JSON in SharedPreferences. Seeded with defaults once. */
class PresetStore(context: Context) {
    private val prefs = context.getSharedPreferences("presets", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _presets = MutableStateFlow(load())
    val presets: StateFlow<List<GlassesPreset>> = _presets

    private fun load(): List<GlassesPreset> {
        val raw = prefs.getString(KEY, null) ?: return DEFAULTS.also { save(it) }
        return runCatching { json.decodeFromString<List<GlassesPreset>>(raw) }.getOrDefault(DEFAULTS)
    }

    private fun save(list: List<GlassesPreset>) {
        prefs.edit().putString(KEY, json.encodeToString(list)).apply()
    }

    private fun update(transform: (List<GlassesPreset>) -> List<GlassesPreset>) {
        _presets.value = transform(_presets.value).also(::save)
    }

    /** Adds or replaces (same name) a preset. */
    fun put(preset: GlassesPreset) = update { list ->
        if (list.any { it.name == preset.name }) list.map { if (it.name == preset.name) preset else it } else list + preset
    }

    fun rename(old: String, new: String) = update { list -> list.map { if (it.name == old) it.copy(name = new) else it } }
    fun delete(name: String) = update { list -> list.filterNot { it.name == name } }
    fun resetToDefaults() = update { DEFAULTS }

    /** Snapshot of the current glasses state as a preset. */
    fun fromCurrent(name: String, s: GlassesState) = GlassesPreset(
        name = name, dof = s.dof, brightness = s.brightness, film = s.film, size = s.displaySize, volume = s.volume,
        distance = s.displayDistance, sideMode = s.sideMode,
    )

    companion object {
        private const val KEY = "list"

        /** The names the built-in presets are stored under, and the ones they show (`GlassesPreset.title`). */
        val BUILT_IN: Map<String, Int> = mapOf(
            "Work" to R.string.preset_work, "Movie" to R.string.preset_movie, "Walk" to R.string.preset_walk, "Night" to R.string.preset_night,
        )

        val DEFAULTS = listOf(
            GlassesPreset("Work", dof = Viture.DOF_3, brightness = 5, film = 0, size = Viture.SIZE_MEDIUM),
            GlassesPreset("Movie", dof = Viture.DOF_SMOOTH_FOLLOW, brightness = 6, film = Viture.BEAST_FILM_STEPS, size = Viture.SIZE_LARGE, distance = 9),
            GlassesPreset("Walk", dof = Viture.DOF_OFF, brightness = 3, film = 0, size = Viture.SIZE_SMALL),
            GlassesPreset("Night", dof = Viture.DOF_3, brightness = 1, film = Viture.BEAST_FILM_STEPS, size = Viture.SIZE_MEDIUM),
        )
    }
}

/** One paced, verified batch (see [GlassesController.applyBatch]); DoF goes first because side mode depends on it. */
fun XrGlasses.applyPreset(p: GlassesPreset) = applyBatch(
    GlassesBatch(
        dof = p.dof, sideMode = p.sideMode, brightness = p.brightness, film = p.film,
        size = p.size, distance = p.distance, volume = p.volume,
    ),
)
