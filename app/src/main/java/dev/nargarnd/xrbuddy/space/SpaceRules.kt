package dev.nargarnd.xrbuddy.space

import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.session.GlassesDisplayMonitor
import dev.nargarnd.xrbuddy.text.UiText

/** The session's rules for XR Space (the plan, 3b.1 to 3b.3), apart from Android so that unit tests reach them. */
object SpaceRules {
    /** The reason the session's other display modes give while XR Space is open. */
    val EXIT_FIRST = UiText(R.string.space_exit_first)

    /**
     * Why XR Space can't open now; null when it can. The first that applies: no session; no head
     * tracking (no motion sensor the app can read, the Wide canvas, no USB control link:
     * [hostImu]); the other XR Buddy build holds the glasses ([sibling]); another mode that draws
     * the whole glasses picture runs.
     */
    fun unavailable(active: Boolean, hostImu: UiText?, sibling: UiText?, hud: Boolean, desktop3d: Boolean, film: Boolean): UiText? = when {
        !active -> UiText(R.string.home_space_no_session)
        hostImu != null -> hostImu
        sibling != null -> sibling
        hud -> UiText(R.string.home_space_hud)
        desktop3d -> UiText(R.string.home_space_desktop3d)
        film -> UiText(R.string.home_space_film)
        else -> null
    }

    /** What an open of the space does on the canvas the glasses are in (#102). */
    enum class On3D { Open, BackTo2D, GiveUp }

    /**
     * An open on 3D SBS that the app did not ask for (the glasses' display-mode button): the space
     * would draw one picture across both eyes, so the glasses go back to 2D first ([On3D.BackTo2D]),
     * once: when they are still in 3D after that switch was asked ([askedAlready]), [On3D.GiveUp].
     */
    fun on3D(sbs: Boolean, askedAlready: Boolean): On3D = when {
        !sbs -> On3D.Open
        askedAlready -> On3D.GiveUp
        else -> On3D.BackTo2D
    }

    /**
     * The host for a session: an activity where the glasses display hosts apps, an overlay window
     * where it can't (also when the work display that was to show them failed to start).
     */
    fun host(glassesHostApps: Boolean): XrSpace.Host =
        if (glassesHostApps) XrSpace.Host.Activity else XrSpace.Host.Overlay

    /**
     * How far ahead of the draw XR Space predicts the head pose: what a frame takes from its drawing
     * to the glasses at [refreshHz] (diag `space:mtp`, #100): [LEAD_FRAMES] frames of the rate plus
     * [LEAD_FIXED_MS] that do not depend on it.
     */
    fun leadNs(refreshHz: Float): Long =
        ((LEAD_FRAMES * 1000f / refreshHz.coerceIn(30f, 240f) + LEAD_FIXED_MS) * 1_000_000f).toLong()

    /*
     * (ref) The frames and the fixed part of [leadNs], fitted to space:mtp at 60 and 120 Hz on the
     * Galaxy Tab S8 (activity host, the tablet's screen held at its fastest rate by PeakRefresh).
     * The overlay host on the POCO F8 Ultra at 120 Hz has the same delay; 60 Hz is not measured there.
     */
    /** (ref) Frames of the display's rate in [leadNs]. */
    const val LEAD_FRAMES = 1.8f
    /** (ref) Milliseconds of [leadNs] that do not depend on the rate. */
    const val LEAD_FIXED_MS = 10f

    /**
     * The 1S has no USB control interface here. Only keep its space through a restart on the same
     * live 2D display. A reused Android display id after removal has a different plug number.
     */
    internal fun same1sDisplay(opened: GlassesDisplayMonitor.Info, now: GlassesDisplayMonitor.Info?): Boolean =
        now != null && now.width in 1..1920 && now.height in 1..now.width && opened.samePlugAs(now)

    /** [restart1s] is supplied only for an internal restart while the 1S is still selected. */
    fun closesOnStop(
        userRequested: Boolean,
        usbPresent: Boolean,
        opened1s: GlassesDisplayMonitor.Info? = null,
        restart1s: GlassesDisplayMonitor.Info? = null,
    ): Boolean = when {
        userRequested -> true
        opened1s != null -> !same1sDisplay(opened1s, restart1s)
        else -> !usbPresent
    }

    /**
     * The status line of a Ready entry: the windows that come back ([lastWindows]), and on a model
     * whose head tracking nobody has checked yet ([unverified], #116) that it is not verified. XR
     * Space opens on such a model; the line says what to expect.
     */
    fun readyStatus(lastWindows: Int, unverified: Boolean): UiText = when {
        lastWindows > 0 -> UiText.plural(if (unverified) R.plurals.home_space_unverified_last else R.plurals.home_space_ready_last, lastWindows, lastWindows)
        else -> UiText(if (unverified) R.string.home_space_unverified else R.string.home_space_ready)
    }

    /**
     * What Glasses Home's XR Space entry shows (the plan, phase 8). The first that applies: open
     * with its host on the glasses ([open], [hostShown]): Running; open with its host gone for a
     * moment (a restart): coming back; a session starting ([starting]); why it can't open
     * ([unavailable]), or that a switch to Standard comes first when the mode is all that is in the
     * way ([viaStandard], #147); else Ready, with the windows that come back: the [kept] ones since an
     * Exit (always), else the [stored] ones Restore last space reopens ([restore]). [refused]: why the
     * last try did not open, shown on a Ready entry (#101).
     */
    fun entry(open: Boolean, hostShown: Boolean, windows: Int, starting: Boolean, unavailable: UiText?, restore: Boolean, stored: Int, kept: Int = 0, refused: UiText? = null, viaStandard: Boolean = false): SpaceEntryState = when {
        open && hostShown -> SpaceEntryState.Running(windows)
        open -> SpaceEntryState.Unavailable(UiText(R.string.home_space_returning))
        starting -> SpaceEntryState.Unavailable(UiText(R.string.home_space_starting))
        unavailable != null && viaStandard -> SpaceEntryState.ViaStandard(unavailable)
        unavailable != null -> SpaceEntryState.Unavailable(unavailable)
        kept > 0 -> SpaceEntryState.Ready(kept, refused)
        else -> SpaceEntryState.Ready(if (restore) stored else 0, refused)
    }
}
