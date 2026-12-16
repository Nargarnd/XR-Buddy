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

/**
 * How a model's IMU sits in the glasses: for each axis of the app's frame (x to the right, y up, z
 * back toward the wearer, as worn), the sensor's axis it is, with its sign. `1` is the sensor's x,
 * `-2` its y reversed, `3` its z. A valid mapping is a rotation: it turns one right-handed frame
 * into another, with no mirror.
 */
data class ImuAxes(val x: Int, val y: Int, val z: Int) {
    init {
        require(listOf(x, y, z).all { it != 0 && kotlin.math.abs(it) <= 3 }) { "axes are 1..3 with a sign" }
        require(determinant() == 1) { "not a rotation: $this" }
    }

    fun x(sx: Float, sy: Float, sz: Float) = pick(x, sx, sy, sz)
    fun y(sx: Float, sy: Float, sz: Float) = pick(y, sx, sy, sz)
    fun z(sx: Float, sy: Float, sz: Float) = pick(z, sx, sy, sz)

    /**
     * Hands [sink] one raw sample of the link ([d]: gyro xyz in rad/s, accel xyz in g, mag xyz,
     * temperature) in the app's frame, the accelerometer in m/s².
     */
    fun deliver(d: FloatArray, tNs: Long, vsyncNs: Long, arrivedNs: Long, sink: ImuSink) = sink.onSample(
        tNs, x(d[0], d[1], d[2]), y(d[0], d[1], d[2]), z(d[0], d[1], d[2]),
        x(d[3], d[4], d[5]) * STANDARD_GRAVITY, y(d[3], d[4], d[5]) * STANDARD_GRAVITY, z(d[3], d[4], d[5]) * STANDARD_GRAVITY,
        d[9], vsyncNs, arrivedNs,
    )

    private fun pick(axis: Int, sx: Float, sy: Float, sz: Float): Float {
        val v = when (kotlin.math.abs(axis)) { 1 -> sx; 2 -> sy; else -> sz }
        return if (axis < 0) -v else v
    }

    /** Of the matrix whose rows are the three picks: +1 for a rotation, -1 for a mirror, 0 for an axis used twice. */
    private fun determinant(): Int {
        fun row(a: Int) = IntArray(3).also { it[kotlin.math.abs(a) - 1] = if (a < 0) -1 else 1 }
        val (a, b, c) = listOf(row(x), row(y), row(z))
        return a[0] * (b[1] * c[2] - b[2] * c[1]) - a[1] * (b[0] * c[2] - b[2] * c[0]) + a[2] * (b[0] * c[1] - b[1] * c[0])
    }

    companion object {
        /** m/s² in one g: the accelerometer's values arrive in g. */
        const val STANDARD_GRAVITY = 9.80665f
    }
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
    /** Where the IMU's axes point, found by hand on real glasses; null while unknown (no head tracking by the app). */
    val imuAxes: ImuAxes? = null,
    /**
     * The optical field of view across the picture's diagonal, in degrees; null while unknown. A
     * renderer that keeps things still in the world must draw with exactly this value.
     */
    val fovDiagonalDeg: Float? = null,
) {
    /**
     * What the app can control on this model. Without native mode the canvas is switched in bypass
     * mode. [imuStream]: the link in use delivers the raw IMU stream; head tracking by the app also
     * needs [imuAxes].
     */
    fun capabilities(camera: Boolean, imuStream: Boolean = false) = GlassesCapabilities(
        canvases = if (native) Canvas.entries.toSet() else setOf(Canvas.Standard, Canvas.Sbs3D),
        refresh120 = native, dof = native, recenter = native,
        brightness = true, volume = true, volumeMax = volumeMax, dimming = film != FilmKind.None,
        displaySize = native, displayDistance = native, sideMode = native,
        wearSensor = wearSensor, camera = camera, hostImu = imuStream && imuAxes != null,
        fovDiagonalDeg = fovDiagonalDeg,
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
        /** The board serial (ASCII after the status), which [HidLink.serialHash] turns into the SDK's serial hash. */
        val serial: Int,
    )

    companion object {
        private val GEN1_IDS = Ids(0x0006, 0x0005, 0x0033, 0x0032, 0x000E, 0x002F, 0x0008, 0x0007, 0x000A, 0x0009, 0x0001, null, 0x0010)
        private val GEN2_IDS = Ids(0x0122, 0x3122, 0x0201, 0x3201, 0x0330, 0x3330, 0x0141, 0x3141, 0x0125, 0x3125, 0x3003, 0x3321, 0x3002)

        val ALL = listOf(
            VitureModel(
                "Beast", setOf(0x1201, 0x1211), VitureFamily.Gen2, 5, native = true, brightnessMax = 8, volumeMax = 15, film = FilmKind.Steps, wearSensor = true, verified = true,
                // The sensor's x is to the right, its y down and its z forward (docs/VITURE-PROTOCOL.md).
                imuAxes = ImuAxes(1, -2, -3),
                // (ref) Measured on a worn Beast with diag space:fov (a grid line held on a door edge
                // while the head turns): 52 still moved with the head, 48 against it. VITURE says 58.
                fovDiagonalDeg = 50f,
            ),
            VitureModel("Pro 2", setOf(0x1301), VitureFamily.Gen2, 0, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.None, wearSensor = true, verified = false),
            VitureModel("One", setOf(0x1011, 0x1013, 0x1017), VitureFamily.Gen1, 1, native = false, brightnessMax = 6, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Lite", setOf(0x1015, 0x101B), VitureFamily.Gen1, 1, native = false, brightnessMax = 6, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Pro", setOf(0x1019, 0x101D), VitureFamily.Gen1, 1, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Luma", setOf(0x1131), VitureFamily.Gen1, 1, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
            VitureModel("Luma Pro", setOf(0x1121, 0x1141), VitureFamily.Gen1, 1, native = false, brightnessMax = 8, volumeMax = 8, film = FilmKind.OnOff, wearSensor = false, verified = false),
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
