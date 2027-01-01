package dev.nargarnd.xrbuddy.session

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.RouteInfo
import android.os.SystemClock
import dev.nargarnd.xrbuddy.R
import dev.nargarnd.xrbuddy.glasses.Canvas
import dev.nargarnd.xrbuddy.glasses.DisplayOnlyGlasses
import dev.nargarnd.xrbuddy.glasses.GlassesCapabilities
import dev.nargarnd.xrbuddy.glasses.HostImuAxes
import dev.nargarnd.xrbuddy.glasses.ImuAxes
import dev.nargarnd.xrbuddy.glasses.ImuSink
import dev.nargarnd.xrbuddy.glasses.TintScale
import dev.nargarnd.xrbuddy.glasses.XrGlasses
import dev.nargarnd.xrbuddy.text.UiText
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Read-only One-series IMU. The owner selects Follow without stabilisation on the glasses. */
internal class Xreal1sGlasses(
    context: Context,
    private val log: (String) -> Unit,
    private val display: DisplayOnlyGlasses = DisplayOnlyGlasses(),
) : XrGlasses by display {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val usb = context.getSystemService(UsbManager::class.java)
    private val prefs = context.getSharedPreferences("xreal_1s", Context.MODE_PRIVATE)
    private val model = OneXrStream.modelAxes
    private val stored get() = ImuAxes.parse(prefs.getString("axes", null))
    override val capabilities: StateFlow<GlassesCapabilities> =
        MutableStateFlow(GlassesCapabilities(
            hostImu = true, ownTrackingByHand = true, fovDiagonalDeg = 52f, tintScale = TintScale.ThreeLevels,
        ))
    @Volatile private var standard = false

    fun update(width: Int, height: Int, wideIsSbs: Boolean) {
        standard = width in 1..1920 && height in 1..width
        display.update("XREAL 1S", width, wideIsSbs)
        if (!standard) active?.let { fail(it, UiText(R.string.xreal_standard), "left standard 2D") }
    }

    override val hostImuUnavailable: UiText?
        get() = if (!standard || display.currentCanvas != Canvas.Standard) UiText(R.string.xreal_standard) else null
    override val hostImuAxes: HostImuAxes
        get() = stored.let { HostImuAxes(model, it, active?.axes ?: it ?: model) }
    override fun setHostImuAxes(axes: ImuAxes?): UiText? {
        prefs.edit().putString("axes", axes?.takeUnless { it == model }?.encode()).apply()
        return null
    }

    private class Run(val axes: ImuAxes, val stopped: ((UiText) -> Unit)?) {
        @Volatile var socket: Socket? = null
        @Volatile var status = "looking for USB Ethernet"
    }

    @Volatile private var active: Run? = null
    val imuInUse get() = active != null
    @Volatile private var last = "idle"
    @Volatile var failure: UiText? = null
        private set
    fun report() = "XREAL 1S (experimental): ${active?.status ?: last}; ${hostImuAxes.describe()}"

    @Synchronized override fun openImu(hz: Int, sink: ImuSink, onStopped: ((UiText) -> Unit)?): Boolean {
        if (hostImuUnavailable != null) return false
        // A diagnostic must not replace a running space's sink and leave its camera frozen.
        if (active != null) {
            log("XREAL 1S: IMU already in use")
            return false
        }
        failure = null
        val run = Run(stored ?: model, onStopped)
        active = run
        thread(name = "xreal-1s-imu", isDaemon = true) {
            try {
                receive(run, hz, sink)
            } catch (e: Exception) {
                fail(run, UiText(R.string.xreal_stream), e.javaClass.simpleName)
            }
        }
        return true
    }

    @Synchronized override fun closeImu() {
        val old = active ?: return
        active = null
        last = "closed; " + old.status
        runCatching { old.socket?.close() }
    }

    fun detached() {
        active?.let { fail(it, UiText(R.string.xreal_stream), "display disconnected") }
    }

    private fun fail(run: Run, reason: UiText, detail: String) {
        synchronized(this) {
            if (active !== run) return
            closeImu()
            failure = reason
            last = "$detail; " + run.status
        }
        log("XREAL 1S: $last")
        run.stopped?.invoke(reason)
    }

    // The standalone probe also uses this reader, without the control SDK. Read descriptors
    // only: the kernel must retain both network interfaces.
    private fun dual1s(): Boolean = runCatching {
        val device = usb?.deviceList?.values?.singleOrNull { it.vendorId == 0x3318 } ?: return@runCatching false
        val name = device.productName.orEmpty()
        device.productId == 0x043E && !name.contains("recovery", true) && !name.contains("bootloader", true) &&
            (0 until device.interfaceCount).any { index ->
                val itf = device.getInterface(index)
                itf.interfaceClass == UsbConstants.USB_CLASS_COMM && (itf.interfaceSubclass == 6 || itf.interfaceSubclass == 13)
            }
    }.getOrDefault(false)

    // As in one-xr, bind only the socket. Never move the process, streaming apps or Wi-Fi
    // to the USB network. Some phones expose the ECM link instead of NCM.
    @Suppress("DEPRECATION")
    private fun routes(): List<Pair<Network, InetAddress>> {
        val cm = connectivity ?: return emptyList()
        val wired = cm.allNetworks.flatMap { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@flatMap emptyList()
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                !(caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_USB))) return@flatMap emptyList()
            val props = cm.getLinkProperties(network) ?: return@flatMap emptyList()
            val linkName = props.interfaceName ?: return@flatMap emptyList()
            val links = props.linkAddresses
            links.map { local ->
                OneXrLink(network, linkName, local.address, local.prefixLength) { host ->
                    val matches = props.routes.filter { it.matches(host) }
                    val prefix = matches.maxOfOrNull { it.destination.prefixLength }
                    // A tied gateway or unreachable route must not depend on enumeration order.
                    prefix != null && links.none { it.address == host } &&
                        matches.filter { it.destination.prefixLength == prefix }.all {
                            it.type == RouteInfo.RTN_UNICAST && !it.hasGateway() && !it.isDefaultRoute && it.getInterface() == linkName
                        }
                }
            }
        }
        return OneXrLink.routes(wired, ::dual1s)
    }

    private fun receive(run: Run, hz: Int, sink: ImuSink) {
        val start = OneXrStartup(SystemClock.elapsedRealtime())
        var reason = R.string.xreal_network
        var strongest = 0
        while (active === run && start.remaining(SystemClock.elapsedRealtime()) > 0) {
            for ((network, address) in routes()) {
                if (active !== run) return
                if (start.remaining(SystemClock.elapsedRealtime()) == 0) break
                val host = address.hostAddress
                val stream = OneXrStream(hz, run.axes, sink)
                var connected = false
                try {
                    network.socketFactory.createSocket().use { socket ->
                        run.socket = socket
                        if (active !== run) return
                        socket.connect(InetSocketAddress(address, 52998), start.connectTimeout(SystemClock.elapsedRealtime()))
                        connected = true
                        val input = socket.getInputStream()
                        val buffer = ByteArray(8192)
                        var readBy = start.firstReadDeadline(SystemClock.elapsedRealtime())
                        var logged = 0L
                        var timeout = 0
                        while (active === run) {
                            val left = readBy - SystemClock.elapsedRealtime()
                            if (left <= 0) throw SocketTimeoutException("no IMU")
                            if (timeout != left.toInt()) {
                                timeout = left.toInt()
                                socket.soTimeout = timeout
                            }
                            val n = input.read(buffer)
                            if (active !== run) return
                            if (n < 0) throw IOException("EOF")
                            val now = SystemClock.elapsedRealtimeNanos()
                            val nowMs = now / 1_000_000L
                            if (nowMs >= readBy) throw SocketTimeoutException("no IMU")
                            val before = stream.samples
                            stream.append(buffer, n, now)
                            if (stream.samples != before) {
                                readBy = nowMs + OneXrStartup.QUIET_MS
                                if (before == 0L || now - logged >= 1_000_000_000L) {
                                    logged = now
                                    run.status = "$host, " + stream.samples + " samples"
                                    if (before == 0L) log("XREAL 1S: first IMU sample on $host")
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    if (stream.samples > 0) throw e // Do not carry a stale pose into a new link.
                    // Keep the most useful attempt. A timed-out fallback must not hide an
                    // accessible first endpoint that sent an unfamiliar packet format.
                    val stage = when {
                        stream.receivedBytes > 0 -> 3
                        connected -> 2
                        else -> 1
                    }
                    if (stage >= strongest) {
                        strongest = stage
                        reason = when (stage) {
                            3 -> R.string.xreal_format
                            2 -> R.string.xreal_silent
                            else -> R.string.xreal_tcp
                        }
                        run.status = "$host: ${e.javaClass.simpleName}, connected=$connected, " +
                            "${stream.receivedBytes} bytes, ${stream.frames} frames, ${stream.imuFrames} IMU"
                    }
                } finally {
                    run.socket = null
                }
            }
            if (active === run) Thread.sleep(minOf(100, start.remaining(SystemClock.elapsedRealtime())).toLong())
        }
        fail(run, UiText(reason), "no stream")
    }
}

/** All candidate sockets share one budget. Leave a full second for XR Space's 3 s start check. */
internal class OneXrStartup(startMs: Long) {
    private val deadline = startMs + 1_750L

    fun remaining(nowMs: Long) = (deadline - nowMs).coerceAtLeast(0L).toInt()

    // A timeout of zero means "wait forever" to Socket.
    fun connectTimeout(nowMs: Long): Int = minOf(400, remaining(nowMs)).also {
        if (it == 0) throw SocketTimeoutException("IMU startup expired")
    }

    fun firstReadDeadline(nowMs: Long) = minOf(deadline, nowMs + QUIET_MS)

    companion object {
        const val QUIET_MS = 500L
    }
}
