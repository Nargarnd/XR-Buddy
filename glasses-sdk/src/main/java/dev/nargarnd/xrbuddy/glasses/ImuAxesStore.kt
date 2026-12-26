package dev.nargarnd.xrbuddy.glasses

import android.content.Context

/**
 * The IMU axes that the owner of a pair of glasses chose in Check head tracking (#195), in place of
 * the model's ([ImuStream.axes]). Some units of a model turn their sensor another way: one Beast
 * reads x and y reversed. The product id alone does not tell these units apart, so each pair keeps
 * its own entry: the product id and the serial hash ([GlassesController.State.snHash], SHA-256 of
 * the serial). No serial is kept. Glasses that do not give their serial share one entry per
 * product id.
 */
class ImuAxesStore(context: Context) {
    private val prefs = context.getSharedPreferences("glasses_imu_axes", Context.MODE_PRIVATE)

    /** The axes stored for these glasses, or null: the model's apply. */
    fun load(pid: Int, snHash: String): ImuAxes? = ImuAxes.parse(prefs.getString(key(pid, snHash), null))

    /** Stores [axes] for these glasses; null removes the entry. */
    fun save(pid: Int, snHash: String, axes: ImuAxes?) {
        val e = prefs.edit()
        if (axes == null) e.remove(key(pid, snHash)) else e.putString(key(pid, snHash), axes.encode())
        e.apply()
    }

    companion object {
        /** The entry of one pair: `0x1201:<serial hash>`, or `0x1201:no-serial`. */
        fun key(pid: Int, snHash: String): String = "0x%04x:%s".format(java.util.Locale.US, pid, snHash.ifEmpty { "no-serial" })
    }
}
