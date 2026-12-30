package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.text.us

/** Constants mirrored from viture_protocol_public.h / viture_result.h (SDK 2.4.0). */
object Viture {
    const val VENDOR_ID = 0x35CA

    /** Pass-through camera (separate UVC device). Beast PID from viture_camera_provider.h. */
    const val CAMERA_VID = 0x0C45
    const val BEAST_CAMERA_PID = 0x6368

    // Result codes
    const val SUCCESS = 0
    const val ERROR_INVALID_PARAM = -1
    const val ERROR_USB_UNAVAILABLE = -2
    const val ERROR_USB_EXEC = -3
    const val ERROR_NOT_SUPPORTED = -4
    const val ERROR_NO_DATA = -5
    const val ERROR_DATA_PARSE = -6
    const val ERROR_DEVICE_REJECTED = -7
    const val ERROR_CALIB_INIT = -8
    const val ERROR_SERIAL_FETCH = -9
    const val ERROR_INVALID_STATE = -10
    const val ERROR_UNKNOWN = -99

    // Device types
    const val DEVICE_GEN1 = 0
    const val DEVICE_GEN2 = 1
    const val DEVICE_CARINA = 2
    fun deviceTypeName(type: Int): String = when (type) {
        DEVICE_GEN1 -> "Gen1 (One / Pro / Luma)"; DEVICE_GEN2 -> "Gen2 (Beast / Pro 2)"; DEVICE_CARINA -> "Carina (Luma Ultra)"; else -> "unknown ($type)"
    }

    // Native mode
    const val MODE_BYPASS = 0
    const val MODE_NATIVE = 1

    // Native DoF
    const val DOF_OFF = 0x00
    const val DOF_3 = 0x01
    const val DOF_SMOOTH_FOLLOW = 0x02

    // Native display modes. Six families x three refresh rates, 0x31..0x42 in header order.
    // The Beast firmware accepts only a subset; Diagnostics > "Try display mode" finds out which.
    const val NATIVE_DISPLAY_1920_1080_60 = 0x31
    const val NATIVE_DISPLAY_1920_1080_120 = 0x33
    const val NATIVE_DISPLAY_1920_1200_60 = 0x34
    const val NATIVE_DISPLAY_1920_1200_120 = 0x36
    const val NATIVE_DISPLAY_3D_SBS_3840_1080_60 = 0x37
    const val NATIVE_DISPLAY_3D_SBS_3840_1200_60 = 0x3A
    const val NATIVE_DISPLAY_ULTRAWIDE_3840_1080_60 = 0x3D
    const val NATIVE_DISPLAY_ULTRAWIDE_3840_1200_60 = 0x40
    val NATIVE_DISPLAY_MODES: List<Int> = (0x31..0x42).toList()

    private val NATIVE_FAMILIES = listOf("1920x1080", "1920x1200", "3D SBS 3840x1080", "3D SBS 3840x1200", "UltraWide 3840x1080", "UltraWide 3840x1200")
    private val NATIVE_RATES = listOf(60, 90, 120)

    fun nativeDisplayModeName(code: Int): String {
        if (code !in 0x31..0x42) return if (code < 0) "unknown" else "0x%02x".us(code)
        val i = code - 0x31
        return "${NATIVE_FAMILIES[i / 3]} @${NATIVE_RATES[i % 3]} Hz"
    }
    /** Width in pixels the phone sees for a native display mode: 1920, or 3840 for SBS and UltraWide; -1 outside the range. */
    fun nativeDisplayWidth(code: Int): Int = when (code) { in 0x31..0x36 -> 1920; in 0x37..0x42 -> 3840; else -> -1 }
    /** 1080 or 1200 lines: the families take turns. */
    fun nativeDisplayHeight(code: Int): Int = if (code !in 0x31..0x42) -1 else if ((code - 0x31) / 3 % 2 == 0) 1080 else 1200
    fun nativeDisplayRefresh(code: Int): Int = if (code in 0x31..0x42) NATIVE_RATES[(code - 0x31) % 3] else -1
    fun isSbs(code: Int) = code in 0x37..0x3C
    fun isUltraWide(code: Int) = code in 0x3D..0x42

    // Display size in native mode
    const val SIZE_SMALL = 0
    const val SIZE_MEDIUM = 1
    const val SIZE_LARGE = 2
    const val SIZE_EXTRA = 3
    const val SIZE_ULTRA = 4

    // State callback ids
    const val CB_BRIGHTNESS = 0
    const val CB_VOLUME = 1
    const val CB_DISPLAY_MODE = 2
    const val CB_FILM = 3
    const val CB_NATIVE_DOF = 4
    const val CB_WEAR_STATUS = 5

    // IMU modes and report frequencies
    const val IMU_MODE_RAW = 0
    const val IMU_MODE_POSE = 1
    const val IMU_60HZ = 0
    const val IMU_90HZ = 1
    const val IMU_120HZ = 2
    const val IMU_240HZ = 3
    const val IMU_500HZ = 4
    const val IMU_1000HZ = 5
    fun imuHz(freq: Int): Int = listOf(60, 90, 120, 240, 500, 1000).getOrElse(freq) { -1 }

    /** Every rate code at most [hz] that [supported] allows, the fastest first: the ones to try, in order (#105). */
    fun imuRateCodes(hz: Int, supported: (code: Int) -> Boolean): List<Int> =
        (IMU_1000HZ downTo IMU_60HZ).filter { imuHz(it) <= hz && supported(it) }

    /**
     * Whether a stream asked for at [hz] brought enough in its first [ms]: at least half of what
     * it should. VITURE's SDK lists rates a model's firmware refuses or does not keep (#105).
     */
    fun imuRateOk(samples: Long, hz: Int, ms: Long): Boolean = samples * 2 * 1000 >= hz.toLong() * ms

    /** The highest IMU rate code not above [hz] that [supported] accepts; -1 for none. */
    fun imuRateCode(hz: Int, supported: (code: Int) -> Boolean): Int =
        (IMU_1000HZ downTo IMU_60HZ).firstOrNull { imuHz(it) <= hz && supported(it) } ?: -1

    // libglasses log levels
    const val LOG_NONE = 0
    const val LOG_ERROR = 1
    const val LOG_INFO = 2
    const val LOG_DEBUG = 3

    // Duty cycle (pixel on-time %) presets from the header
    const val DUTY_CYCLE_H = 98
    const val DUTY_CYCLE_M = 42
    const val DUTY_CYCLE_L = 30

    // Beast ranges
    const val BEAST_BRIGHTNESS_MAX = 8
    const val BEAST_VOLUME_MAX = 15
    const val BEAST_FILM_STEPS = 8
    /**
     * The virtual screen's distance, 1 (nearest) to this (#183). Verified on the Beast, firmware
     * 20.0.01.026: 10 is refused (SDK: "usb exec error", HID: rejected) and 0 is ignored.
     */
    const val BEAST_DISTANCE_MAX = 9

    fun describe(code: Int): String = when (code) {
        SUCCESS -> "ok"
        ERROR_INVALID_PARAM -> "invalid param"
        ERROR_USB_UNAVAILABLE -> "usb unavailable"
        ERROR_USB_EXEC -> "usb exec error"
        ERROR_NOT_SUPPORTED -> "not supported"
        ERROR_NO_DATA -> "no data / timeout"
        ERROR_DATA_PARSE -> "data parse error"
        ERROR_DEVICE_REJECTED -> "device rejected"
        ERROR_CALIB_INIT -> "calibration init failed"
        ERROR_SERIAL_FETCH -> "serial fetch failed"
        ERROR_INVALID_STATE -> "invalid state"
        ERROR_UNKNOWN -> "unknown error"
        else -> "error $code"
    }
}
