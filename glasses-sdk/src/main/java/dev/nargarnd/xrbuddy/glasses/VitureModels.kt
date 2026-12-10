package dev.nargarnd.xrbuddy.glasses

/**
 * VITURE models XR Buddy's own USB protocol ([HidLink]) knows how to drive, worked out from
 * libglasses 2.4.0 for interoperability (docs/VITURE-PROTOCOL.md). Only the Beast is verified on
 * hardware; every other entry follows the SDK's own per-model branches and still needs testing.
 *
 * Luma Ultra (0x1101, 0x1104) is missing on purpose: the SDK drives it through a second
 * proprietary library (libcarina_vio), not a protocol of its own.
 */
enum class VitureFamily {
    /** Packet format V1 (FF FE, CRC-16/XMODEM), HID interface 1. One, Lite, Pro and the Luma line. */
    Gen1,
    /** Packet format V2 (0x10, byte-sum checksum). Beast (HID interface 5) and Pro 2 (interface 0). */
    Gen2,
}

/** How a model's electrochromic film is set: in steps 0..8, only on/off, or not at all. */
enum class FilmKind { Steps, OnOff, None }

data class VitureModel(
    val name: String,
    val pids: Set<Int>,
    val family: VitureFamily,
    val hidInterface: Int,
    /** On-glasses 3DoF, size, distance, side mode, recenter and the native display modes (Beast only). */
    val native: Boolean,
    val brightnessMax: Int,
    val volumeMax: Int,
    val film: FilmKind,
    val wearSensor: Boolean,
    /** Checked on real glasses with XR Buddy's protocol. */
    val verified: Boolean,
) {
    /** What the app can control on this model. Without native mode the canvas is switched in bypass mode. */
    fun capabilities(camera: Boolean) = GlassesCapabilities(
        canvases = if (native) Canvas.entries.toSet() else setOf(Canvas.Standard, Canvas.Sbs3D),
        refresh120 = native, dof = native, recenter = native,
        brightness = true, volume = true, volumeMax = volumeMax, dimming = film != FilmKind.None,
        displaySize = native, displayDistance = native, sideMode = native,
        wearSensor = wearSensor, camera = camera,
    )

    /** Message ids, per family. */
    val ids: Ids get() = if (family == VitureFamily.Gen1) GEN1_IDS else GEN2_IDS

    class Ids(
        val brightnessSet: Int, val brightnessGet: Int,
        val volumeSet: Int, val volumeGet: Int,
        val filmSet: Int, val filmGet: Int,
        /** The display mode outside native mode ("bypass"). */
        val displaySet: Int, val displayGet: Int,
        val dutySet: Int, val dutyGet: Int,
        val version: Int,
        val wear: Int?,
    )

    companion object {
        private val GEN1_IDS = Ids(0x0006, 0x0005, 0x0033, 0x0032, 0x000E, 0x002F, 0x0008, 0x0007, 0x000A, 0x0009, 0x0001, null)
        private val GEN2_IDS = Ids(0x0122, 0x3122, 0x0201, 0x3201, 0x0330, 0x3330, 0x0141, 0x3141, 0x0125, 0x3125, 0x3003, 0x3321)

        val ALL = listOf(
            VitureModel("Beast", setOf(0x1201, 0x1211), VitureFamily.Gen2, 5, native = true, brightnessMax = 8, volumeMax = 15, film = FilmKind.Steps, wearSensor = true, verified = true),
            VitureModel("Pro 2", setOf(0x1301), VitureFamily.Gen2, 0, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.None, wearSensor = true, verified = false),
            VitureModel("One", setOf(0x1011, 0x1013, 0x1017), VitureFamily.Gen1, 1, native = false, brightnessMax = 6, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Lite", setOf(0x1015, 0x101B), VitureFamily.Gen1, 1, native = false, brightnessMax = 6, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Pro", setOf(0x1019, 0x101D), VitureFamily.Gen1, 1, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Luma", setOf(0x1121, 0x1131), VitureFamily.Gen1, 1, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Luma Pro", setOf(0x1141), VitureFamily.Gen1, 1, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Luma Cyber", setOf(0x1151), VitureFamily.Gen1, 1, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
        )

        fun of(pid: Int): VitureModel? = ALL.firstOrNull { pid in it.pids }

        // ---- bypass display modes (outside native mode) <-> the native codes the app works in ----
        // Bypass: 0x31 1080p60, 0x32 3840x1080 SBS, 0x33 1080p90, 0x34 1080p120, 0x35 3840x1080 SBS @90,
        //         0x41 1200p60, 0x42 3840x1200 SBS, 0x43 1200p90, 0x44 1200p120, 0x45 3840x1200 SBS @90.
        private val BYPASS_TO_NATIVE = mapOf(
            0x31 to 0x31, 0x32 to 0x37, 0x33 to 0x32, 0x34 to 0x33, 0x35 to 0x38,
            0x41 to 0x34, 0x42 to 0x3A, 0x43 to 0x35, 0x44 to 0x36, 0x45 to 0x3B,
        )
        private val NATIVE_TO_BYPASS = BYPASS_TO_NATIVE.entries.associate { (b, n) -> n to b }

        fun bypassToNative(code: Int) = BYPASS_TO_NATIVE[code] ?: code

        /**
         * The bypass code for a native one, on glasses whose panel has [lines] (1080 or 1200): the
         * app asks for the 1200-line codes, which 1080-line glasses get as their 1080 equivalent.
         * Null when there is no bypass equivalent (UltraWide).
         */
        fun nativeToBypass(code: Int, lines: Int): Int? {
            val bypass = NATIVE_TO_BYPASS[code] ?: return null
            return if (lines == 1080 && bypass >= 0x41) bypass - 0x10 else bypass
        }

        /** Gen1 report 0x30D carries a display-mode index 1..4. */
        val GEN1_DISPLAY_INDEX = listOf(0x31, 0x33, 0x34, 0x32)
    }
}
