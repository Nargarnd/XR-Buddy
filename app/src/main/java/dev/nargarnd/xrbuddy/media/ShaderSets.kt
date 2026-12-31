package dev.nargarnd.xrbuddy.media

import dev.nargarnd.xrbuddy.text.us
import java.util.concurrent.ConcurrentHashMap

/** The shader programs that [StereoView] builds together, when a picture first needs them. */
enum class ShaderSet(val label: String) {
    /** The picture as it is: both eyes of an SBS film, and what the other sets draw from. */
    Plain("plain"),
    Depth("AI 3D"),
    Hud("HUD"),
}

/**
 * What came of the last build of each [ShaderSet], for the log, the device report and diag `shaders`.
 * A set that this phone's driver refuses is not used: the plain picture shows instead (#262).
 */
object ShaderSets {
    /** Diag `shaders:fail:<plain|depth|hud|off>`: this set gets a shader that does not compile, from the next view on. */
    @Volatile var failing: ShaderSet? = null

    private val results = ConcurrentHashMap<ShaderSet, String>()

    fun built(set: ShaderSet, programs: Int, ns: Long): String =
        "${set.label}: $programs program(s) in %.0f ms".us(ns / 1e6).also { results[set] = it }

    /** [program]: which one of the set, from 1, in the order that [StereoView] builds them. [why]: the driver's text, on one line. */
    fun failed(set: ShaderSet, program: Int, why: String?): String {
        val text = why.orEmpty().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" | ").take(MAX_WHY)
        return "${set.label}: failed at program $program (${text.ifEmpty { "no reason given" }})".also { results[set] = it }
    }

    fun report(): String = ShaderSet.entries.joinToString("; ") { results[it] ?: "${it.label}: not used yet" }

    fun clear() = results.clear()

    private const val MAX_WHY = 300
}
