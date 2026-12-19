package dev.nargarnd.xrbuddy.glasses

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection

/**
 * The low-level link to VITURE glasses that [GlassesController] drives: either VITURE's own
 * libglasses ([SdkLink], when the app is built with it) or XR Buddy's implementation of the Gen2
 * USB protocol ([HidLink], no proprietary code). Results use the SDK's codes ([Viture.SUCCESS], ...).
 * Not thread-safe: the controller calls it from its single worker thread.
 */
interface VitureLink {
    /** "sdk" or "hid", for logs and the device report. */
    val kind: String

    /** Called with (Viture.CB_* id, value) when the glasses report a change (buttons, wear sensor). */
    var stateListener: ((id: Int, value: Int) -> Unit)?

    fun open(device: UsbDevice, connection: UsbDeviceConnection)
    fun close()

    val sdkVersion: String
    fun marketName(pid: Int): String
    fun supportsNativeDof(pid: Int): Boolean
    fun supportsImuFrequency(pid: Int, mode: Int, frequency: Int): Boolean
    fun deviceType(): Int
    fun glassesVersion(): String
    fun snHash(): String

    fun getBrightness(): Int
    fun setBrightness(level: Int): Int
    fun getVolume(): Int
    fun setVolume(level: Int): Int
    /** Lens tint as a fraction 0..1 (the SDK's "voltage"), or a negative code. */
    fun getFilm(): Float
    fun setFilm(fraction: Float): Int
    fun getWearStatus(): Int
    fun getDutyCycle(): Int
    fun setDutyCycle(dutyCycle: Int): Int

    fun nativeGetMode(): Int
    fun nativeSetMode(mode: Int): Int
    fun nativeGetDof(): Int
    fun nativeSetDof(dof: Int): Int
    fun nativeGetDisplayMode(): Int
    fun nativeSetDisplayMode(mode: Int): Int
    fun nativeGetDisplaySize(): Int
    fun nativeSetDisplaySize(size: Int): Int
    fun nativeGetDisplayDistance(): Int
    fun nativeSetDisplayDistance(distance: Int): Int
    fun nativeGetSideMode(): Int
    fun nativeSetSideMode(enabled: Int): Int
    fun nativeRecenter(): Int
    /** Bypass-mode display mode, -1 when unavailable. */
    fun getDisplayModeSafe(): Int

    /**
     * IMU streams (diagnostics only). Raw and pose are exclusive. The listeners run on the link's
     * reader thread, and the array they get may be reused for the next sample.
     */
    var poseListener: ((data: FloatArray, timestamp: Long) -> Unit)?
    var rawListener: RawImuListener?
    fun openPoseStream(frequency: Int): Int
    fun closePoseStream(): Int
    fun openRawStream(frequency: Int): Int
    fun closeRawStream(): Int

    /**
     * What the link saw of the raw stream since its last start, for the log and the device report
     * (#117): the interfaces read, the start commands' replies and the first reports byte for byte,
     * and the reports that were odd, by reason. No identifiers. Empty where the link can't tell.
     */
    fun streamDiag(): List<String> = emptyList()
}

/**
 * Receives a link's raw IMU samples: [data] is gyro xyz, accel xyz, mag xyz and the temperature, as
 * the glasses send them, with the sample's and the last vsync's time in nanoseconds on the glasses'
 * clock. An interface, not a function type, so that the two times are not boxed for every sample.
 */
fun interface RawImuListener {
    fun onRaw(data: FloatArray, timestampNs: Long, vsyncNs: Long)
}

/** VITURE's libglasses through the JNI bridge. Only usable when [GlassesBridge.available]. */
class SdkLink : VitureLink {
    override val kind = "sdk"
    override var stateListener: ((Int, Int) -> Unit)?
        get() = GlassesBridge.stateListener
        set(v) { GlassesBridge.stateListener = v }

    override fun open(device: UsbDevice, connection: UsbDeviceConnection) {
        if (!GlassesBridge.create(device.productId, connection.fileDescriptor)) throw IllegalStateException("create() failed")
        check(GlassesBridge.initialize(), "initialize")
        check(GlassesBridge.start(), "start")
    }

    private fun check(code: Int, what: String) {
        if (code != Viture.SUCCESS) throw IllegalStateException("$what failed: ${Viture.describe(code)}")
    }

    override fun close() {
        runCatching { GlassesBridge.stop() }
        runCatching { GlassesBridge.shutdown() }
        runCatching { GlassesBridge.destroy() }
    }

    override val sdkVersion: String get() = GlassesBridge.sdkVersion()
    override fun marketName(pid: Int) = GlassesBridge.marketName(pid)
    override fun supportsNativeDof(pid: Int) = GlassesBridge.supportsNativeDof(pid)
    override fun supportsImuFrequency(pid: Int, mode: Int, frequency: Int) = GlassesBridge.supportsImuFrequency(pid, mode, frequency)
    override fun deviceType() = GlassesBridge.deviceType()
    override fun glassesVersion() = GlassesBridge.glassesVersion()
    override fun snHash() = GlassesBridge.snHash()
    override fun getBrightness() = GlassesBridge.getBrightness()
    override fun setBrightness(level: Int) = GlassesBridge.setBrightness(level)
    override fun getVolume() = GlassesBridge.getVolume()
    override fun setVolume(level: Int) = GlassesBridge.setVolume(level)
    override fun getFilm() = GlassesBridge.getFilm()
    override fun setFilm(fraction: Float) = GlassesBridge.setFilm(fraction)
    override fun getWearStatus() = GlassesBridge.getWearStatus()
    override fun getDutyCycle() = GlassesBridge.getDutyCycle()
    override fun setDutyCycle(dutyCycle: Int) = GlassesBridge.setDutyCycle(dutyCycle)
    override fun nativeGetMode() = GlassesBridge.nativeGetMode()
    override fun nativeSetMode(mode: Int) = GlassesBridge.nativeSetMode(mode)
    override fun nativeGetDof() = GlassesBridge.nativeGetDof()
    override fun nativeSetDof(dof: Int) = GlassesBridge.nativeSetDof(dof)
    override fun nativeGetDisplayMode() = GlassesBridge.nativeGetDisplayMode()
    override fun nativeSetDisplayMode(mode: Int) = GlassesBridge.nativeSetDisplayMode(mode)
    override fun nativeGetDisplaySize() = GlassesBridge.nativeGetDisplaySize()
    override fun nativeSetDisplaySize(size: Int) = GlassesBridge.nativeSetDisplaySize(size)
    override fun nativeGetDisplayDistance() = GlassesBridge.nativeGetDisplayDistance()
    override fun nativeSetDisplayDistance(distance: Int) = GlassesBridge.nativeSetDisplayDistance(distance)
    override fun nativeGetSideMode() = GlassesBridge.nativeGetSideMode()
    override fun nativeSetSideMode(enabled: Int) = GlassesBridge.nativeSetSideMode(enabled)
    override fun nativeRecenter() = GlassesBridge.nativeRecenter()
    override fun getDisplayModeSafe() = GlassesBridge.getDisplayModeSafe()

    override var poseListener: ((FloatArray, Long) -> Unit)?
        get() = GlassesBridge.poseListener
        set(v) { GlassesBridge.poseListener = v }
    override var rawListener: RawImuListener?
        get() = GlassesBridge.rawListener
        set(v) { GlassesBridge.rawListener = v }
    override fun openPoseStream(frequency: Int) = GlassesBridge.openPoseStream(frequency)
    override fun closePoseStream() = GlassesBridge.closePoseStream()
    override fun openRawStream(frequency: Int) = GlassesBridge.openRawStream(frequency)
    override fun closeRawStream() = GlassesBridge.closeRawStream()
}
