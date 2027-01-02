package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.text.us
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.io.InputStream
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The XREAL One series' protocol over the network interface the glasses make on USB, written from
 * the public description in the one-xr and xr-tools projects (docs/XREAL-PROTOCOL.md). Nothing here
 * touches Android, so the unit tests cover all of it. No XREAL code, and none of theirs.
 */
object XrealProtocol {
    const val VENDOR_ID = 0x3318
    const val HOST = "169.254.2.1"
    const val CONTROL_PORT = 52999
    const val SENSOR_PORT = 52998

    const val GET_FIRMWARE = 0x271D
    const val GET_DSP_FIRMWARE = 0x272D
    const val GET_CONFIG = 0x271F
    const val GET_BRIGHTNESS_COUNT = 0x271A
    const val GET_BRIGHTNESS = 0x271B
    const val SET_BRIGHTNESS = 0x271C
    const val KEY_STATE_CHANGE = 0x272E
    /** The lens tint: 0 clear, 1 medium, 2 dark. */
    const val GET_DIMMER = 0x2726
    const val SET_DIMMER = 0x2727
    /** What the glasses take on their video input: 0 one picture, 1 side-by-side 3D (3840 wide). */
    const val SET_INPUT_MODE = 0x2822
    /** Native display mode. Only GET_SPATIAL_MODE is a getter. */
    const val GET_SPATIAL_MODE = 0x28B5
    const val SET_SPATIAL_MODE = 0x282C
    /** The picture stabilizer of the glasses' own chip: it moves the picture against the head. */
    const val GET_STABILIZER = 0x28A6
    const val SET_STABILIZER = 0x28A7
    /** Native screen scale as a fraction (1.0 = 100%) and distance in metres. */
    const val GET_SCREEN_SIZE = 0x289D
    const val SET_SCREEN_SIZE = 0x289E
    const val GET_SCREEN_DISTANCE = 0x28A0
    const val SET_SCREEN_DISTANCE = 0x28A1
    /** Read the current virtual screen diagonal in inches on supported firmware. */
    const val GET_SCREEN_DIAGONAL = 0x28B9
    const val RECENTER = 0x2827

    const val INPUT_REGULAR = 0
    const val INPUT_SBS = 1
    /** Common One series range, retained for existing presets and automation. */
    const val BRIGHTNESS_MAX = 9
    const val DIMMER_MAX = 2

    /** Bytes of a message's header: its id (2) and the length of what follows (4), big endian. */
    const val HEADER = 6
    /** The body of a control request that asks for a value. */
    val GET: ByteArray get() = byteArrayOf(0x18, 0x00)
    /** Recenter is a one-shot action with an empty setter payload. */
    val RECENTER_BODY: ByteArray get() = byteArrayOf(0x1A, 0x00)

    /** The body of a control request that sets a small number. */
    fun set(value: Int): ByteArray {
        val v = varint(value)
        return byteArrayOf(0x1A, (v.size + 1).toByte(), 0x08) + v
    }

    /** Protobuf field 1, fixed32. The float is little endian even though the header is big endian. */
    fun setFloat(value: Float): ByteArray {
        require(value.isFinite())
        val bits = value.toBits()
        return byteArrayOf(
            0x1A, 0x05, 0x0D,
            bits.toByte(), (bits ushr 8).toByte(), (bits ushr 16).toByte(), (bits ushr 24).toByte(),
        )
    }

    /** A whole control request: header, transaction number (its top bit marks a request), body. */
    fun request(id: Int, transaction: Int, body: ByteArray): ByteArray {
        val length = body.size + 4
        val t = transaction or Int.MIN_VALUE
        return byteArrayOf(
            (id shr 8).toByte(), id.toByte(),
            (length shr 24).toByte(), (length shr 16).toByte(), (length shr 8).toByte(), length.toByte(),
            (t shr 24).toByte(), (t shr 16).toByte(), (t shr 8).toByte(), t.toByte(),
        ) + body
    }

    /** What the glasses answered to a control request. */
    sealed interface Reply {
        /** Done. Some integer getters also use this for zero. It is never a screen measurement. */
        data object Ok : Reply
        data class Number(val value: Int) : Reply
        data class Decimal(val value: Float) : Reply
        /** [text] can hold the glasses' serial number: it is not logged. */
        data class Text(val text: String) : Reply { override fun toString() = "text of ${text.length} characters" }
        data class Refused(val status: Int) : Reply
        /** Not laid out as the known replies; [bytes] is its length. */
        data class Odd(val bytes: Int) : Reply
        /** No answer in time, or the link closed meanwhile. */
        data object None : Reply

        /** A successful text reply to a firmware query. */
        val isVersion: Boolean get() = this is Text && text.isNotBlank()

        /** For a log and a report: English, with no content that could identify the glasses. */
        val said: String get() = when (this) {
            Ok -> "ok"
            is Number -> "value $value"
            is Decimal -> "value $value"
            is Text -> toString()
            is Refused -> "refused, status $status"
            is Odd -> "a reply of $bytes bytes in an unknown layout"
            None -> "no reply"
        }
    }

    /** Reads a reply's body (what follows the transaction number). */
    fun reply(body: ByteArray): Reply = try {
        val c = Cursor(body, 0, body.size)
        if (c.byte() != 0x22) throw IllegalArgumentException()
        val inner = c.sub(c.varint())
        if (c.left != 0) throw IllegalArgumentException()
        var status: Int? = null
        var value: Reply? = null
        while (inner.left > 0) {
            val tag = inner.byte()
            if (tag == 0x08) {
                require(status == null)
                status = inner.varint()
            } else {
                // The three encodings all belong to field 2. Only one value is meaningful.
                require(value == null)
                value = when (tag) {
                    0x10 -> Reply.Number(inner.varint())
                    0x12 -> Reply.Text(inner.sub(inner.varint()).text())
                    0x15 -> Reply.Decimal(inner.float())
                    else -> throw IllegalArgumentException()
                }
            }
        }
        if (status != null && status != 0) Reply.Refused(status) else value ?: Reply.Ok
    } catch (e: IllegalArgumentException) { Reply.Odd(body.size) }

    private class Cursor(val b: ByteArray, var at: Int, val end: Int) {
        val left get() = end - at
        fun byte(): Int { require(at < end); return b[at++].toInt() and 0xFF }
        fun float(): Float {
            val bits = byte() or (byte() shl 8) or (byte() shl 16) or (byte() shl 24)
            return Float.fromBits(bits).also { require(it.isFinite()) }
        }
        fun varint(): Int {
            var v = 0
            for (shift in 0..28 step 7) {
                val x = byte()
                // An overflowing length or status must not wrap to a valid size or success.
                require(shift != 28 || x <= 0x0F)
                v = v or ((x and 0x7F) shl shift)
                if (x and 0x80 == 0) return v
            }
            throw IllegalArgumentException()
        }
        fun sub(n: Int): Cursor { require(n in 0..left); at += n; return Cursor(b, at - n, at) }
        fun text() = String(b, at, left, Charsets.UTF_8)
    }

    private fun varint(value: Int): ByteArray {
        var v = value
        val out = ArrayList<Byte>()
        while (v and 0x7F.inv() != 0) { out += ((v and 0x7F) or 0x80).toByte(); v = v ushr 7 }
        out += v.toByte()
        return out.toByteArray()
    }

    /** The app's brightness steps (0..8, the Beast's) on the glasses' 0..9. */
    fun brightness(step: Int): Int = (step.coerceIn(0, Viture.BEAST_BRIGHTNESS_MAX) * BRIGHTNESS_MAX / Viture.BEAST_BRIGHTNESS_MAX.toFloat()).roundToInt()

    /** The app's tint steps (0..8) on the glasses' three levels: only 0 is clear. */
    fun dimmer(step: Int): Int = ceil(step.coerceIn(0, Viture.BEAST_FILM_STEPS) * DIMMER_MAX / Viture.BEAST_FILM_STEPS.toFloat()).toInt()

    /** The common state and preset step for a native level: 0, 4 or 8. */
    fun tintStep(level: Int): Int = level * Viture.BEAST_FILM_STEPS / DIMMER_MAX

    /** Only for GET_DIMMER. A successful empty reply omits the default value (clear). */
    fun tintLevel(reply: Reply): Int? = when (reply) {
        Reply.Ok -> 0
        is Reply.Number -> reply.value.takeIf { it in 0..DIMMER_MAX }
        else -> null
    }
}

/**
 * The glasses XR Buddy drives over [XrealProtocol]. The Air series is not among them: it has no
 * network interface and another protocol (over HID).
 */
data class XrealModel(
    val name: String,
    /** The USB product id it was found with. */
    val pid: Int,
    /** XREAL's published figure, for a pair whose factory configuration can't be read. */
    val fovDiagonalDeg: Float?,
) {
    val isOneS: Boolean get() = name == ONE_S

    companion object {
        private const val ONE_S = "XREAL 1S"
        private val ONE_S_NAME = Regex("""XREAL[ _-]*(?:1|One)[ _-]*S""", RegexOption.IGNORE_CASE)
        val ONE = XrealModel("XREAL One", 0x0438, 50f)
        private val ALL = listOf(ONE, XrealModel("XREAL One Pro", 0x0436, 57f))

        /**
         * Require a network interface for these IDs. A 1S with PID 0x043E has been
         * observed on a OnePlus 13. Keep checking CDC and conflicts with the product name.
         * 0x0435 and 0x0437 are also what the One Pro and the One show in their firmware's recovery
         * mode (xr-tools), where they are not to be controlled.
         */
        private val UNCONFIRMED = mapOf(
            0x0437 to "XREAL One", 0x0435 to "XREAL One Pro",
            0x043D to ONE_S, 0x043E to ONE_S,
            0x0443 to "XREAL One Pro+", 0x0444 to "XREAL One Pro+",
            0x1D9C to "ROG XREAL R1", 0x1D9D to "ROG XREAL R1", 0x1E74 to "ROG XREAL R1",
        )
        /** ASUS makes the R1: which of the two vendors it has on USB is not known. */
        private const val VENDOR_ASUS = 0x0B05
        val VENDORS = setOf(XrealProtocol.VENDOR_ID, VENDOR_ASUS)
        /** XREAL Aura: other glasses, not known to speak this protocol. */
        private val OTHERS = setOf(0x0439, 0x043A)

        /** USB interface class and subclasses (ECM, NCM) of a network interface. */
        private const val CLASS_COMM = 2
        private val SUBCLASS_NETWORK = setOf(6, 13)

        /**
         * Known products and exact One-series names. A CDC interface alone does not identify glasses.
         * [interfaces]: class and subclass of each.
         */
        fun of(vid: Int, pid: Int, productName: String?, interfaces: List<Pair<Int, Int>>): XrealModel? {
            val product = productName?.trim().orEmpty()
            if (product.contains("recovery", ignoreCase = true) || product.contains("bootloader", ignoreCase = true)) return null
            val name = UNCONFIRMED[pid]
            when (vid) {
                XrealProtocol.VENDOR_ID -> ALL.firstOrNull { it.pid == pid }?.let { return it }
                VENDOR_ASUS -> if (name?.contains("R1") != true) return null
                else -> return null
            }
            if (pid in OTHERS) return null
            if (interfaces.none { (c, s) -> c == CLASS_COMM && s in SUBCLASS_NETWORK }) return null
            val identified = name ?: when {
                ONE_S_NAME.matches(product) -> ONE_S
                else -> UNCONFIRMED.values.firstOrNull { it.equals(product, ignoreCase = true) } ?: return null
            }
            // A provisional PID is weaker evidence than an explicit, conflicting model name.
            if (identified == ONE_S && (product.contains("XREAL", true) || product.contains("Nreal", true)) &&
                !product.equals("XREAL", true) && !ONE_S_NAME.matches(product)) return null
            return XrealModel(identified, pid, if (identified == ONE_S) 52f else null)
        }
    }
}

/**
 * The part of the glasses' factory configuration that head tracking needs, read from the JSON they
 * give ([XrealProtocol.GET_CONFIG]). Each part that is missing or makes no sense is left out, and
 * [notes] says so.
 */
class XrealConfig(
    val version: Int?,
    /** SHA-256 of the serial number (hex), to keep this pair's calibration; "" when there is none. */
    val serialHash: String,
    /** From the sensor's frame to the picture's (x right, y down, z forward), 3x3 by rows. */
    val toPicture: FloatArray,
    /** False: [toPicture] is [NOMINAL_TILT_DEG], not this pair's own. */
    val ownTilt: Boolean,
    val fovDiagonalDeg: Float?,
    val accelBias: FloatArray,
    /** Temperature in °C and the gyroscope's bias there (rad/s), by rising temperature; empty when not given. */
    val gyroBias: List<FloatArray>,
    val notes: List<String>,
) {
    /** A saved setting belongs to this pair only when we know its serial hash. */
    fun matchesSerialHash(saved: String?): Boolean = serialHash.isNotBlank() && serialHash == saved

    /** The gyroscope's bias at [tempC] into [out], between the two nearest measured temperatures. */
    fun gyroBiasAt(tempC: Float, out: FloatArray) {
        if (gyroBias.isEmpty()) { out.fill(0f); return }
        val next = gyroBias.indexOfFirst { tempC < it[0] }
        val a = gyroBias[if (next < 0) gyroBias.size - 1 else (next - 1).coerceAtLeast(0)]
        val b = gyroBias[if (next < 0) gyroBias.size - 1 else next]
        val span = b[0] - a[0]
        val t = if (span <= 0f) 0f else (tempC - a[0]) / span
        for (i in 0..2) out[i] = a[i + 1] + (b[i + 1] - a[i + 1]) * t
    }

    /** How far the sensor leans against the picture, in degrees. */
    val tiltDeg: Double get() = Math.toDegrees(kotlin.math.acos(((toPicture[0] + toPicture[4] + toPicture[8] - 1.0) / 2).coerceIn(-1.0, 1.0)))

    /** For the log and the device report. No serial number, nor its hash. */
    fun describe(): String =
        "configuration version ${version ?: "?"}; sensor %.1f° against the picture (${if (ownTilt) "this pair's own" else "assumed"}); ".us(tiltDeg) +
            "field of view ${fovDiagonalDeg?.let { "%.1f° across".us(it) } ?: "not given"}; gyroscope bias at ${gyroBias.size} temperature(s)" +
            notes.joinToString("") { "; $it" }

    companion object {
        /** The lean of the sensor in the one public configuration, for a pair that does not give its own. */
        const val NOMINAL_TILT_DEG = -35.6f

        /** Without a configuration. */
        fun nominal(note: String) = XrealConfig(null, "", turnBack(nominalTilt()), false, null, FloatArray(3), emptyList(), listOf(note))

        private fun nominalTilt(): DoubleArray {
            val half = Math.toRadians(NOMINAL_TILT_DEG / 2.0)
            return doubleArrayOf(kotlin.math.sin(half), 0.0, 0.0, kotlin.math.cos(half))
        }

        fun parse(json: String): XrealConfig {
            val root = try { Json.parseToJsonElement(json) as? JsonObject } catch (e: IllegalArgumentException) { null }
                ?: return nominal("the configuration can't be read (${json.length} characters)")
            val notes = ArrayList<String>()
            val imu = root.obj("IMU")?.obj("device_1")
            val display = root.obj("display")

            val left = display?.numbers("target_q_left_display", 4)?.let(::unit)
            val right = display?.numbers("target_q_right_display", 4)?.let(::unit)
            val target = (display?.get("target_type") as? JsonPrimitive)?.contentOrNull
            val tilt = if (left != null && right != null && target == "IMU") between(left, right) else null
            if (tilt == null) notes += "no usable lean of the sensor in it"

            val fov = display?.let { d ->
                val size = d.numbers("resolution", 2)
                val each = listOfNotNull(d.numbers("k_left_display", 9), d.numbers("k_right_display", 9))
                if (size == null || each.isEmpty()) null
                else each.map { k -> Math.toDegrees(2 * atan(hypot(size[0] / 2 / k[0], size[1] / 2 / k[4]))) }.average().toFloat().takeIf { it in 20f..100f }
            }
            if (fov == null) notes += "no usable field of view in it"

            val table = ((imu?.get("gyro_bias_temp_data") as? JsonArray).orEmpty()).mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                val t = (o["temp"] as? JsonPrimitive)?.doubleOrNull ?: return@mapNotNull null
                val b = o.numbers("bias", 3)?.takeIf { v -> v.all { abs(it) < MAX_GYRO_BIAS } } ?: return@mapNotNull null
                floatArrayOf(t.toFloat(), b[0].toFloat(), b[1].toFloat(), b[2].toFloat())
            }.sortedBy { it[0] }
            if (table.isEmpty()) notes += "no gyroscope bias in it"
            val accel = imu?.numbers("accel_bias", 3)?.takeIf { v -> v.all { abs(it) < MAX_ACCEL_BIAS } }
            if (accel == null) notes += "no accelerometer bias in it"

            val serial = (root["FSN"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull.orEmpty()
            return XrealConfig(
                version = (root["glasses_version"] as? JsonPrimitive)?.intOrNull,
                serialHash = if (serial.isBlank()) "" else HidLink.serialHash(serial.toByteArray(Charsets.US_ASCII)),
                toPicture = turnBack(tilt ?: nominalTilt()), ownTilt = tilt != null, fovDiagonalDeg = fov,
                accelBias = FloatArray(3) { accel?.get(it)?.toFloat() ?: 0f }, gyroBias = table, notes = notes,
            )
        }

        /** rad/s and m/s²: a larger bias is not one. */
        private const val MAX_GYRO_BIAS = 0.2
        private const val MAX_ACCEL_BIAS = 2.0

        private fun JsonObject.obj(key: String): JsonObject? = get(key) as? JsonObject
        private fun JsonObject.numbers(key: String, n: Int): DoubleArray? {
            val a = get(key) as? JsonArray ?: return null
            val v = a.map { e: JsonElement -> (e as? JsonPrimitive)?.doubleOrNull ?: return null }
            return if (v.size == n && v.all { it.isFinite() }) v.toDoubleArray() else null
        }

        /** [q] (x, y, z, w) with length 1; null when it is no rotation. */
        private fun unit(q: DoubleArray): DoubleArray? {
            val n = sqrt(q.sumOf { it * it })
            return if (abs(n - 1) > 0.02) null else DoubleArray(4) { q[it] / n }
        }

        /** Halfway between two near rotations: one display's lean and the other's. */
        private fun between(a: DoubleArray, b: DoubleArray): DoubleArray? {
            val same = if ((0..3).sumOf { a[it] * b[it] } < 0) -1 else 1
            val sum = DoubleArray(4) { a[it] + same * b[it] }
            val n = sqrt(sum.sumOf { it * it })
            return if (n < 1.9) null else DoubleArray(4) { sum[it] / n }
        }

        /** The matrix that undoes the rotation [q] (picture to sensor): sensor to picture. */
        private fun turnBack(q: DoubleArray): FloatArray {
            val (x, y, z, w) = q
            return floatArrayOf(
                (1 - 2 * (y * y + z * z)).toFloat(), (2 * (x * y + z * w)).toFloat(), (2 * (x * z - y * w)).toFloat(),
                (2 * (x * y - z * w)).toFloat(), (1 - 2 * (x * x + z * z)).toFloat(), (2 * (y * z + x * w)).toFloat(),
                (2 * (x * z + y * w)).toFloat(), (2 * (y * z - x * w)).toFloat(), (1 - 2 * (x * x + y * y)).toFloat(),
            )
        }
    }
}

/**
 * Reads the sensor stream: one report after another, in one buffer, with nothing allocated per
 * report. After bytes that are no report it looks for the next one ([skipped] counts them).
 * One thread.
 *
 * @param now the time a block of bytes arrived, in nanoseconds
 */
class XrealReports(private val input: InputStream, private val now: () -> Long) {
    private val b = ByteArray(32 * 1024)
    private var start = 0
    private var end = 0
    private var body = 0

    /** When the newest bytes came. */
    var arrivedNs = 0L
        private set
    @Volatile var skipped = 0L
        private set

    /** Goes to the next report; false when the stream has ended. */
    fun next(): Boolean {
        while (true) {
            while (end - start >= FRAME) {
                if (isReport(start)) { body = start + XrealProtocol.HEADER; start += FRAME; return true }
                start++
                skipped++
            }
            System.arraycopy(b, start, b, 0, end - start)
            end -= start
            start = 0
            val n = input.read(b, end, b.size - end)
            if (n < 0) return false
            arrivedNs = now()
            end += n
        }
    }

    private fun isReport(at: Int): Boolean {
        val id = (u8(at) shl 8) or u8(at + 1)
        return (id == ID || id == ID_OLD) && b[at + 2].toInt() == 0 && b[at + 3].toInt() == 0 && b[at + 4].toInt() == 0 && u8(at + 5) == BODY
    }

    private fun u8(i: Int) = b[i].toInt() and 0xFF
    private fun u32(i: Int) = u8(i) or (u8(i + 1) shl 8) or (u8(i + 2) shl 16) or (u8(i + 3) shl 24)
    private fun f32(i: Int) = Float.fromBits(u32(i))

    val isImu get() = type == TYPE_IMU
    val isMagnetometer get() = type == TYPE_MAGNETOMETER
    val type get() = u32(body + 0x18)
    /** On the glasses' clock. */
    val timeNs get() = (u32(body + 0x08).toLong() and 0xFFFFFFFFL) or (u32(body + 0x0C).toLong() shl 32)
    /** rad/s, as the sensor lies in the glasses. */
    fun gyro(axis: Int) = f32(body + 0x1C + 4 * axis)
    /** m/s², as the sensor lies in the glasses. */
    fun accel(axis: Int) = f32(body + 0x28 + 4 * axis)
    val tempC get() = f32(body + 0x40)
    /** Counts the motion reports, 24 bits. */
    val number get() = u32(body + 0x45) and 0xFFFFFF

    companion object {
        const val BODY = 128
        const val FRAME = XrealProtocol.HEADER + BODY
        const val ID = 0x2836
        /** The same report from an older firmware. */
        const val ID_OLD = 0x2736
        const val TYPE_IMU = 0x0B
        const val TYPE_MAGNETOMETER = 0x04
        /** Motion reports a second. */
        const val RATE_HZ = 1000
    }
}

/**
 * Turns the glasses' reports into the app's samples: the factory bias off, turned from the sensor's
 * frame into the picture's and then by [axes] into the app's, and [every] reports made into one
 * (their mean: no turn is lost). One thread.
 */
class XrealSampler(private val config: XrealConfig, private val axes: ImuAxes, private val every: Int, private val sink: ImuSink) {
    private val sum = FloatArray(6)
    private val v = FloatArray(6)
    private val bias = FloatArray(3)
    private var biasTemp = Float.NaN
    private var n = 0
    private var last = 0L
    private var lastNumber = -1

    /** Reports that were not in the stream, by their number. */
    @Volatile var lost = 0L
        private set
    /** Reports left out: a value that is not a number, or that the sensor can't measure. */
    @Volatile var odd = 0L
        private set
    /** The values of the first one, for the report. */
    @Volatile var firstOdd = ""
        private set
    private var temp = 30f

    /** One motion report. */
    fun add(r: XrealReports) {
        val number = r.number
        if (lastNumber >= 0) {
            val missing = (number - lastNumber - 1) and 0xFFFFFF
            if (missing in 1..MAX_LOST) lost += missing
        }
        lastNumber = number
        val t = r.timeNs
        for (i in 0..2) { v[i] = r.gyro(i); v[3 + i] = r.accel(i) }
        // Written so that NaN fails too. Only the whole range counts: a shock is a good sample.
        var possible = true
        for (i in 0..2) if (!(abs(v[i]) <= MAX_GYRO && abs(v[3 + i]) <= MAX_ACCEL)) possible = false
        if (!possible) {
            if (odd++ == 0L) firstOdd = " (first: gyro ${v[0]} ${v[1]} ${v[2]}, accel ${v[3]} ${v[4]} ${v[5]})"
            return
        }
        // Only the bias needs it: a wrong one is no reason to lose the motion.
        if (r.tempC in MIN_TEMP..MAX_TEMP) temp = r.tempC
        // A gap or a clock that started again: what was collected belongs to before it.
        if (n > 0 && (t <= last || t - last > MAX_STEP_NS)) reset()
        last = t
        for (i in 0..5) sum[i] += v[i]
        if (++n < every) return
        if (!(abs(temp - biasTemp) < 0.05f)) { config.gyroBiasAt(temp, bias); biasTemp = temp }
        for (i in 0..2) { v[i] = sum[i] / n - bias[i]; v[3 + i] = sum[3 + i] / n - config.accelBias[i] }
        reset()
        val m = config.toPicture
        val gx = m[0] * v[0] + m[1] * v[1] + m[2] * v[2]
        val gy = m[3] * v[0] + m[4] * v[1] + m[5] * v[2]
        val gz = m[6] * v[0] + m[7] * v[1] + m[8] * v[2]
        val ax = m[0] * v[3] + m[1] * v[4] + m[2] * v[5]
        val ay = m[3] * v[3] + m[4] * v[4] + m[5] * v[5]
        val az = m[6] * v[3] + m[7] * v[4] + m[8] * v[5]
        sink.onSample(
            t, axes.x(gx, gy, gz), axes.y(gx, gy, gz), axes.z(gx, gy, gz),
            axes.x(ax, ay, az), axes.y(ax, ay, az), axes.z(ax, ay, az), temp, 0L, r.arrivedNs,
        )
    }

    private fun reset() { n = 0; sum.fill(0f) }

    companion object {
        /** The picture's frame (x right, y down, z forward) in the app's (x right, y up, z back). */
        val AXES = ImuAxes(1, -2, -3)
        /** rad/s, a little over 2000° a second, the widest range of such sensors in use and far above a head. */
        private const val MAX_GYRO = 35f
        /** m/s², a little over 16 g, their widest range. */
        private const val MAX_ACCEL = 160f
        /** °C. */
        private const val MIN_TEMP = -40f
        private const val MAX_TEMP = 125f
        private const val MAX_STEP_NS = 10_000_000L
        /** A larger jump of the number is a counter that started again. */
        private const val MAX_LOST = 100_000

        /** How many reports make a sample at [hz] or a little under it. */
        fun every(hz: Int): Int = ceil(XrealReports.RATE_HZ / hz.coerceIn(50, XrealReports.RATE_HZ).toDouble()).toInt()
    }
}
