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

    /**
     * The host for a session: an activity where the glasses display hosts apps, an overlay window
     * where it can't (also when the work display that was to show them failed to start).
     */
    fun host(glassesHostApps: Boolean): XrSpace.Host =
        if (glassesHostApps) XrSpace.Host.Activity else XrSpace.Host.Overlay

    /**
     * On a session stop: true when XR Space closes with it (a stop asked for, or the glasses off
     * USB); false when only its host goes and it comes back with the session (a restart, a re-plug).
     */
    fun closesOnStop(userRequested: Boolean, usbPresent: Boolean): Boolean = userRequested || !usbPresent
}
