package dev.nargarnd.xrbuddy.glasses

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Finds the network interface that XREAL One glasses make on USB among the phone's networks. Only
 * the sockets to the glasses are opened on it ([Network.getSocketFactory]): the process and the rest
 * of the phone keep their own network, and their internet.
 *
 * @param onChange the phone's networks changed, on a thread of the system
 */
class XrealNetwork(context: Context, private val log: (String) -> Unit, private val onChange: () -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private class Seen { @Volatile var link: LinkProperties? = null; @Volatile var caps: NetworkCapabilities? = null }
    /** The networks since the last [start]; a late callback of an earlier one writes to its own map. */
    @Volatile private var seen = java.util.concurrent.ConcurrentHashMap<Network, Seen>()
    private var callback: ConnectivityManager.NetworkCallback? = null

    private fun watcher(seen: java.util.concurrent.ConcurrentHashMap<Network, Seen>) = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) {
            seen.getOrPut(network, ::Seen).link = link
            onChange()
        }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            // The first one completes what [rank] needs; later ones are signal strength and the like.
            val first = seen.getOrPut(network, ::Seen).let { s -> (s.caps == null).also { s.caps = caps } }
            if (first) onChange()
        }
        override fun onLost(network: Network) { seen.remove(network); onChange() }
    }

    /** Follows the networks from now on: only while the glasses are on USB. */
    @Synchronized fun start() {
        if (callback != null) return
        seen = java.util.concurrent.ConcurrentHashMap()
        val c = watcher(seen)
        // No capability asked for: the glasses' network has no internet.
        try { cm.registerNetworkCallback(NetworkRequest.Builder().clearCapabilities().build(), c); callback = c }
        catch (e: RuntimeException) { log("XREAL: the phone's networks can't be watched: $e") }
    }

    @Synchronized fun stop() {
        val c = callback ?: return
        callback = null
        runCatching { cm.unregisterNetworkCallback(c) }
        seen = java.util.concurrent.ConcurrentHashMap()
    }

    /** The glasses' network, or null while there is none. [sure]: not one that could as well be a dock's ([SURE]). */
    fun find(sure: Boolean = false): Network? =
        seen.entries.map { (n, s) -> n to rank(s) }.filter { it.second >= if (sure) SURE else 1 }.maxByOrNull { it.second }?.first

    /** Whether the phone still has [network]. */
    fun has(network: Network): Boolean = seen.containsKey(network)

    /** The interface name of [network]. */
    fun nameOf(network: Network): String = seen[network]?.link?.interfaceName ?: "?"

    private fun rank(s: Seen): Int {
        val link = s.link ?: return 0
        val host = InetAddress.getByName(XrealProtocol.HOST) // a literal: nothing is looked up
        return rank(
            addresses = link.linkAddresses.mapNotNull { it.address.hostAddress },
            wired = s.caps?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) || it.hasTransport(NetworkCapabilities.TRANSPORT_USB) } == true,
            routed = link.routes.any { !it.isDefaultRoute && it.matches(host) },
        )
    }

    /**
     * The phone's networks for the device report: whether the glasses' came up, and whether the phone
     * still has its internet. Of the addresses only link-local ones are shown.
     */
    fun report(): List<String> {
        val out = ArrayList<String>()
        val glasses = find()
        seen.forEach { (n, s) ->
            val local = s.link?.linkAddresses.orEmpty().mapNotNull { it.address.hostAddress }.filter { it.startsWith(LINK_LOCAL) }
            out += "network ${s.link?.interfaceName ?: "?"} [${transports(s.caps)}]" + (if (local.isEmpty()) "" else " ${local.joinToString()}") +
                (if (n == glasses) " <- the glasses'" else "")
        }
        val names = runCatching { NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.map { it.name } }.getOrDefault(emptyList())
        out += "interfaces up: ${names.joinToString().ifEmpty { "none seen" }}"
        val active = cm.activeNetwork
        val caps = active?.let { cm.getNetworkCapabilities(it) }
        out += "the phone's own network: " + (if (caps == null) "none" else "[${transports(caps)}] internet ${if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) "works" else "not confirmed"}") +
            (if (active != null && active == glasses) "; WARNING: it is the glasses'" else "")
        return out
    }

    private fun transports(c: NetworkCapabilities?): String = if (c == null) "?" else listOf(
        NetworkCapabilities.TRANSPORT_CELLULAR to "mobile", NetworkCapabilities.TRANSPORT_WIFI to "wifi", NetworkCapabilities.TRANSPORT_BLUETOOTH to "bluetooth",
        NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet", NetworkCapabilities.TRANSPORT_VPN to "vpn", NetworkCapabilities.TRANSPORT_USB to "usb",
    ).filter { c.hasTransport(it.first) }.joinToString("+") { it.second }.ifEmpty { "other" }

    companion object {
        private const val LINK_LOCAL = "169.254."
        /** The lowest [rank] with an address or a route that points to the glasses. */
        const val SURE = 3
        private val SUBNET = XrealProtocol.HOST.substringBeforeLast('.') + "."

        /**
         * How likely a network is the glasses': 0 is not. An address beside theirs is best; then a
         * link-local one, a route to them, or nothing more than a wired network (the phone may still
         * be waiting for an address).
         */
        fun rank(addresses: List<String>, wired: Boolean, routed: Boolean): Int = when {
            addresses.any { it.startsWith(SUBNET) } -> if (wired) 6 else 5
            wired && addresses.any { it.startsWith(LINK_LOCAL) } -> 4
            wired && routed -> 3
            wired -> 2
            addresses.any { it.startsWith(LINK_LOCAL) } -> 1
            else -> 0
        }
    }
}
