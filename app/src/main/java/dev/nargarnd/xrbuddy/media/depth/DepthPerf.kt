package dev.nargarnd.xrbuddy.media.depth

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import dev.nargarnd.xrbuddy.BuildConfig
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.text.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * How fast the depth model runs on this phone, per profile, as last measured by [DepthEngine] (the
 * first report after 5 inferences, then every 30). The live 3D modes need a map every few frames: a
 * phone whose GPU can't run the model falls back to the CPU, and there the 3D is greyed out with the
 * number. A GPU is never ruled out, however slow (heat throttles even the reference phone at times).
 *
 * Also where the depth model gave unusable maps on this phone ([fallback], #196): [DepthEngine]
 * starts on the path after the last one that failed, and with none left the 3D is greyed out.
 * Kept per phone build and app build: a system update can bring a new GPU driver.
 */
object DepthPerf {

    data class Measure(val accelerator: String, val ms: Long)

    /** Slower than this on the CPU is no use for live 3D (under ~10 depth maps a second). */
    const val CPU_LIMIT_MS = 100L

    /** The depth paths in the order [DepthEngine] falls back through them after unusable maps. */
    enum class Step(val label: String) {
        Gpu("the GPU"), GpuFp32("the GPU in fp32"), Cpu("the CPU"), Off("none")
    }

    /**
     * The path to start on, [why] the one before it failed. [forced]: caused by the diag
     * `depth:badmap` switch. [stored]: for this phone build; false when it holds until the app
     * restarts, after the diag or after runs that failed with an error (#249).
     */
    data class Fallback(val step: Step, val why: String, val forced: Boolean, val stored: Boolean)

    private var prefs: SharedPreferences? = null
    private var context: Context? = null
    private val _measures = MutableStateFlow<Map<DepthEngine.Profile, Measure>>(emptyMap())
    val measures: StateFlow<Map<DepthEngine.Profile, Measure>> = _measures
    private val _fallback = MutableStateFlow<Fallback?>(null)
    val fallback: StateFlow<Fallback?> = _fallback

    /** The GL renderer and version of the phone's GPU, from the first AI 3D surface; null before. */
    @Volatile var glRenderer: String? = null

    /** The phone build and app build a stored [Fallback] holds for. */
    private val build: String get() = "${Build.FINGERPRINT}|${BuildConfig.VERSION_CODE}"

    fun init(context: Context) {
        val p = context.getSharedPreferences("depth_perf", Context.MODE_PRIVATE)
        prefs = p
        this.context = context.applicationContext
        _measures.value = DepthEngine.Profile.entries.mapNotNull { profile ->
            val acc = p.getString("${profile.name}.acc", null) ?: return@mapNotNull null
            profile to Measure(acc, p.getLong("${profile.name}.ms", 0))
        }.toMap()
        _fallback.value = stored()
    }

    /** The fallback stored for this phone build and app build. */
    private fun stored(): Fallback? {
        val p = prefs ?: return null
        if (p.getString("fallback.build", null) != build) return null
        val step = Step.entries.firstOrNull { it.name == p.getString("fallback.step", null) } ?: return null
        return Fallback(step, p.getString("fallback.why", null).orEmpty(), forced = false, stored = true)
    }

    fun record(profile: DepthEngine.Profile, accelerator: String, ms: Long) {
        val m = Measure(accelerator, ms)
        // Reported every ~30 maps for as long as 3D runs, mostly with the same value: write only news.
        if (_measures.value[profile] == m) return
        _measures.value = _measures.value + (profile to m)
        prefs?.edit()?.putString("${profile.name}.acc", accelerator)?.putLong("${profile.name}.ms", ms)?.apply()
    }

    /**
     * [DepthEngine]: the path before [step] failed; start on [step] from now on, or, without [store],
     * until the app restarts. After a step that is not stored none is: the paths it skipped may work.
     */
    fun recordFallback(step: Step, why: String, forced: Boolean, store: Boolean) {
        // A later step only: two engines (the film's and the desktop's) may report the same failure.
        val now = _fallback.value
        if (now != null && now.step >= step) return
        val stored = store && now?.stored != false
        _fallback.value = Fallback(step, why, forced, stored)
        if (stored) prefs?.edit()?.putString("fallback.build", build)?.putString("fallback.step", step.name)?.putString("fallback.why", why)?.apply()
    }

    /** Diag `depth:badmap:off`: forgets a fallback the forcing caused; a real one stays. */
    fun clearForced() {
        if (_fallback.value?.forced == true) _fallback.value = stored()
    }

    /** Forgets the measures and the fallback (diag `depthperf:reset`). */
    fun reset() {
        _measures.value = emptyMap()
        _fallback.value = null
        prefs?.edit()?.clear()?.apply()
    }

    /** The path [DepthEngine] starts on (the NPU, when set up, comes before all of them). */
    val startStep: Step get() = _fallback.value?.step ?: Step.Gpu

    /**
     * Why AI 3D with [profile] is off on this phone: no path gave usable maps, and the NPU won't
     * run it either (its setup checked it against the CPU); null otherwise.
     */
    fun broken(profile: DepthEngine.Profile): UiText? {
        if (_fallback.value?.step != Step.Off) return null
        if (context?.let { DepthEngine.npuReady(it, profile) } == true) return null
        return UiText(R.string.depth_no_maps)
    }

    /**
     * For the device report and diag `depth` (#196): the path the last engine ran on with its last
     * raw map and unusable maps, the path the next one starts on and why, and the GPU.
     */
    fun report(): String = "AI 3D: last run " + (DepthHealth.last?.toString() ?: "none since the app started") +
        "; starts on " + (_fallback.value?.let { "${it.step.label} (${it.why}${if (it.forced) ", diag depth:badmap" else if (!it.stored) ", until the app restarts" else ""})" } ?: "the GPU") +
        "; GL: " + (glRenderer ?: "not read yet")

    /** Why live 3D with [profile] is off on this phone; null when it runs (or hasn't been measured yet). */
    fun tooSlow(profile: DepthEngine.Profile): UiText? {
        broken(profile)?.let { return it }
        val m = _measures.value[profile] ?: return null
        // The NPU counts as an accelerator like the GPU.
        val accelerated = m.accelerator.contains("GPU", ignoreCase = true) || m.accelerator.contains("NPU", ignoreCase = true)
        return if (!accelerated && m.ms > CPU_LIMIT_MS) UiText(R.string.depth_too_slow, m.ms) else null
    }
}
