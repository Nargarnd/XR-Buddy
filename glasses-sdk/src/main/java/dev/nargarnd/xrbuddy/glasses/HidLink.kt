package dev.nargarnd.xrbuddy.glasses

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import dev.nargarnd.xrbuddy.text.us
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * XR Buddy's own implementation of VITURE's USB protocols, with no proprietary code. Worked out for
 * interoperability; see docs/VITURE-PROTOCOL.md. Models and their message ids: [VitureModel].
 *
 * Transport: one HID interface per model, 64-byte interrupt reports. Two packet formats:
 * - V2 (Gen2): [0] 0x10 · [1] flag · [2..3] message id · [4..5] payload length · [6..7] 16-bit sum
 *   of the payload · [8..] payload. A reply carries the request id + 0x2000.
 * - V1 (Gen1): [0..1] FF FE · [2..3] CRC-16/XMODEM of bytes 4..(17 + payload) · [4..5] payload
 *   length + 12 · [6..13] zero · [14..15] message id · [16..17] zero · [18..] payload. What the
 *   glasses send starts with FF FC or FF FD instead (FF FE is a request's header only); a reply
 *   carries the request's own id.
 * A reply's payload starts with a status byte (0 = ok). The glasses also send unsolicited reports
 * (button presses, wear sensor) whose first payload byte is the value.
 *
 * The glasses also stream their raw IMU, one sample a report ([openRawStream]): Gen2 on the same
 * interface ([decodeRaw]); Gen1 in reports 0x0307 or 0x0309 ([decodeV1Raw]), which are read on
 * HID interface 0 too while the stream is open, since which interface carries them is not known.
 *
 * Only the Beast is verified on hardware; the rest follows the SDK's per-model branches.
 */
class HidLink(private val log: (String) -> Unit) : VitureLink {
    override val kind = "hid"
    @Volatile override var stateListener: ((Int, Int) -> Unit)? = null
    @Volatile override var poseListener: ((FloatArray, Long) -> Unit)? = null
    @Volatile override var rawListener: RawImuListener? = null

    /** One decoded report: message id and payload. */
    class Packet(val msgId: Int, val payload: ByteArray)

    private var connection: UsbDeviceConnection? = null
    private var device: UsbDevice? = null
    private var iface: UsbInterface? = null
    /** Gen1, while the raw stream is open: the other HID interface, which may carry the IMU reports. */
    private var imuIface: UsbInterface? = null
    private var imuReader: Thread? = null
    @Volatile private var imuReading = false
    private var epIn: UsbEndpoint? = null
    private var epOut: UsbEndpoint? = null
    private var reader: Thread? = null
    @Volatile private var running = false
    private val replies = LinkedBlockingQueue<Packet>()
    private lateinit var model: VitureModel
    private val v1 get() = model.family == VitureFamily.Gen1
    /** Panel lines (1080 or 1200) of a model without native mode, for its bypass display codes. */
    private var lines = 1200

    override fun open(device: UsbDevice, connection: UsbDeviceConnection) {
        model = VitureModel.of(device.productId)
            ?: throw IllegalStateException("VITURE 0x${device.productId.toString(16)} is not supported without VITURE's SDK")
        val hid = (0 until device.interfaceCount).map { device.getInterface(it) }
            .firstOrNull { it.id == model.hidInterface && it.interfaceClass == UsbConstants.USB_CLASS_HID }
            ?: throw IllegalStateException("HID interface ${model.hidInterface} not found")
        if (!connection.claimInterface(hid, true)) throw IllegalStateException("claimInterface(${model.hidInterface}) failed")
        this.connection = connection
        this.device = device
        iface = hid
        for (i in 0 until hid.endpointCount) {
            val ep = hid.getEndpoint(i)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_INT) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) epIn = ep else epOut = ep
        }
        if (epIn == null || epOut == null) throw IllegalStateException("HID endpoints not found")
        running = true
        reader = Thread(::readLoop, "glasses-hid").apply { isDaemon = true; start() }
        if (!model.native) {
            val bypass = get(model.ids.displayGet)
            lines = if (bypass in 0x31..0x35) 1080 else 1200
        }
        log("hid: ${model.name} (${model.family}, interface ${model.hidInterface}${if (model.verified) "" else ", unverified"})")
    }

    override fun close() {
        running = false
        closeImuInterface()
        reader?.join(500)
        reader = null
        iface?.let { connection?.releaseInterface(it) }
        connection = null; device = null; iface = null; epIn = null; epOut = null
        replies.clear()
        unknownIds.clear()
    }

    /** Failed reads were logged for this link. */
    @Volatile private var readsFailedLogged = false

    private fun readLoop() = readReports(epIn, model.hidInterface, ImuBuffers(), imuOnly = false) { running }

    /**
     * Reads the reports of [endpoint] (HID interface [from]) while [go]: the main interface for the
     * link's life, and on Gen1 the IMU interface while the raw stream is open ([openImuInterface]).
     * [imuOnly]: only IMU reports are taken from it; whatever else that interface carries is not
     * this link's, and must not pass for a reply or a state report of the main one.
     */
    private fun readReports(endpoint: UsbEndpoint?, from: Int, imu: ImuBuffers, imuOnly: Boolean, go: () -> Boolean) {
        val buf = ByteArray(REPORT)
        var failedReads = 0
        while (go()) {
            val c = connection ?: break
            val asked = System.nanoTime()
            var n = c.bulkTransfer(endpoint, buf, buf.size, READ_MS)
            if (n <= 0) {
                // Nothing came in the time given, or an error, which comes back at once: on glasses that
                // are gone every read is one, until the unplug closes the link (#254). The first ones
                // are tried again at once: a pause costs an open IMU stream its samples.
                if (System.nanoTime() - asked >= READ_MS * 1_000_000L / 2) failedReads = 0
                else if (++failedReads > FAILED_READS) {
                    if (!readsFailedLogged) log("hid: reads fail ($from); trying again every $READ_PAUSE_MS ms")
                    readsFailedLogged = true
                    Thread.sleep(READ_PAUSE_MS)
                }
                continue
            }
            failedReads = 0
            if (tapLeft > 0) { tapLeft--; log("hid tap ($from): " + hex(buf, n)) }
            if (garble > 0 && streaming && isImuAny(buf, n) && garbleSeen++ % garble == 0L) n = garbled(buf, n)
            // IMU samples first: up to 500 a second, and they are neither replies nor state reports.
            if (!v1 && isImu(buf, n)) { imuReport(buf, n, from, imu); continue }
            val p = (if (v1) parseV1(buf, n) else parseV2(buf, n))
            if (p == null) { if (streaming) odd(oddFraming, buf, n); continue }
            if (v1 && p.msgId in V1_IMU_REPORTS) {
                if (streaming && !v1ChecksumOk(buf, n)) odd(oddChecksum, buf, n)
                imuReportV1(p, from, imu, buf, n)
                continue
            }
            if (imuOnly) continue
            if (!reportIfAny(p, buf, n)) replies.offer(p)
        }
    }

    /** One reader thread's sample, reused for every report it hands to [rawListener]. */
    private class ImuBuffers { val data = FloatArray(RAW_VALUES); val times = LongArray(2) }

    /** Reports still to log byte for byte (diag `imu_tap`): the way to see what the glasses really send. */
    @Volatile var tapLeft = 0

    /** True from [openRawStream] to [closeRawStream]: IMU reports are expected. */
    @Volatile private var streaming = false
    /** Uptime of the last stop command, by [closeRawStream] or by [stopStrayStream]. */
    @Volatile private var stopSentAt = 0L

    private fun imuReport(b: ByteArray, n: Int, from: Int, imu: ImuBuffers) {
        if (!streaming) { stopStrayStream(); return }
        if (imuReports.getAndIncrement() < FIRST_REPORTS) firstReports += "interface $from: ${hex(b, n)}"
        // Pose reports (0x308) are not decoded, and are not odd: the Beast's firmware refuses the pose stream.
        if (b[2].toInt() and 0x01 == 0) return
        val listener = rawListener ?: return
        if (!decodeRaw(b, n, imu.data, imu.times)) { odd(oddLength, b, n); return }
        // Counted only, as VITURE's library does: the sample is used.
        if (!v2ChecksumOk(b, n)) odd(oddChecksum, b, n)
        // The gyroscope and the accelerometer only: what the app uses.
        var real = true
        for (k in 0 until 6) if (!imu.data[k].isFinite()) real = false
        if (!real) { odd(oddValue, b, n); return }
        listener.onRaw(imu.data, imu.times[0], imu.times[1])
    }

    // ---- what the stream showed, for a user's report (#117) ----

    /** A reason a report was odd, with how many were and the first one of this stream. */
    private class Odd(val what: String) {
        @Volatile var count = 0L
        @Volatile var first: String? = null
        fun add(hex: () -> String) { if (count++ == 0L) first = hex() }
        fun clear() { count = 0; first = null }
    }
    private val oddFraming = Odd("not a packet")
    private val oddId = Odd("unknown report id")
    private val oddLength = Odd("wrong length")
    private val oddChecksum = Odd("checksum does not match")
    private val oddValue = Odd("a value that is not a number")
    private val odds = listOf(oddFraming, oddId, oddLength, oddChecksum, oddValue)
    /** The unknown report ids seen since the link opened: each is logged once. */
    private val unknownIds: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    /** Uptime of the last line about odd reports: one a minute at most. */
    @Volatile private var oddLoggedAt = 0L
    /** The start commands of the last [openRawStream], each with its reply. */
    @Volatile private var startTrace: List<String> = emptyList()
    /** The first reports of the stream, byte for byte, with the interface that gave each. */
    private val firstReports = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val imuReports = java.util.concurrent.atomic.AtomicLong()

    private fun hex(b: ByteArray, n: Int = b.size): String {
        val out = StringBuilder(n * 3)
        for (i in 0 until n) { if (i > 0) out.append(' '); val v = b[i].toInt() and 0xff; out.append(HEX[v shr 4]).append(HEX[v and 15]) }
        return out.toString()
    }

    /** A reader thread: [odd] happened; says so once a minute at most, with every reason's count so far. */
    private fun odd(odd: Odd, b: ByteArray, n: Int) {
        odd.add { hex(b, n) }
        val now = android.os.SystemClock.uptimeMillis()
        if (now - oddLoggedAt < ODD_LOG_MS) return
        oddLoggedAt = now
        log("hid: odd reports so far: " + oddSummary())
    }

    private fun oddSummary() = odds.filter { it.count > 0 }.joinToString("; ") { "${it.what} ${it.count} (first: ${it.first})" }.ifEmpty { "none" }

    /** Debug (diag `imu_garble`): every [garble]th IMU report is damaged before it is read, one way after another; 0 is off. */
    @Volatile var garble = 0
    private var garbleTurn = 0
    private var garbleSeen = 0L

    /** Reader thread: damages [b] in one of four ways, so that each kind of odd report can be seen in the log. */
    private fun garbled(b: ByteArray, n: Int): Int {
        val payload = if (v1) 18 else 8
        when (garbleTurn++ % 4) {
            0 -> if (v1) b[14] = 0x06 else b[3] = 0x7F                        // another report id (V1: 0x0306, V2: 0x7F09)
            1 -> return payload + 4                                           // cut short
            2 -> b[payload + 30] = (b[payload + 30].toInt() xor 0x55).toByte() // a changed byte: the checksum
            else -> { val f = payload + (if (v1) 0 else 10); b[f] = 0x7F; b[f + 1] = 0xC0.toByte(); b[f + 2] = 0xC0.toByte(); b[f + 3] = 0x7F } // 7F C0 C0 7F: not a number, in either byte order
        }
        return n
    }

    override fun streamDiag(): List<String> {
        val interfaces = "HID interface ${model.hidInterface}" + when {
            !v1 -> ""
            imuIface != null -> ", and interface $V1_IMU_INTERFACE read for IMU reports"
            else -> " only"
        }
        val from = imuFrom.get().takeIf { it >= 0 }?.let { "; IMU reports from interface $it" } ?: ""
        return listOf("  link hid: $interfaces$from; ${imuReports.get()} IMU report(s)") +
            startTrace.map { "  start: $it" } +
            firstReports.map { "  report: $it" } +
            "  odd reports: ${oddSummary()}"
    }

    /**
     * Gen1: the HID interface that gave this stream's first raw report, or -1 before it. Which one
     * carries them is not known; the stream keeps to the first, so that glasses that send on both
     * do not feed the listener twice, from two threads.
     */
    private val imuFrom = java.util.concurrent.atomic.AtomicInteger(-1)

    /**
     * A Gen1 IMU report from HID interface [from]. The fused pose (0x0308) is not used (#116). The
     * sample's time is the phone's at its arrival: the units of the report's own time fields are
     * not known (docs/VITURE-PROTOCOL.md).
     */
    private fun imuReportV1(p: Packet, from: Int, imu: ImuBuffers, b: ByteArray, n: Int) {
        if (!streaming) { stopStrayStream(pose = p.msgId == V1_POSE); return }
        if (imuReports.getAndIncrement() < FIRST_REPORTS) firstReports += "interface $from: ${hex(b, n)}"
        if (p.msgId == V1_POSE) return
        if (imuFrom.compareAndSet(-1, from)) {
            // Byte for byte: the units of the time fields in it are not known yet (#115).
            log("hid: first IMU report 0x%04X".us(p.msgId) + " (${p.payload.size} bytes) on interface $from: ${hex(p.payload)}")
        }
        if (imuFrom.get() != from) return
        val listener = rawListener ?: return
        if (!decodeV1Raw(p.msgId, p.payload, imu.data)) { odd(if (p.payload.size < V1_RAW_PAYLOAD) oddLength else oddValue, b, n); return }
        val now = android.os.SystemClock.elapsedRealtimeNanos()
        listener.onRaw(imu.data, now, now)
    }

    /**
     * Gen1, at the raw stream's start: also reads the other HID interface, if the glasses have one
     * with an interrupt IN endpoint. Which interface carries the IMU reports is not known (a
     * third-party driver opens interface 1 and interface 0); the first report says which
     * ([imuReportV1]). Claimed only while the stream is open, so that whatever Android does with
     * that interface is as before when the app does not track the head.
     */
    private fun openImuInterface() {
        if (imuIface != null) return
        val c = connection ?: return
        val d = device ?: return
        val other = (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull {
            it.id == V1_IMU_INTERFACE && it.id != model.hidInterface && it.interfaceClass == UsbConstants.USB_CLASS_HID
        }
        val ep = other?.let { i -> (0 until i.endpointCount).map { i.getEndpoint(it) } }
            ?.firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_INT && it.direction == UsbConstants.USB_DIR_IN }
        if (other == null || ep == null) { log("hid: no HID interface $V1_IMU_INTERFACE to read; IMU reports are expected on interface ${model.hidInterface}"); return }
        if (!c.claimInterface(other, true)) { log("hid: claimInterface($V1_IMU_INTERFACE) failed; IMU reports are expected on interface ${model.hidInterface}"); return }
        imuIface = other
        imuReading = true
        val buffers = ImuBuffers()
        imuReader = Thread({ readReports(ep, other.id, buffers, imuOnly = true) { imuReading && running } }, "glasses-hid-imu").apply { isDaemon = true; start() }
    }

    private fun closeImuInterface() {
        imuReading = false
        imuReader?.join(500)
        imuReader = null
        imuIface?.let { connection?.releaseInterface(it) }
        imuIface = null
    }

    /**
     * IMU reports that nobody asked for: a stream that an earlier process left open (it was killed
     * or replaced with the stream open). They would wake this thread up to 500 times a second for
     * nothing, so the stream is stopped. Reader thread: the command goes out without waiting for
     * its reply, at most once a second, and not in the moment after a stop that is taking effect.
     */
    private fun stopStrayStream(pose: Boolean = false) {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - stopSentAt < 1_000) return
        stopSentAt = now
        val c = connection ?: return
        // Gen1: the glasses' own fused pose stops with 0x15 [0] on every model, the raw stream with the model's own command.
        val (id, payload) = if (v1 && pose) V1_POSE_AND_LUMA_RAW to byteArrayOf(0)
            else rawStop(model.imu?.format ?: if (v1) ImuFormat.Gen1Nine else ImuFormat.Gen2)
        val packet = if (v1) buildV1(id, payload) else buildV2(id, payload)
        val sent = c.bulkTransfer(epOut, packet, packet.size, 200) >= 0
        log("hid: IMU reports with no stream open (left open by an earlier process?); stop ${if (sent) "sent" else "failed"}")
    }

    /** Dispatches an unsolicited report; false when [p] is a reply. (Gen1 IMU reports never come here.) */
    private fun reportIfAny(p: Packet, b: ByteArray, n: Int): Boolean {
        val isReport = if (v1) p.msgId in 0x0301..0x030D else p.msgId and 0xF000 == 0x7000
        if (!isReport) return false
        if (p.payload.isEmpty()) return true
        val value = p.payload[0].toInt() and 0xff
        val (id, v) = when (p.msgId) {
            // Gen2
            0x7122 -> Viture.CB_BRIGHTNESS to value
            0x7201 -> Viture.CB_VOLUME to value
            0x7141 -> Viture.CB_DISPLAY_MODE to (if (model.native) value else VitureModel.bypassToNative(value))
            0x7142 -> Viture.CB_DISPLAY_MODE to value
            0x7143 -> Viture.CB_NATIVE_DOF to value
            0x7321 -> Viture.CB_WEAR_STATUS to value
            0x7330 -> Viture.CB_FILM to value
            // Gen1
            0x0301 -> Viture.CB_BRIGHTNESS to value
            0x0302 -> Viture.CB_DISPLAY_MODE to VitureModel.bypassToNative(value)
            0x0303 -> Viture.CB_FILM to (if (value > 0) Viture.BEAST_FILM_STEPS else 0)
            0x0304 -> Viture.CB_VOLUME to value
            0x030D -> Viture.CB_DISPLAY_MODE to VitureModel.bypassToNative(VitureModel.GEN1_DISPLAY_INDEX.getOrElse(value - 1) { 0 })
            // Each id is logged the first time it comes, byte for byte: a model nobody here has may
            // send reports the table does not know. After that it is only counted.
            else -> {
                if (unknownIds.size < MAX_UNKNOWN_IDS && unknownIds.add(p.msgId)) log("hid: unhandled report 0x%04X".us(p.msgId) + ": ${hex(b, n)}")
                odd(oddId, b, n)
                return true
            }
        }
        stateListener?.invoke(id, v)
        return true
    }

    /** Sends [msgId] and returns the matching reply, or null after [timeoutMs]. */
    private fun request(msgId: Int, payload: ByteArray = ByteArray(0), timeoutMs: Long = 1_000): Packet? {
        val c = connection ?: return null
        replies.removeAll { it.msgId == msgId || it.msgId == msgId + REPLY }
        val packet = if (v1) buildV1(msgId, payload) else buildV2(msgId, payload)
        if (c.bulkTransfer(epOut, packet, packet.size, 500) < 0) {
            log("hid: send 0x%04X failed".us(msgId)); return null
        }
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (true) {
            val left = deadline - System.nanoTime()
            if (left <= 0) return null
            val r = replies.poll(left, TimeUnit.NANOSECONDS) ?: return null
            if (r.msgId == msgId + REPLY || r.msgId == msgId) { answered(); lastReply = r; return r }
        }
    }

    /** The reply to the last [request] that got one: the worker reads it for the start's trace ([openRawStream]). */
    private var lastReply: Packet? = null

    /** A getter: status byte, then a one-byte value. */
    private fun get(msgId: Int): Int {
        val r = request(msgId) ?: return noReply(msgId)
        if (r.payload.size < 2) return Viture.ERROR_DATA_PARSE
        return if (r.payload[0].toInt() == 0) r.payload[1].toInt() and 0xff else Viture.ERROR_DEVICE_REJECTED
    }

    /**
     * A setter. [ackRequired] false for the commands the SDK sends without waiting (display mode,
     * size, distance, recenter, film, duty): the glasses may re-plug the display before answering.
     */
    private fun set(msgId: Int, payload: ByteArray, ackRequired: Boolean = true): Int {
        val r = request(msgId, payload, if (ackRequired) 1_000 else 400)
            ?: return if (ackRequired) noReply(msgId) else Viture.SUCCESS
        if (r.payload.isEmpty()) return Viture.SUCCESS
        return if (r.payload[0].toInt() == 0) Viture.SUCCESS else Viture.ERROR_DEVICE_REJECTED
    }

    /**
     * A request the glasses left unanswered: logged, since every one stalls the worker for a second.
     * Only the first of a run: a refresh sends about ten getters, and a link that stopped answering
     * would push the rest of the log out. [answered] gives the count when replies come again.
     */
    private fun noReply(msgId: Int): Int {
        if (unanswered++ == 0) log("hid: no reply to 0x%04X".us(msgId))
        return Viture.ERROR_NO_DATA
    }

    /** Requests with no reply since the last one answered ([noReply]). */
    @Volatile private var unanswered = 0

    private fun answered() {
        if (unanswered > 0) log("hid: replies again after $unanswered request(s) with no reply")
        unanswered = 0
    }

    private fun b(v: Int) = byteArrayOf(v.toByte())
    private fun u16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    private inline fun nativeOnly(block: () -> Int) = if (model.native) block() else Viture.ERROR_NOT_SUPPORTED

    override val sdkVersion = "XR Buddy HID"
    override fun marketName(pid: Int) = VitureModel.of(pid)?.name ?: "VITURE"
    override fun supportsNativeDof(pid: Int) = VitureModel.of(pid)?.native == true
    /** The raw stream, at the rates the model table gives ([ImuStream.rawCodes]). No pose stream. */
    override fun supportsImuFrequency(pid: Int, mode: Int, frequency: Int) =
        mode == Viture.IMU_MODE_RAW && VitureModel.of(pid)?.imu?.rawCodes?.contains(frequency) == true
    override fun deviceType() = if (v1) Viture.DEVICE_GEN1 else Viture.DEVICE_GEN2
    override fun glassesVersion(): String {
        val r = request(model.ids.version) ?: return ""
        if (r.payload.isEmpty() || r.payload[0].toInt() != 0) return ""
        return String(r.payload, 1, r.payload.size - 1, Charsets.US_ASCII).trimEnd('\u0000')
    }
    /**
     * The serial hash VITURE's SDK gives (`get_sn_hash`), so that both links key a pair's stored
     * values alike (#103): the board serial read with [VitureModel.Ids.serial], then [serialHash].
     */
    override fun snHash(): String {
        val r = request(model.ids.serial) ?: return "".also { log("hid: no reply to the serial request 0x%04X".us(model.ids.serial)) }
        if (r.payload.isEmpty() || r.payload[0].toInt() != 0) return "".also { log("hid: the serial request 0x%04X failed".us(model.ids.serial)) }
        return serialHash(r.payload)
    }

    override fun getBrightness() = get(model.ids.brightnessGet)
    override fun setBrightness(level: Int) =
        if (level in 0..model.brightnessMax) set(model.ids.brightnessSet, u16(level)) else Viture.ERROR_INVALID_PARAM
    override fun getVolume() = get(model.ids.volumeGet)
    override fun setVolume(level: Int) =
        if (level in 0..model.volumeMax) set(model.ids.volumeSet, u16(level)) else Viture.ERROR_INVALID_PARAM
    override fun getFilm(): Float {
        if (model.film == FilmKind.None) return Viture.ERROR_NOT_SUPPORTED.toFloat()
        val v = get(model.ids.filmGet)
        if (v < 0) return v.toFloat()
        return if (model.film == FilmKind.Steps) v / FILM_STEPS else if (v > 0) 1f else 0f
    }
    override fun setFilm(fraction: Float): Int {
        val on = kotlin.math.abs(fraction) > 1e-6f
        return when (model.film) {
            FilmKind.Steps -> set(model.ids.filmSet, b(if (on) (fraction * FILM_STEPS).toInt() else 0), ackRequired = false)
            FilmKind.OnOff -> set(model.ids.filmSet, b(if (on) 1 else 0), ackRequired = false)
            FilmKind.None -> Viture.ERROR_NOT_SUPPORTED
        }
    }
    override fun getWearStatus() = model.ids.wear?.let { get(it) } ?: Viture.ERROR_NOT_SUPPORTED
    override fun getDutyCycle() = get(model.ids.dutyGet)
    override fun setDutyCycle(dutyCycle: Int) =
        if (dutyCycle in 1..99) set(model.ids.dutySet, b(dutyCycle), ackRequired = false) else Viture.ERROR_INVALID_PARAM

    override fun nativeGetMode() = nativeOnly { get(0x3140) }
    override fun nativeSetMode(mode: Int) = nativeOnly { set(0x0140, b(mode)) }
    override fun nativeGetDof() = nativeOnly { get(0x3143) }
    override fun nativeSetDof(dof: Int) = nativeOnly { set(0x0143, b(dof)) }

    /**
     * Display mode in the native code space. Glasses without native mode are switched in bypass
     * mode; their codes are translated both ways so the rest of the app sees one namespace.
     */
    override fun nativeGetDisplayMode() =
        if (model.native) get(0x3142) else get(model.ids.displayGet).let { if (it < 0) it else VitureModel.bypassToNative(it) }
    override fun nativeSetDisplayMode(mode: Int): Int {
        if (mode !in 0x31..0x42) return Viture.ERROR_INVALID_PARAM
        if (model.native) return set(0x0142, b(mode), ackRequired = false)
        val bypass = VitureModel.nativeToBypass(mode, lines) ?: return Viture.ERROR_NOT_SUPPORTED
        return set(model.ids.displaySet, b(bypass), ackRequired = false)
    }
    override fun nativeGetDisplaySize() = nativeOnly { get(0x3128) }
    override fun nativeSetDisplaySize(size: Int) =
        nativeOnly { if (size in 0..4) set(0x0128, b(size), ackRequired = false) else Viture.ERROR_INVALID_PARAM }
    override fun nativeGetDisplayDistance() = nativeOnly { get(0x3127) }
    override fun nativeSetDisplayDistance(distance: Int) =
        nativeOnly { if (distance in 1..Viture.BEAST_DISTANCE_MAX) set(0x0127, b(distance), ackRequired = false) else Viture.ERROR_INVALID_PARAM }
    override fun nativeGetSideMode() = nativeOnly { get(0x3144) }
    override fun nativeSetSideMode(enabled: Int) = nativeOnly { set(0x0144, b(enabled)) }
    override fun nativeRecenter() = nativeOnly { set(0x0130, b(0), ackRequired = false) }

    /** The Beast's bypass display mode (raw); for models without native mode, the translated code. */
    override fun getDisplayModeSafe() = get(model.ids.displayGet).let {
        when {
            it < 0 -> -1
            model.native -> it
            else -> VitureModel.bypassToNative(it)
        }
    }

    override fun openPoseStream(frequency: Int) = Viture.ERROR_NOT_SUPPORTED
    override fun closePoseStream() = Viture.SUCCESS

    /**
     * Starts the raw IMU stream with the commands of the model's family ([rawStart]; the rate codes
     * of [Viture.IMU_60HZ]..). The samples then arrive as reports, whatever the glasses' DoF. The
     * array given to [rawListener] is reused: a listener copies what it keeps.
     *
     * Gen2 (the Beast): a refused or unanswered command is a refused rate, which the caller steps
     * down from (#105). Gen1 (not verified): only a refusal counts. A command with no reply goes on,
     * since nobody has seen how these glasses answer; a stream that brings no samples is found by
     * the caller's rate check.
     */
    override fun openRawStream(frequency: Int): Int {
        val imu = model.imu ?: return Viture.ERROR_NOT_SUPPORTED
        if (frequency !in Viture.IMU_60HZ..Viture.IMU_1000HZ) return Viture.ERROR_INVALID_PARAM
        if (v1) openImuInterface()
        imuFrom.set(-1)
        odds.forEach { it.clear() }
        firstReports.clear()
        imuReports.set(0)
        val trace = ArrayList<String>()
        startTrace = trace
        streaming = true // before the command: the first samples can come before its reply is read
        for ((id, payload) in rawStart(imu.format, frequency)) {
            lastReply = null
            val r = if (v1) setTolerant(id, payload) else set(id, payload)
            trace += "0x%04X [%s] -> %s".us(id, hex(payload), lastReply?.let { "reply 0x%04X [%s]".us(it.msgId, hex(it.payload)) } ?: "no reply") +
                if (r == Viture.SUCCESS) "" else " (${Viture.describe(r)})"
            if (r != Viture.SUCCESS) { streaming = false; closeImuInterface(); return r }
        }
        return Viture.SUCCESS
    }

    override fun closeRawStream(): Int {
        val imu = model.imu ?: return Viture.SUCCESS
        streaming = false
        stopSentAt = android.os.SystemClock.uptimeMillis()
        val (id, payload) = rawStop(imu.format)
        return (if (v1) setTolerant(id, payload) else set(id, payload)).also { closeImuInterface() }
    }

    /** A Gen1 IMU command: refused only when the glasses say so; no reply is logged and taken as sent. */
    private fun setTolerant(msgId: Int, payload: ByteArray): Int {
        val r = request(msgId, payload, 500)
        if (r == null) { log("hid: no reply to 0x%04X (IMU command); going on".us(msgId)); return Viture.SUCCESS }
        return if (r.payload.isEmpty() || r.payload[0].toInt() == 0) Viture.SUCCESS else Viture.ERROR_DEVICE_REJECTED
    }

    companion object {
        /** How long one read waits for a report. */
        private const val READ_MS = 200
        /** This many reads in a row that fail at once are tried again with no pause. */
        private const val FAILED_READS = 2
        /** The pause after each further one. */
        private const val READ_PAUSE_MS = 100L
        /**
         * The SDK's serial hash of a serial reply's payload (libglasses 2.4.0): SHA-256 over its
         * printable ASCII bytes (0x20-0x7E) in order, which leaves out the status byte and the
         * padding; as 64 lower-case hex digits, as the SDK link gives it. Empty with no such byte.
         */
        fun serialHash(payload: ByteArray): String {
            val ascii = payload.filter { it in 0x20..0x7E }.toByteArray()
            if (ascii.isEmpty()) return ""
            return java.security.MessageDigest.getInstance("SHA-256").digest(ascii).joinToString("") { "%02x".us(it) }
        }

        const val REPORT = 64
        private const val REPLY = 0x2000
        private const val FILM_STEPS = 8f
        private const val IMU_STREAM = 0x0301
        private const val IMU_RAW: Byte = 2
        /** Values of a raw sample: gyro xyz, accel xyz, mag xyz, temperature. */
        const val RAW_VALUES = 10
        private const val RAW_PAYLOAD = 56
        /** Gen1 IMU reports: 0x0307 and 0x0309 raw, 0x0308 the glasses' own fused pose. */
        private val V1_IMU_REPORTS = 0x0307..0x0309
        private const val V1_RAW_SEVEN = 0x0307
        private const val V1_POSE = 0x0308
        private const val V1_RAW_NINE = 0x0309
        private const val V1_RAW_PAYLOAD = 46
        /** Gen1: the HID interface read for IMU reports beside the model's own, while the stream is open. */
        private const val V1_IMU_INTERFACE = 0
        private const val V1_IMU_RATE = 0x0018
        /** How many of a stream's first IMU reports are kept byte for byte. */
        private const val FIRST_REPORTS = 4
        private const val ODD_LOG_MS = 60_000L
        private const val MAX_UNKNOWN_IDS = 32
        private const val HEX = "0123456789abcdef"

        /** A V1 packet whose id is an IMU report's, or a V2 one ([isImu]): what `imu_garble` damages. */
        private fun isImuAny(b: ByteArray, n: Int): Boolean =
            isImu(b, n) || (n >= 18 && b[0] == 0xFF.toByte() && ((b[14].toInt() and 0xff) or ((b[15].toInt() and 0xff) shl 8)) in 0x0307..0x0309)

        /** The V2 header's 16-bit sum of the payload matches. */
        fun v2ChecksumOk(b: ByteArray, n: Int): Boolean {
            if (n < 8) return false
            val len = (b[4].toInt() and 0xff) or ((b[5].toInt() and 0xff) shl 8)
            if (len > n - 8) return false
            var sum = 0
            for (i in 8 until 8 + len) sum += b[i].toInt() and 0xff
            return (sum and 0xffff) == ((b[6].toInt() and 0xff) or ((b[7].toInt() and 0xff) shl 8))
        }

        /** The V1 header's CRC-16/XMODEM of bytes 4 to 17 + payload matches. */
        fun v1ChecksumOk(b: ByteArray, n: Int): Boolean {
            if (n < 18) return false
            val len = (b[4].toInt() and 0xff) or ((b[5].toInt() and 0xff) shl 8)
            if (len < 12 || len + 6 > n) return false
            return crc16Xmodem(b, 4, len + 2) == ((b[2].toInt() and 0xff) or ((b[3].toInt() and 0xff) shl 8))
        }
        private const val V1_RAW_SWITCH_SEVEN = 0x0053
        private const val V1_POSE_AND_LUMA_RAW = 0x0015

        /**
         * The commands that start the raw stream at rate [code], in order, as VITURE's library sends
         * them (docs/VITURE-PROTOCOL.md): message id and payload.
         */
        fun rawStart(format: ImuFormat, code: Int): List<Pair<Int, ByteArray>> = when (format) {
            ImuFormat.Gen2 -> listOf(IMU_STREAM to byteArrayOf(IMU_RAW, code.toByte()))
            ImuFormat.Gen1Seven -> listOf(V1_IMU_RATE to byteArrayOf(code.toByte()), V1_RAW_SWITCH_SEVEN to byteArrayOf(1))
            ImuFormat.Gen1Nine -> listOf(V1_IMU_RATE to byteArrayOf(code.toByte()), V1_POSE_AND_LUMA_RAW to byteArrayOf(2))
        }

        /** The command that stops the raw stream. */
        fun rawStop(format: ImuFormat): Pair<Int, ByteArray> = when (format) {
            ImuFormat.Gen2 -> IMU_STREAM to byteArrayOf(0, 0)
            ImuFormat.Gen1Seven -> V1_RAW_SWITCH_SEVEN to byteArrayOf(0)
            ImuFormat.Gen1Nine -> V1_POSE_AND_LUMA_RAW to byteArrayOf(0)
        }

        /**
         * Decodes a Gen1 raw IMU report's payload into [out] (gyro xyz, accel xyz, mag xyz,
         * temperature, as sent); false when it is not one, is too short, or holds a value that is
         * not a number. From VITURE's library; no hardware has confirmed it.
         *
         * Both payloads are 46 bytes, and their float32 are big endian (the rest of the V1 packet
         * is little endian):
         * - 0x0307 (One, Lite, Pro): 7 floats, taken as gyro xyz, accel xyz and the temperature;
         *   bytes 28..39 not read; bytes 40..45 one 48-bit value, probably a time.
         * - 0x0309 (the Luma family): 9 floats, gyro xyz, accel xyz, magnetometer xyz; bytes 36..44
         *   three 24-bit values; byte 45 the temperature in 0.2 °C.
         */
        fun decodeV1Raw(msgId: Int, p: ByteArray, out: FloatArray): Boolean {
            if (p.size < V1_RAW_PAYLOAD) return false
            val floats = when (msgId) { V1_RAW_SEVEN -> 7; V1_RAW_NINE -> 9; else -> return false }
            fun f(k: Int): Float {
                val i = 4 * k
                return java.lang.Float.intBitsToFloat(
                    ((p[i].toInt() and 0xff) shl 24) or ((p[i + 1].toInt() and 0xff) shl 16) or ((p[i + 2].toInt() and 0xff) shl 8) or (p[i + 3].toInt() and 0xff),
                )
            }
            for (k in 0 until 6) out[k] = f(k).also { if (!it.isFinite()) return false }
            if (floats == 9) {
                for (k in 6 until 9) out[k] = f(k).also { if (!it.isFinite()) return false }
                out[9] = (p[45].toInt() and 0xff) * 0.2f
            } else {
                out[6] = 0f; out[7] = 0f; out[8] = 0f
                out[9] = f(6).takeIf { it.isFinite() } ?: 0f
            }
            return true
        }

        /** True for an IMU stream report (V2): id 0x308 (pose) or 0x309 (raw) under a top nibble of 6 or 7. */
        fun isImu(b: ByteArray, n: Int): Boolean {
            if (n < 8) return false
            val id = (b[2].toInt() and 0xff) or ((b[3].toInt() and 0xff) shl 8)
            return id and 0x0FFE == 0x0308 && (id shr 12) in 6..7
        }

        /**
         * Decodes a raw IMU report (V2, id 0x309) into [out] and [times]; false when [b] is not one.
         *
         * Payload (from report byte 8, little endian): `[0]` u32 the report's time, microseconds part ·
         * `[4]` u32 its milliseconds part · `[8]` u16 temperature in 0.2 °C · `[10]` 9 float32: gyro
         * xyz (rad/s), accelerometer xyz (g), magnetometer xyz · `[46]` u24 age of the sample ·
         * `[52]` u24 age of the last vsync, both in microseconds before the report's time.
         *
         * [out]: the nine floats as sent, then the temperature in °C, kept within 0..100. [times]:
         * the sample's time and the vsync's time on the glasses' clock, in nanoseconds.
         */
        fun decodeRaw(b: ByteArray, n: Int, out: FloatArray, times: LongArray): Boolean {
            if (n < 8 + RAW_PAYLOAD || !isImu(b, n) || b[2].toInt() and 0x01 == 0) return false
            val len = (b[4].toInt() and 0xff) or ((b[5].toInt() and 0xff) shl 8)
            if (len < RAW_PAYLOAD) return false
            fun u8(i: Int) = b[8 + i].toLong() and 0xff
            fun u24(i: Int) = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16)
            fun u32(i: Int) = u24(i) or (u8(i + 3) shl 24)
            for (k in 0 until 9) out[k] = java.lang.Float.intBitsToFloat(u32(10 + 4 * k).toInt())
            out[9] = ((u8(8) or (u8(9) shl 8)) * 0.2f).coerceIn(0f, 100f)
            val fine = u32(0)
            val coarse = u32(4) * 1_000_000L
            times[0] = coarse + (fine - u24(46)) * 1_000L
            times[1] = coarse + (fine - u24(52)) * 1_000L
            return true
        }

        fun supports(pid: Int) = VitureModel.of(pid) != null

        private fun buildV2(msgId: Int, payload: ByteArray): ByteArray {
            require(payload.size <= REPORT - 8)
            val p = ByteArray(REPORT)
            p[0] = 0x10
            p[2] = msgId.toByte(); p[3] = (msgId shr 8).toByte()
            p[4] = payload.size.toByte(); p[5] = (payload.size shr 8).toByte()
            val sum = payload.sumOf { it.toInt() and 0xff }
            p[6] = sum.toByte(); p[7] = (sum shr 8).toByte()
            payload.copyInto(p, 8)
            return p
        }

        private fun parseV2(b: ByteArray, n: Int): Packet? {
            if (n < 8) return null
            val v = b[0].toInt() and 0xff
            if (v >= 0xf0 || v and 0xf0 == 0) return null
            val msgId = (b[2].toInt() and 0xff) or ((b[3].toInt() and 0xff) shl 8)
            val len = (b[4].toInt() and 0xff) or ((b[5].toInt() and 0xff) shl 8)
            if (len > n - 8) return null
            return Packet(msgId, b.copyOfRange(8, 8 + len))
        }

        fun buildV1(msgId: Int, payload: ByteArray): ByteArray {
            require(payload.size <= REPORT - 18)
            val p = ByteArray(REPORT)
            p[0] = 0xFF.toByte(); p[1] = 0xFE.toByte()
            val len = payload.size + 12
            p[4] = len.toByte(); p[5] = (len shr 8).toByte()
            p[14] = msgId.toByte(); p[15] = (msgId shr 8).toByte()
            payload.copyInto(p, 18)
            val crc = crc16Xmodem(p, 4, len + 2)
            p[2] = crc.toByte(); p[3] = (crc shr 8).toByte()
            return p
        }

        /**
         * A packet from Gen1 glasses: header FF FC or FF FD, as VITURE's library reads them (#107).
         * FF FE is the header of a request, which the glasses do not send. The library keeps a packet
         * whose checksum does not match (it only logs it); HidLink keeps it too, and counts the IMU
         * reports whose checksum does not match ([v1ChecksumOk]).
         */
        fun parseV1(b: ByteArray, n: Int): Packet? {
            if (n < 18 || b[0] != 0xFF.toByte() || (b[1].toInt() and 0xFE) != 0xFC) return null
            val len = (b[4].toInt() and 0xff) or ((b[5].toInt() and 0xff) shl 8)
            if (len < 12 || len - 12 > n - 18) return null
            val msgId = (b[14].toInt() and 0xff) or ((b[15].toInt() and 0xff) shl 8)
            return Packet(msgId, b.copyOfRange(18, 18 + len - 12))
        }

        /** CRC-16/XMODEM: polynomial 0x1021, initial value 0, not reflected. */
        fun crc16Xmodem(b: ByteArray, from: Int, count: Int): Int {
            var crc = 0
            for (i in from until from + count) {
                crc = crc xor ((b[i].toInt() and 0xff) shl 8)
                repeat(8) { crc = if (crc and 0x8000 != 0) (crc shl 1) xor 0x1021 else crc shl 1 }
                crc = crc and 0xffff
            }
            return crc
        }
    }
}
