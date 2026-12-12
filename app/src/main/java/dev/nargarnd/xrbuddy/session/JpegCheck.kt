package dev.nargarnd.xrbuddy.session

/**
 * Checks that a baseline JPEG's entropy-coded data holds exactly the blocks its header announces.
 *
 * The glasses camera's MJPEG frames sometimes lose a few hundred bytes in USB transfer. They keep
 * their SOI/EOI markers and every decoder accepts them, filling the rest of the picture from a
 * misaligned bit stream: the lower part comes out shifted and tinted. Walking the Huffman codes
 * (no dequantisation or IDCT) finds that: such a frame runs out of data before its last block, or
 * leaves a lot over.
 */
object JpegCheck {

    /** True if [b] is a single-scan baseline JPEG whose scan decodes to exactly the expected blocks. */
    fun isIntact(b: ByteArray): Boolean =
        runCatching { atScan(b, broken = false, undecided = true) { start, comps, w, h -> scan(b, start, comps, w, h) } }.getOrDefault(false)

    /**
     * For a frame that lost data at byte [valid] (every byte before it is whole, what follows is
     * from after the gap): how many picture rows, from the top, have all their data before the gap.
     * 0 when none has, or when [b] is not a single-scan baseline JPEG without restart markers.
     */
    fun rowsBefore(b: ByteArray, valid: Int): Int =
        runCatching { atScan(b, broken = 0, undecided = 0) { start, comps, w, h -> rows(b, start, comps, w, h, valid) } }.getOrDefault(0)

    private const val LUT_BITS = 9

    /** Canonical Huffman table (JPEG spec F.2.2.3) plus a lookup of codes up to [LUT_BITS] long. */
    private class Huffman(counts: IntArray, val values: IntArray) {
        val maxCode = IntArray(18) { -1 }
        val valPtr = IntArray(17)
        val minCode = IntArray(17)
        /** Indexed by the next LUT_BITS bits: (code length shl 8) or value, 0 when the code is longer. */
        val lut = IntArray(1 shl LUT_BITS)

        init {
            var code = 0
            var k = 0
            for (len in 1..16) {
                if (counts[len] > 0) {
                    valPtr[len] = k
                    minCode[len] = code
                    for (i in 0 until counts[len]) {
                        if (len <= LUT_BITS) {
                            val first = (code + i) shl (LUT_BITS - len)
                            val entry = (len shl 8) or values[k + i]
                            for (j in 0 until (1 shl (LUT_BITS - len))) lut[first + j] = entry
                        }
                    }
                    code += counts[len]
                    k += counts[len]
                    maxCode[len] = code - 1
                }
                code = code shl 1
            }
            maxCode[17] = Int.MAX_VALUE
        }
    }

    private class Component(val id: Int, val h: Int, val v: Int) {
        lateinit var dc: Huffman
        lateinit var ac: Huffman
    }

    /**
     * Reads the headers up to the scan and gives what [found] says about it. [broken]: not a JPEG
     * this can read. [undecided]: a JPEG this does not judge (not baseline, or with restart markers).
     */
    private inline fun <T> atScan(b: ByteArray, broken: T, undecided: T, found: (start: Int, comps: List<Component>, width: Int, height: Int) -> T): T {
        if (b.size < 4 || u8(b, 0) != 0xFF || u8(b, 1) != 0xD8) return broken
        val dcTables = arrayOfNulls<Huffman>(4)
        val acTables = arrayOfNulls<Huffman>(4)
        var components: List<Component> = emptyList()
        var width = 0
        var height = 0
        var restartInterval = 0
        var p = 2
        while (p + 4 <= b.size) {
            if (u8(b, p) != 0xFF) return broken
            val marker = u8(b, p + 1)
            if (marker == 0xFF) { p++; continue }
            val len = (u8(b, p + 2) shl 8) or u8(b, p + 3)
            val seg = p + 4
            when (marker) {
                0xC0, 0xC1 -> {
                    height = (u8(b, seg + 1) shl 8) or u8(b, seg + 2)
                    width = (u8(b, seg + 3) shl 8) or u8(b, seg + 4)
                    val n = u8(b, seg + 5)
                    components = (0 until n).map { i ->
                        val o = seg + 6 + i * 3
                        Component(u8(b, o), u8(b, o + 1) shr 4, u8(b, o + 1) and 15)
                    }
                }
                0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF -> return undecided // not baseline: don't judge
                0xC4 -> {
                    var q = seg
                    while (q < p + 2 + len) {
                        val tc = u8(b, q) shr 4
                        val th = u8(b, q) and 15
                        val counts = IntArray(17) { if (it == 0) 0 else u8(b, q + it) }
                        val total = counts.sum()
                        val h = Huffman(counts, IntArray(total) { u8(b, q + 17 + it) })
                        if (tc == 0) dcTables[th] = h else acTables[th] = h
                        q += 17 + total
                    }
                }
                0xDD -> restartInterval = (u8(b, seg) shl 8) or u8(b, seg + 1)
                0xDA -> {
                    if (restartInterval != 0 || components.isEmpty()) return undecided // restarts resync on their own
                    val ns = u8(b, seg)
                    if (ns != components.size) return undecided
                    for (i in 0 until ns) {
                        val c = components.first { it.id == u8(b, seg + 1 + i * 2) }
                        val t = u8(b, seg + 2 + i * 2)
                        c.dc = dcTables[t shr 4] ?: return broken
                        c.ac = acTables[t and 15] ?: return broken
                    }
                    return found(p + 2 + len, components, width, height)
                }
            }
            p += 2 + len
        }
        return broken
    }

    private fun scan(b: ByteArray, start: Int, comps: List<Component>, width: Int, height: Int): Boolean {
        val hMax = comps.maxOf { it.h }
        val vMax = comps.maxOf { it.v }
        val mcus = ((width + 8 * hMax - 1) / (8 * hMax)) * ((height + 8 * vMax - 1) / (8 * vMax))
        val r = BitReader(b, start)
        for (m in 0 until mcus) {
            for (c in comps) for (n in 0 until c.h * c.v) {
                if (!block(r, c.dc, c.ac)) return false
            }
        }
        // A whole frame ends right before EOI; the camera pads frames to a multiple of 8 bytes. A
        // frame missing data overruns instead; one with extra data would leave much more.
        return !r.overrun && r.bytesLeft() <= 64
    }

    /** [rowsBefore]: walks the scan one row of MCUs at a time, while the row ends before byte [valid]. */
    private fun rows(b: ByteArray, start: Int, comps: List<Component>, width: Int, height: Int, valid: Int): Int {
        val hMax = comps.maxOf { it.h }
        val vMax = comps.maxOf { it.v }
        val perRow = (width + 8 * hMax - 1) / (8 * hMax)
        val mcuRows = (height + 8 * vMax - 1) / (8 * vMax)
        val r = BitReader(b, start)
        var whole = 0
        rows@ for (row in 0 until mcuRows) {
            for (m in 0 until perRow) for (c in comps) for (n in 0 until c.h * c.v) {
                if (!block(r, c.dc, c.ac)) break@rows
            }
            if (r.overrun || r.consumed() > valid) break
            whole++
        }
        return minOf(whole * 8 * vMax, height)
    }

    private fun block(r: BitReader, dc: Huffman, ac: Huffman): Boolean {
        val s = decode(r, dc)
        if (s < 0 || s > 11) return false
        r.skip(s)
        var k = 1
        while (k < 64) {
            val rs = decode(r, ac)
            if (rs < 0) return false
            val size = rs and 15
            if (size == 0) {
                if (rs != 0xF0) break // EOB
                k += 16
            } else {
                k += (rs shr 4) + 1
                r.skip(size)
            }
        }
        return !r.overrun && k <= 64
    }

    private fun decode(r: BitReader, h: Huffman): Int {
        val e = h.lut[r.peek(LUT_BITS)]
        if (e != 0) {
            r.skip(e shr 8)
            return e and 0xFF
        }
        var code = r.peek(LUT_BITS + 1)
        var len = LUT_BITS + 1
        while (code > h.maxCode[len]) {
            len++
            if (len > 16) return -1
            code = r.peek(len)
        }
        r.skip(len)
        return h.values.getOrElse(h.valPtr[len] + code - h.minCode[len]) { -1 }
    }

    /**
     * Bits of the entropy-coded segment through a 32+ bit accumulator, unstuffing FF00. At a marker
     * (or the end) it feeds zeros and notes the overrun once those bits are actually consumed.
     */
    private class BitReader(private val b: ByteArray, private var pos: Int) {
        private var acc = 0L
        private var bits = 0
        /** Zero bits added past the end of the data, not yet consumed. */
        private var padding = 0
        var overrun = false
            private set

        private fun fill() {
            while (bits <= 48) {
                val byte: Int
                if (pos < b.size && !(u8(b, pos) == 0xFF && pos + 1 < b.size && u8(b, pos + 1) != 0x00)) {
                    byte = u8(b, pos)
                    pos += if (byte == 0xFF) 2 else 1
                } else {
                    byte = 0
                    padding += 8
                }
                acc = (acc shl 8) or byte.toLong()
                bits += 8
            }
        }

        fun peek(n: Int): Int {
            if (bits < n) fill()
            return ((acc ushr (bits - n)) and ((1L shl n) - 1)).toInt()
        }

        fun skip(n: Int) {
            if (bits < n) fill()
            bits -= n
            if (padding > bits) overrun = true
        }

        /** Bytes between the read position and the end of the buffer (EOI included). */
        fun bytesLeft() = b.size - (pos - (bits - padding) / 8)

        /** Bytes of the buffer read so far (those still in the accumulator are not). */
        fun consumed() = pos - (bits - padding) / 8
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
}
