package dev.nargarnd.xrbuddy.glasses

import androidx.annotation.Keep

/**
 * Thin JNI surface over libglasses. Not thread-safe by itself; [GlassesController] serialises
 * access. Callbacks arrive on SDK threads.
 */
@Keep
object GlassesBridge {
    /**
     * False when the app was built without VITURE's libglasses (it is not redistributable): the
     * glasses are then driven by [HidLink] and the SDK-only features (the fused pose stream) are off.
     * No external function may be called when this is false.
     */
    val available: Boolean = runCatching { System.loadLibrary("glasses_bridge") }.isSuccess

    @Volatile var stateListener: ((id: Int, value: Int) -> Unit)? = null
    /** Pose samples: [roll, pitch, yaw, qw, qx, qy, qz] in the NWU frame, device timestamp. */
    @Volatile var poseListener: ((data: FloatArray, timestamp: Long) -> Unit)? = null
    /** Raw samples: [gyro xyz, accel xyz, mag xyz, temperature], device timestamp, vsync timestamp. */
    @Volatile var rawListener: ((data: FloatArray, timestamp: Long, vsync: Long) -> Unit)? = null
    /** libglasses log lines (level 1 error, 2 info, 3 debug). */
    @Volatile var logListener: ((level: Int, tag: String, message: String) -> Unit)? = null
    /** Pass-through camera frames: one MJPEG image, its size, device timestamp (ns). */
    @Volatile var cameraListener: ((jpeg: ByteArray, width: Int, height: Int, timestamp: Long) -> Unit)? = null

    /** Called from JNI (SDK thread). */
    @JvmStatic
    @Keep
    fun onStateChanged(id: Int, value: Int) {
        stateListener?.invoke(id, value)
    }

    /** Called from JNI (SDK IMU thread). */
    @JvmStatic
    @Keep
    fun onPose(data: FloatArray, timestamp: Long) {
        poseListener?.invoke(data, timestamp)
    }

    /** Called from JNI (SDK IMU thread). */
    @JvmStatic
    @Keep
    fun onImuRaw(data: FloatArray, timestamp: Long, vsync: Long) {
        rawListener?.invoke(data, timestamp, vsync)
    }

    /** Called from JNI (any SDK thread). */
    @JvmStatic
    @Keep
    fun onSdkLog(level: Int, tag: String, message: String) {
        logListener?.invoke(level, tag, message)
    }

    /** Called from JNI (SDK camera thread). */
    @JvmStatic
    @Keep
    fun onCameraFrame(jpeg: ByteArray, width: Int, height: Int, timestamp: Long) {
        cameraListener?.invoke(jpeg, width, height, timestamp)
    }

    // ---- pass-through camera (a separate USB device: 0C45:6368 on the Beast) ----
    external fun isCamera(vid: Int, pid: Int): Boolean
    /** Starts streaming 1080p30 MJPEG from the opened USB device [fd]; returns an SDK result code (0 = ok). */
    external fun cameraStart(vid: Int, pid: Int, fd: Int): Int
    external fun cameraStop()

    external fun sdkVersion(): String
    external fun isProductIdValid(pid: Int): Boolean
    external fun supportsNativeDof(pid: Int): Boolean
    external fun supportsImuFrequency(pid: Int, mode: Int, frequency: Int): Boolean
    external fun marketName(pid: Int): String

    /** Routes libglasses logging through [onSdkLog]; call once per process. */
    external fun installLogHook()
    external fun setLogLevel(level: Int)

    // Lifecycle: create -> initialize -> start -> ... -> stop -> shutdown -> destroy
    external fun create(pid: Int, fd: Int): Boolean
    external fun deviceType(): Int
    external fun initialize(): Int
    external fun start(): Int
    external fun stop(): Int
    external fun shutdown(): Int
    external fun destroy()

    external fun glassesVersion(): String
    /** SHA-256 of the board serial as 64 hex chars, or "" on failure. */
    external fun snHash(): String
    external fun getBrightness(): Int
    external fun setBrightness(level: Int): Int
    external fun getVolume(): Int
    external fun setVolume(level: Int): Int
    external fun getFilm(): Float
    external fun setFilm(voltage: Float): Int
    external fun getWearStatus(): Int
    /** Pixel on-time percentage 0..100, or a negative result code. */
    external fun getDutyCycle(): Int
    external fun setDutyCycle(dutyCycle: Int): Int

    external fun nativeGetMode(): Int
    external fun nativeSetMode(mode: Int): Int
    external fun nativeGetDof(): Int
    external fun nativeSetDof(dof: Int): Int
    external fun nativeGetDisplayMode(): Int
    external fun nativeSetDisplayMode(mode: Int): Int
    external fun nativeGetDisplaySize(): Int
    external fun nativeSetDisplaySize(size: Int): Int
    external fun nativeGetDisplayDistance(): Int
    external fun nativeSetDisplayDistance(distance: Int): Int
    external fun nativeGetSideMode(): Int
    external fun nativeSetSideMode(enabled: Int): Int
    external fun nativeRecenter(): Int
    /** Bypass-mode display mode (read only; the app never leaves native mode except for an IMU test). */
    external fun getDisplayMode(): Int

    /** Bypass-mode display mode without throwing when the device is in native mode. */
    fun getDisplayModeSafe(): Int = runCatching { getDisplayMode() }.getOrDefault(-1)

    // Host-side IMU. Raw and pose are exclusive; close before stop().
    external fun openPoseStream(frequency: Int): Int
    external fun closePoseStream(): Int
    external fun openRawStream(frequency: Int): Int
    external fun closeRawStream(): Int
}
