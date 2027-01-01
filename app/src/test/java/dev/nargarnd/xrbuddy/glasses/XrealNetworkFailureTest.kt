package dev.nargarnd.xrbuddy.glasses

import dev.nargarnd.xrbuddy.glasses.XrealNetwork.Failure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.InetAddress

class XrealNetworkFailureTest {
    @Test fun usbIdentityDoesNotImplyAnAndroidNetwork() {
        assertEquals(Failure.NO_WIRED, XrealNetwork.failure(false, false, 0))
        assertEquals(Failure.NO_ADDRESS, XrealNetwork.failure(true, false, 0))
        assertEquals(Failure.NO_ROUTE, XrealNetwork.failure(true, true, 0))
    }

    @Test fun aSingleEligiblePeerIsRequired() {
        assertNull(XrealNetwork.failure(true, true, 1))
        assertEquals(Failure.AMBIGUOUS, XrealNetwork.failure(true, true, 2))
    }

    private val model = XrealModel.of(0x3318, 0x043E, "XREAL 1S", listOf(2 to 6))!!
    private fun ip(value: String) = InetAddress.getByName("169.254.$value")
    private val main = XrealNetwork.Candidate(9, "eth0", ip("2.10"), 24, ip("2.1"))
    private val aux = XrealNetwork.Candidate(7, "eth1", ip("1.10"), 24, ip("1.1"))

    @Test fun onePlusDualUsbPrefersTheProtocolPeerInEitherOrder() {
        assertEquals(main, XrealNetwork.select(model, setOf(aux, main)))
        assertEquals(main, XrealNetwork.select(model, setOf(main, aux)))
        val swapped = main.copy(iface = "eth1")
        assertEquals(swapped, XrealNetwork.select(model, setOf(aux.copy(iface = "eth0"), swapped)))
    }

    @Test fun otherModelsAndAmbiguousWiredLinksAreNotResolvedByGuessing() {
        val pair = setOf(aux, main)
        assertNull(XrealNetwork.select(null, pair))
        assertNull(XrealNetwork.select(XrealModel.ONE, pair))
        assertNull(XrealNetwork.select(model.copy(pid = 0x043D), pair))
        assertNull(XrealNetwork.select(model, pair + main.copy(network = 3, iface = "eth2")))
        for (other in listOf(aux.copy(network = main.network), aux.copy(iface = main.iface),
            aux.copy(prefix = 16), aux.copy(local = ip("1.12")), main.copy(network = 8, iface = "eth2"))) {
            assertNull(XrealNetwork.select(model, setOf(main, other)))
        }
    }

    @Test fun singleNetworkStillWorksAndLossOfAllLinksReturnsNothing() {
        assertEquals(main, XrealNetwork.select(model, setOf(main)))
        assertEquals(aux, XrealNetwork.select(model, setOf(aux)))
        assertNull(XrealNetwork.select(model, setOf(aux), hasMainLink = true))
        assertEquals(main, XrealNetwork.select(XrealModel.ONE, setOf(main)))
        assertNull(XrealNetwork.select<Int>(model, emptySet()))
    }
}
