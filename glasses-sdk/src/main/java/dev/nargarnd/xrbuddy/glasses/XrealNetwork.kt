package dev.nargarnd.xrbuddy.glasses

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.RouteInfo
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the network interface that XREAL One glasses make on USB among the phone's networks. Only
 * the sockets to the glasses are opened on it ([Network.getSocketFactory]): the process and the rest
 * of the phone keep their own network, and their internet.
 *
 * @param onChange the phone's networks changed, on a thread of the system
 */
class XrealNetwork(context: Context, private val log: (String) -> Unit, private val onChange: () -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private class Seen(@Volatile var link: LinkProperties? = null, @Volatile var caps: NetworkCapabilities? = null)
    /** A late callback of an earlier plug writes only to its own map. Null means stopped. */
    @Volatile private var seen: ConcurrentHashMap<Network, Seen>? = null
    @Volatile private var registrationError: String? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var request: ConnectivityManager.NetworkCallback? = null

    /**
     * Some phones do not provision Ethernet for a passive listener. Ask Android to keep
     * a wired network up while a real 1S needs it. Never bind the process or assume that
     * the network satisfying this request belongs to the glasses. [find] still decides.
     */
    @Synchronized fun requestWired() {
        if (request != null || seen == null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onChange()
            override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = onChange()
            override fun onLost(network: Network) = onChange()
        }
        try {
            val spec = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_USB)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.requestNetwork(spec, cb)
            request = cb
            log("XREAL: requested USB/Ethernet from Android")
        } catch (e: RuntimeException) {
            // The OS can decline an active request. Passive observation and snapshots still work.
            log("XREAL: wired network request refused (" + e.javaClass.simpleName + ")")
        }
    }

    @Synchronized fun releaseWired() {
        val cb = request ?: return
        request = null
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun watcher(seen: ConcurrentHashMap<Network, Seen>) = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
            seen.getOrPut(network, ::Seen).link = link
            onChange()
        }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val s = seen.getOrPut(network, ::Seen)
            val changed = s.caps?.let(::wired) != wired(caps)
            s.caps = caps
            if (changed) onChange()
        }
        override fun onLost(network: Network) { seen.remove(network); onChange() }
    }

    /** Follows the networks from now on: only while the glasses are on USB. */
    @Synchronized fun start() {
        if (callback != null) return
        val networks = ConcurrentHashMap<Network, Seen>()
        seen = networks
        registrationError = null
        val c = watcher(networks)
        // No capability asked for: the glasses' network has no internet.
        try { cm.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), c); callback = c }
        catch (e: RuntimeException) {
            registrationError = e.javaClass.simpleName
            log("XREAL: network callback unavailable ($registrationError), checking on demand")
        }
    }

    @Synchronized fun stop() {
        releaseWired()
        seen = null
        registrationError = null
        callback?.let { c -> runCatching { cm.unregisterNetworkCallback(c) } }
        callback = null
    }

    data class Endpoint(val network: Network, val host: InetAddress)

    private fun wired(c: NetworkCapabilities) =
        !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || c.hasTransport(NetworkCapabilities.TRANSPORT_USB))

    /** Also inspect links already up at plug-in, even if the callback is late or registration failed.
     * A snapshot is local to this check. Never reuse its entries on a later plug. */
    @Suppress("DEPRECATION")
    private fun snapshot(watch: Map<Network, Seen>, out: MutableList<String>?): Map<Network, Seen> {
        val callbacks = HashMap(watch)
        val networks = try { cm.allNetworks } catch (e: RuntimeException) {
            out?.add("network snapshot unavailable (${e.javaClass.simpleName}), using callbacks")
            return callbacks
        }
        out?.add("network snapshot: ${networks.size}, callbacks: ${callbacks.size}")
        // allNetworks can change during enumeration. Recheck the complete pair for every candidate,
        // including callback-only entries. Never combine old addresses with new capabilities.
        return (callbacks.keys + networks).associateWith { network ->
            try {
                Seen(cm.getLinkProperties(network), cm.getNetworkCapabilities(network))
            } catch (e: RuntimeException) {
                out?.add("network details unavailable (${e.javaClass.simpleName})")
                Seen()
            }
        }
    }

    /** Both sockets must use the same unambiguous USB link, even after the network wait expires. */
    fun find(model: XrealModel?): Endpoint? = inspect(model, null).endpoint

    enum class Failure { NO_WIRED, NO_ADDRESS, NO_ROUTE, AMBIGUOUS }
    data class Check(val endpoint: Endpoint?, val failure: Failure?)

    /** Recheck at the deadline so late DHCP completion and the UI verdict use the same snapshot. */
    fun check(model: XrealModel?): Check = inspect(model, null)

    private fun inspect(model: XrealModel?, out: MutableList<String>?): Check {
        val oneS = model?.isOneS == true
        val watch = seen ?: return Check(null, Failure.NO_WIRED)
        var hasWired = false
        var hasAddress = false
        var hasMainLink = false
        registrationError?.let { out?.add("network callback failed ($it), checking on demand") }
        val candidates = mutableSetOf<Candidate<Network>>()
        for ((network, s) in snapshot(watch, out)) {
            val link = s.link
            val iface = link?.interfaceName
            val caps = s.caps
            val reasons = mutableSetOf<String>()
            when {
                link == null -> reasons += "no link properties"
                iface.isNullOrBlank() -> reasons += "no interface name"
                caps == null -> reasons += "no capabilities"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> reasons += "vpn"
                !wired(caps) -> reasons += "neither usb nor ethernet"
                else -> {
                    hasWired = true
                    for (local in link.linkAddresses) {
                        if (!local.address.isLocalV4()) continue
                        hasAddress = true
                        if (local.address == mainLocal && local.prefixLength == 24) hasMainLink = true
                        var issue = "no peer in usable local prefix"
                        val host = peer(local.address, local.prefixLength, wired = true, oneS = oneS) { address ->
                            if (link.linkAddresses.any { it.address == address }) {
                                issue = "peer is a local address"
                                return@peer false
                            }
                            val routes = link.routes.filter { it.matches(address) }.map {
                                Route(it.destination.prefixLength, it.type == RouteInfo.RTN_UNICAST, it.hasGateway(), it.getInterface())
                            }
                            val rejected = routeIssue(iface, routes)
                            if (rejected != null) issue = rejected
                            rejected == null
                        }
                        if (host == null) reasons += issue else candidates += Candidate(network, iface, local.address, local.prefixLength, host)
                    }
                    if (reasons.isEmpty() && candidates.none { it.network == network }) reasons += "no link-local IPv4"
                }
            }
            if (out != null) {
                val local = link?.linkAddresses.orEmpty().mapNotNull { localPrefix(it.address, it.prefixLength) }
                val matches = candidates.filter { it.network == network }.map { it.host.hostAddress }
                val detail = if (matches.isEmpty()) "rejected: ${reasons.joinToString()}" else "eligible: ${matches.joinToString()}"
                out += "network ${iface ?: "?"} [${transports(caps)}] ${local.joinToString()} $detail"
            }
        }
        if (seen !== watch) return Check(null, Failure.NO_WIRED)
        val chosen = select(model, candidates, hasMainLink)
        val selected = chosen?.let { Endpoint(it.network, it.host) }
        val remaining = when {
            selected != null -> 1
            candidates.size == 1 -> 0  // The alternate cannot replace a blocked primary.
            else -> candidates.size
        }
        if (chosen != null && candidates.any { it.host != chosen.host }) {
            out?.add("1S dual USB: control and IMU on ${chosen.iface}")
        }
        out?.add(when {
            selected != null -> "selected peer: ${selected.host.hostAddress}"
            remaining == 0 -> "no eligible usb network"
            else -> "ambiguous: ${candidates.size} eligible network/peer pairs"
        })
        return Check(selected, failure(hasWired, hasAddress, remaining))
    }

    /** The callback need not have arrived yet for a network found in a snapshot. */
    fun nameOf(network: Network): String =
        seen?.get(network)?.link?.interfaceName ?: runCatching { cm.getLinkProperties(network)?.interfaceName }.getOrNull() ?: "?"

    /** Keep other addresses private, including on interfaces Android does not expose as a Network. */
    fun report(model: XrealModel?): List<String> {
        val out = ArrayList<String>()
        val glasses = inspect(model, out).endpoint?.network
        val names = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.map { iface ->
                val local = iface.interfaceAddresses.mapNotNull { localPrefix(it.address, it.networkPrefixLength.toInt()) }
                if (local.isEmpty()) iface.name else "${iface.name} ${local.joinToString()}"
            }
        }.getOrDefault(emptyList())
        out += "interfaces up: ${names.joinToString().ifEmpty { "none seen" }}"
        val active = runCatching { cm.activeNetwork }.getOrNull()
        val caps = active?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
        out += "the phone's own network: " + (if (caps == null) "none" else "[${transports(caps)}] internet ${if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "works" else "not confirmed"}") +
            (if (active != null && active == glasses) "; WARNING: it is the glasses'" else "")
        return out
    }

    private fun transports(c: NetworkCapabilities?): String = if (c == null) "?" else listOf(
        NetworkCapabilities.TRANSPORT_CELLULAR to "mobile", NetworkCapabilities.TRANSPORT_WIFI to "wifi", NetworkCapabilities.TRANSPORT_BLUETOOTH to "bluetooth",
        NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet", NetworkCapabilities.TRANSPORT_VPN to "vpn", NetworkCapabilities.TRANSPORT_USB to "usb",
    ).filter { c.hasTransport(it.first) }.joinToString("+") { it.second }.ifEmpty { "other" }

    /** Only routes matching the proposed peer are considered. */
    data class Route(val prefix: Int, val unicast: Boolean, val gateway: Boolean, val iface: String?)

    /** A directly routed, non-VPN wired peer, after all link and route checks. */
    data class Candidate<N>(val network: N, val iface: String, val local: InetAddress, val prefix: Int, val host: InetAddress)

    companion object {
        /**
         * The 043E 1S on a OnePlus 13 exposes two Ethernet interfaces at once. Only the
         * observed pair qualifies. Use One's documented control/IMU endpoint regardless
         * of enumeration order. Never use interface numbering or try writes on both.
         */
        fun <N> select(model: XrealModel?, links: Set<Candidate<N>>, hasMainLink: Boolean = false): Candidate<N>? {
            val first = links.firstOrNull() ?: return null
            if (links.all { it.network == first.network && it.host == first.host }) {
                // Do not switch to the auxiliary peer if the primary route was rejected.
                if (model?.isOneS == true && model.pid == 0x043E && hasMainLink && first.host == alternate) return null
                return first
            }
            if (model?.isOneS != true || model.pid != 0x043E || links.size != 2) return null
            val main = links.singleOrNull { it.host == primary && it.local == mainLocal && it.prefix == 24 } ?: return null
            val aux = links.singleOrNull { it.host == alternate && it.local == auxLocal && it.prefix == 24 } ?: return null
            return main.takeIf { it.network != aux.network && it.iface != aux.iface }
        }

        fun failure(wired: Boolean, addressed: Boolean, endpoints: Int): Failure? = when {
            endpoints > 1 -> Failure.AMBIGUOUS
            endpoints == 1 -> null
            !wired -> Failure.NO_WIRED
            !addressed -> Failure.NO_ADDRESS
            else -> Failure.NO_ROUTE
        }

        private fun InetAddress.isLocalV4() = this is Inet4Address && isLinkLocalAddress

        fun localPrefix(address: InetAddress, prefix: Int): String? =
            if (address.isLocalV4()) "${address.hostAddress}/$prefix" else null

        /** A less specific direct route must not hide a blocked or redirected host route. */
        fun routeIssue(iface: String, routes: List<Route>): String? {
            val prefix = routes.maxOfOrNull { it.prefix } ?: return "no matching route"
            if (prefix <= 0) return "default route only"
            val best = routes.filter { it.prefix == prefix }
            return when {
                best.any { !it.unicast } -> "route is not unicast"
                best.any { it.gateway } -> "route via gateway"
                best.any { it.iface != iface } -> "route on another interface"
                else -> null
            }
        }

        private val primary = InetAddress.getByName(XrealProtocol.HOST)
        private val alternate = InetAddress.getByName("169.254.1.1")
        private val mainLocal = InetAddress.getByName("169.254.2.10")
        private val auxLocal = InetAddress.getByName("169.254.1.10")

        /**
         * Require a directly routed link-local peer. Some systems configure a /16 instead of a /24.
         * Only a 1S with a local 169.254.1.x address can use the alternate address.
         */
        fun peer(local: InetAddress, prefix: Int, wired: Boolean, oneS: Boolean, direct: (InetAddress) -> Boolean): InetAddress? {
            if (!wired || local !is Inet4Address || !local.isLinkLocalAddress || prefix !in 16..30) return null
            if (local == primary || local == alternate) return null
            val host = if (oneS && local.address[2].toInt() == 1) alternate else primary
            val address = ByteBuffer.wrap(local.address).int
            val mask = (1 shl (32 - prefix)) - 1
            if (address and mask == 0 || address and mask == mask) return null
            val difference = address xor ByteBuffer.wrap(host.address).int
            return host.takeIf { difference and mask.inv() == 0 && direct(it) }
        }
    }
}
