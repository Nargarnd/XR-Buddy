package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealProtocol.Reply
import java.io.DataInputStream
import java.io.IOException
import java.net.Socket
import java.util.TreeMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The control connection to XREAL One glasses ([XrealProtocol]) over a connected [socket]: one
 * request at a time, from one thread, with its answer. Count unsolicited messages by ID.
 *
 * @param onKey a hint on the reader thread. Post work elsewhere so this thread can receive replies.
 * @param onClosed the connection ended without [close]: why, on the link's reader thread
 */
class XrealLink(
    private val socket: Socket,
    private val onKey: (ByteArray) -> Unit,
    private val onClosed: (String) -> Unit,
) {
    constructor(socket: Socket, onClosed: (String) -> Unit) : this(socket, {}, onClosed)

    private class Waiting(val id: Int, val transaction: Int) {
        val done = CountDownLatch(1)
        @Volatile var body: ByteArray? = null
    }

    @Volatile private var waiting: Waiting? = null
    @Volatile private var closed = false
    private var transaction = 0
    /** Messages nobody asked for, by id. */
    private val unasked = TreeMap<Int, Int>()

    init {
        thread(name = "xreal-control", isDaemon = true) {
            val why = try { read(); "the glasses closed it" } catch (e: IOException) { e.message ?: e.javaClass.simpleName }
            val byUs = closed
            close()
            waiting?.done?.countDown()
            if (!byUs) onClosed(why)
        }
    }

    private fun read() {
        val input = DataInputStream(socket.getInputStream().buffered())
        while (!closed) {
            val id = input.readUnsignedShort()
            val length = input.readInt()
            if (length !in 0..MAX_LENGTH) throw IOException("a message of $length bytes")
            val body = ByteArray(length)
            input.readFully(body)
            val w = waiting
            if (w != null && w.id == id && length >= 4 && transactionOf(body) == w.transaction) {
                w.body = body.copyOfRange(4, length)
                waiting = null
                w.done.countDown()
            } else {
                synchronized(unasked) { unasked.merge(id, 1, Int::plus) }
                if (id == XrealProtocol.KEY_STATE_CHANGE && length > 0) onKey(body)
            }
        }
    }

    /** The answer's transaction number, without the bit that marks a request. */
    private fun transactionOf(b: ByteArray): Int =
        ((b[0].toInt() and 0x7F) shl 24) or ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)

    fun ask(id: Int, body: ByteArray, timeoutMs: Long = REPLY_MS): Reply {
        if (closed) return Reply.None
        transaction = if (transaction == Int.MAX_VALUE) 1 else transaction + 1
        val w = Waiting(id, transaction)
        waiting = w
        try {
            socket.getOutputStream().apply { write(XrealProtocol.request(id, transaction, body)); flush() }
            w.done.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: IOException) {
            return Reply.None
        } finally {
            waiting = null
        }
        return w.body?.let(XrealProtocol::reply) ?: Reply.None
    }

    fun get(id: Int, timeoutMs: Long = REPLY_MS): Reply = ask(id, XrealProtocol.GET, timeoutMs)
    fun set(id: Int, value: Int): Reply = ask(id, XrealProtocol.set(value))

    /** `0x278a x12, 0x272e x2`: what came unasked. Ids and counts only. */
    fun unasked(): String = synchronized(unasked) { unasked.entries.joinToString { "0x${it.key.toString(16)} x${it.value}" } }.ifEmpty { "none" }

    fun close() {
        closed = true
        try { socket.close() } catch (_: IOException) {}
    }

    companion object {
        const val REPLY_MS = 1_500L
        /** The configuration is a few hundred kilobytes. */
        private const val MAX_LENGTH = 8 * 1024 * 1024
    }
}
