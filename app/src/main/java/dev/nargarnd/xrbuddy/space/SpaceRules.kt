package dev.nargarnd.xrbuddy.space

/** The session's rules for XR Space (the plan, 3b.1 to 3b.3), apart from Android so that unit tests reach them. */
object SpaceRules {
    /** The reason the session's other display modes give while XR Space is open. */
    const val EXIT_FIRST = "Exit XR Space first"

    /**
     * Why XR Space can't open now; null when it can. The first that applies: no session; no head
     * tracking (no motion sensor the app can read, the Wide canvas, no USB control link:
     * [hostImu]); the other XR Buddy build holds the glasses ([sibling]); another mode that draws
     * the whole glasses picture runs.
     */
    fun unavailable(active: Boolean, hostImu: String?, sibling: String?, hud: Boolean, desktop3d: Boolean, film: Boolean): String? = when {
        !active -> "Start a session first"
        hostImu != null -> hostImu
        sibling != null -> sibling
        hud -> "Turn off HUD first"
        desktop3d -> "Turn off the 3D desktop first"
        film -> "Stop the film first"
        else -> null
    }

    /** The status line when the dock's settings button can't show its page on the phone (#133). */
    const val SETTINGS_LOCKED = "Unlock the phone to see the settings (hold Volume Down)"
    const val SETTINGS_KEYGUARD = "Unlock the phone to see the settings"

    /**
     * Why the dock's settings button opens nothing, for the status line; null when its page can open.
     * [locked]: Lock phone is on (the phone's screen is dark, and a screen over the trackpad would end
     * the lock); [keyguard]: Android's own lock screen is up, and the page would open behind it.
     */
    fun settingsRefusal(locked: Boolean, keyguard: Boolean): String? = when {
        locked -> SETTINGS_LOCKED
        keyguard -> SETTINGS_KEYGUARD
        else -> null
    }

    /**
     * The status line when the page opened: the glasses' picture does not change, and the phone no
     * longer shows the trackpad, so the next touch on the phone is on the page.
     */
    const val SETTINGS_ON_PHONE = "The settings are on the phone"

    /** What the dock's settings button does (#133). */
    sealed interface SettingsOpen {
        /** Nothing opens; [notice] goes to the status line. */
        data class Refused(val notice: String) : SettingsOpen
        /** A screen above the trackpad is in front on the phone: it shows the page itself, so no second copy opens. */
        data object InShownScreen : SettingsOpen
        /** The trackpad comes to the front (it closes the screens above it), and the page opens above it. */
        data object AboveTrackpad : SettingsOpen
    }

    /** [settingsRefusal] first; then by whether a screen above the trackpad is in front on the phone ([aboveInFront]). */
    fun settingsOpen(locked: Boolean, keyguard: Boolean, aboveInFront: Boolean): SettingsOpen {
        settingsRefusal(locked, keyguard)?.let { return SettingsOpen.Refused(it) }
        return if (aboveInFront) SettingsOpen.InShownScreen else SettingsOpen.AboveTrackpad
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
     * On a session stop: true when XR Space closes with it (a stop asked for, or the glasses off
     * USB); false when only its host goes and it comes back with the session (a restart, a re-plug).
     */
    fun closesOnStop(userRequested: Boolean, usbPresent: Boolean): Boolean = userRequested || !usbPresent

    /**
     * The status line of a Ready entry: the windows that come back ([lastWindows]), and on a model
     * whose head tracking nobody has checked yet ([unverified], #116) that it is not verified. XR
     * Space opens on such a model; the line says what to expect.
     */
    fun readyStatus(lastWindows: Int, unverified: Boolean): String {
        val last = when (lastWindows) { 0 -> ""; 1 -> " · last space: 1 window"; else -> " · last space: $lastWindows windows" }
        return if (unverified) "Ready · head tracking not verified on these glasses$last" else "Ready$last"
    }

    /**
     * What Glasses Home's XR Space entry shows (the plan, phase 8). The first that applies: open
     * with its host on the glasses ([open], [hostShown]): Running; open with its host gone for a
     * moment (a restart): coming back; a session starting ([starting]); why it can't open
     * ([unavailable]); else Ready, with the windows that come back: the [kept] ones since an Exit
     * (always), else the [stored] ones Restore last space reopens ([restore]). [refused]: why the
     * last try did not open, shown on a Ready entry (#101).
     */
    fun entry(open: Boolean, hostShown: Boolean, windows: Int, starting: Boolean, unavailable: String?, restore: Boolean, stored: Int, kept: Int = 0, refused: String? = null): SpaceEntryState = when {
        open && hostShown -> SpaceEntryState.Running(windows)
        open -> SpaceEntryState.Unavailable("XR Space is coming back")
        starting -> SpaceEntryState.Unavailable("The session is starting")
        unavailable != null -> SpaceEntryState.Unavailable(unavailable)
        kept > 0 -> SpaceEntryState.Ready(kept, refused)
        else -> SpaceEntryState.Ready(if (restore) stored else 0, refused)
    }
}
