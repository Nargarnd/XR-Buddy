package dev.nargarnd.xrbuddy.media.depth

import dev.nargarnd.xrbuddy.text.us
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.WritableByteChannel
import java.security.MessageDigest

/**
 * A model file stored as the differences from another one. The two bundled depth models share 99 %
 * of their weights, so the APK carries the game model as a delta against the video model
 * and the phone rebuilds it once, in app storage. The build writes the delta (app/build.gradle.kts,
 * PackDepthModels); this side reads it.
 *
 * Format, little-endian:
 * - magic "XRBD", version (u32) = 1;
 * - base size (u64), target size (u64), target SHA-256 (32 bytes);
 * - operation count (u32), then the operations in target order:
 *   - 0, length (u32), the bytes: bytes of the target itself;
 *   - 1, base offset (u64), length (u32): a range copied from the base.
 */
object ModelDelta {
    const val MAGIC = 0x44425258 // "XRBD" read as a little-endian int
    const val VERSION = 1
    const val OP_LITERAL = 0
    const val OP_COPY = 1

    /** Free space left over after a rebuild, at least. */
    private const val FREE_MARGIN = 64L shl 20

    class Header(val baseSize: Long, val targetSize: Long, val targetSha256: ByteArray) {
        /** A short name for the rebuilt file: changes whenever the target does. */
        val tag: String get() = targetSha256.take(8).joinToString("") { "%02x".us(it) }
    }

    /** Reads the header of [delta] and leaves the stream at the operation count. */
    fun readHeader(delta: DataInputStream): Header {
        if (delta.readIntLe() != MAGIC) throw IOException("not a model delta")
        val v = delta.readIntLe()
        if (v != VERSION) throw IOException("model delta version $v, expected $VERSION")
        val baseSize = delta.readLongLe()
        val targetSize = delta.readLongLe()
        val sha = ByteArray(32).also { delta.readFully(it) }
        return Header(baseSize, targetSize, sha)
    }

    /**
     * Writes the target to [out]: the operations of [delta] (positioned after [readHeader]) against
     * [base], the whole base file. Fails unless the result has the size and SHA-256 the header names.
     */
    fun apply(header: Header, delta: DataInputStream, base: ByteBuffer, out: WritableByteChannel) {
        if (base.remaining().toLong() != header.baseSize) throw IOException("base is ${base.remaining()} bytes, the delta expects ${header.baseSize}")
        val digest = MessageDigest.getInstance("SHA-256")
        val start = base.position()
        val chunk = ByteArray(1 shl 16)
        var written = 0L
        val ops = delta.readIntLe()
        repeat(ops) {
            when (val op = delta.readUnsignedByte()) {
                OP_LITERAL -> {
                    var left = delta.readIntLe()
                    if (left < 0) throw IOException("bad literal length")
                    while (left > 0) {
                        val n = minOf(left, chunk.size)
                        delta.readFully(chunk, 0, n)
                        digest.update(chunk, 0, n)
                        writeFully(out, ByteBuffer.wrap(chunk, 0, n))
                        left -= n; written += n
                    }
                }
                OP_COPY -> {
                    val offset = delta.readLongLe()
                    val length = delta.readIntLe()
                    if (offset < 0 || length < 0 || offset + length > header.baseSize) throw IOException("copy outside the base")
                    val slice = base.duplicate().apply { position(start + offset.toInt()); limit(start + offset.toInt() + length) }
                    digest.update(slice.duplicate())
                    writeFully(out, slice)
                    written += length
                }
                else -> throw IOException("unknown operation $op")
            }
        }
        if (written != header.targetSize) throw IOException("rebuilt $written bytes, expected ${header.targetSize}")
        if (!digest.digest().contentEquals(header.targetSha256)) throw IOException("rebuilt model does not match its checksum")
    }

    /**
     * The target of the delta that [openDelta] reads, as a file in [dir] named `<stem>-<tag>.tflite`:
     * reused when it is there, rebuilt against [base] otherwise. A rebuilt file is only kept once it
     * matched its checksum (written to a temporary name, then renamed), and files of [stem] with
     * another tag (an older model) or left half-written are deleted. Returns the file and whether it
     * was rebuilt now.
     */
    fun rebuildInto(dir: File, stem: String, openDelta: () -> InputStream, base: () -> ByteBuffer): Pair<File, Boolean> {
        val header = openDelta().deltaStream().use { readHeader(it) }
        dir.mkdirs()
        val out = File(dir, "$stem-${header.tag}.tflite")
        if (out.isFile && out.length() == header.targetSize) return out to false
        val ours = Regex(Regex.escape(stem) + "-[0-9a-f]{16}\\.tflite(\\.tmp)?")
        dir.listFiles { f -> ours.matches(f.name) }?.forEach { it.delete() }
        // Not on a nearly full phone: the write would take the last free space from everything else.
        if (dir.usableSpace < header.targetSize + FREE_MARGIN) {
            throw IOException("not enough free space (${dir.usableSpace shr 20} MiB free, ${(header.targetSize + FREE_MARGIN) shr 20} MiB needed)")
        }
        val tmp = File(dir, "${out.name}.tmp")
        try {
            openDelta().deltaStream().use { d ->
                val h = readHeader(d)
                FileOutputStream(tmp).use { fos ->
                    apply(h, d, base(), fos.channel)
                    fos.fd.sync()
                }
            }
            if (!tmp.renameTo(out)) throw IOException("cannot rename ${tmp.name}")
        } finally {
            tmp.delete()
        }
        return out to true
    }

    private fun writeFully(out: WritableByteChannel, buf: ByteBuffer) {
        while (buf.hasRemaining()) out.write(buf)
    }

    private fun DataInputStream.readIntLe(): Int = Integer.reverseBytes(readInt())
    private fun DataInputStream.readLongLe(): Long = java.lang.Long.reverseBytes(readLong())

    /** For tests: builds a delta from explicit operations (the build has its own writer). */
    internal fun write(baseSize: Long, target: ByteArray, ops: List<Pair<Int, LongArray>>): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256").digest(target)
        val body = java.io.ByteArrayOutputStream()
        fun le(n: Int, v: Long) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN).apply { if (n == 4) putInt(v.toInt()) else putLong(v) }.array()
        body.write(le(4, MAGIC.toLong())); body.write(le(4, VERSION.toLong()))
        body.write(le(8, baseSize)); body.write(le(8, target.size.toLong())); body.write(sha)
        body.write(le(4, ops.size.toLong()))
        for ((op, args) in ops) {
            body.write(op)
            if (op == OP_LITERAL) { body.write(le(4, args[1])); body.write(target, args[0].toInt(), args[1].toInt()) }
            else { body.write(le(8, args[0])); body.write(le(4, args[1])) }
        }
        return body.toByteArray()
    }
}

/** An [InputStream] wrapper the delta is read through: buffered, big reads. */
internal fun InputStream.deltaStream() = DataInputStream(buffered(1 shl 16))
