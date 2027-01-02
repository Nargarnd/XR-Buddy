package dev.nargarnd.xrbuddy.space.tracking

import android.content.Context
import android.content.SharedPreferences

/**
 * The gyroscope's bias of each pair of glasses, kept between runs: the tracker starts from it, so
 * the picture holds its heading from the first second, not only once the background estimate has
 * had still time to learn.
 */
class SpaceCalibrationStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("space_calibration", Context.MODE_PRIVATE))

    /**
     * @param tempC the sensor's temperature when it was stored (the bias moves with it)
     * @param manual measured with the glasses lying still ([BiasCapture]), not learned in the background
     */
    data class Bias(val x: Float, val y: Float, val z: Float, val tempC: Float, val atMs: Long, val manual: Boolean) {
        fun encode() = "$x,$y,$z,$tempC,$atMs,${if (manual) 1 else 0}"

        companion object {
            fun decode(s: String?): Bias? {
                val p = s?.split(',') ?: return null
                if (p.size != 6) return null
                return runCatching { Bias(p[0].toFloat(), p[1].toFloat(), p[2].toFloat(), p[3].toFloat(), p[4].toLong(), p[5] == "1") }.getOrNull()
            }
        }
    }

    fun load(glasses: String): Bias? = Bias.decode(prefs.getString(KEY + glasses, null))

    fun save(glasses: String, bias: Bias) = prefs.edit().putString(KEY + glasses, bias.encode()).apply()

    fun forget(glasses: String) = prefs.edit().remove(KEY + glasses).apply()

    /** Moves the bias kept under [from] to [to], where [to] has none; true if it moved (#103). */
    fun adopt(from: String, to: String): Boolean {
        if (from == to || !prefs.contains(KEY + from) || prefs.contains(KEY + to)) return false
        prefs.edit().putString(KEY + to, prefs.getString(KEY + from, null)).remove(KEY + from).commit()
        return true
    }

    private companion object {
        const val KEY = "bias_"
    }
}
