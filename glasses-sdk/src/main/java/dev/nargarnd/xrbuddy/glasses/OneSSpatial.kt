package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import dev.nargarnd.xrbuddy.text.UiText

/** Native screen placement. This is independent of XR Space and VITURE DoF preferences. */
enum class OneSMode(val wire: Int) { Anchor(0), Follow(1), SideView(2) }

data class OneSSpatial(
    val mode: OneSMode? = null,
    val stabilized: Boolean? = null,
    val tracking: Boolean = false,
    val pending: Boolean = false,
    val failed: Boolean = false,
) {
    val complete: Boolean get() = mode != null && (mode != OneSMode.Follow || stabilized != null)

    companion object {
        /** Anchor already corrects head movement. Do not apply a second correction in XR Space. */
        fun trackingUnavailable(mode: OneSMode?): UiText? =
            if (mode == OneSMode.Anchor) UiText(R.string.xreal_tracking_follow) else null

        private fun value(reply: Reply): Int? = when (reply) {
            Reply.Ok -> 0 // A successful protobuf reply can omit the default value.
            is Reply.Number -> reply.value
            else -> null
        }

        fun modeOf(reply: Reply): OneSMode? {
            val wire = value(reply)
            return OneSMode.entries.firstOrNull { it.wire == wire }
        }

        /** Stabilization is only meaningful in Follow. Never infer either field from brightness. */
        fun read(get: (Int) -> Reply): OneSSpatial {
            val mode = modeOf(get(XrealProtocol.GET_SPATIAL_MODE))
            val stabilized = if (mode != OneSMode.Follow) null else when (value(get(XrealProtocol.GET_STABILIZER))) {
                0 -> false
                1 -> true
                else -> null
            }
            return OneSSpatial(mode, stabilized)
        }
    }
}

/** Only explicit panel actions can produce these commands. Side View is read-only. */
sealed class OneSChange {
    data class Mode(val target: OneSMode) : OneSChange()
    data class Stabilizer(val enabled: Boolean) : OneSChange()

    fun matches(s: OneSSpatial): Boolean = when (this) {
        is Mode -> s.mode == target
        is Stabilizer -> s.mode == OneSMode.Follow && s.stabilized == enabled
    }

    /** Recheck the device before writing. A stabilizer SET from Anchor could switch to Follow. */
    fun send(before: OneSSpatial, set: (Int, Int) -> Boolean): Boolean {
        if (before.tracking || before.pending || before.mode == null) return false
        return when (this) {
            is Mode -> target != OneSMode.SideView &&
                (matches(before) || set(XrealProtocol.SET_SPATIAL_MODE, target.wire))
            is Stabilizer -> before.mode == OneSMode.Follow && before.stabilized != null &&
                (matches(before) || set(XrealProtocol.SET_STABILIZER, if (enabled) 1 else 0))
        }
    }
}

/**
 * Whether the mode is read again soon while the 1S panel is closed. In Anchor yes: XR Space is greyed
 * out then, and a switch to another mode can come without a key. After a read with no answer too, a
 * few times. In another mode no: a stream reads the mode itself before it starts.
 */
class OneSModeWatch {
    private var missed = 0

    fun onRead(mode: OneSMode?) { missed = if (mode == null) missed + 1 else 0 }

    fun again(mode: OneSMode?): Boolean = mode == OneSMode.Anchor || (mode == null && missed in 1..MISSED_MAX)

    /** The link closed: the next one starts from nothing. */
    fun reset() { missed = 0 }

    private companion object { const val MISSED_MAX = 3 }
}
