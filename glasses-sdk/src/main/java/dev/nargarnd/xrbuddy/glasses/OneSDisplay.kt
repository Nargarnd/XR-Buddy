package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/** Native screen controls. Keep the raw scale when a distance change preserves the diagonal. */
data class OneSDisplay(
    val sizePercent: Int? = null,
    val distanceMetres: Int? = null,
    val measuredInches: Int? = null,
    val pending: Boolean = false,
    val feedback: Feedback? = null,
    val scale: Float? = sizePercent?.div(100f),
    private val previousMenu: Menu = Menu.Max419,
) {
    /** A long press is a hint, not a confirmation of the resulting pose. */
    enum class Feedback { Accepted, Rejected, LongPress }

    /** The menu writes five FOV factors and ten distances. Readbacks can be between stops. */
    enum class Field(val getter: Int, val setter: Int, val stops: List<Int>) {
        Size(XrealProtocol.GET_SCREEN_SIZE, XrealProtocol.SET_SCREEN_SIZE, listOf(80, 90, 95, 100, 130)),
        Distance(XrealProtocol.GET_SCREEN_DISTANCE, XrealProtocol.SET_SCREEN_DISTANCE, (1..10).toList());

        fun decode(reply: Reply): Int? {
            val raw = (reply as? Reply.Decimal)?.value ?: return null
            return when (this) {
                // Some firmware holds the diagonal when the distance changes. Even an in-menu
                // setting can then read outside 0.8..1.3 by the ratio of the two distances.
                Size -> raw.takeIf { it in 0.08f..13f }?.let { (it * 100f).roundToInt() }
                Distance -> raw.takeIf { it in 1f..10f }?.roundToInt()
            }
        }

        fun encode(value: Int): ByteArray {
            require(value in stops)
            return XrealProtocol.setFloat(if (this == Size) value / 100f else value.toFloat())
        }
    }

    /** Two menus observed on the same 1S. Their cause is unknown. Both use the same five SETs. */
    enum class Menu(val inchesPerMetre: Double) {
        Max419(32.2), Max500(500.0 / 13.0);

        val rows = Field.Distance.stops.map { metres ->
            Field.Size.stops.map { percent ->
                percent to (inchesPerMetre * metres * percent / 100.0).roundToInt()
            }
        }
    }

    // A single rounded measurement cannot reliably predict every other label. Match a known
    // menu with the unrounded scale. Hold it across a missed getter, never across a disconnect.
    val menu: Menu = if (scale != null && distanceMetres != null && measuredInches != null) {
        Menu.entries.singleOrNull {
            abs(it.inchesPerMetre * distanceMetres * scale - measuredInches) <= 1.0
        } ?: previousMenu
    } else previousMenu

    private val preset: Int? = sizePercent?.takeIf {
        scale != null && abs(scale - it / 100f) < 0.0001f && it in Field.Size.stops
    }

    /** The device's rounded size wins at the active stop, including a one-inch rounding edge. */
    val sizeOptions: List<Pair<Int, Int>> = run {
        val row = distanceMetres?.let { menu.rows.getOrNull(it - 1) }.orEmpty()
        val measured = measuredInches
        if (measured == null || preset == null || row.none { it.first == preset && abs(it.second - measured) == 1 }) {
            row
        } else row.map { if (it.first == preset) preset to measured else it }
    }

    val inches: Int?
        get() = measuredInches ?: sizeOptions.firstOrNull { it.first == preset }?.second

    val selectedPercent: Int?
        get() = sizeOptions.firstOrNull { it.first == preset && it.second == inches }?.first

    /** Independent getters. A failed read must not carry a previous distance's diagonal forward. */
    fun read(get: (Field) -> Reply): OneSDisplay {
        val sizeReply = get(Field.Size)
        val percent = Field.Size.decode(sizeReply)
        return copy(
            sizePercent = percent,
            scale = if (percent == null) null else (sizeReply as Reply.Decimal).value,
            distanceMetres = Field.Distance.decode(get(Field.Distance)),
            previousMenu = menu,
            measuredInches = null,
            pending = false,
        )
    }

    companion object {
        fun diagonal(reply: Reply): Int? = when (reply) {
            is Reply.Decimal -> reply.value.takeIf { it in 1f..1000f }?.roundToInt()
            is Reply.Number -> reply.value.takeIf { it in 1..1000 }
            else -> null
        }
    }
}

/** The native reset has no persistent value. Ignore incomplete pairs, repeats and stale releases. */
class OneSButton {
    private var downAt: Long? = null

    fun longPress(body: ByteArray, nowMs: Long): Boolean {
        if (body.size != 64) return false
        val data = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        if (data.int != 1) return false // bottom single button
        when (data.int) {
            1 -> downAt = nowMs
            2 -> {
                val start = downAt ?: return false
                downAt = null
                return nowMs - start in 500L..10_000L
            }
            else -> downAt = null
        }
        return false
    }
}
